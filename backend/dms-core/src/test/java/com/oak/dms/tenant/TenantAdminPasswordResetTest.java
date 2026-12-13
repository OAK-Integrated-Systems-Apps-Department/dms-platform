package com.oak.dms.tenant;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.helper.AuditEventBuilder;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.KeycloakIntegrationException;
import com.oak.dms.common.exception.MailDeliveryException;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.security.auth.KeycloakAuthProperties;
import com.oak.dms.security.auth.PasswordResetService;
import com.oak.dms.security.auth.RevokedSessions;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.tenant.dto.TenantAdminPasswordResetResult;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The platform administrator's "send password reset link" for a tenant administrator: relationship checks, the email
 * reset, session revocation, the audit record's content and partial-failure reporting. Mock-only; no Spring, DB or
 * Keycloak.
 */
class TenantAdminPasswordResetTest {

    private final UUID tenantId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID keycloakId = UUID.randomUUID();

    private TenantRepository tenants;
    private UserRepository users;
    private KeycloakUserService keycloak;
    private PasswordResetService resetService;
    private AuditService audit;
    private RevokedSessions revoked;
    private TenantAdminService service;
    private User admin;

    @BeforeEach
    void setUp() {
        tenants = mock(TenantRepository.class);
        users = mock(UserRepository.class);
        keycloak = mock(KeycloakUserService.class);
        resetService = mock(PasswordResetService.class);
        audit = mock(AuditService.class);
        revoked = new RevokedSessions();
        KeycloakAuthProperties authProperties = new KeycloakAuthProperties();
        authProperties.setClientId("dms-client");
        service = new TenantAdminService(tenants, users, keycloak, resetService, audit, revoked, authProperties,
                org.mockito.Mockito.mock(OrganisationAdminLock.class),
                new TenantAdminMembershipTest.SerialTransactionManager());

        Tenant tenant = Tenant.builder().tenantId(tenantId).tenantName("QA Org").build();
        when(tenants.findByTenantIdAndDeletedFalse(tenantId)).thenReturn(Optional.of(tenant));
        admin = new User();
        admin.setUserId(userId);
        admin.setKeycloakId(keycloakId);
        admin.setTenantId(tenantId);
        admin.setEmail("qa-admin@example.test");
        admin.setFirstName("Qa");
        admin.setDisplayName("Qa Admin");
        when(keycloak.listRealmRoleMemberIds("TENANT_ADMIN")).thenReturn(List.of(keycloakId));
        when(keycloak.listRealmRoleMemberIds("PLATFORM_ADMIN")).thenReturn(List.of());
        when(users.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(tenantId, List.of(keycloakId)))
                .thenReturn(List.of(admin));
        when(keycloak.listSessionIds(keycloakId)).thenReturn(List.of("sid-1", "sid-2"));
        when(audit.event(anyString())).thenAnswer(i -> new AuditEventBuilder(audit, i.getArgument(0)));
    }

    private AuditEventBuilder recorded() {
        ArgumentCaptor<AuditEventBuilder> captor = ArgumentCaptor.forClass(AuditEventBuilder.class);
        verify(audit).persist(captor.capture());
        return captor.getValue();
    }

    @Test
    void sendsTheExistingAdminResetLinkEndsSessionsRevokesAccessTokensAndAudits() {
        TenantAdminPasswordResetResult result = service.sendPasswordResetLink(tenantId, userId);

        assertTrue(result.resetEmailSent());
        assertTrue(result.warnings().isEmpty());
        verify(resetService).issueForAdminReset(admin);
        verify(keycloak).logoutUser(keycloakId);
        verify(keycloak).revokeOfflineTokens(keycloakId, "dms-client");
        assertTrue(revoked.isRevoked("sid-1"));
        assertTrue(revoked.isRevoked("sid-2"));

        AuditEventBuilder event = recorded();
        assertEquals(AuditActionCatalog.TENANT_ADMIN_PASSWORD_RESET, event.action());
        assertEquals(AuditOutcome.SUCCESS, event.outcome());
        assertTrue(event.isPlatformLevel());
        Map<?, ?> details = (Map<?, ?>) event.newValue();
        assertEquals(tenantId, details.get("tenantId"));
        assertEquals("QA Org", details.get("tenantName"));
        assertEquals(userId, details.get("targetUserId"));
        assertEquals("qa-admin@example.test", details.get("targetEmail"));
        assertEquals("EMAIL_LINK", details.get("method"));
        assertEquals(List.of(), details.get("warnings"));
    }

