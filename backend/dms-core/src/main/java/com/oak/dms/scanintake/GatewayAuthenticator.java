package com.oak.dms.scanintake;

import com.oak.dms.security.auth.OrganisationStatusGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/**
 * Authenticates an office gateway from its own revocable credential ({@code X-Gateway-Key}). The gateway has no
 * Keycloak identity and no user: its tenant comes from its registered record, never from anything the request says,
 * and a disabled gateway or a suspended organisation is refused with the same 401 as a wrong key.
 */
@Component
@RequiredArgsConstructor
public class GatewayAuthenticator {

    public static final String HEADER = "X-Gateway-Key";

    private final ScanGatewayRepository gateways;
    private final OrganisationStatusGuard organisationStatus;

    public ScanGateway require(String key) {
        if (key == null || !key.startsWith(GatewayCredentials.PREFIX) || key.length() > 200) {
            throw ScanIntakeException.unauthorized();
        }
        ScanGateway gateway = gateways.findByCredentialHash(GatewayCredentials.hash(key))
                .filter(ScanGateway::isEnabled)
                .orElseThrow(ScanIntakeException::unauthorized);
        if (organisationStatus.inactiveReason(gateway.getTenantId()).isPresent()) {
            throw ScanIntakeException.unauthorized();
        }
        return gateway;
    }

    /** {@link #require} that also records the contact, for the heartbeat. */
    public ScanGateway requireAndTouch(String key) {
        ScanGateway gateway = require(key);
        gateway.setLastHeartbeatAt(OffsetDateTime.now());
        return gateways.save(gateway);
    }
}
