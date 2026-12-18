package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** An interactive scan job started from the web UI (scan_jobs, V147). */
@Entity
@Table(name = "scan_jobs")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ScanJob {

    @Id
    @Column(name = "job_id", updatable = false, nullable = false)
    private UUID jobId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "scanner_id", updatable = false, nullable = false)
    private UUID scannerId;

    @Column(name = "requester_id", updatable = false, nullable = false)
    private UUID requesterId;

    @Column(name = "folder_id", updatable = false, nullable = false)
    private UUID folderId;

    @Column(name = "document_type_id", updatable = false, nullable = false)
    private UUID documentTypeId;

    @Column(name = "title", nullable = false)
    private String title;

    @Column(name = "settings", nullable = false)
    private String settings;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;

    @Column(name = "lease_token_hash")
    private String leaseTokenHash;

    @Column(name = "lease_expires_at")
    private OffsetDateTime leaseExpiresAt;

    /** Pages the gateway holds so far in a multi-page job (V155). */
    @Column(name = "page_count", nullable = false)
    private int pageCount;

    /** What the person chose while the job awaits its next page: next or finish; collected by the gateway's next report. */
    @Column(name = "pending_command")
    private String pendingCommand;

    @Column(name = "scan_result_id")
    private UUID scanResultId;

    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "error_code")
    private String errorCode;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    public static final String QUEUED = "queued";
    public static final String CLAIMED = "claimed";
    public static final String SCANNING = "scanning";
    /** Multi-page: a page is in, the gateway waits for the person to put the next one on the glass or finish. */
    public static final String AWAITING = "awaiting";
    public static final String UPLOADING = "uploading";
    public static final String COMPLETED = "completed";
    public static final String FAILED = "failed";
    public static final String CANCELLED = "cancelled";
    public static final String EXPIRED = "expired";

    /** Claimed, scanning, awaiting the next page or uploading: the device is in use. */
    public boolean isActive() {
        return CLAIMED.equals(status) || SCANNING.equals(status) || AWAITING.equals(status) || UPLOADING.equals(status);
    }

    public boolean isTerminal() {
        return COMPLETED.equals(status) || FAILED.equals(status) || CANCELLED.equals(status) || EXPIRED.equals(status);
    }
}
