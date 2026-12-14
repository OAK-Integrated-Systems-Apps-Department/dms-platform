package com.oak.dms.scanintake;

import com.oak.dms.user.User;
import com.oak.dms.workflow.support.WorkflowApiSupport;
import com.oak.dms.workflow.support.WorkflowFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** "Scan from this server": the built-in gateway row, its key reaching the process, the switch, and the guards. */
@SpringBootTest(properties = "dms.scanintake.direct-approved-ranges=192.168.1.0/24")
@Import(WorkflowFixtures.class)
class BuiltInGatewayIT extends WorkflowApiSupport {

    private static final String BASE = "/api/v1/admin/scanning";

    @MockitoBean
    BuiltInGatewayRunner runner;

    private UUID tenantId;
    private User admin;
    private User manager;

    @BeforeEach
    void world() {
        reset(runner);
        tenantId = fx.tenant();
        admin = fx.user(tenantId, "Admin");
        manager = fx.user(tenantId, "Manager");
        fx.role(tenantId, "Scanner managers " + UUID.randomUUID(), new String[]{"scan.scanners.manage"}, manager);
        // direct scanning needs the deployment's ceiling (the property above) and a range a platform administrator gave this organisation
        fx.jdbc().update("insert into scan_direct_ranges (range_id, tenant_id, site_label, cidr, created_at) values (gen_random_uuid(), ?, 'Colombo', '192.168.1.0/24', now())", tenantId);
    }

    @AfterEach
    void switchOff() {
        // the rows outlive the test; a still-enabled one would be started for real at the next boot against this database
        fx.jdbc().update("update scan_gateways set enabled = false where builtin and tenant_id = ?", tenantId);
    }

    private JsonNode setEnabled(boolean enabled, int expected) throws Exception {
        return call(put(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), Map.of("enabled", enabled), expected);
    }

    private String startedKey() throws Exception {
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(runner).start(any(UUID.class), key.capture(), any(byte[].class));
        return key.getValue();
    }

    private int heartbeat(String key) throws Exception {
        return mvc.perform(post("/api/v1/scan-gateway/heartbeat").header("X-Gateway-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"scanners\":[]}")).andReturn().getResponse().getStatus();
    }

    @Test
    void switchingItOnCreatesTheGatewayAndHandsItsKeyToTheProcess() throws Exception {
        assertThat(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("enabled").asBoolean()).isFalse();

        when(runner.isRunning(any())).thenReturn(true);
        JsonNode on = setEnabled(true, 200);
        assertThat(on.get("enabled").asBoolean()).isTrue();
        assertThat(on.get("running").asBoolean()).isTrue();

        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and builtin and enabled", tenantId)).isEqualTo(1);
        String key = startedKey();
        assertThat(key).startsWith("dmsgw_");
        assertThat(heartbeat(key)).as("the key the process was given is accepted").isEqualTo(200);
        assertThat(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("online").asBoolean())
                .as("its heartbeat makes it online").isTrue();
        assertThat(fx.count("select count(*) from audit_events where tenant_id = ? and action = 'SCAN_GATEWAY_REGISTERED'", tenantId))
                .isEqualTo(1);
    }

    @Test
    void aScannerAddedByIpUsesTheBuiltInGatewayWhenItIsTheOnlyOne_andIsOnlineOnceItBeats() throws Exception {
        setEnabled(true, 200);
        String key = startedKey();
        UUID gatewayId = UUID.fromString(call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("gatewayId").asString());

        JsonNode scanner = call(post(BASE + "/scanners"), fx.tenantAdminJwtFor(admin),
                Map.of("label", "Reception", "ipAddress", "192.168.1.130"), 201);
        assertThat(scanner.get("gatewayId").asString()).isEqualTo(gatewayId.toString());
        assertThat(scanner.get("online").asBoolean()).as("no heartbeat yet").isFalse();

        assertThat(heartbeat(key)).isEqualTo(200);
        JsonNode listed = call(get(BASE + "/scanners"), fx.tenantAdminJwtFor(admin), null, 200);
        assertThat(listed.get(0).get("online").asBoolean()).isTrue();
    }

    @Test
    void switchingItOnAgainKeepsOneRowAndReplacesTheKey_switchingOffStopsTheProcessAndRefusesTheKey() throws Exception {
        setEnabled(true, 200);
        String first = startedKey();
        reset(runner);
        setEnabled(true, 200);
        String second = startedKey();
        assertThat(second).isNotEqualTo(first);
        assertThat(heartbeat(first)).isEqualTo(401);
        assertThat(heartbeat(second)).isEqualTo(200);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and builtin", tenantId)).isEqualTo(1);

        JsonNode off = setEnabled(false, 200);
        assertThat(off.get("enabled").asBoolean()).isFalse();
        verify(runner).stop(any(UUID.class));
        assertThat(heartbeat(second)).as("a switched-off gateway is refused").isEqualTo(401);
    }

    @Test
    void switchingOffWhenItWasNeverOnDoesNothing() throws Exception {
        assertThat(setEnabled(false, 200).get("enabled").asBoolean()).isFalse();
        verify(runner, never()).stop(any());
    }

    @Test
    void theOrdinaryGatewayControlsRefuseTheBuiltInOne() throws Exception {
        setEnabled(true, 200);
        String id = call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(admin), null, 200).get("gatewayId").asString();
        var jwt = fx.tenantAdminJwtFor(admin);
        call(put(BASE + "/gateways/" + id + "/enabled"), jwt, Map.of("enabled", false), 409);
        call(post(BASE + "/gateways/" + id + "/rotate-credential"), jwt, null, 409);
        call(delete(BASE + "/gateways/" + id), jwt, null, 409);
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ? and builtin and enabled", tenantId)).isEqualTo(1);
    }

    @Test
    void onlyATenantAdministratorMayUseTheSwitch() throws Exception {
        call(put(BASE + "/builtin-gateway"), fx.jwtFor(manager), Map.of("enabled", true), 403);
        call(get(BASE + "/builtin-gateway"), fx.jwtFor(manager), null, 403);
        verify(runner, never()).start(any(), any(), any());
        assertThat(fx.count("select count(*) from scan_gateways where tenant_id = ?", tenantId)).isZero();
    }

    @Test
    void oneOrganisationsSwitchDoesNotTouchAnothers() throws Exception {
        setEnabled(true, 200);
        UUID other = fx.tenant();
        User otherAdmin = fx.user(other, "Other admin");
        JsonNode status = call(get(BASE + "/builtin-gateway"), fx.tenantAdminJwtFor(otherAdmin), null, 200);
        assertThat(status.get("enabled").asBoolean()).isFalse();
    }
}
