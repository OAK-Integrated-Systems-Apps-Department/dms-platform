package com.oak.dms.folder;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.document.Document;
import com.oak.dms.document.DocumentApprovals;
import com.oak.dms.document.DocumentRepository;
import com.oak.dms.folder.AccessPrincipals.Grant;
import com.oak.dms.folder.dto.FolderDtos.DocumentAccessResponse;
import com.oak.dms.folder.dto.FolderDtos.FolderAccessResponse;
import com.oak.dms.folder.dto.FolderDtos.UpdateFolderAccessRequest;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.security.auth.UserPermissions;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Document access control (V54), on top of folder access (V53). A document
 * either follows its folder ({@code inherit} - a top-level one is open to
 * everyone) or is {@code restricted} to its own list of users and roles,
 * whatever its folder says - like SharePoint's unique permissions. Tenant
 * admins always have access.
 * <p>
 * A document the caller can't open answers 404, exactly as if it didn't
 * exist; one they can open but not change answers 403. Needs {@link TenantContext}.
 */
@Service
@RequiredArgsConstructor
public class DocumentAccessService {

    private final FolderAccessService folderAccess;
    private final DocumentAccessRepository accessRepository;
    private final DocumentRepository documentRepository;
    private final AccessPrincipals principals;
    private final AuditService auditService;
    private final AccessCache cache;
    private final DocumentApprovals approvals;
    private final UserPermissions userPermissions;
    private final ApplicationEventPublisher events;

    /**
     * The caller's access to folders and to restricted documents, worked out once per request.
     *
     * @param granted          best level the caller's own entries give, per restricted document
     * @param anyRestricted    whether the tenant has any restricted document at all
     * @param workflowReadable documents a running approval lets them read - see {@link DocumentApprovals}
     */
    public record DocumentAccessView(FolderAccessView folders, Map<UUID, FolderAccessLevel> granted, boolean admin,
                                     boolean anyRestricted, Set<UUID> workflowReadable, UUID userId) {

        /** A view with no known user: nothing owner-specific is applied (used where only folder rules matter). */
        public DocumentAccessView(FolderAccessView folders, Map<UUID, FolderAccessLevel> granted, boolean admin,
                                  boolean anyRestricted, Set<UUID> workflowReadable) {
            this(folders, granted, admin, anyRestricted, workflowReadable, null);
        }

        /** Folder and document access only - no approval is running for this caller. */
        public DocumentAccessView(FolderAccessView folders, Map<UUID, FolderAccessLevel> granted, boolean admin,
                                  boolean anyRestricted) {
            this(folders, granted, admin, anyRestricted, Set.of());
        }

        public FolderAccessLevel level(Document document) {
            FolderAccessLevel level = admin ? FolderAccessLevel.manage
                    : document.getAccessMode() == FolderAccessMode.restricted
                    ? granted.getOrDefault(document.getDocumentId(), FolderAccessLevel.none)
                    : folders.level(document.getFolderId());
            // The top level belongs to nobody, so the folder rule gives everyone "manage" there. Managing a document
            // (who can see it, sharing it) is its owner's call: someone else's open document at the top level is
            // theirs to edit, never to re-share or lock the owner out of. A folder's managers still manage what is in it.
            if (!admin && document.getFolderId() == null && level == FolderAccessLevel.manage
                    && userId != null && !Objects.equals(document.getOwnerUserId(), userId)) {
                level = FolderAccessLevel.edit;
            }
            // A template is only ever opened, downloaded or copied here - it's changed through
            // DocumentTemplateService, with the document-type permission, never as a document.
            if (document.isTemplate() && level.atLeast(FolderAccessLevel.view)) {
                level = FolderAccessLevel.view;
            }
            // Workflow-scoped read (3.1 Phase 2): while an approval is running, the people it is
            // waiting on can open the document under approval - read-only, and only until their
            // task or the run ends. It never lowers a level they already have.
            if (!level.atLeast(FolderAccessLevel.view) && workflowReadable.contains(document.getDocumentId())) {
                return FolderAccessLevel.view;
            }
            return level;
        }

        public boolean canSee(Document document) {
            return level(document).atLeast(FolderAccessLevel.view);
        }

        /** Restricted documents the caller is on the list of - never empty, for an IN clause. */
        public Set<UUID> grantedIds() {
            return granted.isEmpty() ? Set.of(AccessPrincipals.NONE) : granted.keySet();
        }

        /** Documents a running approval lets them read - never empty, for an IN clause. */
        public Set<UUID> workflowReadableIds() {
            return workflowReadable.isEmpty() ? Set.of(AccessPrincipals.NONE) : workflowReadable;
        }

        /** No filtering needed: an admin, or nothing restricted anywhere. */
        public boolean seesEverything() {
            return admin || (!anyRestricted && folders.hiddenFolderIds().isEmpty());
        }
    }

