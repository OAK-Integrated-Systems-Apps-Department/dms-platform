package com.oak.dms.security.rbac.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Public API representation of a {@link com.oak.dms.security.rbac.entity.Permission}.
 * actionCode/moduleId/moduleCode are denormalized from the related
 * {@link com.oak.dms.security.rbac.entity.PermissionAction} and
 * {@link com.oak.dms.security.rbac.entity.PermissionModule} rows so a client can
 * render "MODULE / ACTION" (replacing the old free-text `category` field)
 * without a second round trip - see {@link com.oak.dms.security.rbac.mapper.PermissionMapper}.
 * {@code actionName}/{@code moduleName} are the same rows' human-readable
 * labels (e.g. actionCode "MANAGE_ROLES_AND_PERMISSIONS" / actionName
 * "Manage Roles & Permissions"), denormalized the same way, so a client
 * can show a friendly label instead of the machine code without a second
 * round trip either.
 * <p>
 * {@code shared} is {@code true} for the platform's default catalog
 * (visible to and usable by every tenant) and {@code false} for a
 * permission a tenant created themselves (visible only to that tenant -
 * a caller only ever sees their own, so if this is false it's always
 * theirs). It's a derived convenience (`tenantId == null`) rather than
 * making the client compare `tenantId` against its own, since the client
 * has no reliable way to know "my own tenant id" to compare against in
 * every context this response is used from. Only permissions where
 * {@code shared} is false can be edited or deleted - see
 * {@link com.oak.dms.security.rbac.service.impl.PermissionServiceImpl#updatePermission}.
 * <p>
 * {@code deprecated} is true for a permission kept only for backward
 * compatibility (currently just the 4 original coarse codes) - clients
 * should still show it wherever a role already holds it, but omit it from
 * pickers used to grant new permissions.
 */
public record PermissionResponse(
        UUID permissionId,
        String permissionCode,
        String name,
        String description,
        boolean shared,
        UUID actionId,
        String actionCode,
        String actionName,
        UUID moduleId,
        String moduleCode,
        String moduleName,
        boolean deprecated,
        /** enforced | deprecated | redundant | reserved - whether granting this code has any effect (QA-019). */
        String enforcement,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
