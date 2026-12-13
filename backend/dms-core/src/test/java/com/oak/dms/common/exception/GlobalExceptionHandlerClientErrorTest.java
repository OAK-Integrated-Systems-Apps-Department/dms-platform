package com.oak.dms.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import static org.assertj.core.api.Assertions.assertThat;

/** QA-011/QA-003/QA-013: client mistakes about headers and multipart bodies are 4xx, never the 500 catch-all. */
class GlobalExceptionHandlerClientErrorTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler(org.mockito.Mockito.mock(com.oak.dms.audit.controller.AccessDeniedAuditor.class));
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/x");

    private static void guestToken(String ignored) {
    }

    private MethodParameter param() throws NoSuchMethodException {
        return new MethodParameter(getClass().getDeclaredMethod("guestToken", String.class), 0);
    }

    @Test
    void missingGuestTokenIs401() throws Exception {
        var response = handler.handleMissingHeader(new MissingRequestHeaderException("X-Guest-Token", param()), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void otherMissingHeaderIs400() throws Exception {
        var response = handler.handleMissingHeader(new MissingRequestHeaderException("X-Other", param()), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void missingMultipartPartIs400() {
        var response = handler.handleBadMultipart(new MissingServletRequestPartException("file"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void unparseableMultipartIs400() {
        var response = handler.handleBadMultipart(new MultipartException("Failed to parse multipart servlet request"), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void valueTooLongIs400NotConflict() {
        var cause = new java.sql.SQLException("value too long for type character varying(255)", "22001");
        var response = handler.handleDataIntegrity(
                new org.springframework.dao.DataIntegrityViolationException("x", cause), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void uniqueViolationStaysConflict() {
        var cause = new java.sql.SQLException("duplicate key", "23505");
        var response = handler.handleDataIntegrity(
                new org.springframework.dao.DataIntegrityViolationException("x", cause), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void missingBodyFieldIsNamed() throws Exception {
        var mismatch = com.fasterxml.jackson.databind.exc.MismatchedInputException.from(
                (com.fasterxml.jackson.core.JsonParser) null, String.class, "x");
        mismatch.prependPath(new Object(), "mfaEnabled");
        var response = handler.handleUnreadableBody(
                new org.springframework.http.converter.HttpMessageNotReadableException("m", mismatch,
                        new org.springframework.http.server.ServletServerHttpRequest(request)), request);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().message()).contains("mfaEnabled");
    }
}
