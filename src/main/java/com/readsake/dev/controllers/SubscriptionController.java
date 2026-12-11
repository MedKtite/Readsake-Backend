package com.readsake.dev.controllers;

import com.readsake.dev.dto.subscription.SubscriptionResponse;
import com.readsake.dev.exceptions.NotFoundException;
import com.readsake.dev.security.CustomUserDetails;
import com.readsake.dev.services.SubscriptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/me/subscription")
public class SubscriptionController {

    @Autowired
    private SubscriptionService subscriptionService;

    /** BILLING_TEST_EMAILS=true turns on POST /me/subscription/test-email (TestFlight builds); off in production. */
    @Value("${app.billing-test-emails:false}")
    private boolean billingTestEmails;

    /**
     * Always returns a body — free users get tier="free" with the other fields null.
     * The mobile app reads `tier` and flips Pro-only features on/off.
     */
    @GetMapping
    public SubscriptionResponse get(@AuthenticationPrincipal CustomUserDetails me) {
        return subscriptionService.getForUser(me.getUserId());
    }

    /**
     * Sends one billing email ({"type": "STARTED" | "PAYMENT_FAILED" | "CANCELLED" | "EXPIRED"}) to the signed-in
     * user, so each can be checked from TestFlight without waiting for the store. The subscription is not changed.
     * 404 unless enabled, so the route doesn't exist as far as production clients can tell.
     */
    @PostMapping("/test-email")
    public ResponseEntity<Void> sendTestEmail(@AuthenticationPrincipal CustomUserDetails me,
                                              @RequestBody Map<String, String> body) {
        if (!billingTestEmails) {
            throw new NotFoundException("Not found");
        }
        subscriptionService.sendTestBillingEmail(me.getUserId(), body.get("type"));
        return ResponseEntity.accepted().build();
    }
}
