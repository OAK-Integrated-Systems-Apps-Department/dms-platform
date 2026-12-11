package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** One idempotent submission from a gateway (intake_submissions, V147). */
@Entity
@Table(name = "intake_submissions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IntakeSubmission {

    @Id
    @Column(name = "submission_id", updatable = false, nullable = false)
    private UUID submissionId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "scope_key", updatable = false, nullable = false)
    private String scopeKey;

    @Column(name = "submission_key", updatable = false, nullable = false)
    private String submissionKey;

    @Column(name = "checksum_sha256", updatable = false, nullable = false)
    private String checksumSha256;

    @Column(name = "original_filename")
    private String originalFilename;

    @Column(name = "state", nullable = false)
    private String state;

    @Column(name = "scan_result_id")
    private UUID scanResultId;

    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "open_to_folder", nullable = false)
    private boolean openToFolder;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    public static final String RECEIVED = "received";
    public static final String ACCEPTED = "accepted";
    public static final String REJECTED = "rejected";
}
