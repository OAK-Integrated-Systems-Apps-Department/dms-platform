package com.oak.dms.scanintake;

import com.oak.dms.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** A scanner-intake request that isn't allowed or doesn't make sense; the code tells the UI and the gateway which. */
public class ScanIntakeException extends ApiException {

    public ScanIntakeException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    static ScanIntakeException badRequest(String code, String message) {
        return new ScanIntakeException(HttpStatus.BAD_REQUEST, code, message);
    }

    static ScanIntakeException notFound(String what) {
        return new ScanIntakeException(HttpStatus.NOT_FOUND, "SCAN_NOT_FOUND", what + " not found.");
    }

    static ScanIntakeException conflict(String code, String message) {
        return new ScanIntakeException(HttpStatus.CONFLICT, code, message);
    }

    static ScanIntakeException unauthorized() {
        return new ScanIntakeException(HttpStatus.UNAUTHORIZED, "GATEWAY_UNAUTHORIZED",
                "The gateway credential is missing, wrong, revoked or its organisation is not active.");
    }
}
