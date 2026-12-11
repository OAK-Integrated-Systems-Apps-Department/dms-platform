package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A network range a platform administrator approved this organisation to scan directly from the server (V153). */
@Entity
@Table(name = "scan_direct_ranges")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanDirectRange {

    @Id
    @Column(name = "range_id", updatable = false, nullable = false)
    private UUID rangeId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "site_label")
    private String siteLabel;

    @Column(name = "cidr", nullable = false)
    private String cidr;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;
}
