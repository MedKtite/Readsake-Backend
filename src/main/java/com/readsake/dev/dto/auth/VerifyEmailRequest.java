package com.readsake.dev.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@JsonIgnoreProperties(ignoreUnknown = true)
public class VerifyEmailRequest {

    /** The 6-digit code from the verification email. */
    @NotBlank
    @Pattern(regexp = "\\d{6}", message = "Enter the 6-digit code from the email.")
    private String code;

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
}
