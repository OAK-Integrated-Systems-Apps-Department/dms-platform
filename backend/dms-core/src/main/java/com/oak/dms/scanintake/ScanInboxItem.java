package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** One received PDF waiting for someone to choose its folder, type and title (scan_inbox_items, V150). */
@Entity
@Table(name = "scan_inbox_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanInboxItem {

    public static final String PENDING = "pending";
    public static final String FILING = "filing";
    public static final String FILED = "filed";
    public static final String DISCARDED = "discarded";
    public static final String REJECTED = "rejected";

    @Id
    @Column(name = "item_id", updatable = false, nullable = false)
    private UUID itemId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "source_id")
    private UUID sourceId;

    @Column(name = "source_label", nullable = false)
    private String sourceLabel;

    @Column(name = "submission_id")
    private UUID submissionId;

    @Column(name = "original_filename", nullable = false)
    private String originalFilename;

    @Column(name = "suggested_title", nullable = false)
    private String suggestedTitle;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "checksum_sha256", nullable = false)
    private String checksumSha256;

    @Column(name = "storage_location_id", nullable = false)
    private UUID storageLocationId;

    @Column(name = "object_key", nullable = false)
    private String objectKey;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "claimed_at")
    private OffsetDateTime claimedAt;

    @Column(name = "received_at", updatable = false, nullable = false)
    private OffsetDateTime receivedAt;

    @Column(name = "resolved_at")
    private OffsetDateTime resolvedAt;

    @Column(name = "resolved_by")
    private UUID resolvedBy;

    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "message")
    private String message;
}
