package com.readsake.dev.services;

import com.readsake.dev.dto.subscription.RevenueCatWebhookPayload;
import com.readsake.dev.dto.subscription.SubscriptionResponse;

import java.util.UUID;

public interface SubscriptionService {

    SubscriptionResponse getForUser(UUID userId);

    /** Idempotent: a re-delivered webhook for the same event lands on the same end-state. */
    void processWebhook(RevenueCatWebhookPayload payload);

    /**
     * Sends one billing email to the user with their current plan data, without touching the subscription.
     * For TestFlight / sandbox testing; {@code type} is STARTED | PAYMENT_FAILED | CANCELLED | EXPIRED.
     */
    void sendTestBillingEmail(UUID userId, String type);
}