    @Test
    void doesNotTouchTheAdministratorsPasswordCredentialOrRolesOrAuthenticator() {
        service.sendPasswordResetLink(tenantId, userId);

        // Only listing members, listing sessions, logging out and revoking offline tokens are used on Keycloak.
        verify(keycloak).listSessionIds(keycloakId);
        verify(keycloak).logoutUser(keycloakId);
        verify(keycloak).revokeOfflineTokens(keycloakId, "dms-client");
        verify(keycloak, never()).setPassword(any(), anyString());
        verify(keycloak, never()).setTemporaryPassword(any(), anyString());
        verify(keycloak, never()).removeRealmRole(any(), any(), anyString());
        verify(keycloak, never()).assignRealmRole(any(), any(), anyString());
    }

    @Test
    void emailFailureIsReportedAuditedAndDoesNotEndSessions() {
        doThrow(new MailSendException("smtp down")).when(resetService).issueForAdminReset(admin);

        assertThrows(MailDeliveryException.class, () -> service.sendPasswordResetLink(tenantId, userId));

        verify(keycloak, never()).logoutUser(any());
        verify(keycloak, never()).listSessionIds(any());
        AuditEventBuilder event = recorded();
        assertEquals(AuditOutcome.FAILURE, event.outcome());
        assertEquals("MAIL_DELIVERY_FAILED", event.failureReason());
    }

    @Test
    void failedLogoutAfterTheEmailIsAWarningNotAFailedResetAndAccessTokensAreStillRefused() {
        doThrow(new KeycloakIntegrationException("down")).when(keycloak).logoutUser(keycloakId);

        TenantAdminPasswordResetResult result = service.sendPasswordResetLink(tenantId, userId);

        assertTrue(result.resetEmailSent());
        assertEquals(List.of("SESSIONS_NOT_ENDED"), result.warnings());
        assertTrue(revoked.isRevoked("sid-1"), "access tokens are refused even though the Keycloak logout failed");
        AuditEventBuilder event = recorded();
        assertEquals(AuditOutcome.SUCCESS, event.outcome());
        assertEquals(List.of("SESSIONS_NOT_ENDED"), ((Map<?, ?>) event.newValue()).get("warnings"));
    }

    @Test
    void failedOfflineTokenRevocationIsReportedAsSessionsNotEnded() {
        doThrow(new KeycloakIntegrationException("down")).when(keycloak).revokeOfflineTokens(keycloakId, "dms-client");

        TenantAdminPasswordResetResult result = service.sendPasswordResetLink(tenantId, userId);

        assertTrue(result.resetEmailSent());
        assertEquals(List.of("SESSIONS_NOT_ENDED"), result.warnings());
    }

    @Test
    void ifTheSessionsCannotBeListedTheLogoutIsStillAttemptedAndTheGapIsReported() {
        doThrow(new KeycloakIntegrationException("down")).when(keycloak).listSessionIds(keycloakId);

        TenantAdminPasswordResetResult result = service.sendPasswordResetLink(tenantId, userId);

        verify(keycloak).logoutUser(keycloakId);
        assertEquals(List.of("ACCESS_TOKENS_NOT_REVOKED"), result.warnings());
    }

