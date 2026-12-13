package com.oak.dms.tenant.dto;

import java.util.List;

/**
 * Outcome of taking administrator access away from someone. The role is already removed when this is returned;
 * {@code warnings} lists follow-up steps that did not complete (same codes as {@link TenantAdminPasswordResetResult}).
 */
public record TenantAdminRemovalResult(boolean adminAccessRemoved, List<String> warnings) {
}
