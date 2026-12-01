package com.readsake.dev.services;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readsake.dev.dto.catalog.CatalogVolumeResponse;
import com.readsake.dev.dto.catalog.TopAuthorResponse;
import com.readsake.dev.exceptions.ServiceUnavailableException;
import com.readsake.dev.repo.dao.HomeCatalogFeedDao;
import com.readsake.dev.repo.dao.HomeCatalogFeedDao.RefreshJob;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

@Service
public class HomeCatalogService {

    private static final Logger log = LoggerFactory.getLogger(HomeCatalogService.class);
    private static final String TRENDING = "trending";
    private static final String TOP_AUTHORS = "top-authors";
    private static final int MAX_FEED_SIZE = 24;
    private static final int CANDIDATE_LIMIT = 40;
    private static final int BOOKS_ON_HOME = 15;
    private static final int AUTHORS_ON_HOME = 10;
    private static final int JOBS_PER_RUN = 8;

    private final HomeCatalogFeedDao feeds;
    private final CatalogService catalog;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    public HomeCatalogService(HomeCatalogFeedDao feeds, CatalogService catalog) {
        this.feeds = feeds;
        this.catalog = catalog;
    }

    public List<CatalogVolumeResponse> trending(int limit) {
        final List<CatalogVolumeResponse> saved = published(TRENDING, CatalogVolumeResponse.class);
        if (saved.size() >= BOOKS_ON_HOME) return available(saved, limit, BOOKS_ON_HOME);
        final List<CatalogVolumeResponse> books = completeBooks(
                Stream.concat(saved.stream(), catalog.rankedGutenbergBooks().stream()), MAX_FEED_SIZE);
        return available(books, limit, BOOKS_ON_HOME);
    }

    public List<TopAuthorResponse> topAuthors(int limit) {
        final List<TopAuthorResponse> saved = published(TOP_AUTHORS, TopAuthorResponse.class);
        if (saved.size() >= AUTHORS_ON_HOME) {
            return available(saved, limit, AUTHORS_ON_HOME);
        }
        final List<TopAuthorResponse> fallback = catalog.gutenbergTopAuthors(CANDIDATE_LIMIT);
        final List<TopAuthorResponse> authors = withPortraits(Stream.concat(saved.stream(), fallback.stream()));
        return available(authors, limit, AUTHORS_ON_HOME);
    }

    public List<CatalogVolumeResponse> recommendations(UUID userId, String acceptLanguage, int limit) {
        final String key = "recommendations:" + userId;
        final List<CatalogVolumeResponse> personalized = published(key, CatalogVolumeResponse.class);
        if (personalized.isEmpty()) {
            feeds.enqueueRecommendations(key, userId);
        }
        final int max = feedLimit(limit, BOOKS_ON_HOME);
        if (personalized.size() >= max) {
            return personalized.subList(0, max);
        }

        final String requestedLanguage = starterLanguage(acceptLanguage);
        List<CatalogVolumeResponse> books = fillRecommendations(personalized, "starter:" + requestedLanguage, max);
        if (books.size() < BOOKS_ON_HOME && !"en".equals(requestedLanguage)) {
            books = fillRecommendations(books, "starter:en", max);
        }
        if (books.size() < BOOKS_ON_HOME) {
            books = fillRecommendations(books, TRENDING, max);
        }
        return available(books, limit, BOOKS_ON_HOME);
    }

    private List<CatalogVolumeResponse> fillRecommendations(List<CatalogVolumeResponse> books, String fallback, int max) {
        final List<CatalogVolumeResponse> saved = published(fallback, CatalogVolumeResponse.class);
        return completeBooks(Stream.concat(books.stream(), saved.stream()), max);
    }

