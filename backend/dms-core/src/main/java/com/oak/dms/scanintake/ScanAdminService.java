package com.oak.dms.scanintake;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.folder.FolderRepository;
import com.oak.dms.metadata.repository.DocumentTypeRepository;
import com.oak.dms.scanintake.ScanDtos.*;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Tenant-administrator operations: register and revoke gateways, map watched folders to DMS folders, switch scanners
 * on and off. Every change is tenant-scoped from the caller's own context and audited. The controller restricts this to
 * tenant administrators.
 */
@Service
@RequiredArgsConstructor
public class ScanAdminService {

    /** A gateway that has not been heard from for this long is shown as offline and its scanners are not offered. */
    static final Duration ONLINE_WINDOW = Duration.ofMinutes(2);
    static final Set<String> SOURCE_TYPES = Set.of("scanner_panel", "vendor_export");
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    private final ScanGatewayRepository gateways;
    private final ScannerRepository scanners;
    private final IntakeSourceRepository sources;
    private final FolderRepository folders;
    private final DocumentTypeRepository documentTypes;
    private final ScanJobRepository jobs;
    private final ScanCheckRepository checks;
    private final IntakeSubmissionRepository submissions;
    private final DirectRangePolicy directRanges;
    private final com.oak.dms.user.UserRepository users;
    private final AuditService audit;
    private final ObjectMapper json;

    // ---- gateways ------------------------------------------------------------------------------------------------

    @Transactional
    public GatewayRegistered register(RegisterGatewayRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        String label = request.label().strip();
        if (gateways.existsByTenantIdAndLabelIgnoreCase(tenantId, label)) {
            throw ScanIntakeException.conflict("GATEWAY_LABEL_TAKEN", "A gateway called \"" + label + "\" already exists.");
        }
        GatewayCredentials.Issued credential = GatewayCredentials.issue();
        ScanGateway gateway = gateways.save(ScanGateway.builder()
                .gatewayId(UUID.randomUUID()).tenantId(tenantId).label(label)
                .siteLabel(blankToNull(request.siteLabel())).enabled(true)
                .credentialHash(credential.hash()).credentialPrefix(credential.prefix())
                .createdBy(TenantContext.getUserId()).createdAt(OffsetDateTime.now()).build());
        log(AuditActionCatalog.SCAN_GATEWAY_REGISTERED, AuditObjectTypes.SCAN_GATEWAY, gateway.getGatewayId(), label,
                Map.of("site", String.valueOf(gateway.getSiteLabel())));
        return new GatewayRegistered(toResponse(gateway), credential.key());
    }

    @Transactional(readOnly = true)
    public List<GatewayResponse> gateways() {
        return gateways.findByTenantIdOrderByLabelAsc(TenantContext.getTenantId()).stream().map(this::toResponse).toList();
    }

    @Transactional
    public GatewayResponse setGatewayEnabled(UUID gatewayId, boolean enabled) {
        ScanGateway gateway = ownGateway(gatewayId);
        gateway.setEnabled(enabled);
        log(AuditActionCatalog.SCAN_GATEWAY_CHANGED, AuditObjectTypes.SCAN_GATEWAY, gatewayId, gateway.getLabel(),
                Map.of("enabled", enabled));
        return toResponse(gateways.save(gateway));
    }

    /** Replaces the credential: the old key stops working at once. The new one is shown once. */
    @Transactional
    public GatewayRegistered rotateCredential(UUID gatewayId) {
        ScanGateway gateway = ownGateway(gatewayId);
        GatewayCredentials.Issued credential = GatewayCredentials.issue();
        gateway.setCredentialHash(credential.hash());
        gateway.setCredentialPrefix(credential.prefix());
        gateways.save(gateway);
        log(AuditActionCatalog.SCAN_GATEWAY_CHANGED, AuditObjectTypes.SCAN_GATEWAY, gatewayId, gateway.getLabel(),
                Map.of("credentialRotated", true));
        return new GatewayRegistered(toResponse(gateway), credential.key());
    }

