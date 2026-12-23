package com.tomatolive.common.exception;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.tomatolive.common.dto.ApiErrorResponse;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;

class GlobalExceptionHandlerSseTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void asyncRequestNotUsableIsHandledQuietly() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/123/track");
        AsyncRequestNotUsableException ex = new AsyncRequestNotUsableException("Client disconnected", new IOException("Broken pipe"));

        assertDoesNotThrow(() -> handler.handleAsyncRequestNotUsable(ex, request));
    }

    @Test
    void asyncRequestTimeoutReturnsNullForEventStreamAndCommittedResponses() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/123/track");
        MockHttpServletResponse sseResponse = new MockHttpServletResponse();
        sseResponse.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8");

        assertNull(handler.handleAsyncRequestTimeout(new AsyncRequestTimeoutException(), request, sseResponse));

        MockHttpServletResponse committedResponse = new MockHttpServletResponse();
        committedResponse.setCommitted(true);
        assertNull(handler.handleAsyncRequestTimeout(new AsyncRequestTimeoutException(), request, committedResponse));
    }

    @Test
    void unexpectedExceptionSkipsJsonBodyForEventStreamOrCommittedResponse() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/123/track");
        MockHttpServletResponse sseResponse = new MockHttpServletResponse();
        sseResponse.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);

        assertNull(handler.handleUnexpectedException(new RuntimeException("stream error"), request, sseResponse));
    }

    @Test
    void unexpectedExceptionStillReturnsJson500ForStandardRequests() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders/123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        ResponseEntity<ApiErrorResponse> result =
                handler.handleUnexpectedException(new RuntimeException("boom"), request, response);

        assertNotNull(result);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, result.getStatusCode());
        assertNotNull(result.getBody());
        assertEquals("An unexpected error occurred.", result.getBody().message());
    }
}
