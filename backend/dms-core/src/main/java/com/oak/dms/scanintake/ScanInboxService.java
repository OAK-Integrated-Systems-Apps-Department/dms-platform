package com.oak.dms.scanintake;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.document.DocumentService;
import com.oak.dms.folder.FolderService;
import com.oak.dms.metadata.repository.DocumentTypeRepository;
import com.oak.dms.scanintake.ScanDtos.*;
import com.oak.dms.scanning.dto.IngestionTicketResponse;
import com.oak.dms.scanning.enums.ScanResultStatus;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.storage.dto.DownloadedObject;
import com.oak.dms.storage.entity.StorageLocation;
import com.oak.dms.storage.repository.StorageLocationRepository;
import com.oak.dms.storage.service.ObjectStorageService;
import com.oak.dms.storage.service.ObjectStorageServiceFactory;
import com.oak.dms.storage.service.StorageLocationResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The scan inbox. A file from a scan-to-folder source with no folder or document type configured is kept here, in the
 * tenant's own document storage (encrypted like any document), until someone with the inbox permission chooses where it
 * goes. Filing hands it to the ordinary upload - so the antivirus, size limits, retention and search all apply at that
 * moment, as the person filing it, and the document starts private to them like any upload. Nothing here creates a
 * document by itself.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanInboxService {

    /** A filing attempt that has been running this long is presumed dead, and the item can be taken again. */
    static final Duration FILING_STALE_AFTER = Duration.ofMinutes(10);
    private static final List<String> OPEN = List.of(ScanInboxItem.PENDING, ScanInboxItem.FILING);

    private final ScanInboxItemRepository items;
    private final StorageLocationResolver locationResolver;
    private final StorageLocationRepository locations;
    private final ObjectStorageServiceFactory storageFactory;
    private final DocumentService documents;
    private final DocumentTypeRepository documentTypes;
    private final FolderService folderService;
    private final AuditService audit;
    private final TransactionTemplate tx;

    // ---- receiving (called by the intake path) ---------------------------------------------------------------------

    /** Keeps a received file. The file is in storage before the row exists, and removed again if the row cannot be saved. */
    ScanInboxItem store(UUID tenantId, UUID gatewayId, IntakeSource source, UUID submissionId, String filename, String title,
                        long length, String sha256, InputStream content) {
        UUID itemId = UUID.randomUUID();
        StorageLocation location = locationResolver.resolveForTenant(tenantId);
        String key = "scan-inbox/" + tenantId + "/" + itemId + ".pdf";
        ObjectStorageService storage = storageFactory.resolve(location);
        storage.upload(location, key, content, length, "application/pdf");
        try {
            return tx.execute(s -> items.save(ScanInboxItem.builder().itemId(itemId).tenantId(tenantId).gatewayId(gatewayId)
                    .sourceId(source.getSourceId()).sourceLabel(source.getLabel()).submissionId(submissionId)
                    .originalFilename(filename).suggestedTitle(title).sizeBytes(length).checksumSha256(sha256)
                    .storageLocationId(location.getStorageLocationId()).objectKey(key).status(ScanInboxItem.PENDING)
                    .receivedAt(OffsetDateTime.now()).build()));
        } catch (RuntimeException e) {
            deleteQuietly(storage, location, key);
            throw e;
        }
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    public Page<InboxItemResponse> list(Pageable pageable) {
        return items.findByTenantIdAndStatusInOrderByReceivedAtAsc(TenantContext.getTenantId(), OPEN, pageable)
                .map(ScanInboxService::toResponse);
    }

    public InboxCount count() {
        return new InboxCount(items.countByTenantIdAndStatusIn(TenantContext.getTenantId(), OPEN));
    }

    /** The PDF as received - not scanned for malware until it is filed, so it is only ever offered as a download. */
    public DownloadedObject content(UUID itemId, String[] filenameOut) {
        ScanInboxItem item = open(itemId);
        StorageLocation location = location(item);
        filenameOut[0] = item.getOriginalFilename();
        return storageFactory.resolve(location).download(location, item.getObjectKey());
    }

    // ---- acting ----------------------------------------------------------------------------------------------------

    /** Files the item as a document in the chosen folder, with the chosen type and title, as the caller. */
    public InboxFiledResponse file(UUID itemId, FileInboxItemRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        ScanInboxItem item = open(itemId);
        folderService.requireEditable(request.folderId());
        documentTypes.findByDocumentTypeIdAndTenantIdAndDeletedFalse(request.documentTypeId(), tenantId)
                .orElseThrow(() -> ScanIntakeException.notFound("Document type"));
        OffsetDateTime now = OffsetDateTime.now();
        Integer claimed = tx.execute(s -> items.claim(itemId, tenantId, now, now.minus(FILING_STALE_AFTER)));
        if (claimed == null || claimed == 0) {
            throw ScanIntakeException.conflict("INBOX_ITEM_UNAVAILABLE",
                    "Someone else is filing this item, or it has already been filed or discarded.");
        }
        StorageLocation location = location(item);
        ObjectStorageService storage = storageFactory.resolve(location);
        String title = request.title().strip();
        IngestionTicketResponse ticket;
        try (InputStream in = storage.download(location, item.getObjectKey()).content()) {
            ticket = documents.uploadDocument(request.documentTypeId(), title, item.getOriginalFilename(), item.getSizeBytes(),
                    in, request.folderId());
        } catch (IOException | RuntimeException e) {
            // Nothing was created: hand the item back so it can be tried again (or by someone else).
            tx.executeWithoutResult(s -> items.findById(itemId).ifPresent(i -> {
                i.setStatus(ScanInboxItem.PENDING);
                i.setClaimedAt(null);
                items.save(i);
            }));
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new ScanIntakeException(org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "INBOX_READ_FAILED",
                    "Could not read the stored file.");
        }
        boolean rejected = ticket.status() != ScanResultStatus.clean && ticket.status() != ScanResultStatus.released_override
                && ticket.status() != ScanResultStatus.pending;
        String message = rejected ? (ticket.message() != null ? ticket.message() : "The file was not accepted (" + ticket.status() + ").")
                : ticket.status() == ScanResultStatus.pending ? "Filed - the virus check is still running." : null;
        UUID userId = TenantContext.getUserId();
        tx.executeWithoutResult(s -> items.findById(itemId).ifPresent(i -> {
            i.setStatus(rejected ? ScanInboxItem.REJECTED : ScanInboxItem.FILED);
            i.setResolvedAt(OffsetDateTime.now());
            i.setResolvedBy(userId);
            i.setDocumentId(ticket.documentId());
            i.setMessage(truncate(message));
            items.save(i);
        }));
        deleteQuietly(storage, location, item.getObjectKey()); // the upload kept its own copy
        audit.event(AuditActionCatalog.SCAN_INBOX_FILED).objectType(AuditObjectTypes.SCAN_INBOX_ITEM).objectId(itemId)
                .resourceName(title).outcome(rejected ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS)
                .newValue(Map.of("source", item.getSourceLabel(), "folderId", request.folderId().toString(),
                        "documentTypeId", request.documentTypeId().toString(), "documentId", String.valueOf(ticket.documentId()),
                        "result", rejected ? "rejected" : "filed")).log();
        return new InboxFiledResponse(rejected ? ScanInboxItem.REJECTED : ScanInboxItem.FILED, ticket.documentId(), message);
    }

    /** Throws the file away. */
    public void discard(UUID itemId) {
        UUID tenantId = TenantContext.getTenantId();
        ScanInboxItem item = open(itemId);
        OffsetDateTime now = OffsetDateTime.now();
        Integer claimed = tx.execute(s -> items.claim(itemId, tenantId, now, now.minus(FILING_STALE_AFTER)));
        if (claimed == null || claimed == 0) {
            throw ScanIntakeException.conflict("INBOX_ITEM_UNAVAILABLE",
                    "Someone else is filing this item, or it has already been filed or discarded.");
        }
        UUID userId = TenantContext.getUserId();
        tx.executeWithoutResult(s -> items.findById(itemId).ifPresent(i -> {
            i.setStatus(ScanInboxItem.DISCARDED);
            i.setResolvedAt(OffsetDateTime.now());
            i.setResolvedBy(userId);
            items.save(i);
        }));
        StorageLocation location = location(item);
        deleteQuietly(storageFactory.resolve(location), location, item.getObjectKey());
        audit.event(AuditActionCatalog.SCAN_INBOX_DISCARDED).objectType(AuditObjectTypes.SCAN_INBOX_ITEM).objectId(itemId)
                .resourceName(item.getSuggestedTitle()).outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("source", item.getSourceLabel(), "filename", item.getOriginalFilename())).log();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** An item of the caller's organisation that is still waiting; anything else is "not found". */
    private ScanInboxItem open(UUID itemId) {
        return items.findByItemIdAndTenantId(itemId, TenantContext.getTenantId())
                .filter(i -> OPEN.contains(i.getStatus()))
                .orElseThrow(() -> ScanIntakeException.notFound("Inbox item"));
    }

    private StorageLocation location(ScanInboxItem item) {
        return locations.findById(item.getStorageLocationId()).orElseThrow(() -> ScanIntakeException.notFound("Storage"));
    }

    private void deleteQuietly(ObjectStorageService storage, StorageLocation location, String key) {
        try {
            storage.delete(location, key);
        } catch (RuntimeException e) {
            log.warn("Could not delete inbox object {}: {}", key, e.getMessage());
        }
    }

    private static InboxItemResponse toResponse(ScanInboxItem i) {
        return new InboxItemResponse(i.getItemId(), i.getSourceLabel(), i.getOriginalFilename(), i.getSuggestedTitle(),
                i.getSizeBytes(), i.getReceivedAt(), ScanInboxItem.FILING.equals(i.getStatus()));
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
