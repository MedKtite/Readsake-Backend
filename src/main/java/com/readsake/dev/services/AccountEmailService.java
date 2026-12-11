package com.readsake.dev.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Account & security emails (Figma "Readsake · Emails", 01–05), the contact-form confirmation and the billing
 * emails driven by RevenueCat webhooks. Brevo fills the template with the params and
 * sends it from the template's sender (no-reply@readsake.io). The HTML lives in email-template/brevo and the
 * Brevo ID of each template in email/brevo-templates.properties, both maintained by
 * email-template/upload_to_brevo.py.
 *
 * Without BREVO_API_KEY the email is only written to the log: local development, links can be copied from there.
 */
@Service
public class AccountEmailService {

    public enum Template {
        VERIFY_EMAIL, WELCOME, PASSWORD_RESET, PASSWORD_CHANGED, ACCOUNT_DELETED, CONTACT_RECEIVED,
        SUBSCRIPTION_STARTED, PAYMENT_FAILED, SUBSCRIPTION_CANCELLED, SUBSCRIPTION_EXPIRED
    }

    private static final Logger log = LoggerFactory.getLogger(AccountEmailService.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);

    private final RestClient restClient;
    private final String apiKey;
    private final Properties templateIds = new Properties();

    @Value("${app.email-verification-url:readsake://app/verify-email}")
    private String verificationUrl;

    @Value("${app.password-reset-url:readsake://app/reset-password}")
    private String passwordResetUrl;

    @Value("${app.open-url:https://readsake.io}")
    private String openUrl;

    public AccountEmailService(@Value("${brevo.api-url:https://api.brevo.com/v3}") String apiUrl,
                               @Value("${brevo.api-key:}") String apiKey) throws IOException {
        // Spring Boot 4 only auto-configures a RestClient.Builder with spring-boot-restclient; this is enough
        this.restClient = RestClient.builder().baseUrl(apiUrl).build();
        this.apiKey = apiKey;
        ClassPathResource ids = new ClassPathResource("email/brevo-templates.properties");
        if (ids.exists()) {
            try (InputStream in = ids.getInputStream()) {
                templateIds.load(in);
            }
        }
        // With a key, fail at startup rather than on the first email of a template that was never uploaded
        List<String> missing = Arrays.stream(Template.values()).map(Enum::name)
                .filter(t -> templateIds.getProperty(t) == null).toList();
        if (sending() && !missing.isEmpty()) {
            throw new IllegalStateException("No Brevo template for " + missing
                    + ": run email-template/upload_to_brevo.py");
        }
    }

    @Async
    public void sendVerification(String email, String displayName, String rawToken) {
        send(Template.VERIFY_EMAIL, email, displayName, Map.of(
                "name", firstName(displayName),
                "link", withToken(verificationUrl, rawToken)));
    }

    /** After the email is confirmed, or on the first sign-in of a new Google / X account. */
    @Async
    public void sendWelcome(String email, String displayName) {
        send(Template.WELCOME, email, displayName, Map.of(
                "name", firstName(displayName),
                "link", openUrl));
    }

    @Async
    public void sendPasswordReset(String email, String rawToken) {
        send(Template.PASSWORD_RESET, email, null, Map.of(
                "link", withToken(passwordResetUrl, rawToken)));
    }

