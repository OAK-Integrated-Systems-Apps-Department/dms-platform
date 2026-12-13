package com.oak.dms.scanintake;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "Online" is decided per gateway, from THAT gateway's own last heartbeat, and nothing else. In particular the built-in
 * (server-side, "Direct scanning") gateway being online must never make an office gateway look connected, and a gateway
 * that has never sent a heartbeat (just paired, or its program is not running) is offline.
 */
class GatewayOnlineStatusTest {

    private static ScanGateway gateway(boolean builtin, boolean enabled, OffsetDateTime lastHeartbeat) {
        return ScanGateway.builder().gatewayId(UUID.randomUUID()).label(builtin ? "Built-in" : "Office gateway")
                .builtin(builtin).enabled(enabled).lastHeartbeatAt(lastHeartbeat).build();
    }

    @Test
    void aGatewayThatNeverSentAHeartbeatIsOffline() {
        assertThat(ScanAdminService.isOnline(gateway(false, true, null))).isFalse();
    }

    @Test
    void aRecentHeartbeatIsOnline_andAnOldOneIsNot() {
        assertThat(ScanAdminService.isOnline(gateway(false, true, OffsetDateTime.now().minusSeconds(30)))).isTrue();
        assertThat(ScanAdminService.isOnline(gateway(false, true, OffsetDateTime.now().minus(ScanAdminService.ONLINE_WINDOW).minusSeconds(5)))).isFalse();
    }

    @Test
    void aRevokedGatewayIsNeverOnline_evenWithAFreshHeartbeat() {
        assertThat(ScanAdminService.isOnline(gateway(false, false, OffsetDateTime.now()))).isFalse();
    }

    @Test
    void theBuiltInGatewayBeingOnlineDoesNotMakeAnOfficeGatewayOnline() {
        ScanGateway builtIn = gateway(true, true, OffsetDateTime.now());
        ScanGateway office = gateway(false, true, null);
        assertThat(ScanAdminService.isOnline(builtIn)).isTrue();
        assertThat(ScanAdminService.isOnline(office)).isFalse();
    }

    @Test
    void aMissingGatewayIsOffline() {
        assertThat(ScanAdminService.isOnline(null)).isFalse();
    }
}
