package com.oak.dms.scanintake;

import com.oak.dms.document.DocumentService;
import com.oak.dms.scanning.dto.IngestionTicketResponse;
import com.oak.dms.scanning.enums.ScanResultStatus;
import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * The scanner integration end to end over HTTP, against the real database and security chain. Only the existing
 * ingestion (validation, antivirus, storage) is replaced - it has its own tests; what is checked here is everything
 * this feature adds: gateway credentials, tenant isolation, leases, one scan per device, idempotent submissions,
 * partial files and the folder mapping.
 */
@SpringBootTest
@Import(WorkflowFixtures.class)
class ScanIntakeIT extends WorkflowApiSupport {

    static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);
    static final String[] SCANNER_USER = {"docm.documents.view", "docm.documents.create"};

    @MockitoBean
    private DocumentService documents;
    @Autowired
    private ScanJobService jobService;

    private UUID tenantId;
    private UUID typeId;
    private UUID folderId;
    private User alice;
    private User admin;
    private String gatewayKey;
    private UUID gatewayId;

    @BeforeEach
    void world() throws Exception {
        reset(documents);
        tenantId = fx.tenant();
        typeId = fx.documentType(tenantId, "Invoice");
        alice = fx.user(tenantId, "Alice");
        admin = fx.user(tenantId, "Admin");
        fx.role(tenantId, "Scanner user " + UUID.randomUUID(), SCANNER_USER, alice);
        folderId = folder(tenantId, "Finance", alice);
        JsonNode registered = call(post("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "HQ gateway", "siteLabel", "Colombo"), 201);
        gatewayKey = registered.get("key").asString();
        gatewayId = UUID.fromString(registered.get("gateway").get("gatewayId").asString());
        when(documents.uploadDocument(any(), any(), any(), anyLong(), any(), any())).thenAnswer(i -> clean());
    }

    // ------------------------------------------------------------------ helpers

    private UUID folder(UUID tenant, String name, User by) {
        UUID id = UUID.randomUUID();
        fx.jdbc().update("insert into folders (folder_id, tenant_id, parent_folder_id, folder_name, created_by) "
                + "values (?, ?, null, ?, ?)", id, tenant, name, by.getUserId());
        return id;
    }

    private static IngestionTicketResponse clean() {
        return new IngestionTicketResponse(UUID.randomUUID(), ScanResultStatus.clean, UUID.randomUUID(), UUID.randomUUID(),
                "scan.pdf", (long) PDF.length, "h", null, null, false, OffsetDateTime.now(), OffsetDateTime.now());
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private JsonNode heartbeat(String key, String deviceKey) throws Exception {
        Map<String, Object> scanner = Map.of("deviceKey", deviceKey, "label", "Front desk " + deviceKey, "adapterType", "escl",
                "deviceRef", "http://10.0.0.5/eSCL", "capabilities", Map.of("resolutions", List.of(200, 300),
                        "colorModes", List.of("gray", "color"), "sources", List.of("platen", "feeder"), "duplex", true));
        return gateway(post("/api/v1/scan-gateway/heartbeat"), key, Map.of("scanners", List.of(scanner)), 200);
    }

    private JsonNode gateway(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String key,
                             Object body, int expected) throws Exception {
        request.header(GatewayAuthenticator.HEADER, key);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(request + " -> " + response.getContentAsString()).isEqualTo(expected);
        String content = response.getContentAsString();
        return content.isBlank() ? json.createObjectNode() : json.readTree(content);
    }

    private UUID scannerId() throws Exception {
        heartbeat(gatewayKey, "dev-1");
        return fx.jdbc().queryForObject("select scanner_id from scanners where tenant_id = ? and device_key = 'dev-1'",
                UUID.class, tenantId);
    }

    private JsonNode createJob(UUID scanner, String title) throws Exception {
        return call(post("/api/v1/scan-jobs"), fx.jwtFor(alice), Map.of("folderId", folderId, "scannerId", scanner,
                "documentTypeId", typeId, "title", title, "settings", Map.of("resolution", 300, "colorMode", "gray")), 202);
    }

    private MockHttpServletResponse upload(String path, String key, String lease, String submission, byte[] body,
                                           String declaredSha) throws Exception {
        var request = post(path).header(GatewayAuthenticator.HEADER, key).header("X-Submission-Id", submission)
                .header("X-Content-SHA256", declaredSha).header("X-Filename", "scan.pdf")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body);
        if (lease != null) {
            request.header("X-Lease-Token", lease);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private UUID otherTenantGatewayKeyOwner;

    private String otherTenantKey() throws Exception {
        UUID other = fx.tenant();
        User otherAdmin = fx.user(other, "Zed");
        return call(post("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(otherAdmin), Map.of("label", "Other"), 201)
                .get("key").asString();
    }

    // ------------------------------------------------------------------ credentials and administration

    @Test
    void onlyTenantAdministratorsManageGateways_andTheCredentialIsNeverReturnedAgain() throws Exception {
        call(post("/api/v1/admin/scanning/gateways"), fx.jwtFor(alice), Map.of("label", "Mine"), 403);
        JsonNode list = call(get("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(list.toString()).doesNotContain(gatewayKey).contains("HQ gateway");
        assertThat(fx.jdbc().queryForObject("select credential_hash from scan_gateways where gateway_id = ?", String.class,
                gatewayId)).isNotEqualTo(gatewayKey).hasSize(64);
    }

    @Test
    void gatewayRoutesRefuseAWrongDisabledOrRotatedCredential() throws Exception {
        gateway(post("/api/v1/scan-gateway/heartbeat"), "dmsgw_wrong", Map.of("scanners", List.of()), 401);
        mvc.perform(post("/api/v1/scan-gateway/jobs/claim")).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is4xxClientError());

        call(put("/api/v1/admin/scanning/gateways/" + gatewayId + "/enabled"), fx.tenantAdminJwtFor(admin),
                Map.of("enabled", false), 200);
        gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 401);
        call(put("/api/v1/admin/scanning/gateways/" + gatewayId + "/enabled"), fx.tenantAdminJwtFor(admin),
                Map.of("enabled", true), 200);
        gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 204);

        String rotated = call(post("/api/v1/admin/scanning/gateways/" + gatewayId + "/rotate-credential"),
                fx.tenantAdminJwtFor(admin), null, 200).get("key").asString();
        gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 401);
        gateway(post("/api/v1/scan-gateway/jobs/claim"), rotated, null, 204);
    }

    // ------------------------------------------------------------------ interactive jobs

    @Test
    void aUserScansThroughAGateway_endToEnd_andTheDocumentIsFiledOnce() throws Exception {
        UUID scanner = scannerId();
        JsonNode devices = call(get("/api/v1/folders/" + folderId + "/scan-devices"), fx.jwtFor(alice), null, 200);
        assertThat(devices).hasSize(1);
        assertThat(devices.get(0).get("online").asBoolean()).isTrue();

        JsonNode job = createJob(scanner, "Invoice 1042");
        UUID jobId = UUID.fromString(job.get("jobId").asString());
        assertThat(job.get("status").asString()).isEqualTo("queued");

        JsonNode claimed = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200);
        assertThat(claimed.get("jobId").asString()).isEqualTo(jobId.toString());
        assertThat(claimed.get("deviceKey").asString()).isEqualTo("dev-1");
        assertThat(claimed.get("settings").get("resolution").asInt()).isEqualTo(300);
        String lease = claimed.get("leaseToken").asString();

        var status = post("/api/v1/scan-gateway/jobs/" + jobId + "/status").header("X-Lease-Token", lease);
        assertThat(gateway(status, gatewayKey, Map.of("status", "scanning"), 200).get("status").asString()).isEqualTo("scanning");

        MockHttpServletResponse up = upload("/api/v1/scan-gateway/jobs/" + jobId + "/document", gatewayKey, lease, "job-" + jobId,
                PDF, sha(PDF));
        assertThat(up.getStatus()).as(up.getContentAsString()).isEqualTo(201);

        JsonNode done = call(get("/api/v1/scan-jobs/" + jobId), fx.jwtFor(alice), null, 200);
        assertThat(done.get("status").asString()).isEqualTo("completed");
        assertThat(done.get("documentId").isNull()).isFalse();
        verify(documents, times(1)).uploadDocument(eq(typeId), eq("Invoice 1042"), any(), eq((long) PDF.length), any(), eq(folderId));
    }

    @Test
    void aLostResponseIsRetriedWithTheSameSubmissionId_andProducesExactlyOneDocument() throws Exception {
        UUID scanner = scannerId();
        UUID jobId = UUID.fromString(createJob(scanner, "Lost response").get("jobId").asString());
        String lease = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("leaseToken").asString();
        String path = "/api/v1/scan-gateway/jobs/" + jobId + "/document";

        assertThat(upload(path, gatewayKey, lease, "job-" + jobId, PDF, sha(PDF)).getStatus()).isEqualTo(201);
        // ...the gateway never saw that reply and sends it again, even after the job finished and the lease is gone:
        MockHttpServletResponse replay = upload(path, gatewayKey, lease, "job-" + jobId, PDF, sha(PDF));
        assertThat(replay.getStatus()).isEqualTo(200);
        assertThat(json.readTree(replay.getContentAsString()).get("replay").asBoolean()).isTrue();
        verify(documents, times(1)).uploadDocument(any(), any(), any(), anyLong(), any(), any());

        byte[] other = "%PDF-1.4\nsomething else entirely\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);
        assertThat(upload(path, gatewayKey, lease, "job-" + jobId, other, sha(other)).getStatus())
                .as("same id, different content").isEqualTo(409);
        verify(documents, times(1)).uploadDocument(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void oneScannerRunsOneJobAtATime() throws Exception {
        UUID scanner = scannerId();
        UUID first = UUID.fromString(createJob(scanner, "First").get("jobId").asString());
        UUID second = UUID.fromString(createJob(scanner, "Second").get("jobId").asString());

        JsonNode claimed = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200);
        assertThat(claimed.get("jobId").asString()).isEqualTo(first.toString());
        gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 204); // the device is busy

        assertThat(upload("/api/v1/scan-gateway/jobs/" + first + "/document", gatewayKey, claimed.get("leaseToken").asString(),
                "job-" + first, PDF, sha(PDF)).getStatus()).isEqualTo(201);
        assertThat(gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("jobId").asString())
                .isEqualTo(second.toString());
    }

    @Test
    void aPartialScanNeverReachesTheFolder() throws Exception {
        UUID scanner = scannerId();
        UUID jobId = UUID.fromString(createJob(scanner, "Jam").get("jobId").asString());
        String lease = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("leaseToken").asString();
        String path = "/api/v1/scan-gateway/jobs/" + jobId + "/document";

        byte[] half = java.util.Arrays.copyOf(PDF, PDF.length / 2);
        assertThat(upload(path, gatewayKey, lease, "job-" + jobId, half, sha(PDF)).getStatus()).isEqualTo(400);
        byte[] truncatedButHonest = "%PDF-1.4\n1 0 obj<<>>endobj\n".getBytes(StandardCharsets.ISO_8859_1);
        assertThat(upload(path, gatewayKey, lease, "job-" + jobId, truncatedButHonest, sha(truncatedButHonest)).getStatus())
                .isEqualTo(400);
        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());

        // The gateway reports the jam; the user sees why.
        gateway(post("/api/v1/scan-gateway/jobs/" + jobId + "/status").header("X-Lease-Token", lease), gatewayKey,
                Map.of("status", "failed", "errorCode", "PAPER_JAM", "errorMessage", "Paper jam in the feeder."), 200);
        JsonNode seen = call(get("/api/v1/scan-jobs/" + jobId), fx.jwtFor(alice), null, 200);
        assertThat(seen.get("status").asString()).isEqualTo("failed");
        assertThat(seen.get("errorMessage").asString()).contains("jam");
    }

    @Test
    void cancellingAQueuedJobIsImmediate_andAJobInProgressIsAskedToStop() throws Exception {
        UUID scanner = scannerId();
        UUID queued = UUID.fromString(createJob(scanner, "Queued").get("jobId").asString());
        UUID running = UUID.fromString(createJob(scanner, "Running").get("jobId").asString());
        call(post("/api/v1/scan-jobs/" + running + "/cancel"), fx.jwtFor(alice), null, 200); // still queued: gone
        assertThat(call(get("/api/v1/scan-jobs/" + running), fx.jwtFor(alice), null, 200).get("status").asString())
                .isEqualTo("cancelled");

        JsonNode claimed = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200);
        assertThat(claimed.get("jobId").asString()).isEqualTo(queued.toString());
        call(post("/api/v1/scan-jobs/" + queued + "/cancel"), fx.jwtFor(alice), null, 200);
        JsonNode report = gateway(post("/api/v1/scan-gateway/jobs/" + queued + "/status")
                .header("X-Lease-Token", claimed.get("leaseToken").asString()), gatewayKey, Map.of("status", "scanning"), 200);
        assertThat(report.get("cancelRequested").asBoolean()).isTrue();
    }

    @Test
    void aLapsedLeaseStopsTheGateway_andTheJobIsExpiredRatherThanReRun() throws Exception {
        UUID scanner = scannerId();
        UUID jobId = UUID.fromString(createJob(scanner, "Slow").get("jobId").asString());
        String lease = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("leaseToken").asString();
        fx.jdbc().update("update scan_jobs set lease_expires_at = now() - interval '1 minute' where job_id = ?", jobId);

        gateway(post("/api/v1/scan-gateway/jobs/" + jobId + "/status").header("X-Lease-Token", lease), gatewayKey,
                Map.of("status", "scanning"), 409);
        assertThat(upload("/api/v1/scan-gateway/jobs/" + jobId + "/document", gatewayKey, lease, "job-" + jobId, PDF, sha(PDF))
                .getStatus()).isEqualTo(409);

        assertThat(jobService.expireStale()).isGreaterThanOrEqualTo(1);
        JsonNode seen = call(get("/api/v1/scan-jobs/" + jobId), fx.jwtFor(alice), null, 200);
        assertThat(seen.get("status").asString()).isEqualTo("expired");
        assertThat(seen.get("errorCode").asString()).isEqualTo("LEASE_EXPIRED");
        // The device is free again for the next job.
        UUID next = UUID.fromString(createJob(scanner, "Next").get("jobId").asString());
        assertThat(gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("jobId").asString())
                .isEqualTo(next.toString());
    }

    // ------------------------------------------------------------------ access and tenant isolation

    @Test
    void aUserWithoutUploadAccessCannotScan_andAnotherTenantsGatewayCannotTouchThisOnesJobsOrSources() throws Exception {
        UUID scanner = scannerId();
        User reader = fx.user(tenantId, "Reader");
        fx.role(tenantId, "Reader " + UUID.randomUUID(), new String[]{"docm.documents.view"}, reader);
        call(get("/api/v1/folders/" + folderId + "/scan-devices"), fx.jwtFor(reader), null, 403);
        call(post("/api/v1/scan-jobs"), fx.jwtFor(reader), Map.of("folderId", folderId, "scannerId", scanner,
                "documentTypeId", typeId, "title", "x"), 403);

        UUID jobId = UUID.fromString(createJob(scanner, "Mine").get("jobId").asString());
        String lease = gateway(post("/api/v1/scan-gateway/jobs/claim"), gatewayKey, null, 200).get("leaseToken").asString();
        String intruder = otherTenantKey();
        assertThat(upload("/api/v1/scan-gateway/jobs/" + jobId + "/document", intruder, lease, "job-" + jobId, PDF, sha(PDF))
                .getStatus()).as("another tenant's gateway, with a stolen lease").isEqualTo(404);
        gateway(post("/api/v1/scan-gateway/jobs/claim"), intruder, null, 204);
        // A user cannot read or cancel someone else's job either.
        User bob = fx.user(tenantId, "Bob");
        fx.role(tenantId, "Bob " + UUID.randomUUID(), SCANNER_USER, bob);
        call(get("/api/v1/scan-jobs/" + jobId), fx.jwtFor(bob), null, 404);
        call(post("/api/v1/scan-jobs/" + jobId + "/cancel"), fx.jwtFor(bob), null, 404);
        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void aDeviceAlreadyOwnedByAnotherGatewayIsNotStolenByASecondOne() throws Exception {
        scannerId();
        String second = call(post("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "Branch"), 201)
                .get("key").asString();
        heartbeat(second, "dev-1"); // the same physical device, seen by a second gateway
        assertThat(fx.jdbc().queryForObject("select gateway_id from scanners where tenant_id = ? and device_key = 'dev-1'",
                UUID.class, tenantId)).isEqualTo(gatewayId);
    }

    // ------------------------------------------------------------------ watched folders

    @Test
    void aWatchedFolderFilesPdfsIntoItsMappedFolder_idempotently() throws Exception {
        JsonNode source = call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Finance Scanner Panel", "sourceType", "scanner_panel",
                        "destinationFolderId", folderId, "documentTypeId", typeId, "titleTemplate", "Panel {filename}"), 201);
        UUID sourceId = UUID.fromString(source.get("sourceId").asString());
        JsonNode beat = heartbeat(gatewayKey, "dev-1");
        assertThat(beat.get("sources").get(0).get("label").asString()).isEqualTo("Finance Scanner Panel");

        String path = "/api/v1/scan-gateway/sources/" + sourceId + "/documents";
        MockHttpServletResponse first = upload(path, gatewayKey, null, "file-abc", PDF, sha(PDF));
        assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(201);
        assertThat(upload(path, gatewayKey, null, "file-abc", PDF, sha(PDF)).getStatus()).isEqualTo(200);
        verify(documents, times(1)).uploadDocument(eq(typeId), eq("Panel scan"), any(), eq((long) PDF.length), any(), eq(folderId));

        // Identical content in a separate, intentional submission is a separate document.
        assertThat(upload(path, gatewayKey, null, "file-def", PDF, sha(PDF)).getStatus()).isEqualTo(201);
        verify(documents, times(2)).uploadDocument(any(), any(), any(), anyLong(), any(), any());
        assertThat(fx.count("select count(*) from intake_submissions where gateway_id = ?", gatewayId)).isEqualTo(2);

        JsonNode listed = call(get("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(listed.get(0).get("lastResult").get("state").asString()).as("the source shows its last upload result").isEqualTo("accepted");
        assertThat(listed.get(0).get("lastResult").get("at").isNull()).isFalse();
    }

    @Test
    void aSourceBelongsToOneGatewayOneTenant_andADisabledOneRefuses() throws Exception {
        UUID sourceId = UUID.fromString(call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Vendor export", "sourceType", "vendor_export",
                        "destinationFolderId", folderId, "documentTypeId", typeId), 201).get("sourceId").asString());
        String path = "/api/v1/scan-gateway/sources/" + sourceId + "/documents";
        assertThat(upload(path, otherTenantKey(), null, "x1", PDF, sha(PDF)).getStatus()).isEqualTo(404);

        String second = call(post("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "Branch"), 201)
                .get("key").asString();
        assertThat(upload(path, second, null, "x2", PDF, sha(PDF)).getStatus()).as("same tenant, other gateway").isEqualTo(404);

        fx.jdbc().update("update intake_sources set enabled = false where source_id = ?", sourceId);
        assertThat(upload(path, gatewayKey, null, "x3", PDF, sha(PDF)).getStatus()).isEqualTo(409);
        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void sourcesCanOnlyPointAtTheirOwnTenantsFoldersAndTypes() throws Exception {
        UUID foreignFolder = folder(fx.tenant(), "Elsewhere", alice);
        call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Bad", "sourceType", "scanner_panel",
                        "destinationFolderId", foreignFolder, "documentTypeId", typeId), 404);
        call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Bad", "sourceType", "nonsense",
                        "destinationFolderId", folderId, "documentTypeId", typeId), 400);
        call(delete("/api/v1/admin/scanning/gateways/" + UUID.randomUUID()), fx.tenantAdminJwtFor(admin), null, 404);
    }
}
