package com.readsake.dev.services;

import com.readsake.dev.dto.highlight.HighlightCreateRequest;
import com.readsake.dev.dto.highlight.HighlightUpdateRequest;
import com.readsake.dev.entities.Highlight;

import com.readsake.dev.services.FileStorageService.PresignedDownload;
import com.readsake.dev.dto.uploads.PresignUploadResponse;

import java.util.List;
import java.util.UUID;

public interface HighlightService {

    Highlight create(HighlightCreateRequest req, UUID userId);

    Highlight getOne(UUID id, UUID userId);

    List<Highlight> listForBook(UUID bookId, UUID userId);

    List<Highlight> listRecent(UUID userId, int limit);

    List<Highlight> listSaved(UUID userId);

    List<Highlight> listByTag(UUID tagId, UUID userId);

    /** Partial update: colorTag and/or isSaved — only non-null fields apply. */
    Highlight update(UUID id, HighlightUpdateRequest req, UUID userId);

    void delete(UUID id, UUID userId);

    /** One-shot PUT URL (and storage key) for this highlight's voice-memo recording. */
    PresignUploadResponse presignVoiceMemo(UUID id, long contentLength, UUID userId);

    /** Confirms the uploaded recording landed in storage and links it. */
    Highlight attachVoiceMemo(UUID id, UUID userId);

    /** Short-lived GET URL for the stored recording. */
    PresignedDownload voiceMemoDownload(UUID id, UUID userId);
}
