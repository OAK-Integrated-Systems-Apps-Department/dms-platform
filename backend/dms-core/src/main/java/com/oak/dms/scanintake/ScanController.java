package com.oak.dms.scanintake;

import com.oak.dms.scanintake.ScanDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** What the web UI calls: pick a scanner for a folder, start a scan, follow it, cancel it. Needs the upload permission. */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Scan jobs", description = "Scan from the web UI through an office gateway")
public class ScanController {

    private static final String CAN_UPLOAD =
            "@authz.hasPermission(T(com.oak.dms.security.rbac.catalog.PermissionCodes).DOCM_DOCUMENTS_CREATE)";

    private final ScanJobService jobs;

    @GetMapping("/folders/{folderId}/scan-devices")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "Scanners the caller can scan to this folder from (online, enabled, folder editable)")
    public List<ScannerResponse> devices(@PathVariable UUID folderId) {
        return jobs.devicesFor(folderId);
    }

    @PostMapping("/scan-jobs")
    @PreAuthorize(CAN_UPLOAD)
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Queue a scan; returns the job to follow")
    public JobResponse create(@Valid @RequestBody CreateJobRequest request) {
        return jobs.create(request);
    }

    @GetMapping("/scan-jobs")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "The caller's recent scan jobs")
    public List<JobResponse> recent() {
        return jobs.recent();
    }

    @GetMapping("/scan-jobs/{jobId}")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "One of the caller's scan jobs: status, resulting document, user-facing error")
    public JobResponse get(@PathVariable UUID jobId) {
        return jobs.get(jobId);
    }

    @PostMapping("/scan-jobs/{jobId}/next-page")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "A multi-page scan is waiting: scan another page")
    public JobResponse nextPage(@PathVariable UUID jobId) {
        return jobs.requestNextPage(jobId);
    }

    @PostMapping("/scan-jobs/{jobId}/finish")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "A multi-page scan is waiting: no more pages, make the document")
    public JobResponse finish(@PathVariable UUID jobId) {
        return jobs.requestFinish(jobId);
    }

    @PostMapping("/scan-jobs/{jobId}/cancel")
    @PreAuthorize(CAN_UPLOAD)
    @Operation(summary = "Cancel a queued scan now, or ask the gateway to stop one in progress")
    public JobResponse cancel(@PathVariable UUID jobId) {
        return jobs.cancel(jobId);
    }
}
