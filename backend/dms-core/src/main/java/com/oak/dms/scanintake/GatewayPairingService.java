package com.oak.dms.scanintake;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.scanintake.ScanDtos.PairingCreated;
import com.oak.dms.scanintake.ScanDtos.PairingRedeemed;
import com.oak.dms.security.auth.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pairing: an administrator asks for a short code; the gateway app on the office PC sends it back and receives a
 * brand-new gateway and its key, with nobody copying a key anywhere. A code is eight characters (about 40 bits), valid
 * for ten minutes and for one use, stored only as a hash, and a client that guesses wrongly too often is turned away.
 */
@Service
@RequiredArgsConstructor
public class GatewayPairingService {

    static final Duration TTL = Duration.ofMinutes(10);
    /** No 0/O, 1/I/L: a code read off a screen and typed by hand must not be ambiguous. */
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final int LENGTH = 8;
    private static final int MAX_FAILURES = 10;
    private static final Duration FAILURE_WINDOW = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ScanGatewayPairingRepository pairings;
    private final ScanGatewayRepository gateways;
    private final TransactionTemplate tx;
    private final AuditService audit;

    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();

    /** A new code for the caller's organisation, shown as {@code ABCD-EFGH}. */
    public PairingCreated create(String label) {
        UUID tenantId = TenantContext.getTenantId();
        UUID userId = TenantContext.getUserId();
        OffsetDateTime now = OffsetDateTime.now();
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        ScanGatewayPairing p = tx.execute(s -> {
            pairings.deleteExpiredBefore(now.minusDays(1));
            return pairings.save(ScanGatewayPairing.builder().pairingId(UUID.randomUUID()).tenantId(tenantId)
                    .codeHash(GatewayCredentials.hash(code.toString())).label(blank(label) ? null : label.strip())
                    .createdBy(userId).createdAt(now).expiresAt(now.plus(TTL)).build());
        });
        audit.event(AuditActionCatalog.SCAN_GATEWAY_CHANGED).objectType(AuditObjectTypes.SCAN_GATEWAY)
                .objectId(p.getPairingId()).resourceName(p.getLabel() == null ? "New gateway" : p.getLabel())
                .outcome(AuditOutcome.SUCCESS).newValue(Map.of("pairingCodeIssued", true)).log();
        return new PairingCreated(code.substring(0, 4) + "-" + code.substring(4), p.getExpiresAt());
    }

    /** Exchanges a valid code for a new gateway and its key. Every refusal looks the same. */
    public PairingRedeemed redeem(String rawCode, String clientIp) {
        throttle(clientIp);
        String code = rawCode == null ? "" : rawCode.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        GatewayCredentials.Issued credential = GatewayCredentials.issue();
        PairingRedeemed result = code.length() != LENGTH ? null : tx.execute(s -> {
            ScanGatewayPairing p = pairings.findByCodeHash(GatewayCredentials.hash(code)).orElse(null);
            if (p == null || p.getUsedAt() != null || !p.getExpiresAt().isAfter(OffsetDateTime.now())) {
                return null;
            }
            ScanGateway gateway = gateways.save(ScanGateway.builder().gatewayId(UUID.randomUUID()).tenantId(p.getTenantId())
                    .label(freeLabel(p.getTenantId(), p.getLabel())).enabled(true).credentialHash(credential.hash())
                    .credentialPrefix(credential.prefix()).createdBy(p.getCreatedBy()).createdAt(OffsetDateTime.now()).build());
            if (pairings.claim(p.getPairingId(), gateway.getGatewayId(), OffsetDateTime.now()) != 1) {
                s.setRollbackOnly(); // lost a race with another redeem of the same code: nothing is created
                return null;
            }
            return new PairingRedeemed(gateway.getGatewayId(), gateway.getLabel(), credential.key());
        });
        if (result == null) {
            recordFailure(clientIp);
            throw ScanIntakeException.badRequest("PAIRING_CODE_INVALID",
                    "That code is not valid. It may have expired or been used - ask for a new one.");
        }
        UUID previousTenant = TenantContext.getTenantIdOrNull();
        try {
            ScanGateway g = gateways.findById(result.gatewayId()).orElseThrow();
            TenantContext.set(g.getTenantId(), g.getCreatedBy());
            audit.event(AuditActionCatalog.SCAN_GATEWAY_REGISTERED).objectType(AuditObjectTypes.SCAN_GATEWAY)
                    .objectId(g.getGatewayId()).resourceName(g.getLabel()).outcome(AuditOutcome.SUCCESS)
                    .newValue(Map.of("pairedWithCode", true)).log();
        } finally {
            if (previousTenant == null) {
                TenantContext.clear();
            }
        }
        return result;
    }

    private String freeLabel(UUID tenantId, String wanted) {
        String base = blank(wanted) ? "Office gateway" : wanted.strip();
        String label = base;
        for (int n = 2; gateways.existsByTenantIdAndLabelIgnoreCase(tenantId, label); n++) {
            label = base + " " + n;
        }
        return label;
    }

    private void throttle(String ip) {
        Deque<Long> q = failures.get(ip);
        if (q == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - FAILURE_WINDOW.toMillis();
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            if (q.size() >= MAX_FAILURES) {
                throw new ScanIntakeException(HttpStatus.TOO_MANY_REQUESTS, "PAIRING_TOO_MANY_ATTEMPTS",
                        "Too many wrong codes. Wait a few minutes and try again.");
            }
        }
    }

    private void recordFailure(String ip) {
        if (failures.size() > 10_000) {
            failures.clear(); // a flood of addresses must not grow this without bound
        }
        Deque<Long> q = failures.computeIfAbsent(ip, k -> new ArrayDeque<>());
        synchronized (q) {
            q.addLast(System.currentTimeMillis());
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