    @Transactional(readOnly = true)
    public DocumentAccessView forCaller() {
        UUID tenantId = TenantContext.getTenantId();
        UUID userId = TenantContext.getUserId();
        boolean admin = folderAccess.callerIsAdmin();
        return build(tenantId, userId, folderAccess.forCaller(), admin,
                admin ? Set.of() : approvals.readableDocumentIds(tenantId, userId));
    }

    /**
     * {@link #forCaller()} worked out for someone else - what a mentioned
     * person, or a candidate in a people picker, could open. One Keycloak
     * lookup for their tenant-admin status; use {@link #forUsers} for a
     * whole picker, which asks once for everyone.
     */
    @Transactional(readOnly = true)
    public DocumentAccessView forUser(UUID tenantId, UUID userId) {
        boolean admin = userPermissions.isTenantAdmin(tenantId, userId);
        return build(tenantId, userId, folderAccess.forUser(tenantId, userId, admin), admin,
                admin ? Set.of() : approvals.readableDocumentIds(tenantId, userId));
    }

    /** {@link #forUser} for several users at once - one tenant-admin lookup and one workflow query for all of them. */
    @Transactional(readOnly = true)
    public Map<UUID, DocumentAccessView> forUsers(UUID tenantId, Collection<UUID> userIds) {
        Set<UUID> wanted = new LinkedHashSet<>(userIds);
        wanted.remove(null);
        if (wanted.isEmpty()) {
            return Map.of();
        }
        Set<UUID> admins = userPermissions.tenantAdminIds(tenantId);
        Map<UUID, Set<UUID>> workflowReadable = approvals.readableDocumentIdsByUser(tenantId, wanted);
        List<Folder> folders = folderAccess.tenantFolders(tenantId);
        Map<UUID, DocumentAccessView> views = new LinkedHashMap<>();
        for (UUID userId : wanted) {
            boolean admin = admins.contains(userId);
            views.put(userId, build(tenantId, userId, folderAccess.forUser(tenantId, userId, admin, folders), admin,
                    admin ? Set.of() : workflowReadable.getOrDefault(userId, Set.of())));
        }
        return views;
    }

    /**
     * The documents whose own access list names the caller (or a role/department of theirs), admin or not. An
     * admin's view skips this lookup because admins can open everything, but the Documents page still lists what
     * was shared with them.
     */
    @Transactional(readOnly = true)
    public Set<UUID> sharedWithCaller(UUID tenantId, UUID userId) {
        Set<UUID> ids = new java.util.HashSet<>();
        for (DocumentAccessEntry entry : accessRepository.findForPrincipals(tenantId, userId,
                principals.roleIdsOf(tenantId, userId))) {
            ids.add(entry.getDocumentId());
        }
        return ids;
    }

    private DocumentAccessView build(UUID tenantId, UUID userId, FolderAccessView folders, boolean admin,
                                     Set<UUID> workflowReadable) {
        // Deleted ones too: a restricted document in the recycle bin must stay open to the people on its
        // list, so they can restore it - even when no live document is restricted.
        boolean anyRestricted = cache.anyRestrictedDocuments(tenantId, () ->
                documentRepository.existsRestrictedNotPurged(tenantId));
        Map<UUID, FolderAccessLevel> granted = Map.of();
        if (!admin && anyRestricted) {
            granted = cache.documentGrants(tenantId, userId, () -> {
                Map<UUID, FolderAccessLevel> best = new HashMap<>();
                for (DocumentAccessEntry entry : accessRepository.findForPrincipals(tenantId, userId,
                        principals.roleIdsOf(tenantId, userId))) {
                    best.merge(entry.getDocumentId(), entry.getAccessLevel(), (a, b) -> a.atLeast(b) ? a : b);
                }
                return best;
            });
        }
        return new DocumentAccessView(folders, granted, admin, anyRestricted, workflowReadable, userId);
    }