    @Test
    void anAuditFailureAfterASuccessfulSendIsReportedNotThrown() {
        when(audit.persist(any())).thenThrow(new RuntimeException("audit store down"));

        TenantAdminPasswordResetResult result = service.sendPasswordResetLink(tenantId, userId);

        assertTrue(result.resetEmailSent());
        assertEquals(List.of("AUDIT_NOT_RECORDED"), result.warnings());
    }

    @Test
    void anAuditFailureWhileRecordingAFailureDoesNotMaskTheRealError() {
        doThrow(new MailSendException("smtp down")).when(resetService).issueForAdminReset(admin);
        when(audit.persist(any())).thenThrow(new RuntimeException("audit store down"));

        assertThrows(MailDeliveryException.class, () -> service.sendPasswordResetLink(tenantId, userId));
    }

    @Test
    void anUnexpectedFailureWhileSendingIsAuditedAndRethrownWithoutEndingSessions() {
        doThrow(new IllegalStateException("boom")).when(resetService).issueForAdminReset(admin);

        assertThrows(IllegalStateException.class, () -> service.sendPasswordResetLink(tenantId, userId));

        verify(keycloak, never()).logoutUser(any());
        AuditEventBuilder event = recorded();
        assertEquals(AuditOutcome.FAILURE, event.outcome());
        assertEquals("UNEXPECTED_ERROR", event.failureReason());
    }

    @Test
    void anAccountThatIsNotAnAdministratorOfThisOrganisationIsNotFound() {
        UUID other = UUID.randomUUID();
        assertThrows(ResourceNotFoundException.class, () -> service.sendPasswordResetLink(tenantId, other));
        verify(resetService, never()).issueForAdminReset(any());
        verify(keycloak, never()).logoutUser(any());
    }

    @Test
    void anAdministratorOfAnotherOrganisationIsNotFound() {
        UUID otherTenant = UUID.randomUUID();
        when(tenants.findByTenantIdAndDeletedFalse(otherTenant))
                .thenReturn(Optional.of(Tenant.builder().tenantId(otherTenant).tenantName("Other").build()));
        when(users.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(otherTenant, List.of(keycloakId))).thenReturn(List.of());

        assertThrows(ResourceNotFoundException.class, () -> service.sendPasswordResetLink(otherTenant, userId));
        verify(resetService, never()).issueForAdminReset(any());
    }

    @Test
    void aPlatformAdministratorAccountCanNeverBeTargeted() {
        when(keycloak.listRealmRoleMemberIds("PLATFORM_ADMIN")).thenReturn(List.of(keycloakId));

        assertThrows(ResourceNotFoundException.class, () -> service.sendPasswordResetLink(tenantId, userId));
        verify(resetService, never()).issueForAdminReset(any());
    }

    @Test
    void unknownOrganisationIsNotFound() {
        UUID unknown = UUID.randomUUID();
        when(tenants.findByTenantIdAndDeletedFalse(unknown)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.sendPasswordResetLink(unknown, userId));
    }

    @Test
    void onlyTheTargetsOwnSessionsAreRefused() {
        service.sendPasswordResetLink(tenantId, userId);

        verify(keycloak).listSessionIds(keycloakId);
        verify(keycloak, never()).listSessionIds(org.mockito.ArgumentMatchers.argThat(id -> !keycloakId.equals(id)));
        assertFalse(revoked.isRevoked("the-acting-administrators-session"));
    }

    @Test
    void twoRequestsForTheSameAccountRunOneAfterTheOther() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        doAnswer(invocation -> {
            maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            inside.decrementAndGet();
            return null;
        }).when(resetService).issueForAdminReset(any());

        Thread first = new Thread(() -> service.sendPasswordResetLink(tenantId, userId));
        Thread second = new Thread(() -> service.sendPasswordResetLink(tenantId, userId));
        first.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        second.start();
        Thread.sleep(200);
        release.countDown();
        first.join(10_000);
        second.join(10_000);

        assertEquals(1, maxInside.get(), "the two requests must not overlap");
        verify(resetService, times(2)).issueForAdminReset(any());
    }
}
