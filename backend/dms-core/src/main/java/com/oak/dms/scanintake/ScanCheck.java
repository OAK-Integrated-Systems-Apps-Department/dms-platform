package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A connection check or test scan a gateway runs for one scanner (scan_checks, V153). Never produces a document. */
@Entity
@Table(name = "scan_checks")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanCheck {

    public static final String CONNECTION = "connection";
    public static final String TEST_SCAN = "test_scan";
    public static final String PENDING = "pending";
    public static final String RUNNING = "running";
    public static final String PASSED = "passed";
    public static final String FAILED = "failed";
    public static final String GATEWAY_OFFLINE = "GATEWAY_OFFLINE";

    @Id
    @Column(name = "check_id", updatable = false, nullable = false)
    private UUID checkId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "scanner_id", updatable = false, nullable = false)
    private UUID scannerId;

    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "kind", updatable = false, nullable = false)
    private String kind;

    @Column(name = "state", nullable = false)
    private String state;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "message")
    private String message;

    @Column(name = "requested_by", updatable = false, nullable = false)
    private UUID requestedBy;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "claimed_at")
    private OffsetDateTime claimedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;
}
