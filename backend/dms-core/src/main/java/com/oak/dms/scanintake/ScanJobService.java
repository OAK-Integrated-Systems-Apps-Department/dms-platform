package com.oak.dms.scanintake;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.folder.FolderService;
import com.oak.dms.metadata.repository.DocumentTypeRepository;
import com.oak.dms.scanintake.ScanDtos.*;
import com.oak.dms.security.auth.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Interactive scan jobs: what the browser asks for, and the lease the gateway works under.
 * <p>
 * queued -> claimed -> scanning -> uploading -> completed | failed, plus cancelled and expired. A gateway claims a job
 * atomically ({@code FOR UPDATE SKIP LOCKED}) and gets a time-limited lease it must keep renewing; a lease that lapses
 * mid-scan is NOT handed to another worker (the feeder may already have moved the pages) - the job is marked expired and
 * the user retries. One physical scanner runs one job at a time, enforced by a partial unique index.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanJobService {

    static final Duration LEASE = Duration.ofMinutes(2);
    /** A queued job nobody picked up for this long is expired, so the UI does not wait forever for an absent gateway. */
    static final Duration QUEUE_TIMEOUT = Duration.ofMinutes(30);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };
    private static final Set<String> REPORTABLE = Set.of(ScanJob.SCANNING, ScanJob.AWAITING, ScanJob.FAILED, ScanJob.CANCELLED);
    /** Pages one multi-page document may hold - a runaway job must not fill the gateway's disk. */
    static final int MAX_PAGES = 200;

    private final ScanJobRepository jobs;
    private final ScannerRepository scanners;
    private final ScanGatewayRepository gateways;
    private final IntakeSourceRepository sources;
    private final FolderService folderService;
    private final DocumentTypeRepository documentTypes;
    private final ScanAdminService admin;
    private final DirectRangePolicy directRanges;
    private final ScanCheckRepository checks;
    private final AuditService audit;
    private final ObjectMapper json;

    // ---- the browser ---------------------------------------------------------------------------------------------

    /** Scanners the caller may scan to this folder from: they can upload there, and the scanner's gateway is online. */
    @Transactional(readOnly = true)
    public List<ScannerResponse> devicesFor(UUID folderId) {
        folderService.requireEditable(folderId);
        UUID tenantId = TenantContext.getTenantId();
        Map<UUID, ScanGateway> byId = new HashMap<>();
        gateways.findByTenantIdOrderByLabelAsc(tenantId).forEach(g -> byId.put(g.getGatewayId(), g));
        return scanners.findByTenantIdOrderByLabelAsc(tenantId).stream()
                .filter(Scanner::isEnabled)
                .map(s -> admin.toResponse(s, byId.get(s.getGatewayId())))
                .filter(ScannerResponse::online)
                .toList();
    }

    @Transactional
    public JobResponse create(CreateJobRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        UUID userId = TenantContext.getUserId();
        folderService.requireEditable(request.folderId());
        Scanner scanner = scanners.findByScannerIdAndTenantId(request.scannerId(), tenantId)
                .filter(Scanner::isEnabled).orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        ScanGateway gateway = gateways.findById(scanner.getGatewayId()).orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        if (!ScanAdminService.isOnline(gateway)) {
            throw ScanIntakeException.conflict("SCANNER_OFFLINE", "The office gateway for this scanner is not connected right now.");
        }
        if (gateway.isBuiltin()) {
            directRanges.require(tenantId, ScanAdminService.addressOf(scanner)); // a range revoked since it was added blocks scanning
        }
        if (checks.existsByScannerIdAndState(scanner.getScannerId(), ScanCheck.RUNNING)) {
            throw ScanIntakeException.conflict("SCANNER_BUSY", "A test is running on this scanner. Try again in a moment.");
        }
        documentTypes.findByDocumentTypeIdAndTenantIdAndDeletedFalse(request.documentTypeId(), tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Document type"));
        Map<String, Object> settings = validated(request.settings(), admin.capabilities(scanner));
        OffsetDateTime now = OffsetDateTime.now();
        ScanJob job = jobs.save(ScanJob.builder().jobId(UUID.randomUUID()).tenantId(tenantId).gatewayId(gateway.getGatewayId())
                .scannerId(scanner.getScannerId()).requesterId(userId).folderId(request.folderId())
                .documentTypeId(request.documentTypeId()).title(request.title().strip()).settings(write(settings))
                .status(ScanJob.QUEUED).cancelRequested(false).createdAt(now).updatedAt(now).build());
        audit.event(AuditActionCatalog.SCAN_JOB_CREATED).objectType(AuditObjectTypes.SCAN_JOB).objectId(job.getJobId())
                .resourceName(job.getTitle()).outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("scanner", scanner.getLabel(), "gateway", gateway.getLabel(),
                        "folderId", job.getFolderId().toString())).log();
        return toResponse(job);
    }

    @Transactional(readOnly = true)
    public JobResponse get(UUID jobId) {
        return toResponse(own(jobId));
    }

    @Transactional(readOnly = true)
    public List<JobResponse> recent() {
        return jobs.findTop50ByTenantIdAndRequesterIdOrderByCreatedAtDesc(TenantContext.getTenantId(), TenantContext.getUserId())
                .stream().map(this::toResponse).toList();
    }

    /** Queued: cancelled at once. Already on the scanner: the gateway is asked to stop (it sees the flag on its next report). */
    @Transactional
    public JobResponse cancel(UUID jobId) {
        ScanJob job = jobs.lockByJobIdAndTenantId(jobId, TenantContext.getTenantId())
                .filter(j -> j.getRequesterId().equals(TenantContext.getUserId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Scan job"));
        if (job.isTerminal()) {
            return toResponse(job);
        }
        if (ScanJob.QUEUED.equals(job.getStatus())) {
            finish(job, ScanJob.CANCELLED, null, "Cancelled.");
        } else {
            job.setCancelRequested(true);
            job.setUpdatedAt(OffsetDateTime.now());
        }
        return toResponse(jobs.save(job));
    }

    // ---- the gateway ---------------------------------------------------------------------------------------------

    /** Records what the gateway can currently see, and tells it which sources it has. Unknown devices are added. */
    @Transactional
    public HeartbeatResponse heartbeat(ScanGateway gateway, HeartbeatRequest request) {
        OffsetDateTime now = OffsetDateTime.now();
        if (!java.util.Objects.equals(gateway.getGatewayVersion(), blank(request.version()))
                || !java.util.Objects.equals(gateway.getGatewayOs(), blank(request.os()))) {
            gateway.setGatewayVersion(blank(request.version()));
            gateway.setGatewayOs(blank(request.os()));
            gateways.save(gateway);
        }
        for (HeartbeatScanner seen : request.scanners() == null ? List.<HeartbeatScanner>of() : request.scanners()) {
            if (!Set.of("escl", "wia", "twain", "sane").contains(seen.adapterType())) {
                throw ScanIntakeException.badRequest("ADAPTER_INVALID", "Unknown adapter type " + seen.adapterType() + ".");
            }
            Scanner scanner = scanners.findByTenantIdAndDeviceKey(gateway.getTenantId(), seen.deviceKey()).orElse(null);
            if (scanner != null && !scanner.getGatewayId().equals(gateway.getGatewayId())) {
                continue; // one physical device is owned by one gateway; the first to register it keeps it
            }
            if (scanner == null) {
                scanner = Scanner.builder().scannerId(UUID.randomUUID()).tenantId(gateway.getTenantId())
                        .gatewayId(gateway.getGatewayId()).deviceKey(seen.deviceKey()).enabled(true).createdAt(now).build();
            }
            if (!scanner.isManual()) { // a name someone chose by hand is not overwritten by what the gateway calls it
                scanner.setLabel(seen.label());
            }
            scanner.setAdapterType(seen.adapterType());
            scanner.setDeviceRef(seen.deviceRef());
            scanner.setCapabilities(write(seen.capabilities() == null ? Map.of() : seen.capabilities()));
            scanner.setLastSeenAt(now);
            scanners.save(scanner);
        }
        List<GatewaySource> mine = sources.findByGatewayIdOrderByLabelAsc(gateway.getGatewayId()).stream()
                .map(s -> new GatewaySource(s.getSourceId(), s.getLabel(), s.getSourceType(), s.isEnabled())).toList();
        return new HeartbeatResponse(gateway.getGatewayId(), mine);
    }

    /** Hands the gateway its next job with a fresh lease, or empty when nothing is waiting. */
    @Transactional
    public Optional<ClaimedJob> claim(ScanGateway gateway) {
        Optional<ScanJob> next = jobs.lockNextClaimable(gateway.getGatewayId(), gateway.getTenantId());
        if (next.isEmpty()) {
            return Optional.empty();
        }
        ScanJob job = next.get();
        Scanner scanner = scanners.findById(job.getScannerId()).orElseThrow();
        String token = newToken();
        OffsetDateTime now = OffsetDateTime.now();
        job.setStatus(ScanJob.CLAIMED);
        job.setLeaseTokenHash(GatewayCredentials.hash(token));
        job.setLeaseExpiresAt(now.plus(LEASE));
        job.setUpdatedAt(now);
        try {
            jobs.saveAndFlush(job);
        } catch (DataIntegrityViolationException busy) {
            return Optional.empty(); // the scanner became busy between the check and the write: the index said no
        }
        return Optional.of(new ClaimedJob(job.getJobId(), scanner.getScannerId(), scanner.getDeviceKey(), scanner.getDeviceRef(),
                scanner.getAdapterType(), read(job.getSettings()), token, job.getLeaseExpiresAt()));
    }

    /** Renews the lease, or reports scanning / failed / cancelled. The reply carries the user's cancel request. */
    @Transactional
    public JobStatusResponse report(ScanGateway gateway, UUID jobId, String leaseToken, JobStatusRequest request) {
        if (!REPORTABLE.contains(request.status())) {
            throw ScanIntakeException.badRequest("STATUS_INVALID", "A gateway can report scanning, failed or cancelled.");
        }
        ScanJob job = leased(gateway, jobId, leaseToken);
        if (ScanJob.FAILED.equals(request.status())) {
            finish(job, ScanJob.FAILED, request.errorCode(), request.errorMessage());
        } else if (ScanJob.CANCELLED.equals(request.status())) {
            finish(job, ScanJob.CANCELLED, null, "Cancelled.");
        } else if (ScanJob.AWAITING.equals(request.status())) {
            return awaiting(job, request);
        } else {
            // a late "scanning" renewal must not pull a job that is waiting for the next page out of its wait
            if (!ScanJob.AWAITING.equals(job.getStatus())) {
                job.setStatus(ScanJob.SCANNING);
            }
            renew(job);
        }
        jobs.save(job);
        return new JobStatusResponse(job.getStatus(), job.isCancelRequested(), job.getLeaseExpiresAt(), null);
    }

    /**
     * A multi-page job's wait: the gateway reports it holds {@code pages} pages and polls here. When the person has
     * answered, the answer is handed over exactly once and the job moves on - back to scanning for the next page, or
     * on to the upload of the finished document.
     */
    private JobStatusResponse awaiting(ScanJob job, JobStatusRequest request) {
        String command = job.getPendingCommand();
        if (request.pages() != null && request.pages() >= 0) {
            job.setPageCount(request.pages());
        }
        if (command != null) {
            job.setPendingCommand(null);
            job.setStatus(ScanJob.SCANNING);
        } else {
            job.setStatus(ScanJob.AWAITING);
        }
        renew(job);
        jobs.save(job);
        return new JobStatusResponse(job.getStatus(), job.isCancelRequested(), job.getLeaseExpiresAt(), command);
    }

    /** The person's answer to a multi-page job that is waiting: scan another page. */
    @Transactional
    public JobResponse requestNextPage(UUID jobId) {
        ScanJob job = awaitingJob(jobId);
        if (job.getPageCount() >= MAX_PAGES) {
            throw ScanIntakeException.conflict("TOO_MANY_PAGES", "A document can hold at most " + MAX_PAGES + " scanned pages. Finish it.");
        }
        job.setPendingCommand("next");
        job.setUpdatedAt(OffsetDateTime.now());
        return toResponse(jobs.save(job));
    }

    /** The person's answer to a multi-page job that is waiting: no more pages - make the document. */
    @Transactional
    public JobResponse requestFinish(UUID jobId) {
        ScanJob job = awaitingJob(jobId);
        job.setPendingCommand("finish");
        job.setUpdatedAt(OffsetDateTime.now());
        return toResponse(jobs.save(job));
    }

    private ScanJob awaitingJob(UUID jobId) {
        ScanJob job = jobs.lockByJobIdAndTenantId(jobId, TenantContext.getTenantId())
                .filter(j -> j.getRequesterId().equals(TenantContext.getUserId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Scan job"));
        if (!ScanJob.AWAITING.equals(job.getStatus()) || job.getPendingCommand() != null) {
            throw ScanIntakeException.conflict("JOB_NOT_AWAITING", "This scan is not waiting for a page right now.");
        }
        return job;
    }

    /**
     * The job whose lease this gateway holds, locked. Refuses a different gateway, a wrong or lapsed lease, and a job
     * that is no longer in progress - the gateway must not write to a job it no longer owns.
     */
    @Transactional
    public ScanJob leased(ScanGateway gateway, UUID jobId, String leaseToken) {
        ScanJob job = jobs.lockByJobIdAndTenantId(jobId, gateway.getTenantId())
                .filter(j -> j.getGatewayId().equals(gateway.getGatewayId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Scan job"));
        if (leaseToken == null || job.getLeaseTokenHash() == null || !MessageDigest.isEqual(
                job.getLeaseTokenHash().getBytes(StandardCharsets.UTF_8),
                GatewayCredentials.hash(leaseToken).getBytes(StandardCharsets.UTF_8))) {
            throw new ScanIntakeException(HttpStatus.FORBIDDEN, "LEASE_INVALID", "That lease does not belong to this job.");
        }
        if (!job.isActive()) {
            throw ScanIntakeException.conflict("JOB_NOT_ACTIVE", "This job is " + job.getStatus() + ".");
        }
        if (job.getLeaseExpiresAt() == null || job.getLeaseExpiresAt().isBefore(OffsetDateTime.now())) {
            throw ScanIntakeException.conflict("LEASE_EXPIRED", "The lease on this job has expired.");
        }
        return job;
    }

    void renew(ScanJob job) {
        OffsetDateTime now = OffsetDateTime.now();
        job.setLeaseExpiresAt(now.plus(LEASE));
        job.setUpdatedAt(now);
    }

    void finish(ScanJob job, String status, String errorCode, String message) {
        OffsetDateTime now = OffsetDateTime.now();
        job.setStatus(status);
        job.setErrorCode(errorCode);
        job.setErrorMessage(message == null ? null : message.length() > 500 ? message.substring(0, 500) : message);
        job.setLeaseTokenHash(null);
        job.setLeaseExpiresAt(null);
        job.setCompletedAt(now);
        job.setUpdatedAt(now);
    }

    // ---- housekeeping --------------------------------------------------------------------------------------------

    /** Lapsed leases and abandoned queue entries become 'expired' - never silently re-run (see the class comment). */
    @Transactional
    public int expireStale() {
        OffsetDateTime now = OffsetDateTime.now();
        int n = 0;
        for (ScanJob job : jobs.findExpiredLeases(now)) {
            finish(job, ScanJob.EXPIRED, "LEASE_EXPIRED",
                    "The scanner gateway stopped responding mid-scan. Check the paper path, then scan again.");
            jobs.save(job);
            n++;
        }
        for (ScanJob job : jobs.findStaleQueued(now.minus(QUEUE_TIMEOUT))) {
            finish(job, ScanJob.EXPIRED, "NO_GATEWAY", "No office gateway picked this scan up. Try again later.");
            jobs.save(job);
            n++;
        }
        return n;
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private ScanJob own(UUID jobId) {
        return jobs.findByJobIdAndTenantId(jobId, TenantContext.getTenantId())
                .filter(j -> j.getRequesterId().equals(TenantContext.getUserId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Scan job"));
    }

    /** Settings must be among what the device advertised; an absent capability list means no restriction on that setting. */
    Map<String, Object> validated(Map<String, Object> requested, Map<String, Object> capabilities) {
        Map<String, Object> settings = new LinkedHashMap<>(requested == null ? Map.of() : requested);
        if (Boolean.TRUE.equals(settings.get("multiPage")) && !Boolean.TRUE.equals(capabilities.get("multiPage"))) {
            throw ScanIntakeException.badRequest("SETTING_UNSUPPORTED", "This scanner cannot scan several pages into one document.");
        }
        check(settings, capabilities, "resolution", "resolutions");
        check(settings, capabilities, "colorMode", "colorModes");
        check(settings, capabilities, "source", "sources");
        if (Boolean.TRUE.equals(settings.get("duplex")) && Boolean.FALSE.equals(capabilities.get("duplex"))) {
            throw ScanIntakeException.badRequest("SETTING_UNSUPPORTED", "This scanner cannot scan both sides.");
        }
        for (String key : settings.keySet()) {
            if (!Set.of("resolution", "colorMode", "source", "duplex", "multiPage").contains(key)) {
                throw ScanIntakeException.badRequest("SETTING_UNKNOWN", "Unknown scan setting \"" + key + "\".");
            }
        }
        return settings;
    }

    private static void check(Map<String, Object> settings, Map<String, Object> caps, String key, String capKey) {
        Object value = settings.get(key);
        Object allowed = caps.get(capKey);
        if (value != null && allowed instanceof Collection<?> list && !list.isEmpty()
                && list.stream().noneMatch(a -> String.valueOf(a).equals(String.valueOf(value)))) {
            throw ScanIntakeException.badRequest("SETTING_UNSUPPORTED", "This scanner does not support " + key + " = " + value + ".");
        }
    }

    JobResponse toResponse(ScanJob j) {
        return new JobResponse(j.getJobId(), j.getScannerId(), j.getFolderId(), j.getTitle(), j.getStatus(),
                j.isCancelRequested(), j.getDocumentId(), j.getErrorCode(), j.getErrorMessage(), j.getCreatedAt(),
                j.getUpdatedAt(), j.getCompletedAt(), j.getPageCount());
    }

    private String write(Map<String, Object> map) {
        try {
            return json.writeValueAsString(map);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> read(String text) {
        try {
            return json.readValue(text, MAP);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
