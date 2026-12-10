package com.readsake.dev.repo.dao;

import java.util.Optional;
import java.util.UUID;

public interface SupportDao {

    Optional<UUID> insertWebsiteContact(String email, String category, String message);

    UUID insertAppFeedback(
            String email,
            String category,
            String message,
            String appVersion,
            String deviceModel,
            String osVersion
    );
}
