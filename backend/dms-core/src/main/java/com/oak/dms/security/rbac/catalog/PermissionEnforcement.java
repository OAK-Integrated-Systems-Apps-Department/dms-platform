package com.oak.dms.security.rbac.catalog;

import java.util.Map;

/**
 * Which catalogue permission codes actually do anything (QA-019). The catalogue (V7/V10/V15 seeds) lists 264 codes, but
 * only 138 are checked by some endpoint; granting any of the others has no effect, which a role editor must not hide.
 * <ul>
 *   <li>{@link Status#ENFORCED} - checked by at least one endpoint or service (not listed below; the default).</li>
 *   <li>{@link Status#DEPRECATED} - superseded by granular codes (V15/V20); kept so existing roles keep loading.</li>
 *   <li>{@link Status#REDUNDANT} - the capability exists but is enforced through a different code or mechanism, so this
 *       code is not honoured.</li>
 *   <li>{@link Status#RESERVED} - belongs to a feature that is not built yet; no endpoint exists to protect.</li>
 * </ul>
 * Nothing is deleted or ignored on assignment - existing roles and assignments keep working exactly as before; this only
 * labels. The list is the QA inventory ({@code qa-evidence/coverage/permission_inventory.csv}); {@code
 * PermissionEnforcementCatalogTest} fails if a listed code is in fact enforced or an unlisted one is not.
 */
public final class PermissionEnforcement {

    public enum Status {
        ENFORCED, DEPRECATED, REDUNDANT, RESERVED;

