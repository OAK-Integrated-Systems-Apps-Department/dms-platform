package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A physical scanner a gateway can drive (scanners, V147). */
@Entity
@Table(name = "scanners")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Scanner {

    @Id
    @Column(name = "scanner_id", updatable = false, nullable = false)
    private UUID scannerId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "gateway_id", nullable = false)
    private UUID gatewayId;

    @Column(name = "label", nullable = false)
    private String label;

    @Column(name = "adapter_type", nullable = false)
    private String adapterType;

    @Column(name = "device_key", nullable = false)
    private String deviceKey;

    @Column(name = "device_ref", nullable = false)
    private String deviceRef;

    @Column(name = "capabilities", nullable = false)
    private String capabilities;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    /** Added by hand in the admin screen rather than reported by a gateway. */
    @Column(name = "manual", nullable = false)
    private boolean manual;

    @Column(name = "last_seen_at")
    private OffsetDateTime lastSeenAt;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

}
