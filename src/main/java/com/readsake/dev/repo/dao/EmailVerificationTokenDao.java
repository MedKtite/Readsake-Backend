package com.readsake.dev.repo.dao;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface EmailVerificationTokenDao {

    void replaceForUser(UUID userId, String tokenHash, OffsetDateTime expiresAt);

    /** Deletes the user's code when it matches and is still valid; true on success. */
    boolean consumeForUser(UUID userId, String tokenHash);

    /** Counts a wrong guess; returns the attempts so far, or empty when the user has no code. */
    Optional<Integer> recordFailedAttempt(UUID userId);

    void deleteForUser(UUID userId);
}
