package com.oak.dms.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/** The DMS side of the contract. Credentials and lease tokens are sent but never logged. */
public class DmsClient {
    private static final Logger log = LoggerFactory.getLogger(DmsClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BASE = "/api/v1/scan-gateway";

    public record Source(String sourceId, String label, String sourceType, boolean enabled) {
    }

    public record ClaimedJob(String jobId, String scannerId, String deviceKey, String deviceRef, String adapterType,
                             Map<String, Object> settings, String leaseToken, String leaseExpiresAt) {
    }

    public record ClaimedCheck(String checkId, String kind, String deviceKey, String deviceRef, String adapterType) {
    }

    /** @param command next or finish: the person's answer to a multi-page job's wait, else null */
    public record StatusReply(String status, boolean cancelRequested, String leaseExpiresAt, String command) {
    }

    /** Thrown when the lease is gone (LEASE_EXPIRED, LEASE_INVALID, JOB_NOT_ACTIVE): stop working on the job. */
    public static class LeaseLostException extends RuntimeException {
        public final String code;

        public LeaseLostException(String code) {
            super("Lease lost: " + code);
            this.code = code;
        }
    }

    /** A failed call that is worth retrying later (network trouble, 5xx, or a 401 that sets the back-off). */
    public static class DmsUnavailableException extends RuntimeException {
        public DmsUnavailableException(String message) {
            super(message);
        }
    }

    /** The installer this DMS holds for this gateway's system. */
    public record UpdateOffer(String version, String id, String sha256, long size) {
    }

    public enum UploadState {
        /** 201 or 200: the DMS has the file. */
        ACCEPTED,
        /** 202: handed over, the server finishes the antivirus step itself. */
        HANDED_OVER,
        /** 422: definite refusal. */
        REJECTED,
        /** The file itself is unusable (400 INCOMPLETE_UPLOAD / CHECKSUM_MISMATCH / NOT_A_COMPLETE_PDF ...). */
        BAD_FILE,
        /** SUBMISSION_CONFLICT: a gateway bug. */
        CONFLICT,
        /** The lease is gone: discard the scan. */
        LEASE_LOST,
        /** Source unknown or switched off: keep the file, try again later. */
        SOURCE_UNAVAILABLE,
        /** Try again later with the same submission id. */
        RETRY,
        /** 401 */
        UNAUTHORIZED
    }

    public record UploadResult(UploadState state, int httpStatus, String code, String message, String documentId) {
        public boolean delivered() {
            return state == UploadState.ACCEPTED || state == UploadState.HANDED_OVER;
        }
    }

    private final String base;
    private final String key;
    private final HttpClient http;
    private final Duration requestTimeout;
    private final Duration uploadTimeout;
    private final Duration unauthorizedBackoff;
    private final AtomicLong blockedUntil = new AtomicLong();

    public DmsClient(GatewayConfig c) {
        this(c.dmsUrl, c.gatewayKey, c.connectTimeout, c.requestTimeout, c.uploadTimeout, c.unauthorizedBackoff);
    }

    public DmsClient(String baseUrl, String key, Duration connectTimeout, Duration requestTimeout, Duration uploadTimeout,
                     Duration unauthorizedBackoff) {
        this.base = baseUrl.replaceAll("/+$", "") + BASE;
        this.key = key;
        this.requestTimeout = requestTimeout;
        this.uploadTimeout = uploadTimeout;
        this.unauthorizedBackoff = unauthorizedBackoff;
        this.http = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** True while a recent 401 told us to back off. */
    public boolean isBlocked() {
        return System.currentTimeMillis() < blockedUntil.get();
    }

    // ---- JSON calls ----------------------------------------------------------------------------------------------

    public List<Source> heartbeat(List<Map<String, Object>> scanners) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("scanners", scanners);
        if (AppSupport.version() != null) {
            body.put("version", AppSupport.version());
        }
        body.put("os", AppSupport.osName());
        HttpResponse<String> r = sendJson("/heartbeat", body, null);
        requireOk(r);
        List<Source> out = new ArrayList<>();
        JsonNode n = parse(r.body());
        for (JsonNode s : n.path("sources")) {
            out.add(new Source(s.path("sourceId").asText(null), s.path("label").asText(""), s.path("sourceType").asText(""),
                    s.path("enabled").asBoolean(false)));
        }
        return out;
    }

    public Optional<ClaimedJob> claim() {
        HttpResponse<String> r = sendJson("/jobs/claim", null, null);
        if (r.statusCode() == 204) {
            return Optional.empty();
        }
        requireOk(r);
        JsonNode n = parse(r.body());
        Map<String, Object> settings = JSON.convertValue(n.path("settings"), new com.fasterxml.jackson.core.type.TypeReference<>() {
        });
        return Optional.of(new ClaimedJob(n.path("jobId").asText(), n.path("scannerId").asText(null), n.path("deviceKey").asText(null),
                n.path("deviceRef").asText(null), n.path("adapterType").asText(null), settings == null ? Map.of() : settings,
                n.path("leaseToken").asText(), n.path("leaseExpiresAt").asText(null)));
    }

    public Optional<ClaimedCheck> claimCheck() {
        HttpResponse<String> r = sendJson("/checks/claim", null, null);
        if (r.statusCode() == 204) {
            return Optional.empty();
        }
        requireOk(r);
        JsonNode n = parse(r.body());
        return Optional.of(new ClaimedCheck(n.path("checkId").asText(), n.path("kind").asText(), n.path("deviceKey").asText(null),
                n.path("deviceRef").asText(null), n.path("adapterType").asText(null)));
    }

    public void postCheckResult(String checkId, boolean passed, String errorCode, String message) {
        postCheckResult(checkId, passed, errorCode, message, null);
    }

    /** @param capabilities what the device offers (multi-page, resolutions...), sent with a passed check so the DMS knows it */
    public void postCheckResult(String checkId, boolean passed, String errorCode, String message, Map<String, Object> capabilities) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (passed && capabilities != null && !capabilities.isEmpty()) {
            body.put("capabilities", capabilities);
        }
        body.put("state", passed ? "passed" : "failed");
        if (errorCode != null) {
            body.put("errorCode", errorCode);
        }
        if (message != null) {
            body.put("message", message.length() > 500 ? message.substring(0, 500) : message);
        }
        requireOk(sendJson("/checks/" + checkId + "/result", body, null));
    }

