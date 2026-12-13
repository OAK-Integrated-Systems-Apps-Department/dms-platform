package com.oak.dms.scanintake;

import com.oak.dms.scanintake.ScanDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Scanner administration - gateways, watched-folder sources, scanners. Tenant administrators only. */
@RestController
@RequestMapping("/api/v1/admin/scanning")
@RequiredArgsConstructor
@PreAuthorize("@authz.isTenantAdmin()")
@Tag(name = "Scanner administration", description = "Gateways, intake sources and scanners")
public class ScanAdminController {

    private final ScanAdminService admin;
    private final BuiltInGatewayService builtIn;
    private final GatewayPairingService pairing;
    private final ScanCheckService checkService;
    private final DirectRangePolicy directRanges;
    private final GatewayArtifactService artifacts;

    @GetMapping("/gateways")
    public List<GatewayResponse> gateways() {
        return admin.gateways();
    }

    @PostMapping("/gateways")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a gateway. The credential in the reply is shown once and never again")
    public GatewayRegistered register(@Valid @RequestBody RegisterGatewayRequest request) {
        return admin.register(request);
    }

    @PutMapping("/gateways/{id}/enabled")
    public GatewayResponse setEnabled(@PathVariable UUID id, @Valid @RequestBody SetEnabledRequest request) {
        return admin.setGatewayEnabled(id, request.enabled());
    }

    @PostMapping("/gateways/{id}/rotate-credential")
    @Operation(summary = "Issue a new credential; the old one stops working immediately")
    public GatewayRegistered rotate(@PathVariable UUID id) {
        return admin.rotateCredential(id);
    }

    @GetMapping("/builtin-gateway")
    @Operation(summary = "Whether this server scans directly (runs the gateway itself) for the organisation")
    public BuiltInGatewayStatus builtInStatus() {
        return builtIn.status();
    }

    @PutMapping("/builtin-gateway")
    @Operation(summary = "Switch direct scanning from this server on or off")
    public BuiltInGatewayStatus builtInSet(@Valid @RequestBody SetEnabledRequest request) {
        return builtIn.setEnabled(request.enabled());
    }

    @GetMapping("/gateway-downloads")
    // Tenant administrators only (class-level rule): the same people who can pair, rotate and remove gateways.
    @Operation(summary = "The gateway packages this DMS can hand out (version, system, size, checksum); empty when there are none")
    public GatewayDownloads gatewayDownloads() {
        return artifacts.list();
    }

    @GetMapping("/gateway-downloads/{id:.+}")
    // Tenant administrators only (class-level rule): the same people who can pair, rotate and remove gateways.
    @Operation(summary = "Download one gateway package listed above. Carries no key or tenant data; the audit log records who took it")
    public ResponseEntity<org.springframework.core.io.Resource> downloadGatewayInstaller(@PathVariable String id) {
        GatewayArtifactService.Artifact a = artifacts.open(id).orElseThrow(() -> ScanIntakeException.notFound("Gateway package"));
        admin.auditDownload(a.filename(), a.version());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(a.filename()).build().toString())
                .header("X-Content-SHA256", a.sha256())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentLength(a.size())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(a.resource());
    }

    @GetMapping("/direct")
    @PreAuthorize("@authz.hasPermission(T(com.oak.dms.security.rbac.catalog.PermissionCodes).SCAN_SCANNERS_MANAGE)")
    @Operation(summary = "Whether this organisation may scan directly from the server, and from which approved ranges")
    public DirectInfo direct() {
        var mine = directRanges.effectiveRanges(com.oak.dms.security.auth.TenantContext.getTenantId()).stream()
                .map(r -> new DirectRangeDto(r.getCidr(), r.getSiteLabel())).toList();
        return new DirectInfo(directRanges.deploymentApproves(), !mine.isEmpty(), mine);
    }

    @PostMapping("/pairings")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "A one-time pairing code (valid ten minutes) to type into the gateway app on an office PC")
    public PairingCreated createPairing(@Valid @RequestBody PairingRequest request) {
        return pairing.create(request.label());
    }

    @DeleteMapping("/gateways/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteGateway(@PathVariable UUID id) {
        admin.deleteGateway(id);
    }

    @GetMapping("/sources")
    public List<SourceResponse> sources() {
        return admin.sources();
    }

    @PostMapping("/sources")
    @ResponseStatus(HttpStatus.CREATED)
    public SourceResponse createSource(@Valid @RequestBody SourceRequest request) {
        return admin.createSource(request);
    }

    @PutMapping("/sources/{id}")
    public SourceResponse updateSource(@PathVariable UUID id, @Valid @RequestBody SourceRequest request) {
        return admin.updateSource(id, request);
    }

    @DeleteMapping("/sources/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSource(@PathVariable UUID id) {
        admin.deleteSource(id);
    }

    /** Managing scanners is its own permission, so a tenant admin can hand it to other roles (admins hold it implicitly). */
    private static final String MANAGE_SCANNERS =
            "@authz.hasPermission(T(com.oak.dms.security.rbac.catalog.PermissionCodes).SCAN_SCANNERS_MANAGE)";

    @GetMapping("/scanners")
    @PreAuthorize(MANAGE_SCANNERS)
    public List<ScannerResponse> scanners() {
        return admin.allScanners();
    }

    @PostMapping("/scanners")
    @PreAuthorize(MANAGE_SCANNERS)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a scanner by its IP address. The gateway may be left out when the organisation has only one")
    public ScannerResponse addScanner(@Valid @RequestBody ScannerRequest request) {
        return admin.addScanner(request);
    }

    @PutMapping("/scanners/{id}")
    @PreAuthorize(MANAGE_SCANNERS)
    @Operation(summary = "Rename a scanner or move it to another IP address")
    public ScannerResponse updateScanner(@PathVariable UUID id, @Valid @RequestBody ScannerRequest request) {
        return admin.updateScanner(id, request);
    }

    @PostMapping("/scanners/{id}/checks")
    @PreAuthorize(MANAGE_SCANNERS)
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Ask the scanner's gateway to verify the connection (kind=connection) or scan and discard one page (kind=test_scan)")
    public CheckResponse requestCheck(@PathVariable UUID id, @Valid @RequestBody CreateCheckRequest request) {
        return checkService.request(id, request.kind());
    }

    @GetMapping("/scanners/{id}/checks/latest")
    @PreAuthorize(MANAGE_SCANNERS)
    public org.springframework.http.ResponseEntity<CheckResponse> latestCheck(@PathVariable UUID id) {
        return checkService.latest(id).map(org.springframework.http.ResponseEntity::ok)
                .orElseGet(() -> org.springframework.http.ResponseEntity.noContent().build());
    }

    @DeleteMapping("/scanners/{id}")
    @PreAuthorize(MANAGE_SCANNERS)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a scanner that has no scan history")
    public void deleteScanner(@PathVariable UUID id) {
        admin.deleteScanner(id);
    }

    @PutMapping("/scanners/{id}/enabled")
    @PreAuthorize(MANAGE_SCANNERS)
    public ScannerResponse setScannerEnabled(@PathVariable UUID id, @Valid @RequestBody SetEnabledRequest request) {
        return admin.setScannerEnabled(id, request.enabled());
    }

    /** The gateways, for the "which gateway drives it" choice. Names only - the credential is never returned. */
    @GetMapping("/scanner-gateways")
    @PreAuthorize(MANAGE_SCANNERS)
    public List<GatewayResponse> gatewaysForScanners() {
        return admin.gateways();
    }
}
