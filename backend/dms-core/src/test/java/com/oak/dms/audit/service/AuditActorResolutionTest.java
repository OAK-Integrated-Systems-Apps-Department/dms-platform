package com.oak.dms.audit.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.entity.AuditEvent;
import com.oak.dms.audit.enums.AuditActorType;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.helper.AuditRecordHasher;
import com.oak.dms.audit.helper.AuditValueRedactor;
import com.oak.dms.audit.helper.SystemActor;
import com.oak.dms.audit.repository.AuditEventRepository;
import com.oak.dms.security.auth.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who the audit trail names as the actor. A platform administrator has no tenant-scoped profile, so no user is ever bound
 * to {@link TenantContext} for them; these tests pin that they are identified from the validated JWT instead of being
 * recorded as "System", that nothing else changes for tenant users, and that System stays the actor for genuinely
 * automated work. Mock-only; the repository and hasher are stubs.
 */
class AuditActorResolutionTest {

    private static final UUID ADMIN_SUB = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private AuditService audit;
    private AuditEventRepository repository;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
        repository = mock(AuditEventRepository.class);
        when(repository.findTopByOrderByOccurredAtDescIdDesc()).thenReturn(Optional.empty());
        when(repository.save(any(AuditEvent.class))).thenAnswer(i -> i.getArgument(0));
        AuditRecordHasher hasher = mock(AuditRecordHasher.class);
        when(hasher.hash(any())).thenReturn("hash");
        audit = new AuditService(repository, hasher, new AuditValueRedactor(new ObjectMapper()), mock(JdbcTemplate.class));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private static void signInAs(String role, String subject, String username) {
        Jwt jwt = Jwt.withTokenValue("not-a-real-token").header("alg", "none").subject(subject)
                .claim("preferred_username", username).build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private AuditEvent resetByPlatformAdmin() {
        UUID targetAdmin = UUID.randomUUID();
        UUID targetTenant = UUID.randomUUID();
        return audit.event(AuditActionCatalog.TENANT_ADMIN_PASSWORD_RESET)
                .platformLevel()
                .objectType(AuditObjectTypes.USER)
                .objectId(targetAdmin)
                .resourceName("Target Admin")
                .outcome(AuditOutcome.SUCCESS)
                .newValue(Map.of("tenantId", targetTenant, "targetUserId", targetAdmin, "method", "EMAIL_LINK"))
                .log();
    }

    @Test
    void passwordResetByAPlatformAdministratorNamesThatAdministratorNotSystemNorTheTarget() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = resetByPlatformAdmin();

        assertEquals(AuditActorType.USER, event.getActorType());
        assertEquals(ADMIN_SUB, event.getActorId());
        assertEquals("superadmin", event.getActorDisplayName());
        assertNull(event.getTenantId(), "platform-level events keep a null tenant");
        assertEquals("Target Admin", event.getResourceName());
        assertFalse(event.getObjectId().equals(event.getActorId()), "the target is a separate field, never the actor");
        assertTrue(event.getNewValue().contains("targetUserId"));
    }

    @Test
    void aFailedPasswordConfirmationByAPlatformAdministratorNamesThatAdministrator() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = audit.event(AuditActionCatalog.PASSWORD_CONFIRMATION_FAILED)
                .platformLevel()
                .objectType(AuditObjectTypes.TENANT)
                .outcome(AuditOutcome.DENIED)
                .newValue(Map.of("username", "superadmin"))
                .log();

        assertEquals(AuditActorType.USER, event.getActorType());
        assertEquals(ADMIN_SUB, event.getActorId());
        assertEquals("superadmin", event.getActorDisplayName());
        assertEquals(AuditOutcome.DENIED, event.getOutcome());
    }

    @Test
    void otherPlatformLevelOperationsAreAttributedTheSameWay() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = audit.event(AuditActionCatalog.USER_UPDATED)
                .platformLevel()
                .objectType(AuditObjectTypes.USER)
                .objectId(UUID.randomUUID())
                .outcome(AuditOutcome.SUCCESS)
                .log();

        assertEquals(ADMIN_SUB, event.getActorId());
        assertEquals(AuditActorType.USER, event.getActorType());
    }

    @Test
    void tenantLevelEventsStillNameTheBoundTenantUser() {
        UUID tenant = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        TenantContext.set(tenant, user, "Tina Tenant", UUID.randomUUID());
        signInAs("TENANT_ADMIN", UUID.randomUUID().toString(), "tina");

        AuditEvent event = audit.event(AuditActionCatalog.USER_UPDATED)
                .objectType(AuditObjectTypes.USER).objectId(UUID.randomUUID()).outcome(AuditOutcome.SUCCESS).log();

        assertEquals(user, event.getActorId());
        assertEquals("Tina Tenant", event.getActorDisplayName());
        assertEquals(tenant, event.getTenantId());
    }

    @Test
    void aBoundTenantUserWinsEvenIfTheTokenAlsoCarriesThePlatformAdminRole() {
        UUID tenant = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        TenantContext.set(tenant, user, "Impersonated Person", UUID.randomUUID());
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = audit.event(AuditActionCatalog.USER_UPDATED)
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.SUCCESS).log();

        assertEquals(user, event.getActorId());
    }

    @Test
    void noRequestNoContextIsTheSystemActor() {
        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE)
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(AuditActorType.SYSTEM, event.getActorType());
        assertEquals(SystemActor.SYSTEM_USER_ID, event.getActorId());
        assertEquals("System", event.getActorDisplayName());
    }

    @Test
    void anExplicitSystemActorWinsEvenWhileAPlatformAdministratorIsSignedIn() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE).systemActor()
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(AuditActorType.SYSTEM, event.getActorType());
        assertEquals(SystemActor.SYSTEM_USER_ID, event.getActorId());
    }

    @Test
    void backgroundJobsStayTheSystemActor() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");
        TenantContext.markBackgroundJob();

        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE)
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(AuditActorType.SYSTEM, event.getActorType());
    }

    @Test
    void anExplicitActorStillWins() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");
        UUID explicit = UUID.randomUUID();

        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE).actor(explicit, "Someone")
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(explicit, event.getActorId());
        assertEquals("Someone", event.getActorDisplayName());
    }

    @Test
    void aTenantUserWithoutAProfileIsNotAttributedFromTheTokenSoSystemStaysAsBefore() {
        signInAs("TENANT_ADMIN", UUID.randomUUID().toString(), "no-profile-yet");

        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE)
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(AuditActorType.SYSTEM, event.getActorType());
    }

    @Test
    void aTokenWhoseSubjectIsNotAnIdIsNotUsedAsAnActor() {
        signInAs("PLATFORM_ADMIN", "not-a-uuid", "superadmin");

        AuditEvent event = audit.event(AuditActionCatalog.LOGIN_FAILURE)
                .objectType(AuditObjectTypes.USER).outcome(AuditOutcome.FAILURE).log();

        assertEquals(AuditActorType.SYSTEM, event.getActorType());
    }

    @Test
    void theActorRecordHoldsNoCredentialsOrTokens() {
        signInAs("PLATFORM_ADMIN", ADMIN_SUB.toString(), "superadmin");

        AuditEvent event = resetByPlatformAdmin();

        String everything = event.getActorId() + " " + event.getActorDisplayName() + " " + event.getNewValue();
        assertFalse(everything.contains("not-a-real-token"));
    }
}
