package com.oak.dms.scanning.helper;

import com.oak.dms.scanning.dto.IngestionTicketResponse;
import com.oak.dms.scanning.entity.ScanResult;
import com.oak.dms.scanning.enums.ScanResultStatus;
import com.oak.dms.scanning.exception.PromotionRefusedException;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * {@link ScanResult} -> {@link IngestionTicketResponse}, including the
 * uploader-facing message. Hand-written rather than MapStruct: the message
 * and {@code retrying} flag are derived, and the document id comes from the
 * promoted version, not a column on this row.
 */
@Component
public class IngestionTicketMapper {

    /** A pending upload older than this is no longer "being scanned": something is holding it (QA-015). */
    static final java.time.Duration STALLED_AFTER = java.time.Duration.ofMinutes(5);

    public IngestionTicketResponse toTicket(ScanResult row, UUID documentId) {
        return toTicket(row, documentId, java.time.OffsetDateTime.now());
    }

    IngestionTicketResponse toTicket(ScanResult row, UUID documentId, java.time.OffsetDateTime now) {
        boolean stalled = row.getStatus() == ScanResultStatus.pending && row.getCreatedAt() != null
                && row.getCreatedAt().plus(STALLED_AFTER).isBefore(now);
        boolean retrying = row.getStatus() == ScanResultStatus.pending && (row.getAttemptCount() > 0 || stalled);
        boolean threat = row.getStatus() == ScanResultStatus.infected || row.getStatus() == ScanResultStatus.quarantined;
        return new IngestionTicketResponse(
                row.getScanResultId(),
                row.getStatus(),
                documentId,
                row.getDocumentVersionId(),
                row.getOriginalFilename(),
                row.getSizeBytes(),
                row.getFileHash(),
                threat ? row.getThreatName() : null,
                stalled ? STALLED_MESSAGE
                        : message(row.getStatus(), retrying, row.getThreatName(), row.getFailureReason()),
                retrying,
                row.getCreatedAt(),
                row.getCompletedAt());
    }

    /**
     * Said instead of "being scanned" once an upload has sat pending past {@link #STALLED_AFTER}: a storage or scan
     * outage, or a stuck row, used to look like normal progress forever (QA-015 / QA-020).
     */
    static final String STALLED_MESSAGE = "This upload is taking longer than expected and is being retried automatically. "
            + "If it does not complete, contact your administrator.";

    private static String message(ScanResultStatus status, boolean retrying, String threatName, String reason) {
        return switch (status) {
            case pending -> retrying
                    ? "The scan service is temporarily unavailable. Your file is held and will be scanned automatically."
                    : "Your file is being scanned for malware.";
            case clean -> "The file passed the malware scan and has been added.";
            case released_override -> "The file was released from quarantine by an administrator.";
            case infected, quarantined -> "A threat was detected" + (threatName != null ? " (" + threatName + ")" : "")
                    + ". The file was blocked and quarantined.";
            // clamd stopped part-way (AlertExceedsMax) - an archive nested too deep or holding too much.
            case unscannable -> reason != null && reason.startsWith("Heuristics.Limits.Exceeded")
                    ? "This archive is nested too deeply or holds too much for the virus scanner to check in full, "
                    + "so it was not accepted. Unpack the archives inside it, or split it, and upload again."
                    : "Password-protected or encrypted files can't be scanned and are not accepted. "
                    + "Remove the protection and upload the file again.";
            // Scanned clean, but the document stopped accepting a new version meanwhile (PromotionRefusedException).
            case failed -> PromotionRefusedException.userMessage(reason)
                    .map(why -> "The file passed the malware scan but was not added: " + why)
                    .orElse("The file could not be scanned and was not added. Please try uploading it again later.");
        };
    }
}
