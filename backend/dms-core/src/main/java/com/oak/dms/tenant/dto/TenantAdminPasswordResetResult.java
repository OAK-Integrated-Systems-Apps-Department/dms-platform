package com.oak.dms.tenant.dto;

import java.util.List;

/**
 * What a password-reset-link request actually did. {@code resetEmailSent} is the reset itself; {@code warnings} lists, as
 * fixed codes, the follow-up steps that did not complete although the email went out: SESSIONS_NOT_ENDED,
 * ACCESS_TOKENS_NOT_REVOKED, AUDIT_NOT_RECORDED. Never carries a token or message text.
 */
public record TenantAdminPasswordResetResult(boolean resetEmailSent, List<String> warnings) {
}
