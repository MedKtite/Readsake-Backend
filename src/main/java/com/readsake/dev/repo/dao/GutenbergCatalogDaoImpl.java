package com.readsake.dev.repo.dao;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.EmptyResultDataAccessException;

@Repository
public class GutenbergCatalogDaoImpl implements GutenbergCatalogDao {

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Override
    public long count() {
        final Long n = jdbc.getJdbcOperations()
                .queryForObject("SELECT COUNT(*) FROM gutenberg_catalog", Long.class);
        return n == null ? 0 : n;
    }

    @Override
    public void upsertBatch(List<Object[]> rows) {
        final String sql = """
                INSERT INTO gutenberg_catalog
                    (gutenberg_id, title, authors, language, subjects, title_norm, synced_at)
                VALUES (?, ?, ?, ?, ?, ?, NOW())
                ON CONFLICT (gutenberg_id) DO UPDATE SET
                    title      = EXCLUDED.title,
                    authors    = EXCLUDED.authors,
                    language   = EXCLUDED.language,
                    subjects   = EXCLUDED.subjects,
                    title_norm = EXCLUDED.title_norm,
                    synced_at  = NOW()
                """;
        jdbc.getJdbcOperations().batchUpdate(sql, rows);
    }

    @Override
    public List<Map<String, Object>> search(String query, int limit) {
        // plainto_tsquery for word matches, trigram ILIKE as a prefix/typo net.
        final String sql = """
                SELECT gutenberg_id, title, authors, language
                FROM gutenberg_catalog
                WHERE search_tsv @@ plainto_tsquery('simple', :q)
                   OR title_norm LIKE :likeq
                ORDER BY (language = 'en') DESC,
                         ts_rank(search_tsv, plainto_tsquery('simple', :q)) DESC,
                         gutenberg_id
                LIMIT :lim
                """;
        return jdbc.queryForList(sql, new MapSqlParameterSource()
                .addValue("q", query)
                .addValue("likeq", "%" + com.readsake.dev.services.TextNormalizer.normalize(query) + "%")
                .addValue("lim", limit));
    }

    @Override
    public List<Map<String, Object>> advancedSearch(String text, String titleNorm,
                                                    List<String> authorTokens,
                                                    List<String> subjectTerms, int limit) {
        final StringBuilder sql = new StringBuilder("""
                SELECT g.gutenberg_id, g.title, g.authors, g.language, t.download_count
                FROM gutenberg_catalog g
                LEFT JOIN gutenberg_trending_books t ON t.gutenberg_id = g.gutenberg_id
                WHERE TRUE
                """);
        final MapSqlParameterSource params = new MapSqlParameterSource().addValue("lim", limit);
        if (text != null && !text.isBlank()) {
            sql.append(" AND g.search_tsv @@ plainto_tsquery('simple', :text)");
            params.addValue("text", text);
        }
        if (titleNorm != null && !titleNorm.isBlank()) {
            sql.append(" AND g.title_norm LIKE :title");
            params.addValue("title", "%" + titleNorm + "%");
        }
        if (authorTokens != null && !authorTokens.isEmpty()) {
            sql.append(" AND g.authors ILIKE ALL (ARRAY[:authors])");
            params.addValue("authors", authorTokens.stream().map(a -> "%" + a + "%").toList());
        }
        if (subjectTerms != null && !subjectTerms.isEmpty()) {
            sql.append(" AND g.subjects ILIKE ANY (ARRAY[:subjects])");
            params.addValue("subjects", subjectTerms.stream().map(s -> "%" + s + "%").toList());
        }
        sql.append(" ORDER BY t.rank NULLS LAST, (g.language = 'en') DESC, g.gutenberg_id LIMIT :lim");
        return jdbc.queryForList(sql.toString(), params);
    }

    @Override
    public List<Map<String, Object>> findByTitleNorm(String titleNorm) {
        final String sql = """
                SELECT gutenberg_id, title, authors, language
                FROM gutenberg_catalog
                WHERE title_norm = :tn
                LIMIT 20
                """;
        return jdbc.queryForList(sql, new MapSqlParameterSource().addValue("tn", titleNorm));
    }

    @Override
    public List<Map<String, Object>> trending(int limit) {
        final String sql = """
                SELECT g.gutenberg_id, g.title, g.authors, g.language,
                       t.download_count, g.reader_cover_key,
                       COALESCE(NULLIF(trim(g.reader_metadata->>'description'), ''),
                                c.response->>'description') AS description
                FROM gutenberg_trending_books t
                JOIN gutenberg_catalog g ON g.gutenberg_id = t.gutenberg_id
                LEFT JOIN catalog_lookup_cache c ON c.lookup_key = 'gutenberg:' || g.gutenberg_id
                ORDER BY t.rank
                LIMIT :limit
                """;
        return jdbc.queryForList(sql, new MapSqlParameterSource().addValue("limit", limit));
    }

    @Override
    public List<Map<String, Object>> topAuthors(int limit) {
        final String sql = """
                SELECT author_name, rank, download_count, book_count,
                       image_url, tagline
                FROM gutenberg_top_authors
                ORDER BY rank
                LIMIT :limit
                """;
        return jdbc.queryForList(sql, new MapSqlParameterSource().addValue("limit", limit));
    }

    @Override
    public Optional<String> findReaderCoverKey(int gutenbergId) {
        return jdbc.queryForList("SELECT reader_cover_key FROM gutenberg_catalog WHERE gutenberg_id = :id AND reader_cover_key IS NOT NULL",
                new MapSqlParameterSource("id", gutenbergId), String.class).stream().findFirst();
    }

    @Override
    public Optional<String> findReaderFileKey(int gutenbergId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT reader_file_key FROM gutenberg_catalog WHERE gutenberg_id = :id AND reader_file_key IS NOT NULL",
                    new MapSqlParameterSource().addValue("id", gutenbergId), String.class));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> findReaderFileKeyByTitle(String title) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT reader_file_key FROM gutenberg_catalog WHERE title_norm = :title AND reader_file_key IS NOT NULL LIMIT 1",
                    new MapSqlParameterSource().addValue("title", com.readsake.dev.services.TextNormalizer.normalize(title)), String.class));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }
    @Override
    public Optional<Integer> findGutenbergIdByTitle(String title) {
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT gutenberg_id FROM gutenberg_catalog WHERE title_norm = :title ORDER BY (reader_file_key IS NOT NULL) DESC, gutenberg_id LIMIT 1",
                    new MapSqlParameterSource().addValue("title", com.readsake.dev.services.TextNormalizer.normalize(title)), Integer.class));
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }
}