package com.oak.dms.folder;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.folder.AccessPrincipals.Grant;
import com.oak.dms.folder.dto.FolderDtos.AccessPrincipal;
import com.oak.dms.folder.dto.FolderDtos.FolderAccessEntryResponse;
import com.oak.dms.folder.dto.FolderDtos.FolderAccessResponse;
import com.oak.dms.folder.dto.FolderDtos.UpdateFolderAccessRequest;
import com.oak.dms.security.auth.AuthorizationService;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.security.rbac.catalog.PermissionCodes;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Folder access control (Module DSC, V53): who can get into which folder,
 * and the checks every folder and document operation runs through. See
 * {@link FolderAccessView} for how a folder's access is worked out.
 * <p>
 * A folder the caller can't see answers 404 everywhere, exactly as if it
 * didn't exist - its name and contents never leak. One they can see but
 * not change answers 403. Needs {@link TenantContext}.
 */
@Service
@RequiredArgsConstructor
public class FolderAccessService {

    private final FolderRepository folderRepository;
    private final FolderAccessRepository accessRepository;
    private final AccessPrincipals principals;
    private final AuthorizationService authorizationService;
    private final AuditService auditService;
    private final AccessCache cache;
    private final ApplicationEventPublisher events;

    /**
     * The caller's access to every folder of their tenant. The folder tree and the caller's entries
     * come from {@link AccessCache} while nothing access-related has changed; admin status is always
     * the caller's own, from their token.
     */
    @Transactional(readOnly = true)
    public FolderAccessView forCaller() {
        return forUser(TenantContext.getTenantId(), TenantContext.getUserId(), authorizationService.isTenantAdmin());
    }

    /**
     * {@link #forCaller()} worked out for someone else - what a mentioned
     * person or a candidate in a people picker could open. The caller passes
     * {@code admin} because tenant-admin status comes from Keycloak: one
     * lookup for a single user ({@code UserPermissions#isTenantAdmin}), or
     * one list for a whole picker ({@code UserPermissions#tenantAdminIds}).
     */
    @Transactional(readOnly = true)
    public FolderAccessView forUser(UUID tenantId, UUID userId, boolean admin) {
        return forUser(tenantId, userId, admin, tenantFolders(tenantId));
    }

    /**
     * {@link #forUser(UUID, UUID, boolean)} over a folder list already in
     * hand - for working several people out at once, so the tree is read once
     * rather than once per person (the cache can't help inside a read-write
     * transaction, which never stores).
     */
    @Transactional(readOnly = true)
    public FolderAccessView forUser(UUID tenantId, UUID userId, boolean admin, List<Folder> folders) {
        Map<UUID, FolderAccessLevel> granted = Map.of();
        // Only look their entries up when something is actually restricted.
        if (!admin && folders.stream().anyMatch(f -> f.getAccessMode() == FolderAccessMode.restricted)) {
            granted = cache.folderGrants(tenantId, userId, () -> {
                Map<UUID, FolderAccessLevel> best = new HashMap<>();
                for (FolderAccessEntry entry : accessRepository.findForPrincipals(tenantId, userId,
                        principals.roleIdsOf(tenantId, userId))) {
                    best.merge(entry.getFolderId(), entry.getAccessLevel(), (a, b) -> a.atLeast(b) ? a : b);
                }
                return best;
            });
        }
        return new FolderAccessView(folders, granted, admin);
    }

    /** The tenant's live folders, from {@link AccessCache} while nothing access-related has changed. */
    @Transactional(readOnly = true)
    public List<Folder> tenantFolders(UUID tenantId) {
        return cache.folders(tenantId,
                () -> folderRepository.findByTenantIdAndDeletedFalseOrderByFolderNameAsc(tenantId));
    }

    /** Whether the caller is a tenant admin - full access to every folder and document. */
    public boolean callerIsAdmin() {
        return authorizationService.isTenantAdmin();
    }

    /**
     * A live folder the caller has at least {@code needed} in: 404 when they
     * can't see it (or it doesn't exist), 403 when they can see it but not do this.
     */
    @Transactional(readOnly = true)
    public Folder require(UUID folderId, FolderAccessLevel needed) {
        return require(forCaller(), folderId, needed);
    }

    public Folder require(FolderAccessView view, UUID folderId, FolderAccessLevel needed) {
        Folder folder = view.folder(folderId)
                .filter(f -> view.canSee(f.getFolderId()))
                .orElseThrow(() -> new ResourceNotFoundException("Folder", folderId));
        if (!view.level(folderId).atLeast(needed)) {
            throw denied(folder, needed);
        }
        return folder;
    }

    @Transactional(readOnly = true)
    public FolderAccessResponse getAccess(UUID folderId) {
        FolderAccessView view = forCaller();
        Folder folder = require(view, folderId, FolderAccessLevel.view);
        Folder rule = view.governingFolder(folderId).orElse(null);
        boolean inherited = rule == null || !rule.getFolderId().equals(folderId);
        List<FolderAccessEntryResponse> entries = rule != null && rule.getAccessMode() == FolderAccessMode.restricted
                ? principals.describe(grants(accessRepository.findByTenantIdAndFolderIdOrderByCreatedAtAsc(
                folder.getTenantId(), rule.getFolderId())))
                : List.of();
        FolderAccessLevel mine = view.level(folderId);
        return new FolderAccessResponse(folderId, folder.getAccessMode().name(),
                view.restricted(folderId) ? FolderAccessMode.restricted.name() : FolderAccessMode.everyone.name(),
                inherited && rule != null ? rule.getFolderId() : null,
                inherited && rule != null ? rule.getFolderName() : null,
                entries, mine.name(), canManage(mine));
    }

