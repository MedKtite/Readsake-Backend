package com.readsake.dev.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readsake.dev.exceptions.ServiceUnavailableException;
import com.readsake.dev.repo.dao.CatalogLookupCacheDao;
import com.readsake.dev.services.metadata.OpenLibraryClient;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Service
public class CatalogCoverService {
    private static final Logger log = LoggerFactory.getLogger(CatalogCoverService.class);
    private static final Duration HIT_TTL = Duration.ofDays(30);
    private static final Duration MISS_TTL = Duration.ofHours(6);
    private static final long REQUEST_INTERVAL = TimeUnit.MILLISECONDS.toNanos(350);

    private final CatalogLookupCacheDao cache;
    private final OpenLibraryClient openLibrary;
    private final ObjectMapper mapper;
    private final ConcurrentHashMap<String, CompletableFuture<String>> inFlight = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(24));
    private long lastRequest = System.nanoTime() - REQUEST_INTERVAL;

    public CatalogCoverService(CatalogLookupCacheDao cache, OpenLibraryClient openLibrary, ObjectMapper mapper) {
        this.cache = cache;
        this.openLibrary = openLibrary;
        this.mapper = mapper;
    }

    public CompletableFuture<String> find(String title, String author) {
        // Catalog responses join individual author names with commas.
        final String primaryAuthor = author.split(",", 2)[0].trim();
        final String titleKey = TextNormalizer.normalize(title);
        final String authorKey = TextNormalizer.tokenKey(primaryAuthor);
        if (title.length() > 500 || author.length() > 500 || titleKey.isEmpty() || authorKey.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        final String key = "cover:" + titleKey + "|" + authorKey;
        try {
            final var cached = cache.findFresh(key);
            if (cached.isPresent()) {
                final String json = cached.get().json();
                return CompletableFuture.completedFuture(json == null ? null : mapper.readValue(json, String.class));
            }
        } catch (Exception e) {
            log.warn("Could not read the catalog cover cache ({})", e.getClass().getSimpleName());
        }

        // Deduplicate requests for the same book from search cards and detail pages.
        try {
            final var pending = inFlight.computeIfAbsent(key, ignored ->
                    CompletableFuture.supplyAsync(() -> fetchAndCache(key, title.trim(), primaryAuthor), worker));
            pending.whenComplete((url, error) -> inFlight.remove(key, pending));
            return pending;
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(unavailable());
        }
    }

    private String fetchAndCache(String key, String title, String author) {
        final String url;
        try {
            final long wait = REQUEST_INTERVAL - (System.nanoTime() - lastRequest);
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            lastRequest = System.nanoTime();
            url = openLibrary.findCover(title, author).orElse(null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception e) {
            log.debug("Open Library cover lookup failed ({})", e.getMessage());
            throw unavailable();
        }

        try {
            cache.upsert(key, url == null ? null : mapper.writeValueAsString(url), url == null ? MISS_TTL : HIT_TTL);
        } catch (Exception e) {
            log.warn("Could not write the catalog cover cache ({})", e.getClass().getSimpleName());
        }
        return url;
    }

    private static ServiceUnavailableException unavailable() {
        return new ServiceUnavailableException("Cover lookup is temporarily unavailable.");
    }

    @PreDestroy
    void stopWorker() {
        worker.shutdownNow();
    }
}
