package com.oak.dms.scanintake;

import com.oak.dms.document.DocumentService;
import com.oak.dms.scanning.dto.IngestionTicketResponse;
import com.oak.dms.scanning.enums.ScanResultStatus;
import com.oak.dms.storage.dto.DownloadedObject;
import com.oak.dms.storage.service.ObjectStorageService;
import com.oak.dms.storage.service.ObjectStorageServiceFactory;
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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The scan inbox: a watched-folder source with no folder or type keeps what it receives for a person to file, and
 * nothing becomes a document until they do. Storage is an in-memory stand-in; the upload that filing hands over to is
 * mocked (it has its own tests).
 */
@SpringBootTest
@Import(WorkflowFixtures.class)
class ScanInboxIT extends WorkflowApiSupport {

    static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1);
    static final String[] FILER = {"scan.inbox.file", "docm.documents.view", "docm.documents.create"};

    @MockitoBean
    private DocumentService documents;
    @MockitoBean
    private ObjectStorageServiceFactory storageFactory;
    @Autowired
    private ScanInboxItemRepository items;

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private UUID tenantId;
    private UUID typeId;
    private UUID folderId;
    private User admin;
    private User filer;
    private User bystander;
    private String gatewayKey;
    private UUID gatewayId;
    private UUID sourceId;

    @BeforeEach
    void world() throws Exception {
        reset(documents);
        objects.clear();
        ObjectStorageService storage = mock(ObjectStorageService.class);
        when(storage.upload(any(), anyString(), any(), anyLong(), any())).thenAnswer(i -> {
            objects.put(i.getArgument(1), i.<java.io.InputStream>getArgument(2).readAllBytes());
            return null;
        });
        when(storage.download(any(), anyString())).thenAnswer(i -> {
            byte[] bytes = objects.get(i.<String>getArgument(1));
            if (bytes == null) {
                throw new com.oak.dms.storage.exception.StorageObjectNotFoundException(i.getArgument(1));
            }
            return new DownloadedObject(new ByteArrayInputStream(bytes), bytes.length, "application/pdf");
        });
        org.mockito.Mockito.doAnswer(i -> objects.remove(i.<String>getArgument(1))).when(storage).delete(any(), anyString());
        when(storageFactory.resolve(any())).thenReturn(storage);

        tenantId = fx.tenant();
        typeId = fx.documentType(tenantId, "Invoice");
        admin = fx.user(tenantId, "Admin");
        filer = fx.user(tenantId, "Filer");
        bystander = fx.user(tenantId, "Bystander");
        fx.role(tenantId, "Inbox filers " + UUID.randomUUID(), FILER, filer);
        fx.role(tenantId, "Readers " + UUID.randomUUID(), new String[]{"docm.documents.view"}, bystander);
        folderId = UUID.randomUUID();
        fx.jdbc().update("insert into folders (folder_id, tenant_id, parent_folder_id, folder_name, created_by) "
                + "values (?, ?, null, 'Finance', ?)", folderId, tenantId, filer.getUserId());
        JsonNode registered = call(post("/api/v1/admin/scanning/gateways"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "HQ gateway"), 201);
        gatewayKey = registered.get("key").asString();
        gatewayId = UUID.fromString(registered.get("gateway").get("gatewayId").asString());
        JsonNode source = call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Finance MFP", "sourceType", "scanner_panel", "titleTemplate", "Scan {filename}"),
                201);
        sourceId = UUID.fromString(source.get("sourceId").asString());
        when(documents.uploadDocument(any(), any(), any(), anyLong(), any(), any())).thenAnswer(i -> clean());
    }

    // ------------------------------------------------------------------ helpers

    private static IngestionTicketResponse clean() {
        return new IngestionTicketResponse(UUID.randomUUID(), ScanResultStatus.clean, UUID.randomUUID(), UUID.randomUUID(),
                "scan.pdf", (long) PDF.length, "h", null, null, false, OffsetDateTime.now(), OffsetDateTime.now());
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private MockHttpServletResponse receive(String submission, byte[] body) throws Exception {
        var request = post("/api/v1/scan-gateway/sources/" + sourceId + "/documents").header(GatewayAuthenticator.HEADER, gatewayKey)
                .header("X-Submission-Id", submission).header("X-Content-SHA256", sha(body)).header("X-Filename", "invoice-42.pdf")
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body);
        return mvc.perform(request).andReturn().getResponse();
    }

    private UUID receiveOne(String submission) throws Exception {
        MockHttpServletResponse r = receive(submission, PDF);
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(201);
        return fx.jdbc().queryForObject("select item_id from scan_inbox_items where tenant_id = ? order by received_at desc limit 1",
                UUID.class, tenantId);
    }

    private Map<String, Object> fileBody() {
        return Map.of("folderId", folderId, "documentTypeId", typeId, "title", "Invoice 42");
    }

    // ------------------------------------------------------------------ receiving

    @Test
    void aSourceWithNoFolderOrType_keepsTheFileInTheInbox_andCreatesNoDocument() throws Exception {
        UUID item = receiveOne("file-1");

        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());
        assertThat(objects).hasSize(1);
        Map<String, Object> row = fx.jdbc().queryForMap("select status, source_label, suggested_title, original_filename, size_bytes "
                + "from scan_inbox_items where item_id = ?", item);
        assertThat(row.get("status")).isEqualTo("pending");
        assertThat(row.get("source_label")).isEqualTo("Finance MFP");
        assertThat(row.get("suggested_title")).isEqualTo("Scan invoice-42");
        assertThat(row.get("original_filename")).isEqualTo("invoice-42.pdf");
        assertThat(((Number) row.get("size_bytes")).longValue()).isEqualTo(PDF.length);
    }

    @Test
    void aRetryOfTheSameSubmissionIsNotKeptTwice() throws Exception {
        receiveOne("file-1");
        assertThat(receive("file-1", PDF).getStatus()).isEqualTo(200);
        assertThat(fx.count("select count(*) from scan_inbox_items where tenant_id = ?", tenantId)).isEqualTo(1);
        assertThat(objects).hasSize(1);
        // A separate, intentional submission of identical content is a separate item.
        assertThat(receive("file-2", PDF).getStatus()).isEqualTo(201);
        assertThat(fx.count("select count(*) from scan_inbox_items where tenant_id = ?", tenantId)).isEqualTo(2);
    }

    @Test
    void aSourceNeedsBothAFolderAndATypeOrNeither() throws Exception {
        JsonNode half = call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Half", "sourceType", "scanner_panel", "destinationFolderId", folderId), 400);
        assertThat(half.get("code").asString()).isEqualTo("SOURCE_TARGET_INCOMPLETE");
        call(post("/api/v1/admin/scanning/sources"), fx.tenantAdminJwtFor(admin),
                Map.of("gatewayId", gatewayId, "label", "Whole", "sourceType", "scanner_panel", "destinationFolderId", folderId,
                        "documentTypeId", typeId), 201);
    }

    // ------------------------------------------------------------------ the people who file

    @Test
    void onlyThoseWithThePermissionSeeTheInbox() throws Exception {
        UUID item = receiveOne("file-1");

        call(get("/api/v1/scan-inbox"), fx.jwtFor(bystander), null, 403);
        call(get("/api/v1/scan-inbox/count"), fx.jwtFor(bystander), null, 403);
        call(get("/api/v1/scan-inbox/" + item + "/content"), fx.jwtFor(bystander), null, 403);
        call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(bystander), fileBody(), 403);
        call(delete("/api/v1/scan-inbox/" + item), fx.jwtFor(bystander), null, 403);

        JsonNode listed = call(get("/api/v1/scan-inbox"), fx.jwtFor(filer), null, 200);
        assertThat(listed.get("content").size()).isEqualTo(1);
        assertThat(listed.get("content").get(0).get("sourceLabel").asString()).isEqualTo("Finance MFP");
        assertThat(call(get("/api/v1/scan-inbox/count"), fx.tenantAdminJwtFor(admin), null, 200).get("pending").asInt()).isEqualTo(1);
    }

    @Test
    void anotherOrganisationCannotSeeOrTouchTheInbox() throws Exception {
        UUID item = receiveOne("file-1");
        UUID other = fx.tenant();
        User intruder = fx.user(other, "Intruder");
        fx.role(other, "Inbox filers " + UUID.randomUUID(), FILER, intruder);

        assertThat(call(get("/api/v1/scan-inbox"), fx.jwtFor(intruder), null, 200).get("content").size()).isZero();
        call(get("/api/v1/scan-inbox/" + item + "/content"), fx.jwtFor(intruder), null, 404);
        call(delete("/api/v1/scan-inbox/" + item), fx.jwtFor(intruder), null, 404);
    }

    @Test
    void theFileCanBeDownloadedAsReceived() throws Exception {
        UUID item = receiveOne("file-1");
        MockHttpServletResponse response = mvc.perform(get("/api/v1/scan-inbox/" + item + "/content").with(fx.jwtFor(filer)))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray()).isEqualTo(PDF);
        assertThat(response.getHeader("Content-Disposition")).startsWith("attachment");
    }

    // ------------------------------------------------------------------ filing and discarding

    @Test
    void filingCreatesTheDocumentWithTheChosenFolderTypeAndTitle_asThePersonFilingIt() throws Exception {
        UUID item = receiveOne("file-1");

        JsonNode result = call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer), fileBody(), 200);

        assertThat(result.get("status").asString()).isEqualTo("filed");
        verify(documents, times(1)).uploadDocument(eq(typeId), eq("Invoice 42"), eq("invoice-42.pdf"), eq((long) PDF.length), any(),
                eq(folderId));
        Map<String, Object> row = fx.jdbc().queryForMap("select status, resolved_by from scan_inbox_items where item_id = ?", item);
        assertThat(row.get("status")).isEqualTo("filed");
        assertThat(row.get("resolved_by")).isEqualTo(filer.getUserId());
        assertThat(objects).as("the stored copy is removed once filed").isEmpty();
        assertThat(call(get("/api/v1/scan-inbox"), fx.jwtFor(filer), null, 200).get("content").size()).isZero();
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_INBOX_FILED'", tenantId)).isEqualTo(1);

        // It is gone from the inbox: filing it again, or downloading it, finds nothing.
        call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer), fileBody(), 404);
        call(get("/api/v1/scan-inbox/" + item + "/content"), fx.jwtFor(filer), null, 404);
    }

    @Test
    void aFileTheUploadRefusesIsKeptAsRejected_notFiled() throws Exception {
        UUID item = receiveOne("file-1");
        when(documents.uploadDocument(any(), any(), any(), anyLong(), any(), any())).thenReturn(
                new IngestionTicketResponse(UUID.randomUUID(), ScanResultStatus.infected, UUID.randomUUID(), null,
                        "scan.pdf", (long) PDF.length, "h", null, "Malware found", false, OffsetDateTime.now(), OffsetDateTime.now()));

        JsonNode result = call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer), fileBody(), 200);

        assertThat(result.get("status").asString()).isEqualTo("rejected");
        assertThat(result.get("message").asString()).contains("Malware");
        assertThat(fx.jdbc().queryForObject("select status from scan_inbox_items where item_id = ?", String.class, item)).isEqualTo("rejected");
    }

    @Test
    void ifTheUploadFails_theItemGoesBackToWaiting() throws Exception {
        UUID item = receiveOne("file-1");
        when(documents.uploadDocument(any(), any(), any(), anyLong(), any(), any())).thenThrow(new IllegalStateException("storage down"));

        mvc.perform(post("/api/v1/scan-inbox/" + item + "/file").with(fx.jwtFor(filer)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(fileBody())));

        assertThat(fx.jdbc().queryForObject("select status from scan_inbox_items where item_id = ?", String.class, item)).isEqualTo("pending");
        assertThat(objects).as("the file is still kept").hasSize(1);
    }

    @Test
    void filingNeedsAFolderThePersonCanAddTo_andARealType() throws Exception {
        UUID item = receiveOne("file-1");
        call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer),
                Map.of("folderId", UUID.randomUUID(), "documentTypeId", typeId, "title", "x"), 404);
        call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer),
                Map.of("folderId", folderId, "documentTypeId", UUID.randomUUID(), "title", "x"), 404);
        call(post("/api/v1/scan-inbox/" + item + "/file"), fx.jwtFor(filer),
                Map.of("folderId", folderId, "documentTypeId", typeId, "title", " "), 400);
        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());
        assertThat(fx.jdbc().queryForObject("select status from scan_inbox_items where item_id = ?", String.class, item)).isEqualTo("pending");
    }

    @Test
    void discardingThrowsTheFileAway() throws Exception {
        UUID item = receiveOne("file-1");
        call(delete("/api/v1/scan-inbox/" + item), fx.jwtFor(filer), null, 204);

        assertThat(objects).isEmpty();
        assertThat(fx.jdbc().queryForObject("select status from scan_inbox_items where item_id = ?", String.class, item)).isEqualTo("discarded");
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_INBOX_DISCARDED'", tenantId)).isEqualTo(1);
        call(delete("/api/v1/scan-inbox/" + item), fx.jwtFor(filer), null, 404);
        verify(documents, never()).uploadDocument(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void thePermissionIsSeeded() {
        assertThat(fx.count("select count(*) from permissions where permission_code = 'scan.inbox.file' and tenant_id is null")).isEqualTo(1);
    }
}
