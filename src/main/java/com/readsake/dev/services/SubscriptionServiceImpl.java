package com.readsake.dev.services;

import com.readsake.dev.dto.subscription.RevenueCatWebhookPayload;
import com.readsake.dev.dto.subscription.SubscriptionResponse;
import com.readsake.dev.entities.Subscription;
import com.readsake.dev.entities.User;
import com.readsake.dev.exceptions.BadRequestException;
import com.readsake.dev.exceptions.NotFoundException;
import com.readsake.dev.repo.dao.SubscriptionDao;
import com.readsake.dev.repo.dao.UserDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class SubscriptionServiceImpl implements SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionServiceImpl.class);

    @Autowired
    private SubscriptionDao subscriptionDao;

    @Autowired
    private UserDao userDao;

    @Autowired
    private AccountEmailService accountEmailService;

    @Override
    public SubscriptionResponse getForUser(UUID userId) {
        return subscriptionDao.findByUserId(userId)
                .map(SubscriptionResponse::from)
                .orElseGet(() -> SubscriptionResponse.freeFor(userId));
    }

    @Override
    @Transactional
    public void processWebhook(RevenueCatWebhookPayload payload) {
        if (payload == null || payload.getEvent() == null) {
            log.warn("RevenueCat webhook with no event payload — ignoring");
            return;
        }

        RevenueCatWebhookPayload.Event ev = payload.getEvent();
        String t = ev.getType() == null ? "" : ev.getType().toUpperCase();
        if (t.equals("TRANSFER")) {
            // A restore on another account moved the purchase: carries no app_user_id, only from/to lists.
            processTransfer(ev);
            return;
        }

        UUID userId;
        try {
            userId = UUID.fromString(ev.getAppUserId());
        } catch (Exception e) {
            log.warn("RevenueCat webhook with non-UUID app_user_id [{}] — ignoring", ev.getAppUserId());
            return;
        }

        // If the user doesn't exist on our side (could happen with a stale TRANSFER), drop the event.
        Optional<User> user = userDao.findById(userId);
        if (user.isEmpty()) {
            log.warn("RevenueCat webhook for unknown user [{}] — ignoring", userId);
            return;
        }

        Subscription sub = new Subscription();
        sub.setUserId(userId);
        sub.setRevenuecatId(ev.getAppUserId());
        sub.setProductId(ev.getProductId());
        sub.setStore(mapStore(ev.getStore()));
        sub.setCurrentPeriodStart(toOffsetDateTime(ev.getPurchasedAtMs()));
        sub.setCurrentPeriodEnd(toOffsetDateTime(ev.getExpirationAtMs()));
        if ("TRIAL".equalsIgnoreCase(ev.getPeriodType())) {
            sub.setTrialEnd(toOffsetDateTime(ev.getExpirationAtMs()));
        }

        Optional<Subscription> existing = subscriptionDao.findByUserId(userId);
        switch (t) {
            case "INITIAL_PURCHASE":
            case "RENEWAL":
            case "UNCANCELLATION":
            case "SUBSCRIPTION_EXTENDED":
            case "TEMPORARY_ENTITLEMENT_GRANT":
                sub.setTier("pro");
                sub.setStatus("active");
                // cancel_at intentionally cleared by NULL in upsert
                break;

            case "PRODUCT_CHANGE":
                // Informational: product_id is still the old product and access doesn't change. The new product
                // and its period arrive with the RENEWAL that follows.
                log.info("RevenueCat: user={} PRODUCT_CHANGE — waiting for the renewal", userId);
                return;

            case "CANCELLATION":
                if (!isFuture(ev.getExpirationAtMs())) {
                    // A refund (CUSTOMER_SUPPORT) ends access at once; RevenueCat may send no EXPIRATION after it.
                    sub.setTier("free");
                    sub.setStatus("expired");
                    break;
                }
                // User cancelled but still has paid period — keep pro+active, surface cancel_at.
                sub.setTier("pro");
                sub.setStatus("active");
                sub.setCancelAt(toOffsetDateTime(ev.getExpirationAtMs()));
                break;

            case "EXPIRATION":
                if (isStale(existing, sub)) {
                    // Delivered late or retried: a later renewal is already on record, so it must not downgrade.
                    log.info("RevenueCat: user={} stale EXPIRATION — ignoring", userId);
                    return;
                }
                sub.setTier("free");
                sub.setStatus("expired");
                break;

            case "BILLING_ISSUE":
                sub.setTier("pro");
                sub.setStatus("billing_retry");
                break;

            case "SUBSCRIPTION_PAUSED":
                sub.setTier("pro");
                sub.setStatus("in_grace_period");
                break;

            default:
                log.info("RevenueCat event type [{}] — no action taken", t);
                return;
        }

        subscriptionDao.upsert(sub);
        log.info("RevenueCat: user={} type={} env={} → tier={} status={}",
                userId, t, ev.getEnvironment(), sub.getTier(), sub.getStatus());
        sendBillingEmail(t, ev, sub, user.get());
    }

    /**
     * One email per billing moment. Plain renewals send nothing (the store sends the receipt), and a trial start is
     * covered by the welcome email. Cancellations from a refund or a failed payment are skipped: the access-until
     * date wouldn't hold, and a failed payment already got its own email.
     */
    private void sendBillingEmail(String type, RevenueCatWebhookPayload.Event ev, Subscription sub, User user) {
        switch (type) {
            case "INITIAL_PURCHASE" -> {
                if (!"TRIAL".equalsIgnoreCase(ev.getPeriodType())) {
                    accountEmailService.sendSubscriptionStarted(user.getEmail(), user.getDisplayName(),
                            user.getTimezone(), sub.getStore(), sub.getCurrentPeriodEnd());
                }
            }
            case "RENEWAL" -> {
                if (Boolean.TRUE.equals(ev.getTrialConversion())) {
                    accountEmailService.sendSubscriptionStarted(user.getEmail(), user.getDisplayName(),
                            user.getTimezone(), sub.getStore(), sub.getCurrentPeriodEnd());
                }
            }
            case "BILLING_ISSUE" -> accountEmailService.sendPaymentFailed(user.getEmail(), sub.getStore());
            case "CANCELLATION" -> {
                String reason = ev.getCancelReason() == null ? "" : ev.getCancelReason().toUpperCase();
                if (!reason.equals("CUSTOMER_SUPPORT") && !reason.equals("BILLING_ERROR")) {
                    accountEmailService.sendSubscriptionCancelled(user.getEmail(), user.getTimezone(),
                            sub.getStore(), sub.getCancelAt());
                }
            }
            case "EXPIRATION" -> accountEmailService.sendSubscriptionExpired(user.getEmail());
            default -> { }
        }
    }

    @Override
    public void sendTestBillingEmail(UUID userId, String type) {
        User user = userDao.findById(userId)
                .orElseThrow(() -> new NotFoundException("User not found"));
        Subscription sub = subscriptionDao.findByUserId(userId).orElseGet(Subscription::new);
        // A free account has no period yet: show a month from now so the dates still read naturally
        OffsetDateTime periodEnd = sub.getCurrentPeriodEnd() != null
                ? sub.getCurrentPeriodEnd() : OffsetDateTime.now(ZoneOffset.UTC).plusMonths(1);
        String store = sub.getStore() != null ? sub.getStore() : "app_store";

        switch (type == null ? "" : type.toUpperCase()) {
            case "STARTED" -> accountEmailService.sendSubscriptionStarted(user.getEmail(), user.getDisplayName(),
                    user.getTimezone(), store, periodEnd);
            case "PAYMENT_FAILED" -> accountEmailService.sendPaymentFailed(user.getEmail(), store);
            case "CANCELLED" -> accountEmailService.sendSubscriptionCancelled(user.getEmail(), user.getTimezone(),
                    store, sub.getCancelAt() != null ? sub.getCancelAt() : periodEnd);
            case "EXPIRED" -> accountEmailService.sendSubscriptionExpired(user.getEmail());
            default -> throw new BadRequestException(
                    "type must be STARTED, PAYMENT_FAILED, CANCELLED or EXPIRED");
        }
        log.info("Test billing email {} queued for user={}", type, userId);
    }

    /**
     * Moves the subscription row from the account that bought it to the account that restored it, so the
     * purchase grants Pro to exactly one Readsake account at a time.
     */
    private void processTransfer(RevenueCatWebhookPayload.Event ev) {
        UUID to = firstUuid(ev.getTransferredTo());
        UUID from = firstUuid(ev.getTransferredFrom());
        if (to == null || userDao.findById(to).isEmpty()) {
            log.warn("RevenueCat TRANSFER to unknown user {} — ignoring", ev.getTransferredTo());
            return;
        }
        Optional<Subscription> source = from == null ? Optional.empty() : subscriptionDao.findByUserId(from);
        if (source.isEmpty()) {
            log.info("RevenueCat TRANSFER from {} with no subscription on record — ignoring", ev.getTransferredFrom());
            return;
        }

        Subscription moved = source.get();
        moved.setUserId(to);
        moved.setRevenuecatId(to.toString());
        subscriptionDao.upsert(moved);

        Subscription revoked = new Subscription();
        revoked.setUserId(from);
        revoked.setTier("free");
        revoked.setStatus("expired");
        subscriptionDao.upsert(revoked);
        log.info("RevenueCat TRANSFER: {} → {} (tier={})", from, to, moved.getTier());
    }

    private static UUID firstUuid(List<String> ids) {
        if (ids == null) return null;
        for (String id : ids) {
            try {
                return UUID.fromString(id);
            } catch (Exception ignored) {
                // RevenueCat anonymous ids ($RCAnonymousID:…) aren't ours — skip them.
            }
        }
        return null;
    }

    /** An EXPIRATION is stale when the stored period already runs past the one it expires. */
    private static boolean isStale(Optional<Subscription> existing, Subscription incoming) {
        return existing
                .filter(e -> "pro".equals(e.getTier()) && "active".equals(e.getStatus()))
                .map(Subscription::getCurrentPeriodEnd)
                .filter(end -> incoming.getCurrentPeriodEnd() != null && end.isAfter(incoming.getCurrentPeriodEnd()))
                .isPresent();
    }

    private static boolean isFuture(Long millis) {
        return millis != null && millis > System.currentTimeMillis();
    }

    private static String mapStore(String revenuecatStore) {
        if (revenuecatStore == null) return null;
        return switch (revenuecatStore.toUpperCase()) {
            case "APP_STORE"      -> "app_store";
            case "PLAY_STORE"     -> "play_store";
            case "STRIPE"         -> "stripe";
            default               -> null;
        };
    }

    private static OffsetDateTime toOffsetDateTime(Long millis) {
        return millis == null ? null
                : OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
    }
}
