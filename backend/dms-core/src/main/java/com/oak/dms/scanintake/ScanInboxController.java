package com.oak.dms.scanintake;

import com.oak.dms.scanintake.ScanDtos.*;
import com.oak.dms.storage.dto.DownloadedObject;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** The scan inbox: files waiting for someone to choose their folder, type and title. */
@RestController
@RequestMapping("/api/v1/scan-inbox")
@RequiredArgsConstructor
@PreAuthorize("@authz.hasPermission(T(com.oak.dms.security.rbac.catalog.PermissionCodes).SCAN_INBOX_FILE)")
@Tag(name = "Scan inbox", description = "Scanned files waiting to be filed")
public class ScanInboxController {

    private final ScanInboxService inbox;

    @GetMapping
    @Operation(summary = "The files waiting to be filed, oldest first")
    public Page<InboxItemResponse> list(@RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "25") int size) {
        return inbox.list(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100)));
    }

    @GetMapping("/count")
    public InboxCount count() {
        return inbox.count();
    }

    @GetMapping("/{id}/content")
    @Operation(summary = "Download the PDF as received (not yet virus-checked - it is checked when filed)")
    public ResponseEntity<InputStreamResource> content(@PathVariable UUID id) {
        String[] name = new String[1];
        DownloadedObject object = inbox.content(id, name);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name[0], StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(object.sizeBytes())
                .body(new InputStreamResource(object.content()));
    }

    @PostMapping("/{id}/file")
    @Operation(summary = "File it: choose the folder, document type and title. The document is created as the caller")
    public InboxFiledResponse file(@PathVariable UUID id, @Valid @RequestBody FileInboxItemRequest request) {
        return inbox.file(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Discard it")
    public void discard(@PathVariable UUID id) {
        inbox.discard(id);
    }
}