    /** Restricted documents the caller isn't on the list of - left out of exports. */
    @Transactional(readOnly = true)
    public Set<UUID> hiddenRestrictedIds(DocumentAccessView view) {
        if (view.admin() || !view.anyRestricted()) {
            return Set.of();
        }
        Set<UUID> hidden = new HashSet<>(documentRepository.findRestrictedIds(TenantContext.getTenantId()));
        hidden.removeAll(view.granted().keySet());
        return hidden;
    }

    /** Per folder, how many of its documents are restricted away from the caller - so folder counts don't leak them. */
    @Transactional(readOnly = true)
    public Map<UUID, Long> hiddenCountsPerFolder(DocumentAccessView view) {
        Map<UUID, Long> counts = new HashMap<>();
        if (view.admin() || !view.anyRestricted()) {
            return counts;
        }
        for (Object[] row : documentRepository.findRestrictedIdsWithFolder(TenantContext.getTenantId())) {
            UUID documentId = (UUID) row[0];
            UUID folderId = (UUID) row[1];
            if (folderId != null && !view.granted().containsKey(documentId)) {
                counts.merge(folderId, 1L, Long::sum);
            }
        }
        return counts;
    }

    /**
     * For removing or moving a document: edit on it, and it is the caller's own - or manage on it (its folder's
     * managers, a tenant administrator). Someone who can merely edit a shared document cannot delete or file away
     * another person's work.
     */
    public Document requireOwnerOrManager(DocumentAccessView view, Document document) {
        require(view, document, FolderAccessLevel.edit);
        if (view.level(document).atLeast(FolderAccessLevel.manage)
                || Objects.equals(document.getOwnerUserId(), TenantContext.getUserId())) {
            return document;
        }
        return require(view, document, FolderAccessLevel.manage);
    }

    /** The document if the caller has at least {@code needed} on it: 404 when they can't open it, 403 when they can't do this. */
    public Document require(DocumentAccessView view, Document document, FolderAccessLevel needed) {
        FolderAccessLevel level = view.level(document);
        if (!level.atLeast(FolderAccessLevel.view)) {
            throw new ResourceNotFoundException("Document", document.getDocumentId());
        }
        if (!level.atLeast(needed)) {
            String name = "\"" + document.getTitle() + "\"";
            throw new FolderException(HttpStatus.FORBIDDEN, "DOCUMENT_ACCESS_DENIED", needed == FolderAccessLevel.manage
                    ? "Only people who manage " + name + " can do that."
                    : "You can open " + name + " but not change it.");
        }
        return document;
    }

    @Transactional(readOnly = true)
    public DocumentAccessResponse getAccess(UUID documentId) {
        DocumentAccessView view = forCaller();
        Document document = require(view, find(documentId), FolderAccessLevel.view);
        return describe(view, document, view.level(document));
    }

    /** The access panel's answer for a document the caller's own level on which is already known. */
    private DocumentAccessResponse describe(DocumentAccessView view, Document document, FolderAccessLevel mine) {
        UUID documentId = document.getDocumentId();
        if (document.getAccessMode() == FolderAccessMode.restricted) {
            return new DocumentAccessResponse(documentId, FolderAccessMode.restricted.name(),
                    FolderAccessMode.restricted.name(), document.getFolderId(), null, null,
                    principals.describe(grants(accessRepository.findByTenantIdAndDocumentIdOrderByCreatedAtAsc(
                            document.getTenantId(), documentId))),
                    mine.name(), folderAccess.canManage(mine));
        }
        if (document.getFolderId() == null) {
            return new DocumentAccessResponse(documentId, FolderAccessMode.inherit.name(),
                    FolderAccessMode.everyone.name(), null, null, null, List.of(), mine.name(),
                    folderAccess.canManage(mine));
        }
        // Follows its folder - show what the folder says.
        FolderAccessResponse folder = folderAccess.getAccess(document.getFolderId());
        UUID ruleId = folder.inheritedFromFolderId() != null ? folder.inheritedFromFolderId()
                : !FolderAccessMode.inherit.name().equals(folder.mode()) ? document.getFolderId() : null;
        String ruleName = folder.inheritedFromName() != null ? folder.inheritedFromName()
                : ruleId != null ? view.folders().folder(ruleId).map(Folder::getFolderName).orElse(null) : null;
        return new DocumentAccessResponse(documentId, FolderAccessMode.inherit.name(), folder.effectiveMode(),
                document.getFolderId(), ruleId, ruleName, folder.entries(), mine.name(), folderAccess.canManage(mine));
    }

