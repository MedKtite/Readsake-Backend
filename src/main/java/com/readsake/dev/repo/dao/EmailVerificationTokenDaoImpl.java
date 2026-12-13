package com.readsake.dev.repo.dao;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class EmailVerificationTokenDaoImpl implements EmailVerificationTokenDao {

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional
    public void replaceForUser(UUID userId, String tokenHash, OffsetDateTime expiresAt) {
        jdbc.update(
                "DELETE FROM email_verification_tokens WHERE user_id = :userId",
                new MapSqlParameterSource("userId", userId));
        jdbc.update(
                """
                INSERT INTO email_verification_tokens (user_id, token_hash, expires_at)
                VALUES (:userId, :tokenHash, :expiresAt)
                """,
                new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("tokenHash", tokenHash)
                        .addValue("expiresAt", expiresAt));
    }

    @Override
    public boolean consumeForUser(UUID userId, String tokenHash) {
        return jdbc.update(
                """
                DELETE FROM email_verification_tokens
                WHERE user_id = :userId AND token_hash = :tokenHash AND expires_at > NOW()
                """,
                new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("tokenHash", tokenHash)) > 0;
    }

    @Override
    public Optional<Integer> recordFailedAttempt(UUID userId) {
        List<Integer> attempts = jdbc.query(
                """
                UPDATE email_verification_tokens SET attempts = attempts + 1
                WHERE user_id = :userId
                RETURNING attempts
                """,
                new MapSqlParameterSource("userId", userId),
                (rs, rowNum) -> rs.getInt("attempts"));
        return attempts.stream().findFirst();
    }

    @Override
    public void deleteForUser(UUID userId) {
        jdbc.update("DELETE FROM email_verification_tokens WHERE user_id = :userId",
                new MapSqlParameterSource("userId", userId));
    }
}
