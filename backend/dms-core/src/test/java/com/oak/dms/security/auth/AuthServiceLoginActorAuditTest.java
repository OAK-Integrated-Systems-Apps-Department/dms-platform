package com.oak.dms.security.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.entity.AuditEvent;
import com.oak.dms.audit.enums.AuditActorType;
import com.oak.dms.audit.helper.AuditRecordHasher;
import com.oak.dms.audit.helper.AuditValueRedactor;
import com.oak.dms.audit.helper.SystemActor;
import com.oak.dms.audit.repository.AuditEventRepository;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.security.auth.dto.KeycloakTokenResponse;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.keycloak.representations.idm.UserRepresentation;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who a successful sign-in is attributed to: a platform administrator (no tenant profile) is identified from the
 * verified token Keycloak issued, a tenant user as before, and unauthenticated automation stays "System".
 */
class AuthServiceLoginActorAuditTest {

    private KeycloakAuthClient keycloak;
    private KeycloakUserService keycloakUsers;
    private UserRepository users;
    private AuditEventRepository auditRows;
    private AuditService audit;
    private AuthService service;

    @BeforeEach
    void setUp() {
        keycloak = mock(KeycloakAuthClient.class);
        keycloakUsers = mock(KeycloakUserService.class);
        users = mock(UserRepository.class);
        auditRows = mock(AuditEventRepository.class);
        when(auditRows.findTopByOrderByOccurredAtDescIdDesc()).thenReturn(Optional.empty());
        when(auditRows.save(any(AuditEvent.class))).thenAnswer(i -> i.getArgument(0));
        AuditRecordHasher hasher = mock(AuditRecordHasher.class);
        when(hasher.hash(any())).thenReturn("hash");
        audit = new AuditService(auditRows, hasher, new AuditValueRedactor(new ObjectMapper()), mock(JdbcTemplate.class));
        service = new AuthService(keycloak, mock(AuthCookieService.class), null, null, keycloakUsers, users, audit, null,
                mock(RevokedSessions.class));
    }

    private static String token(String sub, String username, String... roles) {
        String rolesJson = String.join(",", java.util.Arrays.stream(roles).map(r -> "\"" + r + "\"").toList());
        String payload = "{\"sub\":\"" + sub + "\",\"preferred_username\":\"" + username
                + "\",\"realm_access\":{\"roles\":[" + rolesJson + "]}}";
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        return enc.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + enc.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".sig";
    }

    private void grant(String username, String accessToken) {
        when(keycloak.passwordGrant(username, "pw", null, false)).thenReturn(
                new KeycloakAuthClient.GrantResult.Success(new KeycloakTokenResponse(accessToken, 1800, "SECRET-REFRESH", 0, "Bearer")));
    }

    private AuditEvent saved() {
        ArgumentCaptor<AuditEvent> c = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditRows).save(c.capture());
        assertThat(c.getValue().getAction()).isEqualTo(AuditActionCatalog.LOGIN_SUCCESS);
        return c.getValue();
    }

    @Test
    void platformAdministratorLoginIsAttributedToThatAdministrator() {
        UUID sub = UUID.randomUUID();
        grant("superadmin@example.test", token(sub.toString(), "superadmin@example.test", "PLATFORM_ADMIN"));

        service.login("superadmin@example.test", "pw", null, false, new MockHttpServletResponse());

        AuditEvent e = saved();
        assertThat(e.getActorType()).isEqualTo(AuditActorType.USER);
        assertThat(e.getActorId()).isEqualTo(sub);
        assertThat(e.getActorDisplayName()).isEqualTo("superadmin@example.test");
        assertThat(e.getNewValue()).contains("\"rememberMeRequested\":false").contains("\"offlineSessionGranted\":false");
        assertThat(String.valueOf(e.getNewValue()) + e.getResourceName()).doesNotContain("SECRET");
    }

    @Test
    void aTokenWithoutThePlatformAdminRoleDoesNotMakeAnUnknownAccountAUser() {
        grant("ghost", token(UUID.randomUUID().toString(), "ghost", "SOME_OTHER_ROLE"));

        service.login("ghost", "pw", null, false, new MockHttpServletResponse());

        AuditEvent e = saved();
        assertThat(e.getActorType()).isEqualTo(AuditActorType.SYSTEM);
        assertThat(e.getActorId()).isEqualTo(SystemActor.SYSTEM_USER_ID);
    }

    @Test
    void unreadableTokenFallsBackToSystemInsteadOfFailingTheLogin() {
        grant("odd", "not-a-jwt");

        service.login("odd", "pw", null, false, new MockHttpServletResponse());

        assertThat(saved().getActorType()).isEqualTo(AuditActorType.SYSTEM);
    }

    @Test
    void tenantUserLoginStillUsesTheirProfileEvenIfTheTokenCarriesTheAdminRole() {
        UUID kc = UUID.randomUUID();
        UserRepresentation rep = new UserRepresentation();
        rep.setId(kc.toString());
        when(keycloakUsers.findByUsernameOrEmail("qa2-admin")).thenReturn(Optional.of(rep));
        User u = new User();
        u.setUserId(UUID.randomUUID());
        u.setTenantId(UUID.randomUUID());
        u.setDisplayName("QA2 Admin2");
        when(users.findByKeycloakIdAndDeletedFalse(kc)).thenReturn(Optional.of(u));
        when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        grant("qa2-admin", token(UUID.randomUUID().toString(), "someone-else", "PLATFORM_ADMIN"));

        service.login("qa2-admin", "pw", null, false, new MockHttpServletResponse());

        AuditEvent e = saved();
        assertThat(e.getActorId()).isEqualTo(u.getUserId());
        assertThat(e.getActorDisplayName()).isEqualTo("QA2 Admin2");
        assertThat(e.getTenantId()).isEqualTo(u.getTenantId());
    }

    @Test
    void genuineAutomationWithNoActorIsStillSystem() {
        audit.event(AuditActionCatalog.LOGIN_FAILURE).objectType(com.oak.dms.audit.catalog.AuditObjectTypes.USER)
                .resourceName("job").log();

        ArgumentCaptor<AuditEvent> c = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditRows).save(c.capture());
        assertThat(c.getValue().getActorType()).isEqualTo(AuditActorType.SYSTEM);
        assertThat(c.getValue().getActorDisplayName()).isEqualTo("System");
    }
}
