package com.readsake.dev.repo.dao;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Repository
public class SupportDaoImpl implements SupportDao {

    private static final int MAX_WEBSITE_MESSAGES_PER_HOUR = 5;

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional
    public Optional<UUID> insertWebsiteContact(String email, String category, String message) {
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        var params = new MapSqlParameterSource("email", normalizedEmail);

        jdbc.query(
                "SELECT pg_advisory_xact_lock(hashtext(:email)::bigint)",
                params,
                rs -> {}
        );

        Integer recentCount = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM contact_messages
                WHERE source = 'website'
                  AND lower(email) = :email
                  AND created_at >= NOW() - INTERVAL '1 hour'
                """, params, Integer.class);
        if (recentCount != null && recentCount >= MAX_WEBSITE_MESSAGES_PER_HOUR) {
            return Optional.empty();
        }

        UUID id = jdbc.queryForObject("""
                INSERT INTO contact_messages (email, category, message, source)
                VALUES (:email, :category, :message, 'website')
                RETURNING id
                """, params
                .addValue("category", category)
                .addValue("message", message), UUID.class);
        return Optional.ofNullable(id);
    }

    @Override
    public UUID insertAppFeedback(
            String email,
            String category,
            String message,
            String appVersion,
            String deviceModel,
            String osVersion
    ) {
        var params = new MapSqlParameterSource()
                .addValue("email", email)
                .addValue("category", category)
                .addValue("message", message)
                .addValue("appVersion", appVersion)
                .addValue("deviceModel", deviceModel)
                .addValue("osVersion", osVersion);
        return jdbc.queryForObject("""
                INSERT INTO contact_messages (
                    email, category, message, source, app_version, device_model, os_version
                )
                VALUES (
                    :email, :category, :message, 'app', :appVersion, :deviceModel, :osVersion
                )
                RETURNING id
                """, params, UUID.class);
    }
}
