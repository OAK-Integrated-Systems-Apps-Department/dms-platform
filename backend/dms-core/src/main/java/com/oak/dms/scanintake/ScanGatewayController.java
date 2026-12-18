package com.oak.dms.scanintake;

import com.oak.dms.scanintake.ScanDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.UUID;

/**
 * What an office gateway calls. It has no Keycloak login: every route authenticates the gateway's own credential
 * ({@code X-Gateway-Key}) and scopes everything to that gateway's registered tenant (see {@link GatewayAuthenticator}).
 * The path is listed in SecurityConfig's public endpoints for that reason and for no other - nothing here is open.
 */
@RestController
@RequestMapping("/api/v1/scan-gateway")
@RequiredArgsConstructor
@Tag(name = "Scan gateway", description = "Office gateway: heartbeat, job claim and PDF upload")
public class ScanGatewayController {

    private static final String LEASE_HEADER = "X-Lease-Token";
    private static final String SUBMISSION_HEADER = "X-Submission-Id";
    private static final String SHA_HEADER = "X-Content-SHA256";
    private static final String FILENAME_HEADER = "X-Filename";

    private final GatewayAuthenticator authenticator;
    private final ScanJobService jobs;
    private final ScanIntakeService intake;
    private final GatewayPairingService pairing;
    private final ScanCheckService checkService;
    private final GatewayArtifactService artifacts;
    @org.springframework.beans.factory.annotation.Value("${dms.security.trusted-proxy-hops:1}")
    private int trustedProxyHops;

    @PostMapping("/heartbeat")
    @Operation(summary = "Report the scanners the gateway can see; returns its configured watched-folder sources")
    public HeartbeatResponse heartbeat(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                       @Valid @RequestBody HeartbeatRequest request) {
        return jobs.heartbeat(authenticator.requireAndTouch(key), request);
    }

    @PostMapping("/pair")
    @Operation(summary = "Exchange a one-time pairing code for a new gateway and its key (no key needed: the code is the proof)")
    public PairingRedeemed pair(@Valid @RequestBody RedeemPairingRequest body, HttpServletRequest request) {
        return pairing.redeem(body.code(), com.oak.dms.security.auth.ClientIp.resolve(request, trustedProxyHops));
    }

    @GetMapping("/update")
    @Operation(summary = "The installer this DMS holds for the gateway's system (version, file, checksum); 204 when it has none")
    public ResponseEntity<GatewayUpdate> update(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                                @RequestParam String os, @RequestParam(defaultValue = "x64") String arch) {
        authenticator.require(key);
        GatewayDownloads all = artifacts.list();
        return all.packages().stream()
                .filter(p -> p.os().equalsIgnoreCase(os) && p.arch().equalsIgnoreCase(arch) && "msi".equals(p.kind()))
                .findFirst()
                .map(p -> ResponseEntity.ok(new GatewayUpdate(all.version(), p.id(), p.sha256(), p.sizeBytes())))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/update/file/{id:.+}")
    @Operation(summary = "The installer named in /update, for the gateway to install; only files in the verified list are served")
    public ResponseEntity<org.springframework.core.io.Resource> updateFile(
            @RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key, @PathVariable String id) {
        authenticator.require(key);
        GatewayArtifactService.Artifact a = artifacts.open(id).orElseThrow(() -> ScanIntakeException.notFound("Gateway package"));
        return ResponseEntity.ok()
                .header("X-Content-SHA256", a.sha256())
                .header("X-Content-Type-Options", "nosniff")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentLength(a.size())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(a.resource());
    }

    @PostMapping("/checks/claim")
    @Operation(summary = "Claim the next connection check or test scan asked for from the Scanners page; 204 when there is none")
    public ResponseEntity<ClaimedCheck> claimCheck(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key) {
        return checkService.claim(authenticator.requireAndTouch(key)).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/checks/{checkId}/result")
    @Operation(summary = "Report how a check ended: passed, or failed with a code the Scanners page explains")
    public ResponseEntity<Void> checkResult(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                            @PathVariable UUID checkId, @Valid @RequestBody CheckResult result) {
        checkService.report(authenticator.require(key), checkId, result);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/jobs/claim")
    @Operation(summary = "Atomically claim the next queued job; 204 when there is none")
    public ResponseEntity<ClaimedJob> claim(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key) {
        return jobs.claim(authenticator.requireAndTouch(key)).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/jobs/{jobId}/status")
    @Operation(summary = "Renew the lease, or report scanning / failed / cancelled. The reply carries the user's cancel request")
    public JobStatusResponse status(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                    @RequestHeader(value = LEASE_HEADER, required = false) String lease, @PathVariable UUID jobId,
                                    @Valid @RequestBody JobStatusRequest request) {
        return jobs.report(authenticator.require(key), jobId, lease, request);
    }

    @PostMapping(value = "/jobs/{jobId}/document", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Operation(summary = "Stream the job's PDF. Folder, type and title come from the job; the submission id makes retries safe")
    public ResponseEntity<SubmissionResult> jobDocument(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                                        @RequestHeader(value = LEASE_HEADER, required = false) String lease,
                                                        @RequestHeader(value = SUBMISSION_HEADER, required = false) String submissionId,
                                                        @RequestHeader(value = SHA_HEADER, required = false) String sha256,
                                                        @RequestHeader(value = FILENAME_HEADER, required = false) String filename,
                                                        @PathVariable UUID jobId, HttpServletRequest request)
            throws IOException {
        SubmissionResult result = intake.submitJob(authenticator.require(key), jobId, lease, submissionId, sha256, filename,
                request.getContentLengthLong(), request.getInputStream());
        return respond(result);
    }

    @PostMapping(value = "/sources/{sourceId}/documents", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @Operation(summary = "Stream a PDF found in a watched folder. Folder and type come from the source mapping")
    public ResponseEntity<SubmissionResult> sourceDocument(@RequestHeader(value = GatewayAuthenticator.HEADER, required = false) String key,
                                                           @RequestHeader(value = SUBMISSION_HEADER, required = false) String submissionId,
                                                           @RequestHeader(value = SHA_HEADER, required = false) String sha256,
                                                           @RequestHeader(value = FILENAME_HEADER, required = false) String filename,
                                                           @PathVariable UUID sourceId, HttpServletRequest request)
            throws IOException {
        SubmissionResult result = intake.submitSource(authenticator.require(key), sourceId, submissionId, sha256, filename,
                request.getContentLengthLong(), request.getInputStream());
        return respond(result);
    }

    /** 201 for a new accepted file, 200 for a replay of one, 202 while the antivirus verdict is pending, 422 for a refusal. */
    private static ResponseEntity<SubmissionResult> respond(SubmissionResult r) {
        return switch (r.state()) {
            case IntakeSubmission.ACCEPTED -> ResponseEntity.status(r.replay() ? HttpStatus.OK : HttpStatus.CREATED).body(r);
            case IntakeSubmission.REJECTED -> ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(r);
            default -> ResponseEntity.accepted().body(r);
        };
    }
}
