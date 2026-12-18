package com.oak.dms.gateway;

import java.nio.file.Path;
import java.util.List;

/**
 * How a scan ended. SUCCESS carries either a complete PDF, or - for one pass of a multi-page job - the page images
 * (JPEG) of that pass, which the caller owns and must delete.
 */
public final class ScanOutcome {
    public enum Status { SUCCESS, FAILED, CANCELLED }

    public final Status status;
    public final Path pdf;
    public final List<Path> pages;
    public final String errorCode;
    public final String message;

    private ScanOutcome(Status status, Path pdf, List<Path> pages, String errorCode, String message) {
        this.status = status;
        this.pdf = pdf;
        this.pages = pages;
        this.errorCode = errorCode;
        this.message = message;
    }

    public static ScanOutcome success(Path pdf) {
        return new ScanOutcome(Status.SUCCESS, pdf, null, null, null);
    }

    /** One finished pass of a multi-page job: its page images, not yet a document. */
    public static ScanOutcome pages(List<Path> pages) {
        return new ScanOutcome(Status.SUCCESS, null, List.copyOf(pages), null, null);
    }

    public static ScanOutcome failure(String code, String message) {
        return new ScanOutcome(Status.FAILED, null, null, code, message);
    }

    public static ScanOutcome cancelled() {
        return new ScanOutcome(Status.CANCELLED, null, null, null, null);
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }
}
