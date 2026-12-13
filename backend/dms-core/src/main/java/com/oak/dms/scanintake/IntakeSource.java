package com.oak.dms.scanintake;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A watched folder on a gateway, mapped to one DMS folder (intake_sources, V147). */
@Entity
@Table(name = "intake_sources")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class IntakeSource {

    @Id
    @Column(name = "source_id", updatable = false, nullable = false)
    private UUID sourceId;

    @Column(name = "tenant_id", updatable = false, nullable = false)
    private UUID tenantId;

    @Column(name = "gateway_id", updatable = false, nullable = false)
    private UUID gatewayId;

    @Column(name = "label", nullable = false)
    private String label;

    @Column(name = "source_type", nullable = false)
    private String sourceType;

    /** Null together with the document type: the source sends its files to the scan inbox. */
    @Column(name = "destination_folder_id")
    private UUID destinationFolderId;

    @Column(name = "document_type_id")
    private UUID documentTypeId;

    @Column(name = "title_template", nullable = false)
    private String titleTemplate;

    @Column(name = "open_to_folder", nullable = false)
    private boolean openToFolder;

    @Column(name = "run_as_user_id", nullable = false)
    private UUID runAsUserId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "created_by", updatable = false, nullable = false)
    private UUID createdBy;

    @Column(name = "created_at", updatable = false, nullable = false)
    private OffsetDateTime createdAt;

}
