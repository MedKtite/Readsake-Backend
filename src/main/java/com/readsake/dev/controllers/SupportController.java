package com.readsake.dev.controllers;

import com.readsake.dev.dto.support.PublicContactRequest;
import com.readsake.dev.repo.dao.SupportDao;
import com.readsake.dev.security.CustomUserDetails;
import com.readsake.dev.services.AccountEmailService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/support")
public class SupportController {

    private static final Logger log = LoggerFactory.getLogger(SupportController.class);

    @Autowired
    private SupportDao supportDao;

    @Autowired
    private AccountEmailService accountEmailService;

    @PostMapping("/feedback")
    public ResponseEntity<Map<String, Object>> submitFeedback(
            @AuthenticationPrincipal CustomUserDetails me,
            @RequestBody Map<String, Object> payload) {

        String category = (String) payload.getOrDefault("category", "general");
        String message = (String) payload.getOrDefault("message", "");
        String email = (String) payload.getOrDefault("email", me != null ? me.getUsername() : "anonymous");
        String appVersion = (String) payload.getOrDefault("app_version", "1.0.0");
        String deviceModel = (String) payload.getOrDefault("device_model", "Unknown");
        String osVersion = (String) payload.get("os_version");

        UUID id = supportDao.insertAppFeedback(
                email, category, message, appVersion, deviceModel, osVersion
        );
        String ticketId = ticketId("TICK-", id);

        log.info("Stored in-app support feedback [{}]", ticketId);

        return ResponseEntity.ok(Map.of(
                "status", "received",
                "ticket_id", ticketId,
                "created_at", OffsetDateTime.now().toString(),
                "message", "Thank you for your feedback. Our team will look into it."
        ));
    }

    @PostMapping("/contact")
    public ResponseEntity<Map<String, Object>> submitPublicContact(
            @Valid @RequestBody PublicContactRequest request) {
        var id = supportDao.insertWebsiteContact(
                request.email(), request.category(), request.message()
        );
        if (id.isEmpty()) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of(
                    "status", HttpStatus.TOO_MANY_REQUESTS.value(),
                    "error", HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                    "message", "Please wait before sending another message."
            ));
        }

        String ticketId = ticketId("WEB-", id.get());
        log.info("Stored public contact request [{}]", ticketId);
        accountEmailService.sendContactReceived(request.email(), ticketId, topic(request));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "status", "received",
                "ticket_id", ticketId,
                "created_at", OffsetDateTime.now().toString(),
                "message", "Your message has been received."
        ));
    }

    /** The landing page sends Billing as a "General Question" whose message starts with "[Billing] ". */
    private String topic(PublicContactRequest request) {
        return request.message().startsWith("[Billing]") ? "Billing" : request.category();
    }

    private String ticketId(String prefix, UUID id) {
        return prefix + id.toString().substring(0, 8).toUpperCase();
    }
}