        public String wire() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private static final Map<String, Status> NOT_ENFORCED = Map.ofEntries(
            Map.entry("abdr.configure-audit-alert-rules.create", Status.RESERVED),
            Map.entry("abdr.configure-audit-alert-rules.delete", Status.RESERVED),
            Map.entry("abdr.configure-audit-alert-rules.update", Status.RESERVED),
            Map.entry("asm.configure-authentication-policy.mfa-policy", Status.RESERVED),
            Map.entry("asm.configure-authentication-policy.password-policy", Status.RESERVED),
            Map.entry("asm.configure-authentication-policy.session-lockout-policy", Status.RESERVED),
            Map.entry("asm.manage-roles-permissions.assign-role-to-user", Status.REDUNDANT),
            Map.entry("asm.monitor-security-events.configure-anomaly-rules", Status.RESERVED),
            Map.entry("asm.monitor-security-events.resolve-alert", Status.RESERVED),
            Map.entry("asm.monitor-security-events.view-security-feed", Status.RESERVED),
            Map.entry("asm.view-audit-log.export", Status.REDUNDANT),
            Map.entry("asm.view-audit-log.search-filter", Status.REDUNDANT),
            Map.entry("asm.view-audit-log.view", Status.REDUNDANT),
            Map.entry("bd.bookmark-unbookmark-documents.remove-bookmark", Status.REDUNDANT),
            Map.entry("brdr.execute-disaster-recovery-procedure.failback", Status.RESERVED),
            Map.entry("brdr.execute-disaster-recovery-procedure.failover", Status.RESERVED),
            Map.entry("brdr.initiate-restoration.full-tenant", Status.RESERVED),
            Map.entry("brdr.initiate-restoration.single-document", Status.RESERVED),
            Map.entry("brdr.manage-backup-configuration.configure-schedule", Status.RESERVED),
            Map.entry("brdr.manage-backup-configuration.configure-storage-location", Status.RESERVED),
            Map.entry("brdr.manage-backup-configuration.view-job-status", Status.RESERVED),
            Map.entry("crg.generate-custom-reports.build", Status.RESERVED),
            Map.entry("crg.generate-custom-reports.run", Status.RESERVED),
            Map.entry("crg.manage-report-templates.create", Status.RESERVED),
            Map.entry("crg.manage-report-templates.delete", Status.RESERVED),
            Map.entry("crg.manage-report-templates.update", Status.RESERVED),
            Map.entry("crg.schedule-automated-reports.create-schedule", Status.RESERVED),
            Map.entry("crg.schedule-automated-reports.update-cancel-schedule", Status.RESERVED),
            Map.entry("de.manage-encryption-keys.revoke-key", Status.REDUNDANT),
            Map.entry("de.view-encryption-audit-log.export", Status.REDUNDANT),
            Map.entry("de.view-encryption-audit-log.view", Status.REDUNDANT),
            Map.entry("dfup.configure-duplicate-detection-rules.configure-method", Status.REDUNDANT),
            Map.entry("dfup.configure-duplicate-detection-rules.set-policy", Status.REDUNDANT),
            Map.entry("dfup.resolve-duplicate-uploads.resolve", Status.REDUNDANT),
            Map.entry("dfup.resolve-duplicate-uploads.view-results", Status.REDUNDANT),
            Map.entry("dlm.approve-document-disposal.approve", Status.REDUNDANT),
            Map.entry("dlm.approve-document-disposal.reject", Status.REDUNDANT),
            Map.entry("dlm.archive-documents.archive", Status.REDUNDANT),
            Map.entry("dlm.archive-documents.unarchive", Status.REDUNDANT),
            Map.entry("dlm.publish-documents.publish", Status.RESERVED),
            Map.entry("dlm.publish-documents.unpublish", Status.RESERVED),
            Map.entry("dlm.restore-documents", Status.REDUNDANT),
            Map.entry("dlm.review-approve-documents.approve", Status.REDUNDANT),
            Map.entry("dlm.review-approve-documents.reject", Status.REDUNDANT),
            Map.entry("dlm.review-approve-documents.request-changes", Status.REDUNDANT),
            Map.entry("dlm.review-approve-documents.review", Status.REDUNDANT),
            Map.entry("dma.configure-migration-mapping.create-mapping", Status.RESERVED),
            Map.entry("dma.configure-migration-mapping.update-mapping", Status.RESERVED),
            Map.entry("dma.configure-migration-mapping.validate-mapping", Status.RESERVED),
            Map.entry("dma.run-commit-migration-batch.commit", Status.RESERVED),
            Map.entry("dma.run-commit-migration-batch.dry-run", Status.RESERVED),
            Map.entry("dma.run-commit-migration-batch.rollback", Status.RESERVED),
            Map.entry("dma.view-migration-history.export", Status.RESERVED),
            Map.entry("dma.view-migration-history.view", Status.RESERVED),
            Map.entry("dot.transfer-document-ownership.approve-transfer", Status.REDUNDANT),
            Map.entry("dprm.configure-preview-security-policy.configure-rendition-formats", Status.RESERVED),
            Map.entry("dprm.view-document-preview", Status.REDUNDANT),
            Map.entry("drm.manage-document-relationships.view-graph", Status.RESERVED),
            Map.entry("dsc.manage-tag-taxonomy.create-tag", Status.RESERVED),
            Map.entry("dsc.manage-tag-taxonomy.delete-tag", Status.RESERVED),
            Map.entry("dsc.manage-tag-taxonomy.merge-tags", Status.RESERVED),
            Map.entry("dsc.manage-tag-taxonomy.update-tag", Status.RESERVED),
            Map.entry("dsi.manage-signature-configuration.configure-provider", Status.RESERVED),
            Map.entry("dsi.manage-signature-configuration.configure-workflow-rules", Status.RESERVED),
            Map.entry("dsi.sign-documents.request-external-signature", Status.RESERVED),
            Map.entry("dsi.view-signature-history.export", Status.RESERVED),
            Map.entry("dsr.manage-saved-search-presets.share", Status.RESERVED),
            Map.entry("dvc.protect-versions.lock", Status.RESERVED),
            Map.entry("dvc.protect-versions.unlock", Status.RESERVED),
            Map.entry("dvc.view-version-history.compare", Status.RESERVED),
            Map.entry("dw.configure-watermark-policy.toggle-by-type", Status.RESERVED),
            Map.entry("dw.view-watermark-audit-log.export", Status.RESERVED),
            Map.entry("dw.view-watermark-audit-log.view", Status.RESERVED),
            Map.entry("fie.bulk-export-documents.configure-format", Status.DEPRECATED),
            Map.entry("fie.bulk-export-documents.select-documents", Status.DEPRECATED),
            Map.entry("fie.bulk-import-documents.execute-import", Status.DEPRECATED),
            Map.entry("fie.bulk-import-documents.map-fields", Status.DEPRECATED),
            Map.entry("fie.bulk-import-documents.validate-preview", Status.DEPRECATED),
            Map.entry("iam.manage-api-access-keys.configure-scopes-limits", Status.RESERVED),
            Map.entry("iam.manage-api-access-keys.generate-key", Status.RESERVED),
            Map.entry("iam.manage-api-access-keys.revoke-key", Status.RESERVED),
            Map.entry("iam.manage-third-party-connectors.configure", Status.RESERVED),
            Map.entry("iam.manage-third-party-connectors.disable", Status.RESERVED),
            Map.entry("iam.manage-third-party-connectors.install-enable", Status.RESERVED),
            Map.entry("iam.manage-webhook-subscriptions.create", Status.RESERVED),
            Map.entry("iam.manage-webhook-subscriptions.delete", Status.RESERVED),
            Map.entry("iam.manage-webhook-subscriptions.update", Status.RESERVED),
            Map.entry("iam.view-integration-activity-log.export", Status.RESERVED),
            Map.entry("iam.view-integration-activity-log.view", Status.RESERVED),
            Map.entry("mdtm.manage-content-types.delete", Status.RESERVED),
            Map.entry("n.configure-escalation-thresholds.set-recipients", Status.RESERVED),
            Map.entry("n.configure-escalation-thresholds.set-threshold", Status.RESERVED),
            Map.entry("n.configure-notification-rules.create", Status.RESERVED),
            Map.entry("n.configure-notification-rules.delete", Status.RESERVED),
            Map.entry("n.configure-notification-rules.update", Status.RESERVED),
            Map.entry("omd.export-operational-reports", Status.RESERVED),
            Map.entry("omd.view-operational-dashboard", Status.RESERVED),
            Map.entry("os.configure-ocr-zones-templates.create-template", Status.RESERVED),
            Map.entry("os.configure-ocr-zones-templates.delete-template", Status.RESERVED),
            Map.entry("os.configure-ocr-zones-templates.update-template", Status.RESERVED),
            Map.entry("otua.manage-org-settings.configure-policies", Status.RESERVED),
            Map.entry("otua.manage-org-settings.manage-branding", Status.RESERVED),
            Map.entry("otua.manage-org-settings.update-profile", Status.RESERVED),
            Map.entry("otua.manage-tenants.create-tenant", Status.REDUNDANT),
            Map.entry("otua.manage-tenants.delete-tenant", Status.REDUNDANT),
            Map.entry("otua.manage-tenants.suspend-reactivate-tenant", Status.REDUNDANT),
            Map.entry("otua.manage-tenants.update-tenant", Status.REDUNDANT),
            Map.entry("otua.manage-tenants.view-tenant", Status.REDUNDANT),
            Map.entry("otua.manage-users.activate-deactivate", Status.DEPRECATED),
            Map.entry("otua.manage-users.bulk-import", Status.DEPRECATED),
            Map.entry("otua.view-tenant-usage.export", Status.RESERVED),
            Map.entry("otua.view-tenant-usage.view", Status.RESERVED),
            Map.entry("role.manage", Status.DEPRECATED),
            Map.entry("role.view", Status.DEPRECATED),
            Map.entry("sea.revoke-share-links.revoke-bulk", Status.REDUNDANT),
            Map.entry("sea.view-sharing-activity-log.export", Status.RESERVED),
            Map.entry("shad.export-system-health-reports", Status.RESERVED),
            Map.entry("user.manage", Status.DEPRECATED),
            Map.entry("user.view", Status.DEPRECATED),
            Map.entry("vmsbdi.manage-scanning-configuration.configure-engine", Status.REDUNDANT),
            Map.entry("vmsbdi.manage-scanning-configuration.configure-quarantine-rules", Status.REDUNDANT),
            Map.entry("vmsbdi.manage-scanning-configuration.configure-schedule", Status.REDUNDANT),
            Map.entry("vmsbdi.review-quarantined-files.delete-file", Status.REDUNDANT),
            Map.entry("vmsbdi.review-quarantined-files.release-file", Status.REDUNDANT),
            Map.entry("vmsbdi.review-quarantined-files.view-quarantine", Status.REDUNDANT),
            Map.entry("wa.view-workflow-audit-trail.export", Status.RESERVED)
    );

    private PermissionEnforcement() {
    }

    public static Status of(String permissionCode) {
        return NOT_ENFORCED.getOrDefault(permissionCode, Status.ENFORCED);
    }

    public static Map<String, Status> notEnforced() {
        return NOT_ENFORCED;
    }
}
