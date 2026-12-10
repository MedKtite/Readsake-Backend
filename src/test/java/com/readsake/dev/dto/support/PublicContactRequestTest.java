package com.readsake.dev.dto.support;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicContactRequestTest {

    private static final ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
    private static final Validator validator = factory.getValidator();

    @AfterAll
    static void closeValidatorFactory() {
        factory.close();
    }

    @Test
    void trimsAndAcceptsValidContactDetails() {
        var request = new PublicContactRequest(
                " reader@example.com ",
                " General Question ",
                " How can I export my notes? ",
                ""
        );

        assertTrue(validator.validate(request).isEmpty());
        assertEquals("reader@example.com", request.email());
        assertEquals("General Question", request.category());
        assertEquals("How can I export my notes?", request.message());
    }

    @Test
    void rejectsInvalidEmailShortMessageAndFilledHoneypot() {
        var request = new PublicContactRequest(
                "not-an-email",
                "General Question",
                "short",
                "spam"
        );

        var violations = validator.validate(request);

        assertFalse(violations.isEmpty());
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("email")));
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("message")));
        assertTrue(violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("website")));
    }
}
