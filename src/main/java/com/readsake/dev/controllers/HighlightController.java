package com.readsake.dev.controllers;

import com.readsake.dev.dto.highlight.HighlightCreateRequest;
import com.readsake.dev.dto.highlight.HighlightResponse;
import com.readsake.dev.dto.highlight.HighlightUpdateRequest;
import com.readsake.dev.dto.highlight.VoiceMemoPresignRequest;
import com.readsake.dev.dto.uploads.DownloadUrlResponse;
import com.readsake.dev.dto.uploads.PresignUploadResponse;
import com.readsake.dev.dto.tag.TagResponse;
import com.readsake.dev.security.CustomUserDetails;
import com.readsake.dev.services.HighlightService;
import com.readsake.dev.services.TagService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/me/highlights")
public class HighlightController {

    @Autowired
    private HighlightService highlightService;

    @Autowired
    private TagService tagService;

    @GetMapping
    public List<HighlightResponse> listRecent(@AuthenticationPrincipal CustomUserDetails me,
                                              @RequestParam(defaultValue = "20") int limit) {
        return highlightService.listRecent(me.getUserId(), limit).stream()
                .map(HighlightResponse::from)
                .toList();
    }

    @GetMapping("/by-book/{bookId}")
    public List<HighlightResponse> listForBook(@AuthenticationPrincipal CustomUserDetails me,
                                               @PathVariable UUID bookId) {
        return highlightService.listForBook(bookId, me.getUserId()).stream()
                .map(HighlightResponse::from)
                .toList();
    }

    /** Highlights the user bookmarked into their Saved collection. */
    @GetMapping("/saved")
    public List<HighlightResponse> listSaved(@AuthenticationPrincipal CustomUserDetails me) {
        return highlightService.listSaved(me.getUserId()).stream()
                .map(HighlightResponse::from)
                .toList();
    }

    /** Every highlight carrying this tag (system or the user's custom). */
    @GetMapping("/by-tag/{tagId}")
    public List<HighlightResponse> listForTag(@AuthenticationPrincipal CustomUserDetails me,
                                              @PathVariable UUID tagId) {
        return highlightService.listByTag(tagId, me.getUserId()).stream()
                .map(HighlightResponse::from)
                .toList();
    }

    @GetMapping("/{id}")
    public HighlightResponse getOne(@AuthenticationPrincipal CustomUserDetails me,
                                    @PathVariable UUID id) {
        return HighlightResponse.from(highlightService.getOne(id, me.getUserId()));
    }

    @PostMapping
    public ResponseEntity<HighlightResponse> create(@AuthenticationPrincipal CustomUserDetails me,
                                                    @Valid @RequestBody HighlightCreateRequest req) {
        var saved = highlightService.create(req, me.getUserId());
        return ResponseEntity.status(HttpStatus.CREATED).body(HighlightResponse.from(saved));
    }

    @PatchMapping("/{id}")
    public HighlightResponse update(@AuthenticationPrincipal CustomUserDetails me,
                                    @PathVariable UUID id,
                                    @Valid @RequestBody HighlightUpdateRequest req) {
        return HighlightResponse.from(highlightService.update(id, req, me.getUserId()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal CustomUserDetails me,
                                       @PathVariable UUID id) {
        highlightService.delete(id, me.getUserId());
        return ResponseEntity.noContent().build();
    }

    // ── Voice memo (direct-to-S3, same flow as book uploads) ─────────
    //   1) POST /{id}/voice-memo/presign → {fileKey, uploadUrl, ...}
    //   2) Client PUTs the recording to uploadUrl
    //   3) PUT  /{id}/voice-memo         → links it (server HEADs the object)
    //   4) GET  /{id}/voice-memo         → short-lived download URL

    @PostMapping("/{id}/voice-memo/presign")
    public PresignUploadResponse presignVoiceMemo(@AuthenticationPrincipal CustomUserDetails me,
                                                  @PathVariable UUID id,
                                                  @Valid @RequestBody VoiceMemoPresignRequest req) {
        return highlightService.presignVoiceMemo(id, req.getContentLength(), me.getUserId());
    }

    @PutMapping("/{id}/voice-memo")
    public HighlightResponse attachVoiceMemo(@AuthenticationPrincipal CustomUserDetails me,
                                             @PathVariable UUID id) {
        return HighlightResponse.from(highlightService.attachVoiceMemo(id, me.getUserId()));
    }

    @GetMapping("/{id}/voice-memo")
    public DownloadUrlResponse voiceMemoDownload(@AuthenticationPrincipal CustomUserDetails me,
                                                 @PathVariable UUID id) {
        var d = highlightService.voiceMemoDownload(id, me.getUserId());
        return new DownloadUrlResponse(d.url(), d.expiresAt(), "m4a");
    }

    // ── Tag attach / detach (M2M) ────────────────────────────────────

    @GetMapping("/{id}/tags")
    public List<TagResponse> listTags(@AuthenticationPrincipal CustomUserDetails me,
                                      @PathVariable UUID id) {
        return tagService.listForHighlight(id, me.getUserId()).stream()
                .map(TagResponse::from).toList();
    }

    @PostMapping("/{id}/tags/{tagId}")
    public ResponseEntity<Void> attachTag(@AuthenticationPrincipal CustomUserDetails me,
                                          @PathVariable UUID id,
                                          @PathVariable UUID tagId) {
        tagService.attachTag(id, tagId, me.getUserId());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}/tags/{tagId}")
    public ResponseEntity<Void> detachTag(@AuthenticationPrincipal CustomUserDetails me,
                                          @PathVariable UUID id,
                                          @PathVariable UUID tagId) {
        tagService.detachTag(id, tagId, me.getUserId());
        return ResponseEntity.noContent().build();
    }
}
