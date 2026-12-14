package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** An office gateway (scan_gateways, V147). */
@Entity
@Table(name = "scan_gateways")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanGateway {

    @Id
    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "label", nullable = false)
    private String label;

    @Column(name = "site_label")
    private String siteLabel;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "credential_hash", nullable = false)
    private String credentialHash;

    @Column(name = "credential_prefix", nullable = false)
    private String credentialPrefix;

    /** Runs inside the DMS server (V151): scans directly, no office PC needed. */
    @Column(name = "builtin", nullable = false)
    private boolean builtin;

    @Column(name = "last_heartbeat_at")
    private OffsetDateTime lastHeartbeatAt;

    /** What the gateway program says it is (version, operating system) on its heartbeat; null for an older one. */
    @Column(name = "gateway_version")
    private String gatewayVersion;

    @Column(name = "gateway_os")
    private String gatewayOs;

    @Column(name = "created_by", updatable = false, nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

}
