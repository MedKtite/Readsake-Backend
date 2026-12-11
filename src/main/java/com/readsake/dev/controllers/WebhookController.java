package com.readsake.dev.controllers;

import com.readsake.dev.dto.subscription.RevenueCatWebhookPayload;
import com.readsake.dev.exceptions.UnauthorizedException;
import com.readsake.dev.services.SubscriptionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Webhook receiver — bypassed by JWT auth (see SecurityConstants.AUTH_WHITELIST).
 * The endpoint does its own shared-secret check via the Authorization header.
 */
@RestController
@RequestMapping("/webhooks")
public class WebhookController {

    @Value("${revenuecat.webhook-secret:}")
    private String revenuecatSecret;

    @Autowired
    private Environment environment;

    @Autowired
    private SubscriptionService subscriptionService;

    @PostMapping("/revenuecat")
    public ResponseEntity<Void> revenuecat(HttpServletRequest request,
                                           @RequestBody RevenueCatWebhookPayload payload) {
        verifyWebhookAuthorization(request);
        subscriptionService.processWebhook(payload);
        // 200 OK — RevenueCat retries on non-2xx.
        return ResponseEntity.ok().build();
    }

    /**
     * Compares the Authorization header against the configured shared secret.
     * A blank secret accepts any caller in dev (makes curl-testing easy), but is refused in prod: the endpoint
     * is public and would otherwise let anyone grant themselves Pro.
     */
    private void verifyWebhookAuthorization(HttpServletRequest request) {
        if (revenuecatSecret == null || revenuecatSecret.isBlank()) {
            if (environment.acceptsProfiles(Profiles.of("prod"))) {
                throw new UnauthorizedException("Webhook secret is not configured");
            }
            return;
        }
        String header = request.getHeader("Authorization");
        if (header == null || !MessageDigest.isEqual(
                header.getBytes(StandardCharsets.UTF_8),
                revenuecatSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedException("Webhook authorization failed");
        }
    }
}