    /**
     * Gives the document its own list ({@code restricted}) or makes it follow
     * its folder again ({@code inherit}). Needs manage on the document (the
     * controller checks the permission code); restricting it keeps the
     * person doing it as a manager.
     */
    @Transactional
    public DocumentAccessResponse updateAccess(UUID documentId, UpdateFolderAccessRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        Document document = require(forCaller(), find(documentId), FolderAccessLevel.manage);
        FolderAccessMode mode = AccessPrincipals.parseEnum(FolderAccessMode.class, request.mode(), "access mode");
        if (mode == FolderAccessMode.everyone) {
            throw FolderException.badRequest("FOLDER_ACCESS_INVALID",
                    "A document follows its folder or has its own list - open its folder to everyone instead.");
        }

        Map<String, Grant> wanted = new LinkedHashMap<>();
        if (mode == FolderAccessMode.restricted) {
            wanted = principals.parse(request.entries());
            if (!folderAccess.callerIsAdmin()) {
                principals.keepCallerAsManager(wanted);
            }
        }

        List<Grant> before = grants(accessRepository.findByTenantIdAndDocumentIdOrderByCreatedAtAsc(tenantId, documentId));
        Map<String, Object> previous = AccessPrincipals.snapshot(document.getAccessMode(), before);
        document.setAccessMode(mode);
        document.setUpdatedAt(OffsetDateTime.now());
        document.setUpdatedBy(TenantContext.getUserId());
        documentRepository.save(document);
        accessRepository.deleteByDocument(tenantId, documentId);
        accessRepository.saveAll(wanted.values().stream().map(g -> DocumentAccessEntry.builder()
                .tenantId(tenantId)
                .documentId(documentId)
                .principalType(g.type())
                .principalId(g.principalId())
                .accessLevel(g.level())
                .createdBy(TenantContext.getUserId())
                .build()).toList());

        // Whoever is newly on the list is told the document was shared with them (3.2, N10); the audit entry
        // records that, and whether the sharer chose to email them and add a message.
        Optional<AccessGrantedEvent> granted = AccessGrantedEvent.of("document", documentId, document.getTitle(),
                before, wanted.values(), request.notifyByEmail(), request.message());
        Map<String, Object> current = AccessPrincipals.snapshot(mode, wanted.values());
        granted.ifPresent(e -> current.put("sharedNotification",
                Map.of("emailed", e.emailPeople(), "messageIncluded", e.message() != null)));
        auditService.event(AuditActionCatalog.DOCUMENT_ACCESS_CHANGED)
                .objectType(AuditObjectTypes.DOCUMENT)
                .objectId(documentId)
                .resourceName(document.getTitle())
                .outcome(AuditOutcome.SUCCESS)
                .previousValue(previous)
                .newValue(current)
                .log();
        granted.ifPresent(events::publishEvent);
        // Answer from what was just written. Re-authorising the caller through getAccess() here would read their access
        // entries from a cache keyed to the state BEFORE this change: someone who has just made their own open document
        // private again would be told it does not exist, and the change rolled back.
        return describe(forCaller(), document, mode == FolderAccessMode.restricted
                ? FolderAccessLevel.manage : forCaller().level(document));
    }

    private Document find(UUID documentId) {
        return documentRepository.findByDocumentIdAndTenantIdAndDeletedFalse(documentId, TenantContext.getTenantId())
                .orElseThrow(() -> new ResourceNotFoundException("Document", documentId));
    }

    private static List<Grant> grants(List<DocumentAccessEntry> entries) {
        return entries.stream().map(e -> new Grant(e.getPrincipalType(), e.getPrincipalId(), e.getAccessLevel()))
                .toList();
    }
}
