package com.oak.dms.common.exception;

import org.springframework.http.HttpStatus;

/** An uploaded file's name is unusable (too long, or contains control characters). 400, stable code {@code INVALID_FILENAME}. */
public class InvalidFilenameException extends ApiException {
    public InvalidFilenameException(String message) {
        super(HttpStatus.BAD_REQUEST, "INVALID_FILENAME", message);
    }
}
