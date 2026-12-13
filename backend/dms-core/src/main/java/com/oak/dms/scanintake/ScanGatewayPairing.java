package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A one-time code that lets a gateway app collect its key (scan_gateway_pairings, V152). */
@Entity
@Table(name = "scan_gateway_pairings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanGatewayPairing {

    @Id
    @Column(name = "pairing_id", updatable = false, nullable = false)
    private UUID pairingId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "code_hash", updatable = false, nullable = false)
    private String codeHash;

    @Column(name = "label")
    private String label;

    @Column(name = "created_by", updatable = false, nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "expires_at", updatable = false, nullable = false)
    private OffsetDateTime expiresAt;

    @Column(name = "used_at")
    private OffsetDateTime usedAt;

    @Column(name = "gateway_id")
    private UUID gatewayId;
}
