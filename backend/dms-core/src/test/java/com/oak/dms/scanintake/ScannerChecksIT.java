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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Connection checks, test scans and the approved direct-scanning ranges: the states an administrator sees, who may ask,
 * what a gateway may touch, and that direct scanning stays inside what the platform administrator approved.
 */
@SpringBootTest(properties = "dms.scanintake.direct-approved-ranges=192.168.1.0/24,10.20.0.0/16")
@Import(WorkflowFixtures.class)
class ScannerChecksIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";
    private static final String GW = "/api/v1/scan-gateway";

    @MockitoBean
    BuiltInGatewayRunner runner;

    @Autowired
    ScanCheckService checkService;

    private UUID tenantId;
    private User admin;
    private String key;
    private UUID gatewayId;

    @BeforeEach
    void world() throws Exception {
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        JsonNode reg = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(admin), Map.of("label", "HQ gateway", "siteLabel", "Colombo"), 201);
        key = reg.get("key").asString();
        gatewayId = UUID.fromString(reg.get("gateway").get("gatewayId").asString());
    }

    private int gw(MockHttpServletRequestBuilder r, String k, Object body) throws Exception {
        if (body != null) {
            r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(r.header("X-Gateway-Key", k)).andReturn().getResponse().getStatus();
    }

    private JsonNode gwJson(MockHttpServletRequestBuilder r, String k) throws Exception {
        var resp = mvc.perform(r.header("X-Gateway-Key", k)).andReturn().getResponse();
        return resp.getStatus() == 204 ? null : json.readTree(resp.getContentAsString());
    }

    private void online() throws Exception {
        assertThat(gw(post(GW + "/heartbeat"), key, Map.of("scanners", List.of()))).isEqualTo(200);
    }

    private UUID addScanner(String ip) throws Exception {
        return UUID.fromString(call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Scanner " + ip, "ipAddress", ip, "gatewayId", gatewayId), 201).get("scannerId").asString());
    }

    private JsonNode check(UUID scanner, String kind, int expected) throws Exception {
        return call(post(BASE + "/scanners/" + scanner + "/checks"), fx.tenantAdminJwtFor(admin), Map.of("kind", kind), expected);
    }

    // ------------------------------------------------------------------ the check lifecycle

    @Test
    void aConnectionCheckIsAskedClaimedAndAnswered_andIsNotATestScan() throws Exception {
        online();
        UUID scanner = addScanner("192.168.50.10");
        JsonNode asked = check(scanner, "connection", 202);
        assertThat(asked.get("state").asString()).isEqualTo("pending");
        assertThat(asked.get("kind").asString()).isEqualTo("connection");

        JsonNode claimed = gwJson(post(GW + "/checks/claim"), key);
        assertThat(claimed.get("checkId").asString()).isEqualTo(asked.get("checkId").asString());
        assertThat(claimed.get("deviceRef").asString()).isEqualTo("http://192.168.50.10/eSCL");
        assertThat(claimed.get("adapterType").asString()).isEqualTo("escl");
        assertThat(gwJson(post(GW + "/checks/claim"), key)).as("nothing else waiting").isNull();

        assertThat(gw(post(GW + "/checks/" + claimed.get("checkId").asString() + "/result"), key,
                Map.of("state", "passed", "message", "Connected to an eSCL scanner."))).isEqualTo(204);

        JsonNode latest = call(get(BASE + "/scanners/" + scanner + "/checks/latest"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(latest.get("state").asString()).isEqualTo("passed");
        assertThat(latest.get("kind").asString()).as("verified is not 'test scan succeeded'").isEqualTo("connection");
        JsonNode listed = call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(listed.get(0).get("lastCheck").get("kind").asString()).isEqualTo("connection");
        assertThat(listed.get(0).get("siteLabel").asString()).isEqualTo("Colombo");
        assertThat(listed.get(0).get("gatewayLabel").asString()).isEqualTo("HQ gateway");
        assertThat(listed.get(0).get("direct").asBoolean()).isFalse();
        assertThat(listed.get(0).get("lastSeenAt").isNull()).as("a verified check counts as contact").isFalse();
    }

    @Test
    void aFailureCarriesItsCode_andATestScanIsReportedSeparately() throws Exception {
        online();
        UUID scanner = addScanner("192.168.50.11");
        check(scanner, "connection", 202);
        JsonNode c = gwJson(post(GW + "/checks/claim"), key);
        gw(post(GW + "/checks/" + c.get("checkId").asString() + "/result"), key,
                Map.of("state", "failed", "errorCode", "SCANNER_UNREACHABLE", "message", "Nothing answered."));
        JsonNode failed = call(get(BASE + "/scanners/" + scanner + "/checks/latest"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(failed.get("state").asString()).isEqualTo("failed");
        assertThat(failed.get("errorCode").asString()).isEqualTo("SCANNER_UNREACHABLE");

        check(scanner, "test_scan", 202);
        JsonNode t = gwJson(post(GW + "/checks/claim"), key);
        assertThat(t.get("kind").asString()).isEqualTo("test_scan");
        gw(post(GW + "/checks/" + t.get("checkId").asString() + "/result"), key, Map.of("state", "passed", "message", "A test page was scanned."));
        JsonNode ok = call(get(BASE + "/scanners/" + scanner + "/checks/latest"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(ok.get("kind").asString()).isEqualTo("test_scan");
        assertThat(ok.get("state").asString()).isEqualTo("passed");
        assertThat(fx.count("select count(*) from documents where tenant_id = ?", tenantId)).as("a check never makes a document").isZero();
    }

    @Test
    void anOfflineGatewayAnswersAtOnce_withAnActionableCode() throws Exception {
        UUID scanner = addScanner("192.168.50.12"); // no heartbeat: the gateway has never been online
        JsonNode r = check(scanner, "connection", 202);
        assertThat(r.get("state").asString()).isEqualTo("failed");
        assertThat(r.get("errorCode").asString()).isEqualTo("GATEWAY_OFFLINE");
        assertThat(r.get("message").asString()).contains("HQ gateway");
        assertThat(fx.count("select count(*) from scan_checks where scanner_id = ? and state = 'pending'", scanner)).isZero();
    }

    @Test
    void onlyOneCheckRunsAtATime_andAnAbandonedOneExpires() throws Exception {
        online();
        UUID scanner = addScanner("192.168.50.13");
        check(scanner, "connection", 202);
        call(post(BASE + "/scanners/" + scanner + "/checks"), fx.tenantAdminJwtFor(admin), Map.of("kind", "test_scan"), 409);

        fx.jdbc().update("update scan_checks set created_at = now() - interval '5 minutes' where scanner_id = ?", scanner);
        assertThat(checkService.expireStale()).isEqualTo(1);
        JsonNode latest = call(get(BASE + "/scanners/" + scanner + "/checks/latest"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(latest.get("state").asString()).isEqualTo("failed");
        assertThat(latest.get("errorCode").asString()).isEqualTo("GATEWAY_OFFLINE");
        check(scanner, "connection", 202); // the scanner is free again
    }

    @Test
    void aResultCanBeReportedOnlyOnceAndOnlyAsPassedOrFailed() throws Exception {
        online();
        UUID scanner = addScanner("192.168.50.14");
        check(scanner, "connection", 202);
        String id = gwJson(post(GW + "/checks/claim"), key).get("checkId").asString();
        assertThat(gw(post(GW + "/checks/" + id + "/result"), key, Map.of("state", "running"))).isEqualTo(400);
        assertThat(gw(post(GW + "/checks/" + id + "/result"), key, Map.of("state", "passed"))).isEqualTo(204);
        assertThat(gw(post(GW + "/checks/" + id + "/result"), key, Map.of("state", "failed"))).as("already finished").isEqualTo(409);
    }

    // ------------------------------------------------------------------ other organisations

    @Test
    void anotherOrganisationCanNeitherAskForNorClaimNorAnswerThisOnesChecks() throws Exception {
        online();
        UUID scanner = addScanner("192.168.50.15");
        String checkId = check(scanner, "connection", 202).get("checkId").asString();

        UUID otherTenant = fx.tenant();
        User otherAdmin = fx.user(otherTenant, "Other admin");
        JsonNode otherReg = call(post(BASE + "/gateways"), fx.tenantAdminJwtFor(otherAdmin), Map.of("label", "Other gateway"), 201);
        String otherKey = otherReg.get("key").asString();
        gw(post(GW + "/heartbeat"), otherKey, Map.of("scanners", List.of()));

        call(post(BASE + "/scanners/" + scanner + "/checks"), fx.tenantAdminJwtFor(otherAdmin), Map.of("kind", "connection"), 404);
        call(get(BASE + "/scanners/" + scanner + "/checks/latest"), fx.tenantAdminJwtFor(otherAdmin), null, 404);
        assertThat(gwJson(post(GW + "/checks/claim"), otherKey)).as("another gateway sees none of it").isNull();
        assertThat(gw(post(GW + "/checks/" + checkId + "/result"), otherKey, Map.of("state", "passed"))).isEqualTo(404);
        assertThat(fx.jdbc().queryForObject("select state from scan_checks where check_id = ?::uuid", String.class, checkId)).isEqualTo("pending");
    }

    @Test
    void aGatewayWithoutAValidKeyIsRefused() throws Exception {
        assertThat(gw(post(GW + "/checks/claim"), "dmsgw_wrong", null)).isEqualTo(401);
        assertThat(gw(post(GW + "/checks/" + UUID.randomUUID() + "/result"), "dmsgw_wrong", Map.of("state", "passed"))).isEqualTo(401);
    }

    // ------------------------------------------------------------------ direct scanning and approved ranges

    private void grant(String cidr, String site) {
        fx.jdbc().update("insert into scan_direct_ranges (range_id, tenant_id, site_label, cidr, created_at) values (gen_random_uuid(), ?, ?, ?, now())",
                tenantId, site, cidr);
    }

    @Test
    void directScanningNeedsAnApprovedRange_andOnlyScannersInsideItAreAccepted() throws Exception {
        call(put(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), Map.of("enabled", true), 409);
        JsonNode none = call(get(BASE + "/direct"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(none.get("deploymentApproved").asBoolean()).isTrue();
        assertThat(none.get("available").asBoolean()).isFalse();

        grant("192.168.1.0/24", "Colombo");
        grant("172.16.5.0/24", "Kandy"); // inside no deployment range: never effective
        JsonNode info = call(get(BASE + "/direct"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(info.get("available").asBoolean()).isTrue();
        assertThat(info.get("ranges")).hasSize(1);
        assertThat(info.get("ranges").get(0).get("siteLabel").asString()).isEqualTo("Colombo");

        call(put(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), Map.of("enabled", true), 200);
        verify(runner).start(any(UUID.class), any(String.class), any(byte[].class));
        UUID direct = UUID.fromString(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("gatewayId").asString());

        String inside = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Reception", "ipAddress", "192.168.1.50", "gatewayId", direct), 201).get("scannerId").asString();
        assertThat(inside).isNotBlank();
        for (String outside : new String[]{"192.168.2.50", "172.16.5.9", "10.20.1.1"}) {
            JsonNode refused = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                    Map.of("label", "X " + outside, "ipAddress", outside, "gatewayId", direct), 409);
            assertThat(refused.get("code").asString()).as(outside).isEqualTo("DIRECT_TARGET_NOT_APPROVED");
        }
        // the same addresses are fine through an office gateway: the range rule is only about the server's own reach
        addScanner("192.168.2.50");
        // moving an approved scanner out of range is refused too
        call(put(BASE + "/scanners/" + inside), fx.tenantAdminJwtFor(admin), Map.of("label", "Reception", "ipAddress", "192.168.2.77"), 409);
        fx.jdbc().update("update scan_gateways set enabled = false where builtin and tenant_id = ?", tenantId);
    }

    @Test
    void aRangeRevokedLaterStopsChecksAndScansOnDirectScanners() throws Exception {
        grant("192.168.1.0/24", "Colombo");
        call(put(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), Map.of("enabled", true), 200);
        UUID direct = UUID.fromString(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("gatewayId").asString());
        UUID scanner = UUID.fromString(call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Reception", "ipAddress", "192.168.1.60", "gatewayId", direct), 201).get("scannerId").asString());

        fx.jdbc().update("delete from scan_direct_ranges where tenant_id = ?", tenantId);
        JsonNode refused = call(post(BASE + "/scanners/" + scanner + "/checks"), fx.tenantAdminJwtFor(admin), Map.of("kind", "connection"), 409);
        assertThat(refused.get("code").asString()).isEqualTo("DIRECT_TARGET_NOT_APPROVED");
        fx.jdbc().update("update scan_gateways set enabled = false where builtin and tenant_id = ?", tenantId);
    }

    @Test
    void onlyAPlatformAdministratorSetsTheRanges_andTheyAreValidated() throws Exception {
        String path = "/api/v1/platform/tenants/" + tenantId + "/scan-direct-ranges";
        var platform = jwt().jwt(b -> b.subject(admin.getKeycloakId().toString()).claim("tenant_id", tenantId.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_PLATFORM_ADMIN"));

        call(put(path), fx.tenantAdminJwtFor(admin), Map.of("ranges", List.of(Map.of("cidr", "192.168.1.0/24"))), 403);
        for (String bad : new String[]{"8.8.8.0/24", "10.0.0.0/8", "192.168.1.0", "192.168.1.0/x", "999.1.1.0/24"}) {
            call(put(path), platform, Map.of("ranges", List.of(Map.of("cidr", bad))), 400);
        }
        JsonNode saved = call(put(path), platform, Map.of("ranges", List.of(
                Map.of("cidr", "192.168.1.77/24", "siteLabel", "Colombo"), Map.of("cidr", "192.168.1.0/24"))), 200);
        assertThat(saved).as("normalised and de-duplicated").hasSize(1);
        assertThat(saved.get(0).get("cidr").asString()).isEqualTo("192.168.1.0/24");
        assertThat(call(get(path), platform, null, 200)).hasSize(1);
        assertThat(call(get(BASE + "/direct"), fx.tenantAdminJwtFor(admin), null, 200).get("available").asBoolean()).isTrue();

        call(put(path), platform, Map.of("ranges", List.of()), 200);
        assertThat(call(get(BASE + "/direct"), fx.tenantAdminJwtFor(admin), null, 200).get("available").asBoolean()).isFalse();
    }
}
