package com.oak.dms.gateway;

import java.nio.file.Path;

/** How a scan ended. Only SUCCESS carries a file, and that file is a complete PDF. */
public final class ScanOutcome {
    public enum Status { SUCCESS, FAILED, CANCELLED }

    public final Status status;
    public final Path pdf;
    public final String errorCode;
    public final String message;

    private ScanOutcome(Status status, Path pdf, String errorCode, String message) {
        this.status = status;
        this.pdf = pdf;
        this.errorCode = errorCode;
        this.message = message;
    }

    public static ScanOutcome success(Path pdf) {
        return new ScanOutcome(Status.SUCCESS, pdf, null, null);
    }

    public static ScanOutcome failure(String code, String message) {
        return new ScanOutcome(Status.FAILED, null, code, message);
    }

    public static ScanOutcome cancelled() {
        return new ScanOutcome(Status.CANCELLED, null, null, null);
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }
}
