package com.readsake.dev.services;

import java.util.Map;
import java.util.UUID;

public interface ExportService {

    byte[] exportCsv(UUID userId, UUID bookId);

    byte[] exportPdf(UUID userId, UUID bookId);

    /** One Markdown file, a section per book; ready for Obsidian, Notion or a plain-text journal. */
    byte[] exportMarkdown(UUID userId, UUID bookId);

    Map<String, Object> getExportSummary(UUID userId);
}
