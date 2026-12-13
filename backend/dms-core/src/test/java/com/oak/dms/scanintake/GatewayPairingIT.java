package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Pairing codes: issue, redeem once, expire, guess-limit, and who may ask. */
@SpringBootTest
@Import(WorkflowFixtures.class)
class GatewayPairingIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";

    private UUID tenantId;
    private User admin;
    private User manager;

    @BeforeEach
    void world() {
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        manager = fx.user(tenantId, "Manager");
        fx.role(tenantId, "Scanner managers " + UUID.randomUUID(), new String[]{"scan.scanners.manage"}, manager);
    }

    private JsonNode issue(String label) throws Exception {
        return call(post(BASE + "/pairings"), fx.tenantAdminJwtFor(admin), label == null ? Map.of() : Map.of("label", label), 201);
    }

    private MockHttpServletResponse redeem(String code, String ip) throws Exception {
        return mvc.perform(post("/api/v1/scan-gateway/pair").with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("code", code)))).andReturn().getResponse();
    }

    private int heartbeat(String key) throws Exception {
        return mvc.perform(post("/api/v1/scan-gateway/heartbeat").header("X-Gateway-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"scanners\":[]}")).andReturn().getResponse().getStatus();
    }

    @Test
    void aCodeBecomesAGatewayWithAWorkingKey_exactlyOnce() throws Exception {
        JsonNode made = issue("Branch office");
        String code = made.get("code").asString();
        assertThat(code).matches("[A-Z2-9]{4}-[A-Z2-9]{4}");
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ?", tenantId)).as("nothing yet").isZero();

        MockHttpServletResponse ok = redeem(code.toLowerCase().replace("-", " "), "10.0.0.1"); // typed loosely
        assertThat(ok.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(ok.getContentAsString());
        assertThat(body.get("label").asString()).isEqualTo("Branch office");
        assertThat(heartbeat(body.get("key").asString())).isEqualTo(200);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and label = 'Branch office'", tenantId)).isEqualTo(1);
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_REGISTERED'", tenantId)).isEqualTo(1);

        assertThat(redeem(code, "10.0.0.1").getStatus()).as("a used code is refused").isEqualTo(400);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ?", tenantId)).isEqualTo(1);
    }

    @Test
    void anExpiredCodeIsRefused_andLeavesNothingBehind() throws Exception {
        String code = issue(null).get("code").asString();
        fx.jdbc().update("update scan_gateway_pairings set expires_at = now() - interval '1 minute' where tenant_id = ?", tenantId);
        MockHttpServletResponse r = redeem(code, "10.0.0.2");
        assertThat(r.getStatus()).isEqualTo(400);
        assertThat(r.getContentAsString()).contains("PAIRING_CODE_INVALID");
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ?", tenantId)).isZero();
    }

    @Test
    void twoGatewaysPairedWithTheSameNameGetDistinctLabels() throws Exception {
        for (int i = 0; i < 2; i++) {
            assertThat(redeem(issue("Office gateway").get("code").asString(), "10.0.0.3").getStatus()).isEqualTo(200);
        }
        assertThat(fx.count("select count(distinct label) from scan_gateways where tenant_id = ?", tenantId)).isEqualTo(2);
    }

    @Test
    void tooManyWrongCodesFromOneAddressAreTurnedAway_evenForARightOneAfterwards() throws Exception {
        String code = issue(null).get("code").asString();
        String ip = "10.9.9." + (int) (Math.random() * 200);
        for (int i = 0; i < 10; i++) {
            assertThat(redeem("ZZZZ-ZZZ" + (i % 8 + 2), ip).getStatus()).isEqualTo(400);
        }
        assertThat(redeem("ZZZZ-ZZZZ", ip).getStatus()).isEqualTo(429);
        assertThat(redeem(code, ip).getStatus()).as("blocked even with the right code").isEqualTo(429);
        assertThat(redeem(code, "10.0.0.4").getStatus()).as("another address is unaffected").isEqualTo(200);
    }

    @Test
    void onlyATenantAdministratorMayIssueACode() throws Exception {
        call(post(BASE + "/pairings"), fx.jwtFor(manager), Map.of(), 403);
        assertThat(fx.count("select count(*) from scan_gateway_pairings where tenant_id = ?", tenantId)).isZero();
    }

    @Test
    void theCodeIsStoredOnlyAsAHash() throws Exception {
        String code = issue(null).get("code").asString().replace("-", "");
        assertThat(fx.count("select count(*) from scan_gateway_pairings where tenant_id = ? and code_hash = ?", tenantId,
                GatewayCredentials.hash(code))).isEqualTo(1);
        assertThat(fx.count("select count(*) from scan_gateway_pairings where tenant_id = ? and code_hash = ?", tenantId, code)).isZero();
    }
}
