package com.readsake.dev.services;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readsake.dev.dto.catalog.CatalogVolumeResponse;
import com.readsake.dev.dto.catalog.TopAuthorResponse;
import com.readsake.dev.repo.dao.HomeCatalogFeedDao;
import com.readsake.dev.repo.dao.HomeCatalogFeedDao.RefreshJob;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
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
    private static final int BOOKS_ON_HOME = 12;
    private static final int AUTHORS_ON_HOME = 8;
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
        return published(TRENDING, CatalogVolumeResponse.class).stream()
                .limit(feedLimit(limit)).toList();
    }

    public List<TopAuthorResponse> topAuthors(int limit) {
        final List<TopAuthorResponse> saved = published(TOP_AUTHORS, TopAuthorResponse.class);
        final List<TopAuthorResponse> authors = saved.isEmpty()
                ? withPortraits(catalog.gutenbergTopAuthors(CANDIDATE_LIMIT)) : saved;
        return authors.stream().limit(feedLimit(limit)).toList();
    }

    public List<CatalogVolumeResponse> recommendations(UUID userId, String acceptLanguage, int limit) {
        final String key = "recommendations:" + userId;
        final List<CatalogVolumeResponse> personalized = published(key, CatalogVolumeResponse.class);
        if (personalized.isEmpty()) {
            feeds.enqueueRecommendations(key, userId);
        }
        final int max = feedLimit(limit);
        if (personalized.size() >= max) {
            return personalized.subList(0, max);
        }

        final String requestedLanguage = starterLanguage(acceptLanguage);
        List<CatalogVolumeResponse> starter = published("starter:" + requestedLanguage, CatalogVolumeResponse.class);
        if (starter.isEmpty() && !"en".equals(requestedLanguage)) {
            starter = published("starter:en", CatalogVolumeResponse.class);
        }
        if (starter.isEmpty()) {
            starter = published(TRENDING, CatalogVolumeResponse.class);
        }
        final Set<String> seen = new HashSet<>();
        return Stream.concat(personalized.stream(), starter.stream())
                .filter(book -> seen.add(book.getTitle().strip().toLowerCase(Locale.ROOT)
                        + "|" + book.getAuthor().strip().toLowerCase(Locale.ROOT)))
                .limit(max)
                .toList();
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
            final var job = feeds.claimDue();
            if (job.isEmpty()) {
                return;
            }
            refresh(job.get());
        }
    }

    private void refresh(RefreshJob job) {
        try {
            if (TOP_AUTHORS.equals(job.key())) {
                publish(job, withPortraits(catalog.openLibraryTopAuthors()), AUTHORS_ON_HOME);
                return;
            }
            final List<CatalogVolumeResponse> candidates;
            if (TRENDING.equals(job.key())) {
                candidates = catalog.trendingCandidates(CANDIDATE_LIMIT);
            } else if (job.userId() != null) {
                candidates = catalog.recommendations(job.userId(), CANDIDATE_LIMIT, null);
            } else {
                candidates = catalog.starterRecommendations(job.language(), CANDIDATE_LIMIT);
            }
            final List<CatalogVolumeResponse> complete = candidates.stream()
                    .filter(HomeCatalogService::hasBookMetadata)
                    .limit(MAX_FEED_SIZE)
                    .toList();
            publish(job, complete, BOOKS_ON_HOME);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Home catalog {} refresh failed ({})", feedName(job), e.getClass().getSimpleName());
        }
    }

    private void publish(RefreshJob job, List<?> results, int visibleLimit) throws JsonProcessingException {
        if (results.isEmpty() || !feeds.publish(job, mapper.writeValueAsString(results), visibleLimit)) {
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

    private static List<TopAuthorResponse> withPortraits(List<TopAuthorResponse> authors) {
        final Set<String> seen = new HashSet<>();
        return authors.stream()
                .filter(author -> hasText(author.getName()) && hasImageUrl(author.getImageUrl()))
                .filter(author -> seen.add(author.getName().strip().toLowerCase(Locale.ROOT)))
                .limit(MAX_FEED_SIZE)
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

    private static int feedLimit(int limit) {
        return Math.min(Math.max(limit, 1), MAX_FEED_SIZE);
    }

    private static String feedName(RefreshJob job) {
        return job.userId() == null ? job.key() : "recommendations";
    }
}
