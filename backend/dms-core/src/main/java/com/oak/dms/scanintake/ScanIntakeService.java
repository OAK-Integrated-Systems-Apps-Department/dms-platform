package com.oak.dms.scanintake;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.document.DocumentService;
import com.oak.dms.scanintake.ScanDtos.SubmissionResult;
import com.oak.dms.scanning.dto.IngestionTicketResponse;
import com.oak.dms.scanning.enums.ScanResultStatus;
import com.oak.dms.scanning.service.IngestionGate;
import com.oak.dms.security.auth.JobIdentity;
import com.oak.dms.security.auth.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Takes a finished PDF from a gateway and hands it to the existing ingestion gate (validation, antivirus, storage, audit,
 * OCR) - this service never creates a document itself.
 * <p>
 * <b>Idempotency.</b> Every submission carries a stable key chosen by the gateway and kept across retries and restarts.
 * The first request reserves a ledger row (unique per gateway + scope + key) bound to the content's SHA-256; a replay with
 * the same content returns the original result, a replay with different content is refused (409), and a replay that
 * arrives while the first is still running is told to wait (409). An interrupted submission with no ingestion ticket yet
 * is taken over after {@link #STUCK_AFTER}; one WITH a ticket is reconciled against that ticket - it is never ingested a
 * second time. Success is reported only once the gate has durably accepted the file.
 * <p>
 * <b>Partial files.</b> The body is spooled to a temp file first and must match its declared length and SHA-256 and look
 * like a complete PDF; anything else is rejected before ingestion, so a half-written scan never reaches the folder.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanIntakeService {

    static final java.time.Duration STUCK_AFTER = java.time.Duration.ofMinutes(5);
    private static final HexFormat HEX = HexFormat.of();

    private final ScanJobService jobs;
    private final ScanJobRepository jobRepository;
    private final IntakeSourceRepository sources;
    private final IntakeSubmissionRepository submissions;
    private final JobIdentity jobIdentity;
    private final DocumentService documents;
    private final IngestionGate ingestionGate;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ScanInboxService inbox;

    @Value("${dms.scanintake.max-pdf-bytes:209715200}")
    private long maxPdfBytes;

    // ---- the two entry points ------------------------------------------------------------------------------------

    /** The finished PDF of an interactive job. The lease, the job's owner and the owner's folder access are re-checked now. */
    public SubmissionResult submitJob(ScanGateway gateway, UUID jobId, String leaseToken, String submissionKey,
                                      String declaredSha256, String filename, long length, InputStream body) {
        String scope = "job:" + jobId;
        // The response to an accepted upload can be lost, and by then the job is finished and its lease gone: a retry of a
        // submission this gateway already made must get the original result, not "job not active". Only the gateway's own
        // job, found by its own key, takes this path; a first attempt still needs a live lease.
        boolean retry = submissionKey != null && tx.execute(s -> jobRepository.findByJobIdAndTenantId(jobId, gateway.getTenantId())
                .filter(j -> j.getGatewayId().equals(gateway.getGatewayId())).isPresent()
                && submissions.findByGatewayIdAndScopeKeyAndSubmissionKey(gateway.getGatewayId(), scope, submissionKey).isPresent());
        ScanJob job = retry
                ? tx.execute(s -> jobRepository.findByJobIdAndTenantId(jobId, gateway.getTenantId()).orElseThrow())
                : tx.execute(s -> jobs.leased(gateway, jobId, leaseToken));
        Spool spool = spool(body, length, declaredSha256);
        try {
            if (!retry) {
                tx.executeWithoutResult(s -> {
                    ScanJob j = jobRepository.lockByJobIdAndTenantId(jobId, gateway.getTenantId()).orElseThrow();
                    j.setStatus(ScanJob.UPLOADING);
                    jobs.renew(j);
                    jobRepository.save(j);
                });
            }
            SubmissionResult result = ingest(gateway, scope, submissionKey, spool, filename, job.getRequesterId(),
                    job.getFolderId(), job.getDocumentTypeId(), job.getTitle(), false, null);
            settleJob(gateway, jobId, result);
            return result;
        } catch (RuntimeException e) {
            failJob(gateway, jobId, e);
            throw e;
        } finally {
            spool.delete();
        }
    }

    /** A PDF found in a watched folder: filed in the source's folder, as the source's configured user. */
    public SubmissionResult submitSource(ScanGateway gateway, UUID sourceId, String submissionKey, String declaredSha256,
                                         String filename, long length, InputStream body) {
        IntakeSource source = sources.findBySourceIdAndTenantId(sourceId, gateway.getTenantId())
                .filter(s -> s.getGatewayId().equals(gateway.getGatewayId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Source"));
        if (!source.isEnabled()) {
            throw ScanIntakeException.conflict("SOURCE_DISABLED", "This source is switched off.");
        }
        Spool spool = spool(body, length, declaredSha256);
        try {
            return ingest(gateway, "source:" + sourceId, submissionKey, spool, filename, source.getRunAsUserId(),
                    source.getDestinationFolderId(), source.getDocumentTypeId(), titleFor(source, filename),
                    source.isOpenToFolder(), source);
        } finally {
            spool.delete();
        }
    }

    // ---- the shared path -----------------------------------------------------------------------------------------

    private SubmissionResult ingest(ScanGateway gateway, String scope, String key, Spool spool, String filename, UUID actAs,
                                    UUID folderId, UUID documentTypeId, String title, boolean openToFolder,
                                    IntakeSource source) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw ScanIntakeException.badRequest("SUBMISSION_KEY_REQUIRED", "X-Submission-Id is required (at most 100 characters).");
        }
        Reservation reservation = reserve(gateway, scope, key, spool.sha256(), filename, openToFolder);
        if (reservation.replayOf() != null) {
            return reconcile(reservation.replayOf(), gateway.getTenantId(), actAs);
        }
        IntakeSubmission row = reservation.row();
        if (!jobIdentity.bind(gateway.getTenantId(), actAs)) {
            return reject(row, "The user this intake acts as is no longer active in the organisation.");
        }
        try (InputStream in = Files.newInputStream(spool.path())) {
            if (source != null && folderId == null && documentTypeId == null) {
                return recordInbox(row, gateway, scope, source, safeName(filename), title, spool, in);
            }
            IngestionTicketResponse ticket = documents.uploadDocument(documentTypeId, title, safeName(filename), spool.length(),
                    in, folderId);
            return record(row, ticket, gateway, scope, folderId);
        } catch (IOException e) {
            throw new ScanIntakeException(HttpStatus.INTERNAL_SERVER_ERROR, "SPOOL_READ_FAILED", "Could not read the received file.");
        } catch (com.oak.dms.common.exception.ApiException refused) {
            // Folder access, document type, size limits ...: a definite no. Recorded, so a retry gets the same answer.
            reject(row, refused.getMessage());
            throw refused;
        } catch (RuntimeException transientFailure) {
            // Storage or the scan engine briefly unavailable: not a verdict on the file. Let the gateway's retry take the
            // row over at once instead of waiting out STUCK_AFTER.
            tx.executeWithoutResult(s -> submissions.findById(row.getSubmissionId()).ifPresent(r -> {
                r.setUpdatedAt(OffsetDateTime.now().minus(STUCK_AFTER).minusSeconds(1));
                submissions.save(r);
            }));
            throw transientFailure;
        } finally {
            TenantContext.clear();
        }
    }

    /** A source with no folder or type: the file waits in the scan inbox, and the submission is done once it is kept. */
    private SubmissionResult recordInbox(IntakeSubmission row, ScanGateway gateway, String scope, IntakeSource source,
                                         String filename, String title, Spool spool, InputStream in) {
        ScanInboxItem item = inbox.store(gateway.getTenantId(), gateway.getGatewayId(), source, row.getSubmissionId(),
                filename, title, spool.length(), spool.sha256(), in);
        IntakeSubmission saved = tx.execute(s -> {
            IntakeSubmission r = submissions.findById(row.getSubmissionId()).orElseThrow();
            r.setState(IntakeSubmission.ACCEPTED);
            r.setUpdatedAt(OffsetDateTime.now());
            return submissions.save(r);
        });
        audit.event(AuditActionCatalog.SCAN_INTAKE_RECEIVED).objectType(AuditObjectTypes.SCAN_GATEWAY)
                .objectId(gateway.getGatewayId()).resourceName(gateway.getLabel()).outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("gateway", gateway.getLabel(), "scope", scope, "inboxItemId", item.getItemId().toString(),
                        "state", saved.getState())).log();
        return toResult(saved, false);
    }

    private record Reservation(IntakeSubmission row, IntakeSubmission replayOf) {
    }

    /** Reserves the ledger row, or finds the one a first attempt left. See the class comment for the rules. */
    private Reservation reserve(ScanGateway gateway, String scope, String key, String sha, String filename, boolean open) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Reservation found = tx.execute(s -> {
                Optional<IntakeSubmission> existing = submissions.lockByKey(gateway.getGatewayId(), scope, key);
                if (existing.isEmpty()) {
                    return null;
                }
                IntakeSubmission row = existing.get();
                if (!row.getChecksumSha256().equals(sha)) {
                    throw ScanIntakeException.conflict("SUBMISSION_CONFLICT",
                            "That submission id was already used for different content.");
                }
                if (!IntakeSubmission.RECEIVED.equals(row.getState()) || row.getScanResultId() != null) {
                    return new Reservation(null, row); // finished, or ticketed: never ingest it again
                }
                if (row.getUpdatedAt().isAfter(OffsetDateTime.now().minus(STUCK_AFTER))) {
                    throw ScanIntakeException.conflict("SUBMISSION_IN_PROGRESS", "This submission is still being processed. Retry shortly.");
                }
                row.setUpdatedAt(OffsetDateTime.now()); // an earlier attempt died before a ticket existed: take it over
                return new Reservation(submissions.save(row), null);
            });
            if (found != null) {
                return found;
            }
            try {
                OffsetDateTime now = OffsetDateTime.now();
                IntakeSubmission fresh = tx.execute(s -> submissions.saveAndFlush(IntakeSubmission.builder()
                        .submissionId(UUID.randomUUID()).tenantId(gateway.getTenantId()).gatewayId(gateway.getGatewayId())
                        .scopeKey(scope).submissionKey(key).checksumSha256(sha).originalFilename(safeName(filename))
                        .state(IntakeSubmission.RECEIVED).openToFolder(open).createdAt(now).updatedAt(now).build()));
                return new Reservation(fresh, null);
            } catch (DataIntegrityViolationException raced) {
                // two first attempts at once: the other one won the unique key - loop and read its row
            }
        }
        throw ScanIntakeException.conflict("SUBMISSION_IN_PROGRESS", "This submission is still being processed. Retry shortly.");
    }

    /** What to answer for a submission that already exists: its stored result, refreshed from its ticket if one is pending. */
    private SubmissionResult reconcile(IntakeSubmission stored, UUID tenantId, UUID actAs) {
        IntakeSubmission row = stored;
        if (IntakeSubmission.RECEIVED.equals(row.getState()) && row.getScanResultId() != null && jobIdentity.bind(tenantId, actAs)) {
            try {
                IngestionTicketResponse ticket = ingestionGate.getTicket(stored.getScanResultId());
                row = tx.execute(s -> apply(submissions.findById(stored.getSubmissionId()).orElseThrow(), ticket));
            } catch (RuntimeException e) {
                log.warn("Could not reconcile intake submission {}: {}", row.getSubmissionId(), e.getMessage());
            } finally {
                TenantContext.clear();
            }
        }
        return toResult(row, true);
    }

    private SubmissionResult record(IntakeSubmission row, IngestionTicketResponse ticket, ScanGateway gateway, String scope,
                                    UUID folderId) {
        IntakeSubmission saved = tx.execute(s -> apply(submissions.findById(row.getSubmissionId()).orElseThrow(), ticket));
        audit.event(AuditActionCatalog.SCAN_INTAKE_RECEIVED).objectType(AuditObjectTypes.SCAN_GATEWAY)
                .objectId(gateway.getGatewayId()).resourceName(gateway.getLabel()).outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("gateway", gateway.getLabel(), "scope", scope, "folderId", String.valueOf(folderId),
                        "state", saved.getState(), "documentId", String.valueOf(saved.getDocumentId()))).log();
        return toResult(saved, false);
    }

    /** Folds a ticket into the ledger row; a clean one finishes it (and opens the document to its folder if so configured). */
    IntakeSubmission apply(IntakeSubmission row, IngestionTicketResponse ticket) {
        row.setScanResultId(ticket.scanResultId());
        row.setUpdatedAt(OffsetDateTime.now());
        ScanResultStatus status = ticket.status();
        if (status == ScanResultStatus.clean || status == ScanResultStatus.released_override) {
            row.setState(IntakeSubmission.ACCEPTED);
            row.setDocumentId(ticket.documentId());
            if (row.isOpenToFolder() && ticket.documentId() != null) {
                openToFolder(row.getTenantId(), ticket.documentId());
            }
        } else if (status != ScanResultStatus.pending) {
            row.setState(IntakeSubmission.REJECTED);
            row.setErrorMessage(truncate(ticket.message() != null ? ticket.message() : "File " + status + "."));
        }
        return submissions.save(row);
    }

    /**
     * New uploads start private to whoever uploaded them. A folder-mapped source is a shared inbox - its documents belong
     * to the folder's audience, not to the user the gateway happens to act as - so once clean the document follows its
     * folder again and the placeholder access entry is dropped.
     */
    private void openToFolder(UUID tenantId, UUID documentId) {
        jdbc.update("delete from document_access where tenant_id = ? and document_id = ?", tenantId, documentId);
        jdbc.update("update documents set access_mode = 'inherit' where tenant_id = ? and document_id = ?", tenantId, documentId);
    }

    private SubmissionResult reject(IntakeSubmission row, String message) {
        IntakeSubmission saved = tx.execute(s -> {
            IntakeSubmission r = submissions.findById(row.getSubmissionId()).orElseThrow();
            r.setState(IntakeSubmission.REJECTED);
            r.setErrorMessage(truncate(message));
            r.setUpdatedAt(OffsetDateTime.now());
            return submissions.save(r);
        });
        return toResult(saved, false);
    }

    private void settleJob(ScanGateway gateway, UUID jobId, SubmissionResult result) {
        tx.executeWithoutResult(s -> {
            ScanJob job = jobRepository.lockByJobIdAndTenantId(jobId, gateway.getTenantId()).orElseThrow();
            if (job.isTerminal()) {
                return;
            }
            job.setScanResultId(result.scanResultId());
            job.setDocumentId(result.documentId());
            if (IntakeSubmission.ACCEPTED.equals(result.state())) {
                jobs.finish(job, ScanJob.COMPLETED, null, null);
            } else if (IntakeSubmission.REJECTED.equals(result.state())) {
                jobs.finish(job, ScanJob.FAILED, "INGESTION_REJECTED", result.message());
            } else {
                jobs.renew(job); // pending antivirus verdict: stays 'uploading' and keeps its lease until the ticket settles
            }
            jobRepository.save(job);
        });
    }

    private void failJob(ScanGateway gateway, UUID jobId, RuntimeException cause) {
        // Only a definite refusal fails the job. A conflict means a duplicate request raced a live one, and anything that
        // is not an ApiException is a transient fault: the job stays 'uploading' under its lease and the gateway retries.
        if (!(cause instanceof com.oak.dms.common.exception.ApiException api) || api.getStatus() == HttpStatus.CONFLICT
                || api.getStatus() == HttpStatus.UNAUTHORIZED) {
            return;
        }
        try {
            tx.executeWithoutResult(s -> jobRepository.lockByJobIdAndTenantId(jobId, gateway.getTenantId()).ifPresent(job -> {
                if (!job.isTerminal()) {
                    jobs.finish(job, ScanJob.FAILED, "UPLOAD_REFUSED", cause.getMessage());
                    jobRepository.save(job);
                }
            }));
        } catch (RuntimeException e) {
            log.warn("Could not mark scan job {} failed: {}", jobId, e.getMessage());
        }
    }

    // ---- pending antivirus verdicts ------------------------------------------------------------------------------

    /** How long a ticket may stay pending before the job is given up on. */
    private static final java.time.Duration PENDING_LIMIT = java.time.Duration.ofHours(1);

    /**
     * Settles what was accepted while the antivirus verdict was still pending: interactive jobs still 'uploading' with a
     * ticket, and source submissions awaiting their ticket (which also opens the document to its folder once clean).
     */
    public void reconcilePending() {
        for (ScanJob job : jobRepository.findTop100ByStatusAndScanResultIdIsNotNull(ScanJob.UPLOADING)) {
            if (!jobIdentity.bind(job.getTenantId(), job.getRequesterId())) {
                tx.executeWithoutResult(s -> fail(job.getJobId(), job.getTenantId(), "The requesting user is no longer active."));
                continue;
            }
            try {
                IngestionTicketResponse ticket = ingestionGate.getTicket(job.getScanResultId());
                tx.executeWithoutResult(s -> settle(job.getJobId(), job.getTenantId(), ticket));
            } catch (RuntimeException e) {
                log.warn("Could not reconcile scan job {}: {}", job.getJobId(), e.getMessage());
            } finally {
                TenantContext.clear();
            }
        }
        for (IntakeSubmission row : submissions.findTop100ByStateAndOpenToFolderTrueAndScanResultIdIsNotNull(IntakeSubmission.RECEIVED)) {
            UUID runAs = row.getScopeKey().startsWith("source:")
                    ? sources.findById(UUID.fromString(row.getScopeKey().substring(7))).map(IntakeSource::getRunAsUserId).orElse(null)
                    : null;
            if (runAs == null || !jobIdentity.bind(row.getTenantId(), runAs)) {
                continue;
            }
            try {
                IngestionTicketResponse ticket = ingestionGate.getTicket(row.getScanResultId());
                tx.executeWithoutResult(s -> apply(submissions.findById(row.getSubmissionId()).orElseThrow(), ticket));
            } catch (RuntimeException e) {
                log.warn("Could not reconcile intake submission {}: {}", row.getSubmissionId(), e.getMessage());
            } finally {
                TenantContext.clear();
            }
        }
    }

    private void settle(UUID jobId, UUID tenantId, IngestionTicketResponse ticket) {
        ScanJob job = jobRepository.lockByJobIdAndTenantId(jobId, tenantId).orElseThrow();
        if (job.isTerminal()) {
            return;
        }
        if (ticket.status() == ScanResultStatus.clean || ticket.status() == ScanResultStatus.released_override) {
            job.setDocumentId(ticket.documentId());
            jobs.finish(job, ScanJob.COMPLETED, null, null);
        } else if (ticket.status() == ScanResultStatus.pending) {
            if (job.getUpdatedAt().isBefore(OffsetDateTime.now().minus(PENDING_LIMIT))) {
                jobs.finish(job, ScanJob.FAILED, "SCAN_TIMEOUT", "The virus check did not finish in time.");
            } else {
                return;
            }
        } else {
            jobs.finish(job, ScanJob.FAILED, "INGESTION_REJECTED", ticket.message());
        }
        jobRepository.save(job);
    }

    private void fail(UUID jobId, UUID tenantId, String message) {
        jobRepository.lockByJobIdAndTenantId(jobId, tenantId).ifPresent(job -> {
            if (!job.isTerminal()) {
                jobs.finish(job, ScanJob.FAILED, "REQUESTER_INACTIVE", message);
                jobRepository.save(job);
            }
        });
    }

    // ---- spooling and checks -------------------------------------------------------------------------------------

    record Spool(Path path, long length, String sha256) {
        void delete() {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // a temp file; the OS temp cleaner gets it
            }
        }
    }

    /** Streams the body to a temp file, checking length, checksum and that it is a complete PDF. */
    Spool spool(InputStream body, long declaredLength, String declaredSha256) {
        if (declaredLength <= 0) {
            throw ScanIntakeException.badRequest("CONTENT_LENGTH_REQUIRED", "Content-Length is required and must be positive.");
        }
        if (declaredLength > maxPdfBytes) {
            throw new ScanIntakeException(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "The PDF is larger than the limit.");
        }
        if (declaredSha256 == null || !declaredSha256.matches("(?i)[0-9a-f]{64}")) {
            throw ScanIntakeException.badRequest("CHECKSUM_REQUIRED", "X-Content-SHA256 (hex) is required.");
        }
        Path file = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            file = Files.createTempFile("dms-scan-", ".pdf");
            long written;
            try (DigestInputStream in = new DigestInputStream(body, digest)) {
                written = Files.copy(in, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            String actual = HEX.formatHex(digest.digest());
            if (written != declaredLength) {
                throw ScanIntakeException.badRequest("INCOMPLETE_UPLOAD", "Received " + written + " of " + declaredLength + " bytes.");
            }
            if (!actual.equalsIgnoreCase(declaredSha256)) {
                throw ScanIntakeException.badRequest("CHECKSUM_MISMATCH", "The file does not match its declared checksum.");
            }
            requireCompletePdf(file, written);
            return new Spool(file, written, actual);
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            deleteQuietly(file);
            throw new ScanIntakeException(HttpStatus.BAD_REQUEST, "UPLOAD_READ_FAILED", "The upload was interrupted.");
        } catch (RuntimeException e) {
            deleteQuietly(file);
            throw e;
        }
    }

    /** A PDF starts with %PDF- and ends (within its last KB) with %%EOF; anything else is a partial or foreign file. */
    static void requireCompletePdf(Path file, long length) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            byte[] head = new byte[5];
            f.readFully(head);
            long tailStart = Math.max(0, length - 1024);
            f.seek(tailStart);
            byte[] tail = new byte[(int) (length - tailStart)];
            f.readFully(tail);
            if (!"%PDF-".equals(new String(head, StandardCharsets.ISO_8859_1))
                    || !new String(tail, StandardCharsets.ISO_8859_1).contains("%%EOF")) {
                throw ScanIntakeException.badRequest("NOT_A_COMPLETE_PDF", "The file is not a complete PDF.");
            }
        } catch (java.io.EOFException e) {
            throw ScanIntakeException.badRequest("NOT_A_COMPLETE_PDF", "The file is not a complete PDF.");
        }
    }

    private static void deleteQuietly(Path file) {
        if (file != null) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // temp file
            }
        }
    }

    // ---- small things --------------------------------------------------------------------------------------------

    static String titleFor(IntakeSource source, String filename) {
        String base = safeName(filename);
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String title = source.getTitleTemplate().replace("{filename}", stem).replace("{date}", LocalDate.now().toString())
                .replace("{source}", source.getLabel()).strip();
        return title.isEmpty() ? stem : title.length() > 300 ? title.substring(0, 300) : title;
    }

    static String safeName(String filename) {
        String name = filename == null ? "scan.pdf" : filename.replaceAll("[\\\\/\\r\\n\\u0000]", "_").strip();
        if (name.isEmpty()) {
            name = "scan.pdf";
        }
        return name.toLowerCase().endsWith(".pdf") ? name : name + ".pdf";
    }

    private static SubmissionResult toResult(IntakeSubmission row, boolean replay) {
        return new SubmissionResult(row.getSubmissionId(), row.getState(), row.getScanResultId(), row.getDocumentId(),
                row.getErrorMessage(), replay);
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