    /** Renews the lease ("scanning") or reports "failed"/"cancelled". Throws {@link LeaseLostException} if the lease is gone. */
    public StatusReply postStatus(String jobId, String leaseToken, String status, String errorCode, String errorMessage) {
        return postStatus(jobId, leaseToken, status, errorCode, errorMessage, null);
    }

    /** @param pages pages held so far, sent with "awaiting" (a multi-page job waiting for the next page) */
    public StatusReply postStatus(String jobId, String leaseToken, String status, String errorCode, String errorMessage, Integer pages) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        if (pages != null) {
            body.put("pages", pages);
        }
        if (errorCode != null) {
            body.put("errorCode", errorCode);
        }
        if (errorMessage != null) {
            body.put("errorMessage", errorMessage.length() > 500 ? errorMessage.substring(0, 500) : errorMessage);
        }
        HttpResponse<String> r = sendJson("/jobs/" + jobId + "/status", body, leaseToken);
        if (isLeaseLost(r)) {
            throw new LeaseLostException(errorCodeOf(r));
        }
        requireOk(r);
        JsonNode n = parse(r.body());
        return new StatusReply(n.path("status").asText(), n.path("cancelRequested").asBoolean(false), n.path("leaseExpiresAt").asText(null),
                n.hasNonNull("command") ? n.path("command").asText() : null);
    }

    // ---- self-update ---------------------------------------------------------------------------------------------

    /** The newest installer the DMS holds for {@code os}/{@code arch}, or empty when it has none (or cannot be asked now). */
    public Optional<UpdateOffer> latestInstaller(String os, String arch) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/update?os=" + os + "&arch=" + arch)).timeout(requestTimeout)
                    .header("X-Gateway-Key", key).header("Accept", "application/json").GET().build();
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode n = parse(r.body());
            if (n.path("id").asText("").isBlank() || n.path("sha256").asText("").isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new UpdateOffer(n.path("version").asText(null), n.path("id").asText(), n.path("sha256").asText(),
                    n.path("size").asLong(-1)));
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    /** Saves the installer to {@code dest}; false when the download did not complete. The caller checks the checksum. */
    public boolean downloadInstaller(String id, Path dest) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/update/file/" + java.net.URLEncoder.encode(id, StandardCharsets.UTF_8)))
                    .timeout(Duration.ofMinutes(15)).header("X-Gateway-Key", key).GET().build();
            HttpResponse<Path> r = http.send(req, HttpResponse.BodyHandlers.ofFile(dest));
            return r.statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ---- uploads ------------------------------------------------------------------------------------------------

    public UploadResult uploadJobDocument(String jobId, String leaseToken, String submissionId, String sha256, String filename,
                                          Path file) {
        return upload("/jobs/" + jobId + "/document", leaseToken, submissionId, sha256, filename, file);
    }

    public UploadResult uploadSourceDocument(String sourceId, String submissionId, String sha256, String filename, Path file) {
        return upload("/sources/" + sourceId + "/documents", null, submissionId, sha256, filename, file);
    }

    private UploadResult upload(String path, String leaseToken, String submissionId, String sha256, String filename, Path file) {
        HttpResponse<String> r;
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(uploadTimeout)
                    .header("Content-Type", "application/octet-stream").header("X-Gateway-Key", key)
                    .header("X-Submission-Id", submissionId).header("X-Content-SHA256", sha256)
                    .header("X-Filename", PdfFiles.safeName(filename))
                    .POST(HttpRequest.BodyPublishers.ofFile(file));
            if (leaseToken != null) {
                b.header("X-Lease-Token", leaseToken);
            }
            r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // includes timeouts: the server may or may not have the file; the same submission id makes the retry safe
            return new UploadResult(UploadState.RETRY, 0, "IO_ERROR", e.getClass().getSimpleName(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new UploadResult(UploadState.RETRY, 0, "INTERRUPTED", "interrupted", null);
        }
        UploadResult result = mapUpload(r, leaseToken != null);
        if (result.state() == UploadState.UNAUTHORIZED) {
            blockedUntil.set(System.currentTimeMillis() + unauthorizedBackoff.toMillis());
            log.error("GATEWAY_UNAUTHORIZED: the DMS refused this gateway's key. Backing off {}s.", unauthorizedBackoff.toSeconds());
        }
        return result;
    }

    static UploadResult mapUpload(HttpResponse<String> r, boolean jobUpload) {
        int s = r.statusCode();
        String code = errorCodeOf(r);
        String msg = messageOf(r);
        JsonNode n = parse(r.body());
        String docId = n.path("documentId").isNull() ? null : n.path("documentId").asText(null);
        if (s == 201 || s == 200) {
            return new UploadResult(UploadState.ACCEPTED, s, "ACCEPTED", null, docId);
        }
        if (s == 202) {
            return new UploadResult(UploadState.HANDED_OVER, s, "RECEIVED", null, docId);
        }
        if (s == 422) {
            String m = n.path("message").asText(null);
            return new UploadResult(UploadState.REJECTED, s, "REJECTED", m != null ? m : msg, null);
        }
        if (s == 401) {
            return new UploadResult(UploadState.UNAUTHORIZED, s, "GATEWAY_UNAUTHORIZED", msg, null);
        }
        if (jobUpload && (s == 403 && "LEASE_INVALID".equals(code) || s == 409 && ("LEASE_EXPIRED".equals(code) || "JOB_NOT_ACTIVE".equals(code)))) {
            return new UploadResult(UploadState.LEASE_LOST, s, code, msg, null);
        }
        if (s == 409 && "SUBMISSION_IN_PROGRESS".equals(code)) {
            return new UploadResult(UploadState.RETRY, s, code, msg, null);
        }
        if (s == 409 && "SUBMISSION_CONFLICT".equals(code)) {
            return new UploadResult(UploadState.CONFLICT, s, code, msg, null);
        }
        if (!jobUpload && (s == 404 || s == 409)) {
            return new UploadResult(UploadState.SOURCE_UNAVAILABLE, s, code, msg, null);
        }
        if (s == 400 || s == 413) {
            return new UploadResult(UploadState.BAD_FILE, s, code, msg, null);
        }
        if (s == 408 || s == 429 || s >= 500) {
            return new UploadResult(UploadState.RETRY, s, code == null ? "HTTP_" + s : code, msg, null);
        }
        return new UploadResult(UploadState.BAD_FILE, s, code == null ? "HTTP_" + s : code, msg, null);
    }

    // ---- plumbing -----------------------------------------------------------------------------------------------

    private HttpResponse<String> sendJson(String path, Object body, String leaseToken) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(requestTimeout)
                    .header("X-Gateway-Key", key).header("Accept", "application/json");
            if (leaseToken != null) {
                b.header("X-Lease-Token", leaseToken);
            }
            if (body != null) {
                b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            } else {
                b.POST(HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() == 401) {
                blockedUntil.set(System.currentTimeMillis() + unauthorizedBackoff.toMillis());
                log.error("GATEWAY_UNAUTHORIZED: the DMS refused this gateway's key (revoked, wrong, or organisation inactive). "
                        + "Backing off {}s; check the key in the gateway configuration.", unauthorizedBackoff.toSeconds());
                throw new DmsUnavailableException("GATEWAY_UNAUTHORIZED");
            }
            return r;
        } catch (IOException e) {
            throw new DmsUnavailableException(e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DmsUnavailableException("interrupted");
        }
    }

    private static void requireOk(HttpResponse<String> r) {
        if (r.statusCode() / 100 != 2) {
            throw new DmsUnavailableException("HTTP " + r.statusCode() + " " + errorCodeOf(r));
        }
    }

    private static boolean isLeaseLost(HttpResponse<String> r) {
        String c = errorCodeOf(r);
        return (r.statusCode() == 403 && "LEASE_INVALID".equals(c)) || (r.statusCode() == 409
                && ("LEASE_EXPIRED".equals(c) || "JOB_NOT_ACTIVE".equals(c)));
    }

    private static JsonNode parse(String body) {
        try {
            return body == null || body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }

    private static String errorCodeOf(HttpResponse<String> r) {
        String c = parse(r.body()).path("code").asText(null);
        return c;
    }

    private static String messageOf(HttpResponse<String> r) {
        return parse(r.body()).path("message").asText(null);
    }
}
