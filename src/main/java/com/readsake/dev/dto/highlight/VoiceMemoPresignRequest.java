package com.readsake.dev.dto.highlight;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Asks for a one-shot PUT URL for a highlight's voice-memo recording (AAC in M4A). */
@JsonIgnoreProperties(ignoreUnknown = true)
public class VoiceMemoPresignRequest {

    /** 25 MiB — far above a long spoken reflection at the client's bitrate. */
    public static final long MAX_BYTES = 25L * 1024 * 1024;

    /** MIME type the client will set on the PUT (must match the presign). */
    @NotBlank
    @Pattern(regexp = "audio/mp4")
    private String contentType;

    /** Exact byte length the client will upload. Required by S3 signature. */
    @Min(1)
    @Max(MAX_BYTES)
    private long contentLength;

    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }

    public long getContentLength() { return contentLength; }
    public void setContentLength(long contentLength) { this.contentLength = contentLength; }
}
