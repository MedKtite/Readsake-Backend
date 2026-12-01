package com.readsake.dev.services;

import com.readsake.dev.exceptions.ServiceUnavailableException;
import com.readsake.dev.exceptions.UnauthorizedException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AppleOAuthService {
    private static final Logger log = LoggerFactory.getLogger(AppleOAuthService.class);
    private static final String ISSUER = "https://appleid.apple.com";
    private static final String TOKEN_ENCRYPTION_SALT = "c51a82d71798ba9f";

    private final RestClient apple;
    private final JdbcClient jdbc;
    private final String clientId;
    private final String teamId;
    private final String keyId;
    private final String privateKeyPath;
    private final String encryptionKey;

    public AppleOAuthService(JdbcClient jdbc,
                             @Value("${APPLE_CLIENT_ID:io.readsake.app}") String clientId,
                             @Value("${APPLE_TEAM_ID:}") String teamId,
                             @Value("${APPLE_KEY_ID:}") String keyId,
                             @Value("${APPLE_PRIVATE_KEY_PATH:}") String privateKeyPath,
                             @Value("${APPLE_REFRESH_TOKEN_ENCRYPTION_KEY:}") String encryptionKey) {
        this.jdbc = jdbc;
        this.clientId = clientId;
        this.teamId = teamId;
        this.keyId = keyId;
        this.privateKeyPath = privateKeyPath;
        this.encryptionKey = encryptionKey;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(8));
        this.apple = RestClient.builder().baseUrl(ISSUER).requestFactory(factory).build();
    }

    public Identity exchange(String code) {
        var form = clientCredentials();
        form.add("grant_type", "authorization_code");
        form.add("code", code);

        try {
            var tokens = apple.post().uri("/auth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(TokenResponse.class);
            if (tokens == null || !StringUtils.hasText(tokens.id_token())
                    || !StringUtils.hasText(tokens.refresh_token())) {
                throw new UnauthorizedException("Apple token response was incomplete.");
            }
            var keys = apple.get().uri("/auth/keys").retrieve().body(AppleKeys.class);
            Claims claims = Jwts.parser().requireIssuer(ISSUER).requireAudience(clientId)
                    .keyLocator(header -> verificationKey(keys, header.get("kid"), header.get("alg")))
                    .build().parseSignedClaims(tokens.id_token()).getPayload();
            if (!StringUtils.hasText(claims.getSubject()) || claims.getExpiration() == null) {
                throw new UnauthorizedException("Apple token was invalid.");
            }
            String email = "true".equals(String.valueOf(claims.get("email_verified")))
                    ? claims.get("email", String.class) : null;
            return new Identity(claims.getSubject(), email, tokens.refresh_token());
        } catch (JwtException e) {
            throw new UnauthorizedException("Apple token was invalid.");
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 400 && invalidGrant(e)) {
                throw new UnauthorizedException("Apple token was invalid or expired.");
            }
            throw unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    public void storeRefreshToken(UUID userId, String token) {
        String encrypted = Encryptors.delux(encryptionKey, TOKEN_ENCRYPTION_SALT).encrypt(token);
        jdbc.sql("""
                INSERT INTO apple_oauth_tokens (user_id, refresh_token)
                VALUES (:userId, :token)
                ON CONFLICT (user_id) DO UPDATE SET refresh_token = EXCLUDED.refresh_token
                """).param("userId", userId).param("token", encrypted).update();
    }

    public void revokeForAccountDeletion(UUID userId) {
        try {
            var stored = jdbc.sql("SELECT refresh_token FROM apple_oauth_tokens WHERE user_id = :userId")
                    .param("userId", userId).query(String.class).optional();
            if (stored.isEmpty()) {
                return;
            }
            var form = clientCredentials();
            form.add("token", Encryptors.delux(encryptionKey, TOKEN_ENCRYPTION_SALT).decrypt(stored.get()));
            form.add("token_type_hint", "refresh_token");
            apple.post().uri("/auth/revoke").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().toBodilessEntity();
        } catch (RuntimeException e) {
            // Fulfill deletion even if Apple cannot revoke the credential.
            log.warn("Apple authorization revocation failed for account {} ({})",
                    userId, e.getClass().getSimpleName());
        }
    }

    private LinkedMultiValueMap<String, String> clientCredentials() {
        if (!StringUtils.hasText(clientId) || !StringUtils.hasText(teamId) || !StringUtils.hasText(keyId)
                || !StringUtils.hasText(privateKeyPath) || !StringUtils.hasText(encryptionKey)) {
            throw unavailable();
        }
        try {
            String pem = Files.readString(Path.of(privateKeyPath));
            byte[] bytes = Base64.getMimeDecoder().decode(
                    pem.replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", ""));
            var key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(bytes));
            Instant now = Instant.now();
            String secret = Jwts.builder().header().keyId(keyId).and()
                    .issuer(teamId).subject(clientId).audience().add(ISSUER).and()
                    .issuedAt(Date.from(now)).expiration(Date.from(now.plus(Duration.ofMinutes(5))))
                    .signWith(key, Jwts.SIG.ES256).compact();
            var form = new LinkedMultiValueMap<String, String>();
            form.add("client_id", clientId);
            form.add("client_secret", secret);
            return form;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            log.warn("Apple sign-in configuration is invalid ({})", e.getClass().getSimpleName());
            throw unavailable();
        }
    }

    private static RSAPublicKey verificationKey(AppleKeys keys, Object keyId, Object algorithm) {
        if (keys == null || keys.keys() == null || !(keyId instanceof String) || !"RS256".equals(algorithm)) {
            throw new JwtException("Missing Apple signing key");
        }
        for (AppleKey key : keys.keys()) {
            if (!keyId.equals(key.kid()) || !"RSA".equals(key.kty())) {
                continue;
            }
            try {
                var decoder = Base64.getUrlDecoder();
                var spec = new RSAPublicKeySpec(
                        new BigInteger(1, decoder.decode(key.n())), new BigInteger(1, decoder.decode(key.e())));
                return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
            } catch (GeneralSecurityException | IllegalArgumentException e) {
                throw new JwtException("Invalid Apple signing key", e);
            }
        }
        throw new JwtException("Unknown Apple signing key");
    }

    private static boolean invalidGrant(RestClientResponseException error) {
        try {
            var body = error.getResponseBodyAs(Map.class);
            return body != null && "invalid_grant".equals(body.get("error"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static ServiceUnavailableException unavailable() {
        return new ServiceUnavailableException("Apple sign-in is unavailable.");
    }

    public record Identity(String subject, String email, String refreshToken) {}
    private record TokenResponse(String id_token, String refresh_token) {}
    private record AppleKeys(List<AppleKey> keys) {}
    private record AppleKey(String kid, String kty, String n, String e) {}
}
