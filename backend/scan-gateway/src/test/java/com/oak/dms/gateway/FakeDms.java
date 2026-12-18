package com.oak.dms.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** An in-process stand-in for the DMS gateway API, following the contract (idempotent by submission id). */
class FakeDms implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();

    static class Job {
        String id = UUID.randomUUID().toString();
        String deviceKey;
        Map<String, Object> settings;
        String lease = UUID.randomUUID().toString();
        volatile boolean active = true;
        volatile boolean cancelRequested;
        volatile boolean expireLease;
        volatile String status = "claimed";
        volatile String errorCode;
        /** Multi-page: pages the gateway reported holding, and the person's answer to hand over on its next report. */
        volatile int pages;
        volatile String command;
    }

    record Forced(int status, String body) {
    }

    record Doc(String documentId, String submissionId, String scope, byte[] bytes) {
    }

    final HttpServer server;
    final String key = "dmsgw_testkey";
    final String url;
    /** Checks the "Scanners page" has asked for, and what the gateway answered. */
    final java.util.concurrent.ConcurrentLinkedQueue<Map<String, String>> checkQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    final Map<String, JsonNode> checkResults = new java.util.concurrent.ConcurrentHashMap<>();

    String askCheck(String kind, String deviceKey, String deviceRef, String adapterType) {
        String id = UUID.randomUUID().toString();
        checkQueue.add(Map.of("checkId", id, "kind", kind, "deviceKey", deviceKey, "deviceRef", deviceRef, "adapterType", adapterType));
        return id;
    }

    final List<JsonNode> heartbeats = new CopyOnWriteArrayList<>();
    final Map<String, Job> jobs = new ConcurrentHashMap<>();
    final Deque<Job> queue = new ArrayDeque<>();
    final Map<String, Doc> subs = new ConcurrentHashMap<>();
    final List<Doc> documents = new CopyOnWriteArrayList<>();
    final List<String> uploadSubmissionIds = new CopyOnWriteArrayList<>();
    final List<String> sourcesLabels = new CopyOnWriteArrayList<>();
    final Map<String, Boolean> sourceEnabled = new ConcurrentHashMap<>();
    final Map<String, String> sourceIds = new ConcurrentHashMap<>();
    volatile long delayFirstUploadResponseMs;
    volatile boolean rejectUploads;
    volatile boolean rejectLeaseOnDocument;
    volatile Forced forcedDocumentResponse;
    volatile int claimCalls;

    FakeDms() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/v1/scan-gateway/", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void addSource(String label, boolean enabled) {
        sourceIds.put(label, UUID.randomUUID().toString());
        sourceEnabled.put(label, enabled);
    }

    Job enqueue(String deviceKey, Map<String, Object> settings) {
        Job j = new Job();
        j.deviceKey = deviceKey;
        j.settings = settings;
        jobs.put(j.id, j);
        synchronized (queue) {
            queue.add(j);
        }
        return j;
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            route(ex);
        } catch (IOException | RuntimeException e) {
            try {
                ex.close();
            } catch (RuntimeException ignored) {
                // client went away
            }
        }
    }

    private void route(HttpExchange ex) throws IOException {
        if (!key.equals(ex.getRequestHeaders().getFirst("X-Gateway-Key"))) {
            error(ex, 401, "GATEWAY_UNAUTHORIZED", "bad key");
            return;
        }
        String path = ex.getRequestURI().getPath().substring("/api/v1/scan-gateway".length());
        String[] p = path.substring(1).split("/");
        if (path.equals("/heartbeat")) {
            JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
            heartbeats.add(body);
            List<Map<String, Object>> src = new ArrayList<>();
            for (String l : sourceIds.keySet()) {
                src.add(Map.of("sourceId", sourceIds.get(l), "label", l, "sourceType", "watched_folder", "enabled", sourceEnabled.get(l)));
            }
            json(ex, 200, Map.of("gatewayId", UUID.randomUUID().toString(), "sources", src));
        } else if (path.equals("/checks/claim")) {
            Map<String, String> c = checkQueue.poll();
            if (c == null) {
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }
            json(ex, 200, c);
        } else if (p.length == 3 && p[0].equals("checks") && p[2].equals("result")) {
            JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
            checkResults.put(p[1], body);
            ex.sendResponseHeaders(204, -1);
            ex.close();
        } else if (path.equals("/jobs/claim")) {
            claimCalls++;
            Job j;
            synchronized (queue) {
                j = queue.poll();
            }
            if (j == null) {
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }
            j.status = "claimed";
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("jobId", j.id);
            m.put("scannerId", UUID.randomUUID().toString());
            m.put("deviceKey", j.deviceKey);
            m.put("deviceRef", "ref");
            m.put("adapterType", "escl");
            m.put("settings", j.settings);
            m.put("leaseToken", j.lease);
            m.put("leaseExpiresAt", "2099-01-01T00:00:00Z");
            json(ex, 200, m);
        } else if (p.length == 3 && p[0].equals("jobs") && p[2].equals("status")) {
            Job j = jobs.get(p[1]);
            JsonNode body = JSON.readTree(ex.getRequestBody().readAllBytes());
            if (!leaseOk(ex, j)) {
                return;
            }
            String st = body.path("status").asText();
            if (!st.equals("scanning") && !st.equals("awaiting")) {
                j.active = false;
            }
            j.status = st;
            j.errorCode = body.path("errorCode").asText(null);
            Map<String, Object> reply = new java.util.LinkedHashMap<>();
            reply.put("cancelRequested", j.cancelRequested);
            reply.put("leaseExpiresAt", "2099-01-01T00:00:00Z");
            if (st.equals("awaiting")) {
                j.pages = body.path("pages").asInt(0);
                String command = j.command;
                if (command != null) {
                    j.command = null;
                    j.status = "scanning"; // the DMS moves a job on once the answer is collected
                    st = "scanning";
                    reply.put("command", command);
                }
            }
            reply.put("status", st);
            json(ex, 200, reply);
        } else if (p.length == 3 && p[0].equals("jobs") && p[2].equals("document")) {
            document(ex, "job:" + p[1], jobs.get(p[1]));
        } else if (p.length == 3 && p[0].equals("sources") && p[2].equals("documents")) {
            String id = p[1];
            String label = sourceIds.entrySet().stream().filter(e -> e.getValue().equals(id)).map(Map.Entry::getKey).findFirst().orElse(null);
            if (label == null) {
                ex.getRequestBody().readAllBytes();
                error(ex, 404, "SCAN_NOT_FOUND", "Source not found.");
            } else if (!sourceEnabled.get(label)) {
                ex.getRequestBody().readAllBytes();
                error(ex, 409, "SOURCE_DISABLED", "This source is switched off.");
            } else {
                document(ex, "src:" + id, null);
            }
        } else {
            error(ex, 404, "SCAN_NOT_FOUND", "no route");
        }
    }

    private boolean leaseOk(HttpExchange ex, Job j) throws IOException {
        if (j == null || !j.lease.equals(ex.getRequestHeaders().getFirst("X-Lease-Token"))) {
            error(ex, 403, "LEASE_INVALID", "bad lease");
            return false;
        }
        if (!j.active) {
            error(ex, 409, "JOB_NOT_ACTIVE", "not active");
            return false;
        }
        if (j.expireLease) {
            error(ex, 409, "LEASE_EXPIRED", "expired");
            return false;
        }
        return true;
    }

    private void document(HttpExchange ex, String scope, Job job) throws IOException {
        String sid = ex.getRequestHeaders().getFirst("X-Submission-Id");
        byte[] body = ex.getRequestBody().readAllBytes();
        uploadSubmissionIds.add(sid);
        Forced f = forcedDocumentResponse;
        if (f != null) {
            raw(ex, f.status(), f.body());
            return;
        }
        Doc existing = subs.get(scope + "|" + sid);
        if (existing != null) {
            json(ex, 200, Map.of("submissionId", sid, "state", "accepted", "documentId", existing.documentId(), "replay", true));
            return;
        }
        if (job != null) {
            if (rejectLeaseOnDocument) {
                error(ex, 409, "LEASE_EXPIRED", "expired");
                return;
            }
            if (!leaseOk(ex, job)) {
                return;
            }
        }
        String declared = ex.getRequestHeaders().getFirst("X-Content-SHA256");
        try {
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
            if (!actual.equals(declared) || String.valueOf(body.length).compareTo(ex.getRequestHeaders().getFirst("Content-Length")) != 0) {
                error(ex, 400, "CHECKSUM_MISMATCH", "mismatch");
                return;
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        if (rejectUploads) {
            json(ex, 422, Map.of("submissionId", sid, "state", "rejected", "message", "Infected file"));
            return;
        }
        Doc d = new Doc(UUID.randomUUID().toString(), sid, scope, body);
        subs.put(scope + "|" + sid, d);
        documents.add(d);
        if (job != null) {
            job.active = false;
            job.status = "completed";
        }
        long delay = delayFirstUploadResponseMs;
        if (delay > 0) {
            delayFirstUploadResponseMs = 0;
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        json(ex, 201, Map.of("submissionId", sid, "state", "accepted", "documentId", d.documentId(), "replay", false));
    }

    private static void error(HttpExchange ex, int status, String code, String message) throws IOException {
        json(ex, status, Map.of("status", status, "code", code, "message", message));
    }

    private static void json(HttpExchange ex, int status, Object body) throws IOException {
        raw(ex, status, JSON.writeValueAsString(body));
    }

    private static void raw(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
    }
}
