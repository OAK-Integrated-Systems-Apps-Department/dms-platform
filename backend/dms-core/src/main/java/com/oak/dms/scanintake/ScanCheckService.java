package com.oak.dms.scanintake;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.scanintake.ScanDtos.CheckResponse;
import com.oak.dms.scanintake.ScanDtos.CheckResult;
import com.oak.dms.scanintake.ScanDtos.ClaimedCheck;
import com.oak.dms.security.auth.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * "Test connection" and "Test scan" for a registered scanner. The scanner's own gateway runs them (the built-in gateway
 * for direct scanning), so the answer is what that gateway really sees. A connection check only asks the scanner for its
 * capabilities - it proves the gateway can reach and talk to the device. A test scan goes further: one page is scanned and
 * thrown away, which proves the device actually scans. Neither ever creates a document.
 */
@Service
@RequiredArgsConstructor
public class ScanCheckService {

    static final Duration PENDING_TIMEOUT = Duration.ofMinutes(2);
    static final Duration TEST_SCAN_TIMEOUT = Duration.ofMinutes(7);
    private static final Set<String> RESULT_STATES = Set.of(ScanCheck.PASSED, ScanCheck.FAILED);

    private final ScanCheckRepository checks;
    private final ScannerRepository scanners;
    private final ScanGatewayRepository gateways;
    private final ScanJobRepository jobs;
    private final DirectRangePolicy directRanges;
    private final AuditService audit;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    // ---- the Scanners page ---------------------------------------------------------------------------------------

