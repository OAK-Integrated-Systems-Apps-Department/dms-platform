package com.oak.dms.tenant.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One administrator of a tenant, as the platform administrator sees them in the organisation list:
 * who they are, whether they have finished setting up their account, and when they last signed in.
 */
public record TenantAdminResponse(
        UUID userId,
        String username,
        String email,
        String firstName,
        String lastName,
        String displayName,
        /** active, locked or disabled. */
        String status,
        /** The administrator has set their own password (accepted the invitation). */
        boolean verified,
        OffsetDateTime lastLoginAt,
        OffsetDateTime createdAt,
        /** They have accepted their invitation: signed in once, or chosen their own password. Pending invitations are not. */
        boolean activated,
        /** Follow-ups that did not complete (for example INVITATION_NOT_SENT after adding); empty in the list. */
        java.util.List<String> warnings
) {
    public TenantAdminResponse withWarnings(java.util.List<String> warnings) {
        return new TenantAdminResponse(userId, username, email, firstName, lastName, displayName, status, verified,
                lastLoginAt, createdAt, activated, java.util.List.copyOf(warnings));
    }

}
