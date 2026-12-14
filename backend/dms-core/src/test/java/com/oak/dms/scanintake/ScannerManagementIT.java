package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Adding, renaming, re-addressing and removing scanners by hand: the permission that gates it, the address rules, the
 * gateway choice, and a gateway heartbeat still updating the row afterwards.
 */
@SpringBootTest
@Import(WorkflowFixtures.class)
class ScannerManagementIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";

    private UUID tenantId;
    private User admin;
    private User manager;
    private User bystander;
    private String gatewayKey;
    private UUID gatewayId;

    @BeforeEach
    void world() throws Exception {
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        manager = fx.user(tenantId, "Manager");
        bystander = fx.user(tenantId, "Bystander");
        fx.role(tenantId, "Scanner managers " + UUID.randomUUID(), new String[]{"scan.scanners.manage"}, manager);
        fx.role(tenantId, "Readers " + UUID.randomUUID(), new String[]{"docm.documents.view"}, bystander);
        JsonNode registered = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "HQ gateway", "siteLabel", "Colombo"), 201);
        gatewayKey = registered.get("key").asString();
        gatewayId = UUID.fromString(registered.get("gateway").get("gatewayId").asString());
    }

    private Map<String, Object> body(String label, String ip) {
        return Map.of("label", label, "ipAddress", ip);
    }

    private JsonNode add(User as, String label, String ip, int expected) throws Exception {
        return call(post(BASE + "/scanners"), as == admin ? fx.tenantAdminJwtFor(as) : fx.jwtFor(as), body(label, ip), expected);
    }

    private long auditCount(String action) {
        return fx.count("select count(*) from audit_events where tenant_id = ? and action = ?", tenantId, action);
    }

    // ------------------------------------------------------------------ adding

    @Test
    void addingAScanner_usesTheOnlyGateway_andBuildsTheEsclAddress() throws Exception {
        JsonNode added = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), body("Front desk", "192.168.1.50"), 201);

        assertThat(added.get("label").asString()).isEqualTo("Front desk");
        assertThat(added.get("adapterType").asString()).as("eSCL by default").isEqualTo("escl");
        assertThat(added.get("address").asString()).isEqualTo("192.168.1.50");
        assertThat(added.get("manual").asBoolean()).isTrue();
        assertThat(added.get("gatewayId").asString()).isEqualTo(gatewayId.toString());
        assertThat(fx.jdbc().queryForObject("select device_ref from scanners where scanner_id = ?::uuid", String.class,
                added.get("scannerId").asString())).isEqualTo("http://192.168.1.50/eSCL");
        assertThat(auditCount("SCAN_SCANNER_ADDED")).isEqualTo(1);

        JsonNode listed = call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(listed.size()).isEqualTo(1);
    }

    @Test
    void anAddressIsUniquePerOrganisation_whoeverRegisteredIt() throws Exception {
        add(admin, "Front desk", "192.168.1.50", 201);
        JsonNode again = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), body("Same one", "192.168.1.50"), 409);
        assertThat(again.get("code").asString()).isEqualTo("SCANNER_ADDRESS_TAKEN");

        // One a gateway reported on its own counts too.
        heartbeat("escl:10.0.0.5:80", "Finance MFP", "http://10.0.0.5/eSCL");
        call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), body("Finance again", "10.0.0.5"), 409);

        // Another organisation may use the same address.
        UUID other = fx.tenant();
        User otherAdmin = fx.user(other, "Other admin");
        call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(otherAdmin), Map.of("label", "Their gateway"), 201);
        call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(otherAdmin), body("Theirs", "192.168.1.50"), 201);
    }

    @Test
    void onlyAnOfficeAddressIsAccepted() throws Exception {
        for (String bad : List.of("not-an-ip", "192.168.1", "192.168.1.300", "8.8.8.8", "127.0.0.1", "169.254.169.254",
                "172.32.0.1", "http://192.168.1.5")) {
            JsonNode error = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), body("Bad", bad), 400);
            assertThat(error.get("code").asString()).as(bad).startsWith("IP_");
        }
        assertThat(add(admin, "Edge of the range", "172.31.255.254", 201).get("address").asString()).isEqualTo("172.31.255.254");
    }

    @Test
    void theGatewayIsChosenWhenThereIsMoreThanOne_andRequiredWhenThereIsNone() throws Exception {
        UUID empty = fx.tenant();
        User emptyAdmin = fx.user(empty, "No-gateway admin");
        JsonNode none = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(emptyAdmin), body("Orphan", "192.168.1.9"), 400);
        assertThat(none.get("code").asString()).isEqualTo("GATEWAY_REQUIRED");

        JsonNode second = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "Branch gateway"), 201);
        UUID branch = UUID.fromString(second.get("gateway").get("gatewayId").asString());
        JsonNode unclear = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), body("Which one", "192.168.1.51"), 400);
        assertThat(unclear.get("code").asString()).isEqualTo("GATEWAY_REQUIRED");

        JsonNode chosen = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Branch scanner", "ipAddress", "192.168.2.20", "gatewayId", branch), 201);
        assertThat(chosen.get("gatewayId").asString()).isEqualTo(branch.toString());

        // Another organisation's gateway cannot be used.
        UUID foreign = fx.tenant();
        User foreignAdmin = fx.user(foreign, "Foreign admin");
        JsonNode theirs = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(foreignAdmin), Map.of("label", "Theirs"), 201);
        call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), Map.of("label", "Stolen", "ipAddress", "192.168.3.3",
                "gatewayId", theirs.get("gateway").get("gatewayId").asString()), 404);
    }

    @Test
    void anIpAddressCanOnlyDescribeANetworkEsclScanner() throws Exception {
        for (String type : List.of("wia", "twain", "sane")) {
            JsonNode refused = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                    Map.of("label", "USB " + type, "ipAddress", "192.168.1.77", "adapterType", type), 400);
            assertThat(refused.get("code").asString()).as(type).isEqualTo("ADAPTER_NOT_SUPPORTED_BY_IP");
        }
        call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Spelled out", "ipAddress", "192.168.1.77", "adapterType", "escl"), 201);
        assertThat(fx.count("select count(*) from scanners where tenant_id = ?", tenantId)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ permission

    @Test
    void theManagePermissionGatesEveryEndpoint_andIsNotTenantAdminOnly() throws Exception {
        UUID id = UUID.fromString(add(admin, "Front desk", "192.168.1.50", 201).get("scannerId").asString());

        call(get(BASE + "/scanners"), fx.jwtFor(bystander), null, 403);
        call(get(BASE + "/scanner-gateways"), fx.jwtFor(bystander), null, 403);
        add(bystander, "Nope", "192.168.1.60", 403);
        call(put(BASE + "/scanners/" + id), fx.jwtFor(bystander), body("Renamed", "192.168.1.50"), 403);
        call(put(BASE + "/scanners/" + id + "/enabled"), fx.jwtFor(bystander), Map.of("enabled", false), 403);
        call(delete(BASE + "/scanners/" + id), fx.jwtFor(bystander), null, 403);

        // Someone given the permission through a role can do all of it, without being an administrator.
        call(get(BASE + "/scanners"), fx.jwtFor(manager), null, 200);
        call(get(BASE + "/scanner-gateways"), fx.jwtFor(manager), null, 200);
        UUID mine = UUID.fromString(add(manager, "Mine", "192.168.1.60", 201).get("scannerId").asString());
        call(put(BASE + "/scanners/" + mine), fx.jwtFor(manager), body("Mine, renamed", "192.168.1.61"), 200);
        call(put(BASE + "/scanners/" + mine + "/enabled"), fx.jwtFor(manager), Map.of("enabled", false), 200);
        call(delete(BASE + "/scanners/" + mine), fx.jwtFor(manager), null, 204);

        // ...but not the rest of the administration (gateways, sources), which stays with tenant administrators.
        call(post(BASE + "/gateways"), fx.jwtFor(manager), Map.of("label", "Sneaky"), 403);
        call(get(BASE + "/gateways"), fx.jwtFor(manager), null, 403);
    }

    @Test
    void aUserWhoIsNotActiveCannotAddOne() throws Exception {
        fx.jdbc().update("update users set status = 'disabled' where user_id = ?", manager.getUserId());
        JsonNode refused = call(post(BASE + "/scanners"), fx.jwtFor(manager), body("Late", "192.168.1.70"), 403);
        assertThat(refused.get("code").asString()).as("refused by the account filter, or by the service's own check").isIn("ACCOUNT_INACTIVE", "USER_NOT_ACTIVE");
        assertThat(fx.count("select count(*) from scanners where tenant_id = ?", tenantId)).isZero();
    }

    // ------------------------------------------------------------------ heartbeat

    private JsonNode heartbeat(String deviceKey, String label, String ref) throws Exception {
        Map<String, Object> scanner = Map.of("deviceKey", deviceKey, "label", label, "adapterType", "escl", "deviceRef", ref,
                "capabilities", Map.of("resolutions", List.of(300), "colorModes", List.of("color"), "duplex", true));
        var request = post("/api/v1/scan-gateway/heartbeat").header(GatewayAuthenticator.HEADER, gatewayKey)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("scanners", List.of(scanner))));
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return json.readTree(response.getContentAsString());
    }

    @Test
    void aGatewayHeartbeatStillUpdatesAHandAddedRow_withoutRenamingItOrAddingAnother() throws Exception {
        UUID id = UUID.fromString(add(admin, "Reception scanner", "192.168.1.80", 201).get("scannerId").asString());
        assertThat(fx.jdbc().queryForObject("select last_seen_at from scanners where scanner_id = ?", java.sql.Timestamp.class, id))
                .as("never reported yet").isNull();

        heartbeat("escl:192.168.1.80:80", "Canon MF440 Series (192.168.1.80)", "http://192.168.1.80/eSCL");

        assertThat(fx.count("select count(*) from scanners where tenant_id = ?", tenantId)).isEqualTo(1);
        Map<String, Object> row = fx.jdbc().queryForMap("select label, capabilities, last_seen_at from scanners where scanner_id = ?", id);
        assertThat(row.get("label")).as("the name chosen by hand is kept").isEqualTo("Reception scanner");
        assertThat(row.get("capabilities").toString()).contains("resolutions");
        assertThat(row.get("last_seen_at")).isNotNull();
    }

    // ------------------------------------------------------------------ edit and remove

    @Test
    void renamingAndReAddressing_keepsTheRulesAndIsAudited() throws Exception {
        UUID a = UUID.fromString(add(admin, "Front desk", "192.168.1.50", 201).get("scannerId").asString());
        add(admin, "Finance", "192.168.1.51", 201);

        JsonNode changed = call(put(BASE + "/scanners/" + a), fx.tenantAdminJwtFor(admin), body("Front desk (moved)", "192.168.1.52"), 200);
        assertThat(changed.get("label").asString()).isEqualTo("Front desk (moved)");
        assertThat(changed.get("address").asString()).isEqualTo("192.168.1.52");
        assertThat(fx.jdbc().queryForObject("select device_ref from scanners where scanner_id = ?", String.class, a))
                .isEqualTo("http://192.168.1.52/eSCL");
        assertThat(auditCount("SCAN_SCANNER_CHANGED")).isEqualTo(1);

        // Saving a scanner with its own address is fine; taking another's is not.
        call(put(BASE + "/scanners/" + a), fx.tenantAdminJwtFor(admin), body("Front desk", "192.168.1.52"), 200);
        JsonNode clash = call(put(BASE + "/scanners/" + a), fx.tenantAdminJwtFor(admin), body("Front desk", "192.168.1.51"), 409);
        assertThat(clash.get("code").asString()).isEqualTo("SCANNER_ADDRESS_TAKEN");

        call(put(BASE + "/scanners/" + UUID.randomUUID()), fx.tenantAdminJwtFor(admin), body("Ghost", "192.168.1.99"), 404);
    }

    @Test
    void aScannerCanBeRemoved_unlessItHasScanHistory() throws Exception {
        UUID unused = UUID.fromString(add(admin, "Unused", "192.168.1.90", 201).get("scannerId").asString());
        call(delete(BASE + "/scanners/" + unused), fx.tenantAdminJwtFor(admin), null, 204);
        assertThat(fx.count("select count(*) from scanners where scanner_id = ?", unused)).isZero();
        assertThat(auditCount("SCAN_SCANNER_REMOVED")).isEqualTo(1);
        call(delete(BASE + "/scanners/" + unused), fx.tenantAdminJwtFor(admin), null, 404);

        // After it is removed, the address is free again.
        add(admin, "Reused", "192.168.1.90", 201);

        // One that has been scanned with keeps its history: it is switched off, not deleted.
        UUID used = UUID.fromString(add(admin, "Used", "192.168.1.91", 201).get("scannerId").asString());
        UUID folder = UUID.randomUUID();
        fx.jdbc().update("insert into folders (folder_id, tenant_id, parent_folder_id, folder_name, created_by) values (?, ?, null, 'F', ?)",
                folder, tenantId, admin.getUserId());
        UUID type = fx.documentType(tenantId, "Memo");
        fx.jdbc().update("insert into scan_jobs (tenant_id, gateway_id, scanner_id, requester_id, folder_id, document_type_id, title, status) "
                + "values (?, ?, ?, ?, ?, ?, 'old scan', 'completed')", tenantId, gatewayId, used, admin.getUserId(), folder, type);
        JsonNode refused = call(delete(BASE + "/scanners/" + used), fx.tenantAdminJwtFor(admin), null, 409);
        assertThat(refused.get("code").asString()).isEqualTo("SCANNER_HAS_HISTORY");
        call(put(BASE + "/scanners/" + used + "/enabled"), fx.tenantAdminJwtFor(admin), Map.of("enabled", false), 200);
    }

    @Test
    void theManagePermissionIsSeeded() {
        assertThat(fx.count("select count(*) from permissions where permission_code = 'scan.scanners.manage' and tenant_id is null"))
                .isEqualTo(1);
    }
}
