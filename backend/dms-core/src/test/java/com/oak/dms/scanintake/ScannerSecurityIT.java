package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Security and lifecycle of scanners and gateways: moving a scanner to another gateway without losing it, what another
 * organisation or a member of staff may and may not do, the address rules (the server and gateways must never be steered
 * at anything but a private-network scanner), and the revoke / reconnect cycle of a gateway's credential.
 */
@SpringBootTest(properties = "dms.scanintake.direct-approved-ranges=192.168.1.0/24")
@Import(WorkflowFixtures.class)
class ScannerSecurityIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";
    private static final String GW = "/api/v1/scan-gateway";

    @MockitoBean
    BuiltInGatewayRunner runner;

    private UUID tenantId;
    private User admin;
    private User manager;
    private User staff;
    private UUID gatewayA;
    private String keyA;
    private UUID gatewayB;
    private String keyB;

    @BeforeEach
    void world() throws Exception {
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        manager = fx.user(tenantId, "Manager");
        staff = fx.user(tenantId, "Staff");
        fx.role(tenantId, "Scanner managers " + UUID.randomUUID(), new String[]{"scan.scanners.manage"}, manager);
        fx.role(tenantId, "Staff " + UUID.randomUUID(), new String[]{"docm.documents.view", "docm.documents.create"}, staff);
        JsonNode a = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "Gateway A", "siteLabel", "Colombo"), 201);
        keyA = a.get("key").asString();
        gatewayA = UUID.fromString(a.get("gateway").get("gatewayId").asString());
        JsonNode b = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "Gateway B", "siteLabel", "Kandy"), 201);
        keyB = b.get("key").asString();
        gatewayB = UUID.fromString(b.get("gateway").get("gatewayId").asString());
    }

    // ------------------------------------------------------------------ helpers

    private int gw(MockHttpServletRequestBuilder r, String key, Object body) throws Exception {
        if (body != null) {
            r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(r.header(GatewayAuthenticator.HEADER, key)).andReturn().getResponse().getStatus();
    }

    private void beat(String key, UUID gateway) throws Exception {
        assertThat(gw(post(GW + "/heartbeat"), key, Map.of("scanners", List.of()))).isEqualTo(200);
    }

    private UUID addScanner(String label, String ip, UUID gateway) throws Exception {
        return UUID.fromString(call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", label, "ipAddress", ip, "gatewayId", gateway), 201).get("scannerId").asString());
    }

    private JsonNode move(UUID scanner, String label, String ip, UUID gateway, int expected) throws Exception {
        return call(put(BASE + "/scanners/" + scanner), fx.tenantAdminJwtFor(admin),
                Map.of("label", label, "ipAddress", ip, "gatewayId", gateway), expected);
    }

    private long audits(String action) {
        return fx.count("select count(*) from audit_events where tenant_id = ? and action = ?", tenantId, action);
    }

    /** A second organisation with its own administrator, gateway and scanner. */
    private record Other(UUID tenant, User admin, UUID gateway, UUID scanner) {
    }

    private Other otherOrganisation() throws Exception {
        UUID tenant = fx.tenant();
        User other = fx.user(tenant, "Zed");
        UUID gateway = UUID.fromString(call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(other), Map.of("label", "Their gateway"), 201)
                .get("gateway").get("gatewayId").asString());
        UUID scanner = UUID.fromString(call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(other),
                Map.of("label", "Their scanner", "ipAddress", "192.168.7.7", "gatewayId", gateway), 201).get("scannerId").asString());
        return new Other(tenant, other, gateway, scanner);
    }

    // ------------------------------------------------------------------ gateway reassignment

    @Test
    void aScannerMovesToAnotherGatewayAsTheSameRow_keepingItsNameHistoryAndAudit() throws Exception {
        UUID scanner = addScanner("Front desk", "192.168.5.20", gatewayA);
        fx.jdbc().update("update scanners set capabilities = '{\"duplex\":true}' where scanner_id = ?", scanner);
        long addedBefore = audits("SCAN_SCANNER_ADDED");

        JsonNode moved = move(scanner, "Front desk", "192.168.5.20", gatewayB, 200);

        assertThat(moved.get("scannerId").asString()).as("same record, not delete-and-recreate").isEqualTo(scanner.toString());
        assertThat(moved.get("gatewayLabel").asString()).isEqualTo("Gateway B");
        assertThat(moved.get("siteLabel").asString()).isEqualTo("Kandy");
        assertThat(moved.get("capabilities").get("duplex").asBoolean()).as("configuration is kept").isTrue();
        assertThat(fx.count("select count(*) from scanners where tenant_id = ? and scanner_id = ? and gateway_id = ?",
                tenantId, scanner, gatewayB)).isEqualTo(1);
        assertThat(fx.count("select count(*) from scanners where tenant_id = ?", tenantId)).isEqualTo(1);
        assertThat(audits("SCAN_SCANNER_ADDED")).as("the earlier audit record is untouched").isEqualTo(addedBefore);
        assertThat(audits("SCAN_SCANNER_CHANGED")).isEqualTo(1);
        String change = fx.jdbc().queryForObject("select cast(previous_value as text) || cast(new_value as text) "
                + "from audit_events where tenant_id = ? and action = 'SCAN_SCANNER_CHANGED'", String.class, tenantId);
        assertThat(change).contains(gatewayA.toString()).contains(gatewayB.toString());
    }

    @Test
    void theOnlineStateFollowsTheNewGateway_andTheOldOneCannotTakeTheScannerBack() throws Exception {
        UUID scanner = addScanner("Front desk", "192.168.5.21", gatewayA);
        beat(keyA, gatewayA);
        assertThat(call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0).get("online").asBoolean()).isTrue();

        move(scanner, "Front desk", "192.168.5.21", gatewayB, 200);
        assertThat(call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0).get("online").asBoolean())
                .as("B has not been in touch, so the scanner is offline until it is").isFalse();

        // gateway A still reports the device (it has it in its settings): it must not pull the row back
        Map<String, Object> seen = Map.of("deviceKey", "escl:192.168.5.21:80", "label", "Reported by A", "adapterType", "escl",
                "deviceRef", "http://192.168.5.21/eSCL", "capabilities", Map.of());
        assertThat(gw(post(GW + "/heartbeat"), keyA, Map.of("scanners", List.of(seen)))).isEqualTo(200);
        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and gateway_id = ? and label = 'Front desk'",
                scanner, gatewayB)).isEqualTo(1);

        beat(keyB, gatewayB);
        assertThat(call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0).get("online").asBoolean()).isTrue();
    }

    @Test
    void aScannerWithAScanWaitingOrRunningIsNotMoved() throws Exception {
        UUID scanner = addScanner("Busy one", "192.168.5.22", gatewayA);
        UUID folder = UUID.randomUUID();
        fx.jdbc().update("insert into folders (folder_id, tenant_id, parent_folder_id, folder_name, created_by) values (?, ?, null, 'F', ?)",
                folder, tenantId, staff.getUserId());
        UUID type = fx.documentType(tenantId, "Invoice");
        fx.jdbc().update("insert into scan_jobs (job_id, tenant_id, gateway_id, scanner_id, requester_id, folder_id, document_type_id, "
                        + "title, settings, status, cancel_requested, created_at, updated_at) "
                        + "values (gen_random_uuid(), ?, ?, ?, ?, ?, ?, 't', '{}', 'scanning', false, now(), now())",
                tenantId, gatewayA, scanner, staff.getUserId(), folder, type);

        assertThat(move(scanner, "Busy one", "192.168.5.22", gatewayB, 409).get("code").asString()).isEqualTo("SCANNER_BUSY");
        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and gateway_id = ?", scanner, gatewayA)).isEqualTo(1);

        fx.jdbc().update("update scan_jobs set status = 'completed' where scanner_id = ?", scanner);
        move(scanner, "Busy one", "192.168.5.22", gatewayB, 200);
        assertThat(fx.count("select count(*) from scan_jobs where scanner_id = ? and gateway_id = ?", scanner, gatewayA))
                .as("finished jobs keep the gateway that ran them").isEqualTo(1);
    }

    @Test
    void aScannerCannotBeMovedToAnotherOrganisationsGateway_orBeMovedByIt() throws Exception {
        UUID scanner = addScanner("Mine", "192.168.5.23", gatewayA);
        Other other = otherOrganisation();

        assertThat(move(scanner, "Mine", "192.168.5.23", other.gateway(), 404).get("code").asString()).isEqualTo("SCAN_NOT_FOUND");
        call(put(BASE + "/scanners/" + scanner), fx.tenantAdminJwtFor(other.admin()),
                Map.of("label", "Stolen", "ipAddress", "192.168.5.23", "gatewayId", other.gateway()), 404);
        call(put(BASE + "/scanners/" + other.scanner()), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Stolen", "ipAddress", "192.168.7.7", "gatewayId", gatewayA), 404);

        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and gateway_id = ? and label = 'Mine'", scanner, gatewayA)).isEqualTo(1);
        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and gateway_id = ?", other.scanner(), other.gateway())).isEqualTo(1);
    }

    @Test
    void movingNeedsTheManagePermission_andMovingOntoTheServerStaysInsideTheApprovedRange() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.1.40", gatewayA);
        call(put(BASE + "/scanners/" + scanner), fx.jwtFor(staff), Map.of("label", "x", "ipAddress", "192.168.1.40", "gatewayId", gatewayB), 403);
        call(put(BASE + "/scanners/" + scanner), fx.jwtFor(manager), Map.of("label", "Reception", "ipAddress", "192.168.1.40", "gatewayId", gatewayB), 200);

        // the server's own gateway: an approved range is a precondition for moving there too
        fx.jdbc().update("insert into scan_direct_ranges (range_id, tenant_id, site_label, cidr, created_at) values (gen_random_uuid(), ?, 'Colombo', '192.168.1.0/24', now())", tenantId);
        call(put(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), Map.of("enabled", true), 200);
        UUID direct = UUID.fromString(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("gatewayId").asString());
        UUID outside = addScanner("Branch", "192.168.9.9", gatewayA);
        assertThat(move(outside, "Branch", "192.168.9.9", direct, 409).get("code").asString()).isEqualTo("DIRECT_TARGET_NOT_APPROVED");
        move(scanner, "Reception", "192.168.1.40", direct, 200);
        fx.jdbc().update("update scan_gateways set enabled = false where builtin and tenant_id = ?", tenantId);
    }

    // ------------------------------------------------------------------ the address rules

    @Test
    void noAddressTrickGetsPastTheOfficeNetworkRule() throws Exception {
        List<String> tricks = List.of("2130706433", "0x7f.0.0.1", "0177.0.0.1", "127.1", "localhost", "::1", "[::1]",
                "::ffff:192.168.1.5", "192.168.1.5:8080", "192.168.1.5/eSCL", "192.168.1.5#@evil.example", "evil.example@192.168.1.5",
                "192.168.1.5 192.168.1.6", "192.168.1.5\n8.8.8.8", "0.0.0.0", "100.64.0.1", "172.15.0.1", "172.32.0.1",
                "192.169.1.1", "11.0.0.1", "169.254.169.254", "224.0.0.1", "255.255.255.255", "１９２.168.1.5",
                "192.168.1.5%00.evil", "", " ");
        for (String bad : tricks) {
            JsonNode error = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                    Map.of("label", "Trick", "ipAddress", bad, "gatewayId", gatewayA), 400);
            if (error.has("code")) {
                assertThat(error.get("code").asString()).as("«" + bad + "»").isIn("IP_INVALID", "IP_NOT_PRIVATE");
            }
        }
        assertThat(fx.count("select count(*) from scanners where tenant_id = ?", tenantId)).isZero();
        // leading zeros are decimal, never octal: 010.0.0.1 is 10.0.0.1, which is stored in that plain form
        UUID id = addScanner("Zeros", "010.000.000.005", gatewayA);
        assertThat(fx.jdbc().queryForObject("select device_ref from scanners where scanner_id = ?", String.class, id))
                .isEqualTo("http://10.0.0.5/eSCL");
    }

    @Test
    void theSameRulesApplyWhenAScannerIsReAddressed() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.5.30", gatewayA);
        for (String bad : new String[]{"127.0.0.1", "169.254.169.254", "8.8.8.8", "evil.example", "2130706433"}) {
            call(put(BASE + "/scanners/" + scanner), fx.tenantAdminJwtFor(admin),
                    Map.of("label", "Reception", "ipAddress", bad, "gatewayId", gatewayA), 400);
        }
        assertThat(fx.jdbc().queryForObject("select device_ref from scanners where scanner_id = ?", String.class, scanner))
                .isEqualTo("http://192.168.5.30/eSCL");
    }

    // ------------------------------------------------------------------ organisations and roles

    @Test
    void anotherOrganisationCannotSeeOrChangeScannersAndGateways() throws Exception {
        UUID scanner = addScanner("Mine", "192.168.5.40", gatewayA);
        Other other = otherOrganisation();
        var theirs = fx.tenantAdminJwtFor(other.admin());

        JsonNode theirScanners = call(get(BASE + "/scanners"), theirs, null, 200);
        assertThat(theirScanners).hasSize(1);
        assertThat(theirScanners.get(0).get("scannerId").asString()).isEqualTo(other.scanner().toString());
        assertThat(call(get(BASE + "/gateways"), theirs, null, 200)).hasSize(1);

        call(put(BASE + "/scanners/" + scanner), theirs, Map.of("label", "x", "ipAddress", "192.168.5.40"), 404);
        call(delete(BASE + "/scanners/" + scanner), theirs, null, 404);
        call(put(BASE + "/scanners/" + scanner + "/enabled"), theirs, Map.of("enabled", false), 404);
        call(post(BASE + "/scanners/" + scanner + "/checks"), theirs, Map.of("kind", "connection"), 404);
        call(get(BASE + "/scanners/" + scanner + "/checks/latest"), theirs, null, 404);
        call(put(BASE + "/gateways/" + gatewayA + "/enabled"), theirs, Map.of("enabled", false), 404);
        call(post(BASE + "/gateways/" + gatewayA + "/rotate-credential"), theirs, null, 404);
        call(delete(BASE + "/gateways/" + gatewayA), theirs, null, 404);

        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and enabled and label = 'Mine'", scanner)).isEqualTo(1);
        assertThat(fx.count("select count(*) from scan_gateways where gateway_id = ? and enabled", gatewayA)).isEqualTo(1);
        assertThat(gw(post(GW + "/heartbeat"), keyA, Map.of("scanners", List.of()))).as("their attempts did not rotate my key").isEqualTo(200);
    }

    @Test
    void aPairingCodeBelongsToTheOrganisationThatIssuedIt() throws Exception {
        Other other = otherOrganisation();
        String code = call(post(BASE + "/pairings"), fx.tenantAdminJwtFor(other.admin()), Map.of("label", "Theirs"), 201).get("code").asString();
        var redeemed = mvc.perform(post(GW + "/pair").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("code", code)))).andReturn().getResponse();
        assertThat(redeemed.getStatus()).isEqualTo(200);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and label = 'Theirs'", other.tenant())).isEqualTo(1);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and label = 'Theirs'", tenantId)).isZero();
        assertThat(call(get(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), null, 200)).hasSize(2);
    }

    @Test
    void staffAndManagersAndPlatformAdministratorsAreEachHeldToTheirOwnRole() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.5.50", gatewayA);

        // staff with ordinary document rights: no administration at all
        for (MockHttpServletRequestBuilder r : List.of(get(BASE + "/scanners"), get(BASE + "/gateways"), get(BASE + "/direct"),
                get(BASE + "/builtin-gateway"), get(BASE + "/sources"))) {
            assertThat(mvc.perform(r.with(fx.jwtFor(staff))).andReturn().getResponse().getStatus()).as(r.toString()).isEqualTo(403);
        }
        call(post(BASE + "/scanners/" + scanner + "/checks"), fx.jwtFor(staff), Map.of("kind", "connection"), 403);
        call(post(BASE + "/pairings"), fx.jwtFor(staff), Map.of(), 403);

        // a scanner manager runs scanners, but gateways, credentials and pairing stay with tenant administrators
        call(post(BASE + "/scanners/" + scanner + "/checks"), fx.jwtFor(manager), Map.of("kind", "connection"), 202);
        call(post(BASE + "/pairings"), fx.jwtFor(manager), Map.of(), 403);
        call(post(BASE + "/gateways"), fx.jwtFor(manager), Map.of("label", "Mine"), 403);
        call(post(BASE + "/gateways/" + gatewayA + "/rotate-credential"), fx.jwtFor(manager), null, 403);
        call(put(BASE + "/builtin-gateway"), fx.jwtFor(manager), Map.of("enabled", true), 403);

        // the platform administrator role sets the approved ranges, and is not thereby a tenant administrator
        var platform = jwt().jwt(b -> b.subject(UUID.randomUUID().toString()).claim("tenant_id", tenantId.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_PLATFORM_ADMIN"));
        String ranges = "/api/v1/platform/tenants/" + tenantId + "/scan-direct-ranges";
        call(get(ranges), platform, null, 200);
        call(get(ranges), fx.tenantAdminJwtFor(admin), null, 403);
        call(get(ranges), fx.jwtFor(manager), null, 403);
        assertThat(mvc.perform(post(BASE + "/gateways/" + gatewayA + "/rotate-credential").with(platform)).andReturn().getResponse().getStatus())
                .as("a platform administrator is not a tenant administrator").isIn(401, 403);
        assertThat(gw(post(GW + "/heartbeat"), keyA, Map.of("scanners", List.of()))).as("and the key was not rotated").isEqualTo(200);
    }

    // ------------------------------------------------------------------ revoke, reconnect, rotate

    @Test
    void aRevokedGatewayIsCutOffAtOnce_andReconnectsWithoutLosingItsScanners() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.5.60", gatewayA);
        beat(keyA, gatewayA);
        assertThat(call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0).get("online").asBoolean()).isTrue();

        call(put(BASE + "/gateways/" + gatewayA + "/enabled"), fx.tenantAdminJwtFor(admin), Map.of("enabled", false), 200);
        assertThat(gw(post(GW + "/heartbeat"), keyA, Map.of("scanners", List.of()))).as("switched off").isEqualTo(401);
        assertThat(gw(post(GW + "/jobs/claim"), keyA, null)).isEqualTo(401);
        assertThat(gw(post(GW + "/checks/claim"), keyA, null)).isEqualTo(401);
        assertThat(call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0).get("online").asBoolean()).isFalse();

        call(put(BASE + "/gateways/" + gatewayA + "/enabled"), fx.tenantAdminJwtFor(admin), Map.of("enabled", true), 200);
        beat(keyA, gatewayA); // the same key works again: no re-pairing for a switch-off and on
        assertThat(fx.count("select count(*) from scanners where scanner_id = ? and gateway_id = ?", scanner, gatewayA)).isEqualTo(1);

        String newKey = call(post(BASE + "/gateways/" + gatewayA + "/rotate-credential"), fx.tenantAdminJwtFor(admin), null, 200).get("key").asString();
        assertThat(gw(post(GW + "/heartbeat"), keyA, Map.of("scanners", List.of()))).as("the old key stops at once").isEqualTo(401);
        beat(newKey, gatewayA);
        assertThat(audits("SCAN_GATEWAY_CHANGED")).isGreaterThanOrEqualTo(3);
    }

    @Test
    void aDeletedGatewayKeyNeverWorksAgain_andItsScannersAreNotLeftPointingAtNothing() throws Exception {
        beat(keyB, gatewayB);
        assertThat(mvc.perform(delete(BASE + "/gateways/" + gatewayB).with(fx.tenantAdminJwtFor(admin))).andReturn().getResponse().getStatus())
                .isIn(204, 200);
        assertThat(gw(post(GW + "/heartbeat"), keyB, Map.of("scanners", List.of()))).isEqualTo(401);
        assertThat(fx.count("select count(*) from scanners s where tenant_id = ? and not exists "
                + "(select 1 from scan_gateways g where g.gateway_id = s.gateway_id)", tenantId)).isZero();
    }

    @Test
    void aGatewayWithScanHistoryIsSwitchedOffNotDeleted_andOneWithoutTakesItsScannersWithIt() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.5.80", gatewayA);
        UUID folder = UUID.randomUUID();
        fx.jdbc().update("insert into folders (folder_id, tenant_id, parent_folder_id, folder_name, created_by) values (?, ?, null, 'F', ?)",
                folder, tenantId, staff.getUserId());
        fx.jdbc().update("insert into scan_jobs (job_id, tenant_id, gateway_id, scanner_id, requester_id, folder_id, document_type_id, "
                        + "title, settings, status, cancel_requested, created_at, updated_at) "
                        + "values (gen_random_uuid(), ?, ?, ?, ?, ?, ?, 't', '{}', 'completed', false, now(), now())",
                tenantId, gatewayA, scanner, staff.getUserId(), folder, fx.documentType(tenantId, "Invoice"));

        JsonNode refused = call(delete(BASE + "/gateways/" + gatewayA), fx.tenantAdminJwtFor(admin), null, 409);
        assertThat(refused.get("code").asString()).isEqualTo("GATEWAY_HAS_HISTORY");
        assertThat(fx.count("select count(*) from scanners where scanner_id = ?", scanner)).as("nothing was lost").isEqualTo(1);

        UUID bare = addScanner("Spare", "192.168.5.81", gatewayB);
        assertThat(mvc.perform(delete(BASE + "/gateways/" + gatewayB).with(fx.tenantAdminJwtFor(admin))).andReturn().getResponse().getStatus())
                .isIn(200, 204);
        assertThat(fx.count("select count(*) from scanners where scanner_id = ?", bare)).isZero();
    }

    @Test
    void aGatewayThatWasOfflineIsOnlineAgainAfterOneHeartbeat_andNothingIsLostWhileAway() throws Exception {
        UUID scanner = addScanner("Reception", "192.168.5.70", gatewayA);
        beat(keyA, gatewayA);
        fx.jdbc().update("update scan_gateways set last_heartbeat_at = now() - interval '10 minutes' where gateway_id = ?", gatewayA);
        JsonNode away = call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0);
        assertThat(away.get("online").asBoolean()).isFalse();

        beat(keyA, gatewayA);
        JsonNode back = call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200).get(0);
        assertThat(back.get("online").asBoolean()).isTrue();
        assertThat(back.get("scannerId").asString()).isEqualTo(scanner.toString());
    }

    @Test
    void theGatewayCredentialIsStoredOnlyAsAHash_andNeverReturnedByAListing() throws Exception {
        String stored = fx.jdbc().queryForObject("select credential_hash from scan_gateways where gateway_id = ?", String.class, gatewayA);
        assertThat(stored).isEqualTo(GatewayCredentials.hash(keyA)).doesNotContain(keyA).hasSize(64);
        assertThat(call(get(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), null, 200).toString())
                .doesNotContain(keyA).doesNotContain(stored).contains(keyA.substring(0, 12));
    }
}
