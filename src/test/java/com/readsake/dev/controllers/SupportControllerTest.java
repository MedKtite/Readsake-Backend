package com.readsake.dev.controllers;

import com.readsake.dev.dto.support.PublicContactRequest;
import com.readsake.dev.repo.dao.SupportDao;
import com.readsake.dev.services.AccountEmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SupportControllerTest {

    @Mock
    private SupportDao supportDao;

    @Mock
    private AccountEmailService accountEmailService;

    @InjectMocks
    private SupportController controller;

    @Test
    void publicContactReturnsTheStoredTicketReference() {
        UUID id = UUID.fromString("12345678-1234-1234-1234-123456789abc");
        var request = new PublicContactRequest(
                "reader@example.com", "General Question", "How do I export my notes?", ""
        );
        when(supportDao.insertWebsiteContact(
                request.email(), request.category(), request.message()
        )).thenReturn(Optional.of(id));

        var response = controller.submitPublicContact(request);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("WEB-12345678", response.getBody().get("ticket_id"));
        verify(supportDao).insertWebsiteContact(
                request.email(), request.category(), request.message()
        );
        verify(accountEmailService).sendContactReceived(
                request.email(), "WEB-12345678", request.category()
        );
    }

    @Test
    void publicContactReturnsTooManyRequestsWhenRateLimited() {
        var request = new PublicContactRequest(
                "reader@example.com", "General Question", "How do I export my notes?", ""
        );
        when(supportDao.insertWebsiteContact(
                request.email(), request.category(), request.message()
        )).thenReturn(Optional.empty());

        var response = controller.submitPublicContact(request);

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, response.getStatusCode());
        assertEquals(
                "Please wait before sending another message.",
                ((Map<?, ?>) response.getBody()).get("message")
        );
    }
}
