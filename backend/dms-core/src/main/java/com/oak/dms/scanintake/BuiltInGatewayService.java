package com.oak.dms.scanintake;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.scanintake.ScanDtos.BuiltInGatewayStatus;
import com.oak.dms.security.auth.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

/**
 * "Scan from this server": for an organisation whose DMS server can reach its scanners, the server runs the gateway
 * itself, so adding a scanner on the Scanners page is all it takes - nothing to install anywhere.
 *
 * <p>The gateway key is only ever held in memory and in the child process: each (re)start issues a new one (only its
 * hash is stored). A watchdog restarts the process if it dies, and every enabled built-in gateway is started again
 * when the server boots.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BuiltInGatewayService {

    static final String LABEL = "Built-in (this server)";

    private final ScanGatewayRepository gateways;
    private final BuiltInGatewayRunner runner;
    private final GatewayProgram program;
    private final TransactionTemplate tx;
    private final DirectRangePolicy directRanges;
    private final AuditService audit;

    public BuiltInGatewayStatus status() {
        return gateways.findByTenantIdAndBuiltinTrue(TenantContext.getTenantId()).map(this::toStatus)
                .orElse(new BuiltInGatewayStatus(null, false, false, false));
    }

    /** Switches direct scanning on or off for the caller's organisation. */
    public BuiltInGatewayStatus setEnabled(boolean enabled) {
        UUID tenantId = TenantContext.getTenantId();
        if (!enabled) {
            ScanGateway off = tx.execute(s -> gateways.findByTenantIdAndBuiltinTrue(tenantId).map(g -> {
                g.setEnabled(false);
                audit(AuditActionCatalog.SCAN_GATEWAY_CHANGED, g, Map.of("enabled", false));
                return gateways.save(g);
            }).orElse(null));
            if (off == null) {
                return new BuiltInGatewayStatus(null, false, false, false);
            }
            runner.stop(off.getGatewayId());
            return toStatus(off);
        }
        if (!directRanges.isAvailable(tenantId)) {
            throw ScanIntakeException.conflict("DIRECT_NOT_APPROVED", directRanges.deploymentApproves()
                    ? "Direct scanning is not approved for your organisation. Ask your platform administrator to approve the network your scanners are on."
                    : "This installation has no network approved for direct scanning. Use an office gateway instead.");
        }
        byte[] jar = program.bytes(); // fails first, with a clear message, when this build has no gateway program
        GatewayCredentials.Issued credential = GatewayCredentials.issue();
        ScanGateway on = tx.execute(s -> {
            ScanGateway g = gateways.findByTenantIdAndBuiltinTrue(tenantId).orElse(null);
            boolean created = g == null;
            if (created) {
                g = ScanGateway.builder().gatewayId(UUID.randomUUID()).tenantId(tenantId).label(uniqueLabel(tenantId))
                        .builtin(true).createdBy(TenantContext.getUserId()).createdAt(OffsetDateTime.now()).build();
            }
            g.setEnabled(true);
            g.setCredentialHash(credential.hash());
            g.setCredentialPrefix(credential.prefix());
            g = gateways.save(g);
            audit(created ? AuditActionCatalog.SCAN_GATEWAY_REGISTERED : AuditActionCatalog.SCAN_GATEWAY_CHANGED, g,
                    Map.of("builtin", true, "enabled", true));
            return g;
        });
        launch(on, credential.key(), jar);
        return toStatus(on);
    }

    /** Starts every enabled built-in gateway when the server boots (each with a new key). */
    @EventListener(ApplicationReadyEvent.class)
    public void startAll() {
        for (ScanGateway g : gateways.findByBuiltinTrueAndEnabledTrue()) {
            restart(g);
        }
    }

    /** Brings back a built-in gateway whose process has died. */
    @Scheduled(fixedDelayString = "${dms.scanintake.builtin-watchdog-ms:30000}", initialDelay = 60000)
    public void watchdog() {
        try {
            for (ScanGateway g : gateways.findByBuiltinTrueAndEnabledTrue()) {
                if (!runner.isRunning(g.getGatewayId())) {
                    log.warn("Built-in scan gateway {} is not running; restarting", g.getGatewayId());
                    restart(g);
                }
            }
        } catch (RuntimeException e) {
            log.warn("Built-in gateway watchdog failed: {}", e.getMessage());
        }
    }

    private void restart(ScanGateway g) {
        if (!directRanges.isAvailable(g.getTenantId())) {
            log.warn("Built-in scan gateway {} not started: direct scanning is no longer approved for its organisation", g.getGatewayId());
            runner.stop(g.getGatewayId());
            return;
        }
        try {
            byte[] jar = program.bytes();
            GatewayCredentials.Issued credential = GatewayCredentials.issue();
            tx.executeWithoutResult(s -> {
                ScanGateway fresh = gateways.findById(g.getGatewayId()).orElseThrow();
                fresh.setCredentialHash(credential.hash());
                fresh.setCredentialPrefix(credential.prefix());
                gateways.save(fresh);
            });
            launch(g, credential.key(), jar);
        } catch (RuntimeException e) {
            log.warn("Could not start the built-in scan gateway {}: {}", g.getGatewayId(), e.getMessage());
        }
    }

    private void launch(ScanGateway g, String key, byte[] jar) {
        try {
            runner.start(g.getGatewayId(), key, jar);
        } catch (java.io.IOException e) {
            throw ScanIntakeException.conflict("BUILTIN_GATEWAY_START_FAILED", "The server could not start its built-in gateway.");
        }
    }

    private String uniqueLabel(UUID tenantId) {
        return gateways.existsByTenantIdAndLabelIgnoreCase(tenantId, LABEL) ? LABEL + " " + UUID.randomUUID().toString().substring(0, 4) : LABEL;
    }

    private BuiltInGatewayStatus toStatus(ScanGateway g) {
        return new BuiltInGatewayStatus(g.getGatewayId(), g.isEnabled(), runner.isRunning(g.getGatewayId()), ScanAdminService.isOnline(g));
    }

    private void audit(String action, ScanGateway g, Map<String, Object> detail) {
        audit.event(action).objectType(AuditObjectTypes.SCAN_GATEWAY).objectId(g.getGatewayId()).resourceName(g.getLabel())
                .outcome(AuditOutcome.SUCCESS).newValue(detail).log();
    }
}