    /**
     * Replaces the folder's access setting. Needs manage in the folder (the
     * controller checks the permission code). Making a folder restricted
     * always keeps the person doing it as a manager - nobody but an admin can
     * lock themselves out by accident.
     */
    @Transactional
    public FolderAccessResponse updateAccess(UUID folderId, UpdateFolderAccessRequest request) {
        UUID tenantId = TenantContext.getTenantId();
        Folder folder = require(forCaller(), folderId, FolderAccessLevel.manage);
        FolderAccessMode mode = AccessPrincipals.parseEnum(FolderAccessMode.class, request.mode(), "access mode");

        Map<String, Grant> wanted = new LinkedHashMap<>();
        if (mode == FolderAccessMode.restricted) {
            wanted = principals.parse(request.entries());
            if (!authorizationService.isTenantAdmin()) {
                principals.keepCallerAsManager(wanted);
            }
        }

        List<Grant> before = grants(accessRepository.findByTenantIdAndFolderIdOrderByCreatedAtAsc(tenantId, folderId));
        Map<String, Object> previous = AccessPrincipals.snapshot(folder.getAccessMode(), before);
        folder.setAccessMode(mode);
        folder.setUpdatedAt(OffsetDateTime.now());
        folder.setUpdatedBy(TenantContext.getUserId());
        folderRepository.save(folder);
        accessRepository.deleteByFolder(tenantId, folderId);
        accessRepository.saveAll(wanted.values().stream().map(g -> FolderAccessEntry.builder()
                .tenantId(tenantId)
                .folderId(folderId)
                .principalType(g.type())
                .principalId(g.principalId())
                .accessLevel(g.level())
                .createdBy(TenantContext.getUserId())
                .build()).toList());

        // Whoever is newly on the list is told the folder was shared with them (3.2, N10); the audit entry records
        // that, and whether the sharer chose to email them and add a message.
        Optional<AccessGrantedEvent> granted = AccessGrantedEvent.of("folder", folderId, folder.getFolderName(),
                before, wanted.values(), request.notifyByEmail(), request.message());
        Map<String, Object> current = AccessPrincipals.snapshot(mode, wanted.values());
        granted.ifPresent(e -> current.put("sharedNotification",
                Map.of("emailed", e.emailPeople(), "messageIncluded", e.message() != null)));
        auditService.event(AuditActionCatalog.FOLDER_ACCESS_CHANGED)
                .objectType(AuditObjectTypes.FOLDER)
                .objectId(folderId)
                .resourceName(folder.getFolderName())
                .outcome(AuditOutcome.SUCCESS)
                .previousValue(previous)
                .newValue(current)
                .log();
        granted.ifPresent(events::publishEvent);
        return getAccess(folderId);
    }

    /**
     * Makes a just-created top-level folder private to its creator (My Documents): restricted, with only the creator
     * on the list, as a manager. It then stays out of the shared Documents area and nobody else sees it until the
     * creator shares it from its Access setting. Runs in the creating transaction; the access generation trigger
     * (V61) moves on its own, so cached folder views refresh.
     */
    @Transactional
    public void makePrivateToCreator(Folder folder) {
        UUID userId = TenantContext.getUserId();
        folder.setAccessMode(FolderAccessMode.restricted);
        folderRepository.save(folder);
        accessRepository.save(FolderAccessEntry.builder()
                .tenantId(folder.getTenantId())
                .folderId(folder.getFolderId())
                .principalType(FolderAccessEntry.PrincipalType.user)
                .principalId(userId)
                .accessLevel(FolderAccessLevel.manage)
                .createdBy(userId)
                .build());
    }

    /** Users and roles matching {@code q}, for the access picker. */
    @Transactional(readOnly = true)
    public List<AccessPrincipal> searchPrincipals(String q) {
        return principals.search(q);
    }

    /** Manage level plus the permission code - who may change a folder's or document's access. */
    boolean canManage(FolderAccessLevel level) {
        return level.atLeast(FolderAccessLevel.manage)
                && authorizationService.hasPermission(PermissionCodes.DSC_FOLDER_ACCESS_ASSIGN);
    }

    private static FolderException denied(Folder folder, FolderAccessLevel needed) {
        String name = "\"" + folder.getFolderName() + "\"";
        return FolderException.forbidden("FOLDER_ACCESS_DENIED", needed == FolderAccessLevel.manage
                ? "Only people who manage " + name + " can do that."
                : "You can view " + name + " but not change what's in it.");
    }

    private static List<Grant> grants(List<FolderAccessEntry> entries) {
        return entries.stream().map(e -> new Grant(e.getPrincipalType(), e.getPrincipalId(), e.getAccessLevel()))
                .toList();
    }
}
