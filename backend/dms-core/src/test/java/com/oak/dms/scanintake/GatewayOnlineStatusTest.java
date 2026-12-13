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

    private static Scanner scanner(OffsetDateTime lastSeen) {
        Scanner s = new Scanner();
        s.setLastSeenAt(lastSeen);
        return s;
    }

    private static ScanCheck check(String state, String code, OffsetDateTime at) {
        ScanCheck c = new ScanCheck();
        c.setState(state);
        c.setErrorCode(code);
        c.setCreatedAt(at);
        c.setCompletedAt(at);
        return c;
    }

    @Test
    void aScannerWhoseLatestCheckFailedIsUnreachable_evenIfItsGatewayIsOnline() {
        OffsetDateTime now = OffsetDateTime.now();
        assertThat(ScanAdminService.unreachable(scanner(now.minusHours(1)), check(ScanCheck.FAILED, "SCANNER_UNREACHABLE", now))).isTrue();
        assertThat(ScanAdminService.unreachable(scanner(null), check(ScanCheck.FAILED, "NOT_ESCL", now))).isTrue();
    }

    @Test
    void aPassedCheckOrALaterSightingClearsIt_andAGatewayOfflineAnswerIsNotTheScannersFault() {
        OffsetDateTime now = OffsetDateTime.now();
        assertThat(ScanAdminService.unreachable(scanner(now), check(ScanCheck.FAILED, "SCANNER_UNREACHABLE", now.minusMinutes(5)))).isFalse();
        assertThat(ScanAdminService.unreachable(scanner(null), check(ScanCheck.PASSED, null, now))).isFalse();
        assertThat(ScanAdminService.unreachable(scanner(null), check(ScanCheck.FAILED, ScanCheck.GATEWAY_OFFLINE, now))).isFalse();
        assertThat(ScanAdminService.unreachable(scanner(null), null)).isFalse();
    }
}