    /** Check persisted deadlines on startup and each minute. Provider I/O runs off the scheduler. */
    @Scheduled(fixedDelay = 60_000L)
    public void scheduleRefresh() {
        if (!refreshing.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                refreshDueFeeds();
            } catch (RuntimeException e) {
                log.warn("Could not claim Home catalog refresh jobs", e);
            } finally {
                refreshing.set(false);
            }
        });
    }

    @PreDestroy
    void stopWorker() {
        worker.shutdownNow();
    }

    private void refreshDueFeeds() {
        for (int i = 0; i < JOBS_PER_RUN && !Thread.currentThread().isInterrupted(); i++) {
            final var job = feeds.claimDue(BOOKS_ON_HOME, AUTHORS_ON_HOME);
            if (job.isEmpty()) {
                return;
            }
            refresh(job.get());
        }
    }

    private void refresh(RefreshJob job) {
        try {
            if (TOP_AUTHORS.equals(job.key())) {
                publish(job, withPortraits(catalog.openLibraryTopAuthors().stream()), AUTHORS_ON_HOME);
                return;
            }
            final List<CatalogVolumeResponse> candidates;
            if (TRENDING.equals(job.key())) {
                candidates = trendingBatch();
            } else if (job.userId() != null) {
                candidates = catalog.homeRecommendationCandidates(job.userId(), CANDIDATE_LIMIT);
            } else {
                candidates = catalog.starterRecommendations(job.language(), CANDIDATE_LIMIT);
            }
            publish(job, completeBooks(candidates.stream(), MAX_FEED_SIZE), BOOKS_ON_HOME);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Home catalog {} refresh failed ({})", feedName(job), e.getClass().getSimpleName());
        }
    }

    private List<CatalogVolumeResponse> trendingBatch() {
        List<CatalogVolumeResponse> newest;
        try {
            newest = completeBooks(catalog.trendingCandidates(CANDIDATE_LIMIT, BOOKS_ON_HOME,
                    HomeCatalogService::hasBookMetadata).stream(), MAX_FEED_SIZE);
        } catch (ServiceUnavailableException e) {
            if (Thread.currentThread().isInterrupted()) throw e;
            newest = List.of();
        }
        if (newest.size() >= BOOKS_ON_HOME) return newest;

        final List<CatalogVolumeResponse> ranked = catalog.rankedGutenbergBooks();
        final List<CatalogVolumeResponse> candidates = new ArrayList<>(newest);
        candidates.addAll(ranked);
        // External summary lookups belong in the worker, never in a Home request.
        if (completeBooks(candidates.stream(), MAX_FEED_SIZE).size() < BOOKS_ON_HOME) {
            for (final CatalogVolumeResponse book : ranked.stream()
                    .filter(b -> !hasText(b.getDescription()) && hasText(b.getAuthor()))
                    .limit(CANDIDATE_LIMIT).toList()) {
                if (Thread.currentThread().isInterrupted()) break;
                catalog.loadTrendingDescription(book);
                if (hasText(book.getDescription())
                        && completeBooks(candidates.stream(), MAX_FEED_SIZE).size() >= BOOKS_ON_HOME) break;
            }
        }
        return candidates;
    }

    private void publish(RefreshJob job, List<?> results, int minimumSize) throws JsonProcessingException {
        if (results.size() < minimumSize || !feeds.publish(job, mapper.writeValueAsString(results), minimumSize)) {
            log.debug("Kept previous Home catalog {} feed", feedName(job));
        }
    }

    private <T> List<T> published(String key, Class<T> itemType) {
        final var response = feeds.published(key);
        if (response.isEmpty()) {
            return List.of();
        }
        try {
            return mapper.readValue(response.get(), mapper.getTypeFactory().constructCollectionType(List.class, itemType));
        } catch (JsonProcessingException e) {
            log.warn("Unreadable saved Home catalog response for {}", itemType.getSimpleName());
            return List.of();
        }
    }

    private static List<TopAuthorResponse> withPortraits(Stream<TopAuthorResponse> authors) {
        final Set<String> seen = new HashSet<>();
        return authors
                .filter(author -> hasText(author.getName()) && hasImageUrl(author.getImageUrl()))
                .filter(author -> seen.add(author.getName().strip().toLowerCase(Locale.ROOT)))
                .limit(MAX_FEED_SIZE)
                .toList();
    }

    private static List<CatalogVolumeResponse> completeBooks(Stream<CatalogVolumeResponse> books, int max) {
        final Set<String> seen = new HashSet<>();
        return books.filter(HomeCatalogService::hasBookMetadata)
                .filter(book -> seen.add(book.getTitle().strip().toLowerCase(Locale.ROOT)
                        + "|" + book.getAuthor().strip().toLowerCase(Locale.ROOT)))
                .limit(max)
                .toList();
    }

    private static boolean hasBookMetadata(CatalogVolumeResponse book) {
        return hasText(book.getTitle()) && hasText(book.getAuthor()) && hasText(book.getDescription())
                && hasImageUrl(book.getThumbnailUrl());
    }

    private static boolean hasImageUrl(String image) {
        if (!hasText(image)) {
            return false;
        }
        try {
            final URI uri = URI.create(image.strip());
            if (uri.isAbsolute()) {
                return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        && uri.getHost() != null;
            }
            final String path = uri.getPath();
            return uri.getRawAuthority() == null && path != null && path.startsWith("/") && path.length() > 1;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static String starterLanguage(String acceptLanguage) {
        if (acceptLanguage == null) {
            return "en";
        }
        final String language = acceptLanguage.strip().toLowerCase(Locale.ROOT).split("[-_,;]", 2)[0];
        return switch (language) {
            case "fr", "es", "ar" -> language;
            default -> "en";
        };
    }

    private static <T> List<T> available(List<T> items, int limit, int minimum) {
        return items.size() < minimum
                ? List.of() : items.subList(0, Math.min(items.size(), feedLimit(limit, minimum)));
    }

    private static int feedLimit(int limit, int minimum) {
        return Math.min(Math.max(limit, minimum), MAX_FEED_SIZE);
    }

    private static String feedName(RefreshJob job) {
        return job.userId() == null ? job.key() : "recommendations";
    }
}