    /** {@code timezone} is the user's IANA zone: the change time is shown in it. */
    @Async
    public void sendPasswordChanged(String email, String timezone) {
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone != null ? timezone : "UTC");
        } catch (Exception e) {
            zone = ZoneId.of("UTC");
        }
        send(Template.PASSWORD_CHANGED, email, null, Map.of(
                "when", ZonedDateTime.now(zone).format(WHEN) + " (" + zone.getId() + ")"));
    }

    @Async
    public void sendAccountDeleted(String email) {
        send(Template.ACCOUNT_DELETED, email, null, Map.of());
    }

    /**
     * After the readsake.io/contact form. Only the reference and topic are sent back, never the message: the form
     * takes any address, so echoing its text would let anyone send their own words from our domain.
     */
    @Async
    public void sendContactReceived(String email, String ticketId, String topic) {
        send(Template.CONTACT_RECEIVED, email, null, Map.of(
                "ticket", ticketId,
                "topic", topic));
    }

    /** RevenueCat INITIAL_PURCHASE (paid) or a trial that converts. {@code renews} is the end of the paid period. */
    @Async
    public void sendSubscriptionStarted(String email, String displayName, String timezone, String store,
                                        OffsetDateTime renews) {
        send(Template.SUBSCRIPTION_STARTED, email, displayName, Map.of(
                "name", firstName(displayName),
                "store", storeName(store),
                "renews", day(renews, timezone),
                "link", openUrl));
    }

    /** RevenueCat BILLING_ISSUE: the store could not charge the renewal and is retrying. */
    @Async
    public void sendPaymentFailed(String email, String store) {
        send(Template.PAYMENT_FAILED, email, null, Map.of(
                "store", storeName(store)));
    }

    /** RevenueCat CANCELLATION: auto-renew is off, Pro stays until {@code until}. */
    @Async
    public void sendSubscriptionCancelled(String email, String timezone, String store, OffsetDateTime until) {
        send(Template.SUBSCRIPTION_CANCELLED, email, null, Map.of(
                "store", storeName(store),
                "until", day(until, timezone)));
    }

    /** RevenueCat EXPIRATION: the account is back on the free plan. */
    @Async
    public void sendSubscriptionExpired(String email) {
        send(Template.SUBSCRIPTION_EXPIRED, email, null, Map.of(
                "link", openUrl));
    }

    private void send(Template template, String to, String toName, Map<String, String> extra) {
        if (to == null || !to.contains("@")) {
            return; // X accounts without an email are stored as "x:<id>"
        }
        Map<String, String> params = new HashMap<>(extra);
        params.put("email", to);
        if (!sending()) {
            log.info("EMAIL (not sent, no BREVO_API_KEY) to={} template={} params={}", to, template, params);
            return;
        }
        Map<String, String> recipient = toName != null && !toName.isBlank()
                ? Map.of("email", to, "name", toName.strip()) : Map.of("email", to);
        Map<String, Object> body = Map.of(
                "to", List.of(recipient),
                "templateId", Long.parseLong(templateIds.getProperty(template.name())),
                "params", params);
        try {
            restClient.post()
                    .uri("/smtp/email")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("api-key", apiKey)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Email {} sent to {}", template, to);
        } catch (Exception e) {
            log.error("Email {} to {} failed: {}", template, to, e.getMessage());
        }
    }

    private boolean sending() {
        return apiKey != null && !apiKey.isBlank();
    }

    private static String withToken(String url, String rawToken) {
        return url + (url.contains("?") ? "&" : "?") + "token=" + URLEncoder.encode(rawToken, StandardCharsets.UTF_8);
    }

    /** Subscriptions.store value → how the emails name it: "Billed by …", "in your … account". */
    private static String storeName(String store) {
        if (store == null) {
            return "App Store or Google Play";
        }
        return switch (store) {
            case "app_store" -> "App Store";
            case "play_store" -> "Google Play";
            default -> "App Store or Google Play";
        };
    }

    /** A date in the user's IANA zone, e.g. "14 December 2026"; empty when the store sent none. */
    private static String day(OffsetDateTime at, String timezone) {
        if (at == null) {
            return "";
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone != null ? timezone : "UTC");
        } catch (Exception e) {
            zone = ZoneId.of("UTC");
        }
        return at.atZoneSameInstant(zone).format(DAY);
    }

    private static String firstName(String displayName) {
        if (displayName == null || displayName.isBlank() || "User".equals(displayName)) {
            return "";
        }
        return displayName.strip().split("\\s+")[0];
    }
}