    @Transactional
    public CheckResponse request(UUID scannerId, String kind) {
        if (!ScanCheck.CONNECTION.equals(kind) && !ScanCheck.TEST_SCAN.equals(kind)) {
            throw ScanIntakeException.badRequest("CHECK_KIND_INVALID", "A check is either connection or test_scan.");
        }
        UUID tenantId = TenantContext.getTenantId();
        Scanner scanner = scanners.findByScannerIdAndTenantId(scannerId, tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        ScanGateway gateway = gateways.findByGatewayIdAndTenantId(scanner.getGatewayId(), tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        if (gateway.isBuiltin()) {
            directRanges.require(tenantId, ScanAdminService.addressOf(scanner));
        }
        OffsetDateTime now = OffsetDateTime.now();
        ScanCheck.ScanCheckBuilder b = ScanCheck.builder().checkId(UUID.randomUUID()).tenantId(tenantId).scannerId(scannerId)
                .gatewayId(gateway.getGatewayId()).kind(kind).requestedBy(TenantContext.getUserId()).createdAt(now);
        ScanCheck saved;
        if (!ScanAdminService.isOnline(gateway)) { // answered at once: nobody is there to run it
            saved = checks.save(b.state(ScanCheck.FAILED).errorCode(ScanCheck.GATEWAY_OFFLINE).completedAt(now)
                    .message(gateway.isBuiltin() ? "The server's scanning service is not running."
                            : "The gateway \"" + gateway.getLabel() + "\" is offline. Check that its PC is on and the gateway app is running.")
                    .build());
        } else {
            if (checks.existsByScannerIdAndState(scannerId, ScanCheck.PENDING) || checks.existsByScannerIdAndState(scannerId, ScanCheck.RUNNING)) {
                throw ScanIntakeException.conflict("CHECK_IN_PROGRESS", "A check is already running on this scanner.");
            }
            if (ScanCheck.TEST_SCAN.equals(kind) && jobs.existsByScannerIdAndStatusIn(scannerId,
                    List.of(ScanJob.QUEUED, ScanJob.CLAIMED, ScanJob.SCANNING, ScanJob.AWAITING, ScanJob.UPLOADING))) {
                throw ScanIntakeException.conflict("SCANNER_BUSY", "Someone is scanning with this scanner right now. Try again in a moment.");
            }
            saved = checks.saveAndFlush(b.state(ScanCheck.PENDING).build());
        }
        audit.event(AuditActionCatalog.SCAN_SCANNER_CHANGED).objectType(AuditObjectTypes.SCANNER).objectId(scannerId)
                .resourceName(scanner.getLabel()).outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("check", kind, "state", saved.getState())).log();
        return ScanAdminService.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public Optional<CheckResponse> latest(UUID scannerId) {
        UUID tenantId = TenantContext.getTenantId();
        scanners.findByScannerIdAndTenantId(scannerId, tenantId).orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        return checks.findFirstByScannerIdAndTenantIdOrderByCreatedAtDesc(scannerId, tenantId).map(ScanAdminService::toResponse);
    }

    // ---- the gateway ---------------------------------------------------------------------------------------------

    /** The next pending check for this gateway, marked running; empty when there is none. */
    @Transactional
    public Optional<ClaimedCheck> claim(ScanGateway gateway) {
        Optional<ScanCheck> next = checks.lockNextPending(gateway.getGatewayId(), gateway.getTenantId());
        if (next.isEmpty()) {
            return Optional.empty();
        }
        ScanCheck c = next.get();
        Scanner s = scanners.findByScannerIdAndTenantId(c.getScannerId(), gateway.getTenantId()).orElse(null);
        if (s == null) {
            fail(c, "SCANNER_REMOVED", "The scanner was removed.");
            return Optional.empty();
        }
        c.setState(ScanCheck.RUNNING);
        c.setClaimedAt(OffsetDateTime.now());
        checks.save(c);
        return Optional.of(new ClaimedCheck(c.getCheckId(), c.getKind(), s.getDeviceKey(), s.getDeviceRef(), s.getAdapterType()));
    }

    @Transactional
    public void report(ScanGateway gateway, UUID checkId, CheckResult result) {
        if (!RESULT_STATES.contains(result.state())) {
            throw ScanIntakeException.badRequest("STATUS_INVALID", "A check ends as passed or failed.");
        }
        ScanCheck c = checks.lockForGateway(checkId, gateway.getGatewayId())
                .filter(x -> x.getTenantId().equals(gateway.getTenantId()))
                .orElseThrow(() -> ScanIntakeException.notFound("Check"));
        if (!ScanCheck.RUNNING.equals(c.getState())) {
            throw ScanIntakeException.conflict("CHECK_NOT_RUNNING", "This check is already " + c.getState() + ".");
        }
        c.setState(result.state());
        c.setErrorCode(ScanCheck.FAILED.equals(result.state()) ? (result.errorCode() == null ? "CHECK_FAILED" : result.errorCode()) : null);
        c.setMessage(result.message());
        c.setCompletedAt(OffsetDateTime.now());
        checks.save(c);
        if (ScanCheck.PASSED.equals(result.state())) {
            scanners.findByScannerIdAndTenantId(c.getScannerId(), c.getTenantId()).ifPresent(s -> {
                s.setLastSeenAt(c.getCompletedAt());
                // A scanner added by its IP address is never listed by the gateway, so a passed check is where the DMS learns
                // what it can do (multi-page, resolutions...). Without this its Scan dialog offers no options.
                if (result.capabilities() != null && !result.capabilities().isEmpty()) {
                    try {
                        s.setCapabilities(json.writeValueAsString(result.capabilities()));
                    } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                        // keep what was stored
                    }
                }
                scanners.save(s);
            });
        }
    }

    /** A check nobody finished (the gateway vanished or crashed) ends as failed instead of waiting forever. */
    @Transactional
    public int expireStale() {
        OffsetDateTime now = OffsetDateTime.now();
        int n = 0;
        for (ScanCheck c : checks.findStale(now.minus(PENDING_TIMEOUT))) {
            boolean longRunning = ScanCheck.TEST_SCAN.equals(c.getKind()) && ScanCheck.RUNNING.equals(c.getState());
            if (longRunning && c.getCreatedAt().isAfter(now.minus(TEST_SCAN_TIMEOUT))) {
                continue;
            }
            fail(c, "GATEWAY_OFFLINE", "The gateway did not answer in time. Check that it is running, then try again.");
            n++;
        }
        return n;
    }

    private void fail(ScanCheck c, String code, String message) {
        c.setState(ScanCheck.FAILED);
        c.setErrorCode(code);
        c.setMessage(message);
        c.setCompletedAt(OffsetDateTime.now());
        checks.save(c);
    }
}
