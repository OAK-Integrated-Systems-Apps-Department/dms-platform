package com.oak.dms.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Authorization coverage guard (no database needed). Every HTTP endpoint must either carry {@code @PreAuthorize} (on the
 * method or its controller) or appear in {@link #REVIEWED} with the mechanism that protects it. Adding an endpoint with
 * neither fails this test, so "forgot to protect it" cannot reach main unnoticed. The list is the result of reading each of
 * these endpoints and the service behind it; the mechanism named is checked by that flow's own integration tests.
 * <p>
 * SELF = acts only on the caller's own data; SERVICE = the service enforces tenant and resource access; KEY / SECRET /
 * TOKEN / INTERNAL = authenticated by a credential other than the Keycloak session (permitted in
 * SecurityConfig.PUBLIC_ENDPOINTS, refusing everything without it); PUBLIC = the sign-in flow itself.
 */
class ControllerAuthorizationCoverageTest {

    private static final Map<String, String> REVIEWED = new TreeMap<>();

    static {
        REVIEWED.put("DocumentCommentController#get", "SERVICE: tenant-scoped lookup (404), mention or documents.view + document access [GET /api/v1/comments/{commentId}]");
        REVIEWED.put("DocumentCommentController#myMentions", "SERVICE: tenant-scoped lookup (404), mention or documents.view + document access [GET /api/v1/mentions/my]");
        REVIEWED.put("DashboardController#dashboard", "SELF: caller-scoped; cache key holds organisation, user and permission fingerprint [GET /api/v1/dashboard]");
        REVIEWED.put("DashboardController#impact", "SELF: caller-scoped; cache key holds organisation, user and permission fingerprint [GET /api/v1/dashboard/impact]");
        REVIEWED.put("OcrInternalContentController#content", "INTERNAL: shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly [GET /internal/v1/ocr/versions/{versionId}/content]");
        REVIEWED.put("OcrInternalContentController#putOutput", "INTERNAL: shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly [PUT /internal/v1/ocr]");
        REVIEWED.put("OcrInternalContentController#putRendition", "INTERNAL: shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly [PUT /internal/v1/ocr]");
        REVIEWED.put("WopiController#checkFileInfo", "INTERNAL: signed, expiring, document-bound WOPI token; live state re-checked [GET /internal/v1/wopi/files/{documentId}]");
        REVIEWED.put("WopiController#getFile", "INTERNAL: signed, expiring, document-bound WOPI token; live state re-checked [GET /internal/v1/wopi/files/{documentId}/contents]");
        REVIEWED.put("WopiController#putFile", "INTERNAL: signed, expiring, document-bound WOPI token; live state re-checked [POST /internal/v1/wopi/files/{documentId}/contents]");
        REVIEWED.put("NotificationInboxController#list", "SELF: every query filtered by the caller tenant and user id [GET /api/v1/notifications]");
        REVIEWED.put("NotificationInboxController#markRead", "SELF: every query filtered by the caller tenant and user id [POST /api/v1/notifications/{notificationId}/read]");
        REVIEWED.put("NotificationInboxController#markAllRead", "SELF: every query filtered by the caller tenant and user id [POST /api/v1/notifications/read-all]");
        REVIEWED.put("ScanGatewayController#heartbeat", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway/heartbeat]");
        REVIEWED.put("ScanGatewayController#claimCheck", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway/checks/claim]");
        REVIEWED.put("ScanGatewayController#checkResult", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway/checks/{checkId}/result]");
        REVIEWED.put("ScanGatewayController#update", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [GET /api/v1/scan-gateway/update]");
        REVIEWED.put("ScanGatewayController#updateFile", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator); serves only files in the verified list [GET /api/v1/scan-gateway/update/file/{id}]");
        REVIEWED.put("ScanGatewayController#claim","KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway/jobs/claim]");
        REVIEWED.put("ScanGatewayController#status", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway/jobs/{jobId}/status]");
        REVIEWED.put("ScanGatewayController#jobDocument", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway]");
        REVIEWED.put("ScanGatewayController#sourceDocument", "KEY: per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) [POST /api/v1/scan-gateway]");
        REVIEWED.put("ScanCallbackController#receive", "SECRET: provider shared secret, constant-time compare; can only trigger a re-check [POST /api/v1/scanning/callbacks]");
        REVIEWED.put("AuthController#isMfaRequired", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [GET /api/v1/auth/mfa-required]");
        REVIEWED.put("AuthController#refresh", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [POST /api/v1/auth/refresh]");
        REVIEWED.put("AuthController#logout", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [POST /api/v1/auth/logout]");
        REVIEWED.put("AuthController#forgotPassword", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [POST /api/v1/auth/forgot-password]");
        REVIEWED.put("AuthController#validateResetToken", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [GET /api/v1/auth/reset-password/validate]");
        REVIEWED.put("AuthController#resetPassword", "PUBLIC: sign-in flow; rate limited, returns nothing without credentials or tokens [POST /api/v1/auth/reset-password]");
        REVIEWED.put("PortalController#invite", "TOKEN: guest signed token or invite token; lockout on failures [GET /api/v1/public/portal/invite/{token}]");
        REVIEWED.put("PortalController#accept", "TOKEN: guest signed token or invite token; lockout on failures [POST /api/v1/public/portal/accept-invite]");
        REVIEWED.put("PortalController#login", "TOKEN: guest signed token or invite token; lockout on failures [POST /api/v1/public/portal/login]");
        REVIEWED.put("PortalController#me", "TOKEN: guest signed token or invite token; lockout on failures [GET /api/v1/public/portal/me]");
        REVIEWED.put("PortalController#items", "TOKEN: guest signed token or invite token; lockout on failures [GET /api/v1/public/portal/items]");
        REVIEWED.put("PortalController#content", "TOKEN: guest signed token or invite token; lockout on failures [GET /api/v1/public/portal/content]");
        REVIEWED.put("PublicShareController#info", "TOKEN: share-link token (+password, signed access token) re-checked against the database [GET /api/v1/public/share/{token}]");
        REVIEWED.put("PublicShareController#open", "TOKEN: share-link token (+password, signed access token) re-checked against the database [POST /api/v1/public/share/{token}/open]");
        REVIEWED.put("PublicShareController#items", "TOKEN: share-link token (+password, signed access token) re-checked against the database [GET /api/v1/public/share/{token}/items]");
        REVIEWED.put("PublicShareController#content", "TOKEN: share-link token (+password, signed access token) re-checked against the database [GET /api/v1/public/share/{token}/content]");
        REVIEWED.put("SharingController#settings", "SERVICE: tenant policy read; activity checked per target or by the sharing-activity permission [GET /api/v1/sharing/settings]");
        REVIEWED.put("SharingController#events", "SERVICE: tenant policy read; activity checked per target or by the sharing-activity permission [GET /api/v1/sharing/events]");
        REVIEWED.put("UserController#provisionCurrentUser", "SELF: JWT identity only; acts on the caller, never on a path-supplied user [POST /api/v1/users/me/provision]");
        REVIEWED.put("UserController#getCurrentUser", "SELF: JWT identity only; acts on the caller, never on a path-supplied user [GET /api/v1/users/me]");
        REVIEWED.put("UserController#getMyIdentity", "SELF: JWT identity only; acts on the caller, never on a path-supplied user [GET /api/v1/users/me/identity]");
        REVIEWED.put("UserController#updateMyIdentity", "SELF: JWT identity only; acts on the caller, never on a path-supplied user [PUT /api/v1/users/me/identity]");
        REVIEWED.put("UserController#changeMyPassword", "SELF: JWT identity only; acts on the caller, never on a path-supplied user [POST /api/v1/users/me/password]");
        REVIEWED.put("WorkflowInfoRequestController#withdraw", "SERVICE: requireVisible (404) / requester-only withdraw [POST /api/v1/workflow/info-requests/{id}/withdraw]");
        REVIEWED.put("WorkflowInfoRequestController#forInstance", "SERVICE: requireVisible (404) / requester-only withdraw [GET /api/v1/workflow/instances/{id}/info-requests]");
        REVIEWED.put("WorkflowInstanceController#get", "SERVICE: findOwned (tenant, 404) + requireVisible; remove only by the person who attached it [GET /api/v1/workflow/instances/{id}]");
        REVIEWED.put("WorkflowInstanceController#timeline", "SERVICE: findOwned (tenant, 404) + requireVisible; remove only by the person who attached it [GET /api/v1/workflow/instances/{id}/actions]");
        REVIEWED.put("WorkflowInstanceController#supportingDocuments", "SERVICE: findOwned (tenant, 404) + requireVisible; remove only by the person who attached it [GET /api/v1/workflow/instances/{id}/supporting-documents]");
        REVIEWED.put("WorkflowInstanceController#removeSupportingDocument", "SERVICE: findOwned (tenant, 404) + requireVisible; remove only by the person who attached it [DELETE /api/v1/workflow/instances/{id}/supporting-documents/{supportingDocumentId}]");
        REVIEWED.put("WorkflowTaskController#myTaskCount", "SELF: count of the caller own tasks [GET /api/v1/workflow/tasks/my/count]");
        REVIEWED.put("AuthController#login", "PUBLIC: sign-in flow; rate limited, issues a session only for valid credentials [POST /api/v1/auth/login]");
        REVIEWED.put("BookmarkController#remove", "SELF: SQL filtered by tenant, caller user and document [DELETE /api/v1/bookmarks/{documentId}]");
        REVIEWED.put("BookmarkController#updateNote", "SELF: SQL filtered by tenant, caller user and document [PUT /api/v1/bookmarks/{documentId}]");
        REVIEWED.put("ImpersonationController#stop", "SELF: ends the caller's own active session; ImpersonationService refuses when none is active [POST /api/v1/impersonation/stop]");
        REVIEWED.put("NotificationInboxController#archive", "SELF: filtered by the caller tenant and user id [notifications archive]");
        REVIEWED.put("NotificationInboxController#preferences", "SELF: the caller's own preferences [notifications preferences]");
        REVIEWED.put("NotificationInboxController#unreadCount", "SELF: count for the caller tenant and user id [notifications unread-count]");
        REVIEWED.put("NotificationInboxController#updatePreference", "SELF: the caller's own preference [notifications preference update]");
        REVIEWED.put("PreviewController#policy", "SELF: read of the caller's own organisation policy, needed to render any preview (write is permission-gated) [GET /api/v1/preview/policy]");
        REVIEWED.put("ScanGatewayController#pair", "TOKEN: one-time pairing code (10 min, single use, throttled per client); no session needed [POST /api/v1/scan-gateway/pair]");
        REVIEWED.put("SharingController#confidential", "SERVICE: ConfidentialService: tenant admin or someone who manages the target (404 if it cannot be seen, 403 if not managed); clearing is admin-only; audited [PUT /api/v1/sharing/confidential]");
        REVIEWED.put("UserController#getMyPlatformRoles", "SELF: roles from the caller's own validated JWT [GET /api/v1/users/me/platform-roles]");
        REVIEWED.put("UserController#updateCurrentUser", "SELF: updates the caller's own profile only [PUT /api/v1/users/me]");
        REVIEWED.put("UserPreferencesController#get", "SELF: the caller's own preferences [GET /api/v1/users/me/preferences]");
        REVIEWED.put("UserPreferencesController#save", "SELF: the caller's own preferences [PUT /api/v1/users/me/preferences]");
        REVIEWED.put("WorkflowInfoRequestController#respond", "SERVICE: requireRequestedPerson: only the person asked; tenant-scoped locked lookup [POST /api/v1/workflow/info-requests/{id}/respond]");
        REVIEWED.put("WorkflowInfoRequestController#decline", "SERVICE: requireRequestedPerson: only the person asked [POST /api/v1/workflow/info-requests/{id}/decline]");
        REVIEWED.put("WorkflowInfoRequestController#reassign", "SERVICE: only the submitter or a tenant admin (WORKFLOW_INFO_REASSIGN_FORBIDDEN); tenant-scoped [POST /api/v1/workflow/info-requests/{id}/reassign]");
        REVIEWED.put("WorkflowInfoRequestController#mine", "SELF: requests addressed to the caller (tenant and user filtered) [GET /api/v1/workflow/info-requests/mine]");
        REVIEWED.put("WorkflowInstanceController#supportingDocumentContent", "SERVICE: requireVisible (404), then documents.view and the caller's own document access on the pinned version [GET /api/v1/workflow/instances/{id}/supporting-documents/{sid}/content]");
        REVIEWED.put("WorkflowTaskController#myTasks", "SELF: tasks of the caller (tenant and user filtered) [GET /api/v1/workflow/tasks/my]");
    }

    private static final List<Class<? extends Annotation>> MAPPINGS = List.of(
            GetMapping.class, PostMapping.class, PutMapping.class, DeleteMapping.class, PatchMapping.class, RequestMapping.class);

    @Test
    void everyEndpointIsAuthorizedOrReviewed() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<String> unprotected = new TreeSet<>();
        Set<String> seenReviewed = new TreeSet<>();
        int endpoints = 0;
        for (var bd : scanner.findCandidateComponents("com.oak.dms")) {
            Class<?> controller = Class.forName(((AnnotatedBeanDefinition) bd).getMetadata().getClassName());
            boolean classProtected = AnnotatedElementUtils.hasAnnotation(controller, PreAuthorize.class);
            for (Method m : controller.getDeclaredMethods()) {
                boolean isEndpoint = MAPPINGS.stream().anyMatch(a -> AnnotatedElementUtils.hasAnnotation(m, a));
                if (!isEndpoint) continue;
                endpoints++;
                String key = controller.getSimpleName() + "#" + m.getName();
                if (classProtected || AnnotatedElementUtils.hasAnnotation(m, PreAuthorize.class)) continue;
                if (REVIEWED.containsKey(key)) seenReviewed.add(key);
                else unprotected.add(key);
            }
        }
        assertThat(endpoints).as("controllers were found").isGreaterThan(100);
        assertThat(unprotected)
                .as("endpoints with neither @PreAuthorize nor an entry in REVIEWED - protect them, or review and list them")
                .isEmpty();
        assertThat(REVIEWED.keySet())
                .as("REVIEWED entries that no longer exist or are now @PreAuthorize-protected - remove them")
                .allMatch(seenReviewed::contains);
    }
}
