package com.readsake.dev.repo.dao;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class HomeCatalogFeedDao {

    public record RefreshJob(String key, UUID userId, String language, UUID claimToken) {}

    private final NamedParameterJdbcTemplate jdbc;

    public HomeCatalogFeedDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> published(String key) {
        final String sql = """
                SELECT response::text
                FROM home_catalog_feeds
                WHERE feed_key = :key AND response IS NOT NULL
                """;
        return jdbc.queryForList(sql, new MapSqlParameterSource("key", key), String.class)
                .stream().findFirst();
    }

    public void enqueueRecommendations(String key, UUID userId) {
        final String sql = """
                INSERT INTO home_catalog_feeds (feed_key, user_id)
                SELECT :key, u.id
                FROM users u
                WHERE u.id = :userId
                  AND EXISTS (SELECT 1 FROM search_queries WHERE user_id = u.id)
                ON CONFLICT (feed_key) DO NOTHING
                """;
        jdbc.update(sql, new MapSqlParameterSource("key", key).addValue("userId", userId));
    }

    /** Claims a due feed for 15 minutes without keeping a transaction open during HTTP calls. */
    public Optional<RefreshJob> claimDue(int minimumBooks, int minimumAuthors) {
        final UUID token = UUID.randomUUID();
        final String sql = """
                WITH due AS (
                    SELECT feed_key
                    FROM home_catalog_feeds
                    WHERE next_attempt_at <= NOW()
                       OR (claim_token IS NULL AND jsonb_array_length(response) <
                           CASE WHEN feed_key = 'top-authors' THEN :minimumAuthors ELSE :minimumBooks END)
                    ORDER BY (user_id IS NOT NULL), next_attempt_at, feed_key
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE home_catalog_feeds AS feed
                SET next_attempt_at = NOW() + INTERVAL '15 minutes',
                    claim_token = :token
                FROM due
                WHERE feed.feed_key = due.feed_key
                RETURNING feed.feed_key, feed.user_id, feed.language
                """;
        final var params = new MapSqlParameterSource("token", token)
                .addValue("minimumBooks", minimumBooks)
                .addValue("minimumAuthors", minimumAuthors);
        return jdbc.query(sql, params,
                (row, i) -> new RefreshJob(row.getString("feed_key"),
                        row.getObject("user_id", UUID.class), row.getString("language"), token))
                .stream().findFirst();
    }

    /** Keep the previous snapshot when a candidate list falls below the Home minimum. */
    public boolean publish(RefreshJob job, String json, int minimumSize) {
        final String sql = """
                UPDATE home_catalog_feeds
                SET response = CAST(:json AS jsonb),
                    published_at = NOW(),
                    next_attempt_at = NOW() + INTERVAL '72 hours',
                    claim_token = NULL
                WHERE feed_key = :key
                  AND claim_token = :token
                  AND jsonb_array_length(CAST(:json AS jsonb)) >= :minimumSize
                """;
        return jdbc.update(sql, new MapSqlParameterSource("key", job.key())
                .addValue("token", job.claimToken())
                .addValue("json", json)
                .addValue("minimumSize", minimumSize)) == 1;
    }
}
