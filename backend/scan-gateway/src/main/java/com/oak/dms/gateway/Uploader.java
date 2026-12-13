package com.oak.dms.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Delivers spooled files. One attempt at a time per file; failures back off exponentially and always reuse the file's
 * persisted submission id, so a response lost on the wire cannot create a second document.
 */
public class Uploader {
    private static final Logger log = LoggerFactory.getLogger(Uploader.class);

    public enum Result { DELIVERED, REFUSED, DISCARDED, RETRY_LATER }

    private final DmsClient client;
    private final Spool spool;
    private final SourceRegistry sources;
    private final Duration retryBase;
    private final Duration retryMax;
    private final Duration unauthorizedBackoff;
    private final Map<String, Long> nextAttemptAt = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public Uploader(DmsClient client, Spool spool, SourceRegistry sources, Duration retryBase, Duration retryMax,
                    Duration unauthorizedBackoff) {
        this.client = client;
        this.spool = spool;
        this.sources = sources;
        this.retryBase = retryBase;
        this.retryMax = retryMax;
        this.unauthorizedBackoff = unauthorizedBackoff;
    }

    /** Attempts every spooled file whose back-off has passed. Returns how many were attempted. */
    public int runPending() {
        if (client.isBlocked()) {
            return 0;
        }
        int n = 0;
        try {
            for (Spool.Entry e : spool.pending()) {
                if (nextAttemptAt.getOrDefault(e.data.id, 0L) <= System.currentTimeMillis()) {
                    attempt(e);
                    n++;
                }
            }
            spool.purge();
        } catch (IOException e) {
            log.error("Spool unreadable: {}", e.getClass().getSimpleName());
        }
        return n;
    }

    public Result attempt(Spool.Entry e) {
        Spool.Sidecar d = e.data;
        if (!inFlight.add(d.id)) {
            return Result.RETRY_LATER;
        }
        try {
            return doAttempt(e, d);
        } catch (IOException io) {
            log.error("Spool error for {}: {}", label(d), io.getClass().getSimpleName());
            return Result.RETRY_LATER;
        } finally {
            inFlight.remove(d.id);
        }
    }

    private Result doAttempt(Spool.Entry e, Spool.Sidecar d) throws IOException {
        String sourceId = null;
        if ("source".equals(d.kind)) {
            var src = sources.usable(d.sourceLabel);
            if (src.isEmpty()) {
                // Not registered (yet) or switched off in the DMS: keep the file, say so, look again later.
                d.lastError = "SOURCE_UNAVAILABLE";
                spool.save(e);
                log.warn("Source \"{}\" is not registered or is disabled in the DMS; file kept in the spool", d.sourceLabel);
                postpone(d, unauthorizedBackoff);
                return Result.RETRY_LATER;
            }
            sourceId = src.get().sourceId();
        }
        if (d.sha256 == null) {
            d.sha256 = PdfFiles.sha256(e.pdf);
        }
        d.attempts++;
        d.state = "uploading";
        spool.save(e);
        DmsClient.UploadResult r = "job".equals(d.kind)
                ? client.uploadJobDocument(d.jobId, d.leaseToken, d.submissionId, d.sha256, d.filename, e.pdf)
                : client.uploadSourceDocument(sourceId, d.submissionId, d.sha256, d.filename, e.pdf);
        switch (r.state()) {
            case ACCEPTED, HANDED_OVER -> {
                spool.complete(e);
                nextAttemptAt.remove(d.id);
                log.info("Delivered {} state={} attempts={}", label(d), r.state(), d.attempts);
                return Result.DELIVERED;
            }
            case REJECTED, BAD_FILE, CONFLICT -> {
                String code = r.state() == DmsClient.UploadState.REJECTED ? "REJECTED" : r.code();
                refuse(e, d, code == null ? r.state().name() : code, r.message());
                return Result.REFUSED;
            }
            case LEASE_LOST -> {
                log.warn("Lease lost for {} ({}); scan discarded, not uploaded", label(d), r.code());
                spool.discard(e);
                nextAttemptAt.remove(d.id);
                return Result.DISCARDED;
            }
            case SOURCE_UNAVAILABLE -> {
                d.state = "pending";
                d.lastError = r.code();
                spool.save(e);
                log.warn("Source \"{}\" refused the file ({}); kept in the spool", d.sourceLabel, r.code());
                postpone(d, unauthorizedBackoff);
                return Result.RETRY_LATER;
            }
            case UNAUTHORIZED -> {
                d.state = "pending";
                d.lastError = "GATEWAY_UNAUTHORIZED";
                spool.save(e);
                postpone(d, unauthorizedBackoff);
                return Result.RETRY_LATER;
            }
            default -> {
                d.state = "pending";
                d.lastError = r.code();
                spool.save(e);
                long ms = Math.min(retryMax.toMillis(), retryBase.toMillis() << Math.min(20, d.attempts - 1));
                log.warn("Upload of {} will be retried in {}ms ({})", label(d), ms, r.code());
                postpone(d, Duration.ofMillis(ms));
                return Result.RETRY_LATER;
            }
        }
    }

    private void refuse(Spool.Entry e, Spool.Sidecar d, String code, String message) throws IOException {
        log.error("File refused: {} code={}; moved to the error queue", label(d), code);
        if ("job".equals(d.kind)) {
            try {
                client.postStatus(d.jobId, d.leaseToken, "failed", code, message);
            } catch (RuntimeException ignored) {
                // best effort: the DMS has already recorded the refusal
            }
        }
        spool.fail(e, code, message);
        nextAttemptAt.remove(d.id);
    }

    private void postpone(Spool.Sidecar d, Duration by) {
        nextAttemptAt.put(d.id, System.currentTimeMillis() + by.toMillis());
    }

    static String label(Spool.Sidecar d) {
        return "job".equals(d.kind) ? "job=" + d.jobId : "source=" + d.sourceLabel;
    }
}