    @Transactional
    public void deleteGateway(UUID gatewayId) {
        ScanGateway gateway = ownGateway(gatewayId);
        if (jobs.existsByGatewayId(gatewayId)) {
            throw ScanIntakeException.conflict("GATEWAY_HAS_HISTORY",
                    "This gateway has scan history and cannot be deleted. Switch it off instead; its key then stops working.");
        }
        gateways.delete(gateway);
        log(AuditActionCatalog.SCAN_GATEWAY_REMOVED, AuditObjectTypes.SCAN_GATEWAY, gatewayId, gateway.getLabel(), Map.of());
    }

    // ---- sources -------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<SourceResponse> sources() {
        return sources.findByTenantIdOrderByLabelAsc(TenantContext.getTenantId()).stream().map(this::toResponse).toList();
    }

    @Transactional
    public SourceResponse createSource(SourceRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        validate(request, tenantId);
        IntakeSource source = IntakeSource.builder().sourceId(UUID.randomUUID()).tenantId(tenantId)
                .createdBy(TenantContext.getUserId()).createdAt(OffsetDateTime.now()).build();
        return save(source, request);
    }

    @Transactional
    public SourceResponse updateSource(UUID sourceId, SourceRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        IntakeSource source = sources.findBySourceIdAndTenantId(sourceId, tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Source"));
        validate(request, tenantId);
        return save(source, request);
    }

    @Transactional
    public void deleteSource(UUID sourceId) {
        IntakeSource source = sources.findBySourceIdAndTenantId(sourceId, TenantContext.getTenantId())
                .orElseThrow(() -> ScanIntakeException.notFound("Source"));
        sources.delete(source);
        log(AuditActionCatalog.SCAN_SOURCE_CHANGED, AuditObjectTypes.SCAN_GATEWAY, source.getGatewayId(), source.getLabel(),
                Map.of("removed", true));
    }

    private void validate(SourceRequest request, UUID tenantId) {
        gateway(request.gatewayId());
        if (!SOURCE_TYPES.contains(request.sourceType())) {
            throw ScanIntakeException.badRequest("SOURCE_TYPE_INVALID", "Source type must be scanner_panel or vendor_export.");
        }
        // Both a folder and a type (file straight in) or neither (send to the scan inbox, filed by hand).
        if ((request.destinationFolderId() == null) != (request.documentTypeId() == null)) {
            throw ScanIntakeException.badRequest("SOURCE_TARGET_INCOMPLETE",
                    "Choose both a destination folder and a document type, or neither to send the files to the scan inbox.");
        }
        if (request.destinationFolderId() != null) {
            folders.findByFolderIdAndTenantIdAndDeletedFalse(request.destinationFolderId(), tenantId)
                    .orElseThrow(() -> ScanIntakeException.notFound("Destination folder"));
            documentTypes.findByDocumentTypeIdAndTenantIdAndDeletedFalse(request.documentTypeId(), tenantId)
                    .orElseThrow(() -> ScanIntakeException.notFound("Document type"));
        }
    }

    private SourceResponse save(IntakeSource source, SourceRequest request) {
        source.setGatewayId(request.gatewayId());
        source.setLabel(request.label().strip());
        source.setSourceType(request.sourceType());
        source.setDestinationFolderId(request.destinationFolderId());
        source.setDocumentTypeId(request.documentTypeId());
        source.setTitleTemplate(request.titleTemplate() == null || request.titleTemplate().isBlank()
                ? "{filename}" : request.titleTemplate().strip());
        source.setOpenToFolder(request.openToFolder() == null || request.openToFolder());
        source.setEnabled(request.enabled() == null || request.enabled());
        // Documents arrive acting as the administrator who last configured the source; ScanIntakeService re-checks that
        // they are still an active user of the organisation on every submission.
        source.setRunAsUserId(TenantContext.getUserId());
        IntakeSource saved = sources.save(source);
        log(AuditActionCatalog.SCAN_SOURCE_CHANGED, AuditObjectTypes.SCAN_GATEWAY, saved.getGatewayId(), saved.getLabel(),
                Map.of("folderId", String.valueOf(saved.getDestinationFolderId()), "type", saved.getSourceType(),
                        "enabled", saved.isEnabled()));
        return toResponse(saved);
    }

    // ---- scanners ------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<ScannerResponse> allScanners() {
        UUID tenantId = TenantContext.getTenantId();
        Map<UUID, ScanGateway> byId = new java.util.HashMap<>();
        gateways.findByTenantIdOrderByLabelAsc(tenantId).forEach(g -> byId.put(g.getGatewayId(), g));
        return scanners.findByTenantIdOrderByLabelAsc(tenantId).stream()
                .map(s -> toResponse(s, byId.get(s.getGatewayId()))).toList();
    }

    @Transactional
    public ScannerResponse setScannerEnabled(UUID scannerId, boolean enabled) {
        Scanner scanner = scanners.findByScannerIdAndTenantId(scannerId, TenantContext.getTenantId())
                .orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        scanner.setEnabled(enabled);
        scanners.save(scanner);
        log(AuditActionCatalog.SCAN_GATEWAY_CHANGED, AuditObjectTypes.SCAN_GATEWAY, scanner.getGatewayId(),
                scanner.getLabel(), Map.of("scannerEnabled", enabled));
        return toResponse(scanner, gateways.findById(scanner.getGatewayId()).orElse(null));
    }

    // ---- scanners added by hand ------------------------------------------------------------------------------------

    static final Set<String> ADAPTERS = Set.of("escl", "wia", "twain", "sane");
    private static final java.util.regex.Pattern IPV4 =
            java.util.regex.Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");

    /** Adds a scanner by its network address. Only an active user of the organisation can; the address must be new. */
    @Transactional
    public ScannerResponse addScanner(ScannerRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        requireActiveCaller(tenantId);
        String type = networkAdapterOf(request.adapterType());
        String ip = normaliseAddress(request.ipAddress());
        ScanGateway gateway = gatewayFor(tenantId, request.gatewayId());
        if (gateway.isBuiltin()) {
            directRanges.require(tenantId, ip); // the server will be the one talking to it
        }
        requireFreeAddress(tenantId, ip, null);
        Scanner scanner = Scanner.builder().scannerId(UUID.randomUUID()).tenantId(tenantId).gatewayId(gateway.getGatewayId())
                .label(request.label().strip()).adapterType(type).deviceKey(deviceKey(type, ip)).deviceRef(deviceRef(type, ip))
                .capabilities("{}").manual(true).enabled(true).createdAt(OffsetDateTime.now()).build();
        scanner = saveScanner(scanner, tenantId, ip);
        log(AuditActionCatalog.SCAN_SCANNER_ADDED, AuditObjectTypes.SCANNER, scanner.getScannerId(), scanner.getLabel(),
                Map.of("address", ip, "adapter", type, "gatewayId", gateway.getGatewayId().toString()));
        return toResponse(scanner, gateway);
    }

    /**
     * Renames a scanner and/or moves it to another address. The scanner keeps the name afterwards even when its gateway
     * reports it under another one. A gateway of the same organisation may be named to move it there.
     */
    @Transactional
    public ScannerResponse updateScanner(UUID scannerId, ScannerRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        requireActiveCaller(tenantId);
        Scanner scanner = scanners.findByScannerIdAndTenantId(scannerId, tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        String type = networkAdapterOf(request.adapterType() == null ? scanner.getAdapterType() : request.adapterType());
        String ip = normaliseAddress(request.ipAddress());
        // Moving to another gateway keeps the same row: its id, name, settings, jobs and audit history all stay.
        UUID fromGatewayId = scanner.getGatewayId();
        ScanGateway target = request.gatewayId() == null || request.gatewayId().equals(fromGatewayId)
                ? gateways.findById(fromGatewayId).orElse(null)
                : gateway(request.gatewayId()); // 404 for a gateway of another organisation
        boolean moving = target != null && !target.getGatewayId().equals(fromGatewayId);
        if (moving && jobs.existsByScannerIdAndStatusIn(scannerId,
                List.of(ScanJob.QUEUED, ScanJob.CLAIMED, ScanJob.SCANNING, ScanJob.AWAITING, ScanJob.UPLOADING))) {
            throw ScanIntakeException.conflict("SCANNER_BUSY",
                    "A scan is in progress or waiting on this scanner. Move it once that has finished.");
        }
        if (moving && checks.existsByScannerIdAndStateIn(scannerId, List.of(ScanCheck.PENDING, ScanCheck.RUNNING))) {
            throw ScanIntakeException.conflict("SCANNER_BUSY", "A check is running on this scanner. Move it once that has finished.");
        }
        if (target != null && target.isBuiltin()) {
            directRanges.require(tenantId, ip); // the server would be the one talking to it
        }
        requireFreeAddress(tenantId, ip, scannerId);
        Map<String, Object> before = Map.of("name", scanner.getLabel(), "address", String.valueOf(addressOf(scanner)),
                "gatewayId", String.valueOf(fromGatewayId));
        if (moving) {
            scanner.setGatewayId(target.getGatewayId());
            scanner.setLastSeenAt(null); // the new gateway has not seen it yet; "online" must not be inherited
        }
        scanner.setLabel(request.label().strip());
        scanner.setAdapterType(type);
        scanner.setDeviceKey(deviceKey(type, ip));
        scanner.setDeviceRef(deviceRef(type, ip));
        scanner.setManual(true);
        scanner = saveScanner(scanner, tenantId, ip);
        audit.event(AuditActionCatalog.SCAN_SCANNER_CHANGED).objectType(AuditObjectTypes.SCANNER).objectId(scannerId)
                .resourceName(scanner.getLabel()).outcome(AuditOutcome.SUCCESS).previousValue(before)
                .newValue(Map.of("name", scanner.getLabel(), "address", ip, "adapter", type,
                        "gatewayId", String.valueOf(scanner.getGatewayId()))).log();
        return toResponse(scanner, gateways.findById(scanner.getGatewayId()).orElse(null));
    }

    /** Removes a scanner that has never been used. One with scan history is switched off instead. */
    @Transactional
    public void deleteScanner(UUID scannerId) {
        UUID tenantId = TenantContext.getTenantId();
        requireActiveCaller(tenantId);
        Scanner scanner = scanners.findByScannerIdAndTenantId(scannerId, tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Scanner"));
        if (jobs.existsByScannerId(scannerId)) {
            throw ScanIntakeException.conflict("SCANNER_HAS_HISTORY",
                    "This scanner has scan history and cannot be removed. Switch it off instead.");
        }
        scanners.delete(scanner);
        log(AuditActionCatalog.SCAN_SCANNER_REMOVED, AuditObjectTypes.SCANNER, scannerId, scanner.getLabel(),
                Map.of("address", String.valueOf(addressOf(scanner))));
    }

    private Scanner saveScanner(Scanner scanner, UUID tenantId, String ip) {
        try {
            return scanners.saveAndFlush(scanner);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw ScanIntakeException.conflict("SCANNER_ADDRESS_TAKEN", "A scanner at " + ip + " is already registered.");
        }
    }

    private void requireActiveCaller(UUID tenantId) {
        boolean active = users.findByUserIdAndTenantIdAndDeletedFalse(TenantContext.getUserId(), tenantId)
                .filter(u -> u.getStatus() == User.UserStatus.active).isPresent();
        if (!active) {
            throw new ScanIntakeException(org.springframework.http.HttpStatus.FORBIDDEN, "USER_NOT_ACTIVE",
                    "Only an active user can manage scanners.");
        }
    }

    /** The one gateway to use: the one asked for, or the organisation's only one. */
    private ScanGateway gatewayFor(UUID tenantId, UUID gatewayId) {
        if (gatewayId != null) {
            return gateway(gatewayId);
        }
        List<ScanGateway> all = gateways.findByTenantIdOrderByLabelAsc(tenantId);
        if (all.size() == 1) {
            return all.get(0);
        }
        throw ScanIntakeException.badRequest("GATEWAY_REQUIRED", all.isEmpty()
                ? "Register a gateway first - a scanner is driven by one."
                : "Choose which gateway drives this scanner.");
    }

    /** An address is unique per organisation, whoever registered it (a hand-added row or one a gateway reported). */
    private void requireFreeAddress(UUID tenantId, String ip, UUID except) {
        for (Scanner other : scanners.findByTenantIdOrderByLabelAsc(tenantId)) {
            if (!other.getScannerId().equals(except) && ip.equalsIgnoreCase(addressOf(other))) {
                throw ScanIntakeException.conflict("SCANNER_ADDRESS_TAKEN",
                        "A scanner at " + ip + " is already registered (" + other.getLabel() + ").");
            }
        }
    }

    private static String adapterOf(String adapter) {
        String type = adapter == null || adapter.isBlank() ? "escl" : adapter.strip().toLowerCase(java.util.Locale.ROOT);
        if (!ADAPTERS.contains(type)) {
            throw ScanIntakeException.badRequest("ADAPTER_INVALID", "Adapter type must be one of escl, wia, twain or sane.");
        }
        return type;
    }

    /**
     * What an IP address can describe: a network scanner that speaks eSCL (AirScan). WIA, TWAIN and SANE drive a device
     * plugged into the gateway's own computer - there is no address to give - so those are set up on the gateway and reach
     * this list by themselves when it reports them.
     */
    private static String networkAdapterOf(String adapter) {
        String type = adapterOf(adapter);
        if (!"escl".equals(type)) {
            throw ScanIntakeException.badRequest("ADAPTER_NOT_SUPPORTED_BY_IP",
                    "Only network scanners that support eSCL (AirScan) can be added by IP address. A USB scanner is set up on "
                            + "the gateway and appears here by itself; any other scanner can send its files through scan-to-folder.");
        }
        return type;
    }

    /** A private-network IPv4 address: the scanner is in the office, so nothing else is accepted. */
    static String normaliseAddress(String raw) {
        java.util.regex.Matcher m = IPV4.matcher(raw == null ? "" : raw.strip());
        if (!m.matches()) {
            throw ScanIntakeException.badRequest("IP_INVALID", "Enter the scanner's IP address, for example 192.168.1.50.");
        }
        int[] p = new int[4];
        for (int i = 0; i < 4; i++) {
            p[i] = Integer.parseInt(m.group(i + 1));
            if (p[i] > 255) {
                throw ScanIntakeException.badRequest("IP_INVALID", "Each part of an IP address is between 0 and 255.");
            }
        }
        boolean privateRange = p[0] == 10 || (p[0] == 172 && p[1] >= 16 && p[1] <= 31) || (p[0] == 192 && p[1] == 168);
        if (!privateRange) {
            throw ScanIntakeException.badRequest("IP_NOT_PRIVATE",
                    "Use the scanner's address on your office network (10.x.x.x, 172.16-31.x.x or 192.168.x.x).");
        }
        return p[0] + "." + p[1] + "." + p[2] + "." + p[3];
    }

    /** Same key a gateway uses for the device, so its heartbeat updates this row instead of adding another. */
    static String deviceKey(String type, String ip) {
        return type + ":" + ip + (type.equals("escl") ? ":80" : "");
    }

    static String deviceRef(String type, String ip) {
        return type.equals("escl") ? "http://" + ip + "/eSCL" : ip;
    }

    /** The host a scanner is reached at, whichever way it was registered. */
    static String addressOf(Scanner s) {
        String ref = s.getDeviceRef();
        if (ref == null) {
            return null;
        }
        try {
            java.net.URI uri = java.net.URI.create(ref);
            return uri.getHost() != null ? uri.getHost() : ref;
        } catch (IllegalArgumentException e) {
            return ref;
        }
    }

    // ---- mapping -------------------------------------------------------------------------------------------------

    /** A gateway whose key, switch and existence an administrator manages; the built-in one has its own switch. */
    private ScanGateway ownGateway(UUID gatewayId) {
        ScanGateway gateway = gateway(gatewayId);
        if (gateway.isBuiltin()) {
            throw ScanIntakeException.conflict("BUILTIN_GATEWAY",
                    "This gateway runs inside the DMS server. Use the \"Scan from this server\" switch instead.");
        }
        return gateway;
    }

    ScanGateway gateway(UUID gatewayId) {
        return gateways.findByGatewayIdAndTenantId(gatewayId, TenantContext.getTenantId())
                .orElseThrow(() -> ScanIntakeException.notFound("Gateway"));
    }

    static boolean isOnline(ScanGateway gateway) {
        return gateway != null && gateway.isEnabled() && gateway.getLastHeartbeatAt() != null
                && gateway.getLastHeartbeatAt().isAfter(OffsetDateTime.now().minus(ONLINE_WINDOW));
    }

    GatewayResponse toResponse(ScanGateway g) {
        return new GatewayResponse(g.getGatewayId(), g.getLabel(), g.getSiteLabel(), g.isEnabled(), g.getCredentialPrefix(),
                g.getLastHeartbeatAt(), isOnline(g), g.getCreatedAt(), g.isBuiltin(), g.getGatewayVersion(), g.getGatewayOs());
    }

    ScannerResponse toResponse(Scanner s, ScanGateway gateway) {
        boolean gatewayOnline = isOnline(gateway);
        ScanCheck last = checks.findFirstByScannerIdAndTenantIdOrderByCreatedAtDesc(s.getScannerId(), s.getTenantId()).orElse(null);
        // a "gateway offline" answer says nothing about now once the gateway is back (or the scanner moved to another one)
        if (last != null && gatewayOnline && ScanCheck.GATEWAY_OFFLINE.equals(last.getErrorCode())) {
            last = null;
        }
        return new ScannerResponse(s.getScannerId(), s.getGatewayId(), s.getLabel(), s.getAdapterType(),
                capabilities(s), s.isEnabled(), s.isEnabled() && gatewayOnline && !unreachable(s, last), s.getLastSeenAt(), s.isManual(),
                addressOf(s), gateway == null ? null : gateway.getLabel(), gateway == null ? null : gateway.getSiteLabel(),
                gateway != null && gateway.isBuiltin(), last == null ? null : toResponse(last));
    }

    /**
     * The scanner itself is known to be unreachable: its latest check failed after the last time it was seen working. A
     * working gateway does not make a switched-off or unplugged scanner "online"; a passed check (or scan) clears it.
     */
    static boolean unreachable(Scanner s, ScanCheck last) {
        if (last == null || !ScanCheck.FAILED.equals(last.getState()) || ScanCheck.GATEWAY_OFFLINE.equals(last.getErrorCode())) {
            return false;
        }
        OffsetDateTime at = last.getCompletedAt() != null ? last.getCompletedAt() : last.getCreatedAt();
        return s.getLastSeenAt() == null || (at != null && at.isAfter(s.getLastSeenAt()));
    }

    static CheckResponse toResponse(ScanCheck c) {
        return new CheckResponse(c.getCheckId(), c.getScannerId(), c.getKind(), c.getState(), c.getErrorCode(), c.getMessage(),
                c.getCreatedAt(), c.getCompletedAt());
    }

    private SourceResponse toResponse(IntakeSource s) {
        SourceLastResult last = submissions.findFirstByTenantIdAndScopeKeyOrderByUpdatedAtDesc(s.getTenantId(), "source:" + s.getSourceId())
                .map(x -> new SourceLastResult(x.getState(), x.getUpdatedAt(), x.getErrorMessage())).orElse(null);
        return new SourceResponse(s.getSourceId(), s.getGatewayId(), s.getLabel(), s.getSourceType(),
                s.getDestinationFolderId(), s.getDocumentTypeId(), s.getTitleTemplate(), s.isOpenToFolder(), s.isEnabled(),
                s.getCreatedAt(), last);
    }

    Map<String, Object> capabilities(Scanner scanner) {
        try {
            return json.readValue(scanner.getCapabilities(), MAP);
        } catch (Exception e) {
            return Map.of();
        }
    }

    /** A package download is recorded: who took which build of the gateway, and when. */
    public void auditDownload(String file, String version) {
        audit.event(AuditActionCatalog.SCAN_GATEWAY_DOWNLOADED).objectType(AuditObjectTypes.SCAN_GATEWAY)
                .resourceName(file).outcome(AuditOutcome.SUCCESS).newValue(Map.of("file", file, "version", String.valueOf(version))).log();
    }

    private void log(String action, String objectType, UUID id, String name, Map<String, Object> detail) {
        audit.event(action).objectType(objectType).objectId(id).resourceName(name).outcome(AuditOutcome.SUCCESS)
                .newValue(detail).log();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
