package com.readsake.dev.dto.support;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PublicContactRequest(
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(max = 60) String category,
        @NotBlank @Size(min = 10, max = 2000) String message,
        @Size(max = 0) String website
) {
    public PublicContactRequest {
        email = email == null ? null : email.strip();
        category = category == null ? null : category.strip();
        message = message == null ? null : message.strip();
        website = website == null ? null : website.strip();
    }
}
