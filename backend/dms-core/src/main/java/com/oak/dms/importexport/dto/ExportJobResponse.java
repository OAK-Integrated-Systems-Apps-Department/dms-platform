package com.oak.dms.importexport.dto;

import com.oak.dms.importexport.entity.ExportJob;
import com.oak.dms.importexport.enums.ExportJobStatus;
import com.oak.dms.importexport.enums.ExportType;
import com.oak.dms.importexport.enums.TemplateFormat;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One row of "My exports". Never carries file_object_key or the storage
 * location: the file is only ever fetched through
 * {@code GET /api/v1/export-jobs/{id}/download}, and the client only needs
 * to know whether it can be.
 */
public record ExportJobResponse(
        UUID exportJobId,
        ExportType exportType,
        ExportJobStatus status,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime expiresAt,
        boolean downloadAvailable,
        TemplateFormat metadataFormat,
        int documentCount,
        Long fileSizeBytes,
        String failureReason,
        OffsetDateTime completedAt,
        /** How many different documents were chosen, for an export of chosen documents; null for a folder or date-range export. */
        Integer requestedCount,
        /**
         * Chosen documents that are not in the export: the ones the requester cannot open and the ones that do not exist
         * are not told apart, so this reveals nothing about any particular id. 0 when everything chosen was included.
         */
        int unavailableCount
) {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** The number of distinct ids in the stored request, or null when the export was not by ids. */
    static Integer requestedCountOf(String requestParams) {
        try {
            com.fasterxml.jackson.databind.JsonNode ids = JSON.readTree(requestParams == null ? "{}" : requestParams)
                    .path("documentIds");
            if (!ids.isArray() || ids.isEmpty()) {
                return null;
            }
            java.util.Set<String> distinct = new java.util.HashSet<>();
            ids.forEach(n -> distinct.add(n.asText()));
            return distinct.size();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    public static ExportJobResponse from(ExportJob job) {
        Integer requested = requestedCountOf(job.getRequestParams());
        boolean available = job.getStatus() == ExportJobStatus.completed && job.getFileObjectKey() != null
                && (job.getExpiresAt() == null || job.getExpiresAt().isAfter(OffsetDateTime.now()));
        return new ExportJobResponse(
                job.getExportJobId(),
                job.getExportType(),
                job.getStatus(),
                job.getCreatedAt(),
                job.getUpdatedAt(),
                job.getExpiresAt(),
                available,
                job.getMetadataFormat(),
                job.getDocumentCount(),
                job.getFileSizeBytes(),
                job.getFailureReason(),
                job.getCompletedAt(),
                requested,
                requested == null ? 0 : Math.max(0, requested - job.getDocumentCount()));
    }
}
