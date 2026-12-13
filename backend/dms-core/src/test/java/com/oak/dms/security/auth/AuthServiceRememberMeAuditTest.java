package com.oak.dms.security.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.entity.AuditEvent;
import com.oak.dms.audit.helper.AuditRecordHasher;
import com.oak.dms.audit.helper.AuditValueRedactor;
import com.oak.dms.audit.repository.AuditEventRepository;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.security.auth.dto.KeycloakTokenResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What a successful login records about "Remember me", without changing how the login itself behaves. */
class AuthServiceRememberMeAuditTest {

    private KeycloakAuthClient keycloak;
    private AuditEventRepository auditRows;
    private AuthService service;
    private AuthCookieService cookies;

    @BeforeEach
    void setUp() {
        keycloak = mock(KeycloakAuthClient.class);
        cookies = mock(AuthCookieService.class);
        auditRows = mock(AuditEventRepository.class);
        when(auditRows.findTopByOrderByOccurredAtDescIdDesc()).thenReturn(Optional.empty());
        when(auditRows.save(any(AuditEvent.class))).thenAnswer(i -> i.getArgument(0));
        AuditRecordHasher hasher = mock(AuditRecordHasher.class);
        when(hasher.hash(any())).thenReturn("hash");
        AuditService audit = new AuditService(auditRows, hasher, new AuditValueRedactor(new ObjectMapper()), mock(JdbcTemplate.class));
        // user lookups are mocked to find nobody: login still succeeds, the audit row is what is under test
        service = new AuthService(keycloak, cookies, null, null, mock(com.oak.dms.security.keycloak.KeycloakUserService.class),
                mock(com.oak.dms.user.UserRepository.class), audit, null, mock(RevokedSessions.class));
    }

    private static KeycloakAuthClient.GrantResult ok() {
        return new KeycloakAuthClient.GrantResult.Success(new KeycloakTokenResponse("SECRET-ACCESS", 1800, "SECRET-REFRESH", 0, "Bearer"));
    }

    private AuditEvent loginAudit() {
        ArgumentCaptor<AuditEvent> c = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditRows).save(c.capture());
        AuditEvent e = c.getValue();
        assertThat(e.getAction()).isEqualTo(AuditActionCatalog.LOGIN_SUCCESS);
        return e;
    }

    @Test
    void rememberMeGrantedIsRecordedAndAsksForTheOfflineGrant() {
        when(keycloak.passwordGrant("qa2-admin", "pw", null, true)).thenReturn(ok());

        service.login("qa2-admin", "pw", null, true, new MockHttpServletResponse());

        AuditEvent e = loginAudit();
        assertThat(e.getNewValue()).contains("\"rememberMeRequested\":true").contains("\"offlineSessionGranted\":true");
        verify(cookies).writeSessionCookies(any(), any(), eq(true));
        assertNoSecrets(e);
    }

    @Test
    void withoutRememberMeNoOfflineGrantIsRequestedOrRecorded() {
        when(keycloak.passwordGrant("qa2-admin", "pw", null, false)).thenReturn(ok());

        service.login("qa2-admin", "pw", null, false, new MockHttpServletResponse());

        AuditEvent e = loginAudit();
        assertThat(e.getNewValue()).contains("\"rememberMeRequested\":false").contains("\"offlineSessionGranted\":false");
        verify(keycloak, times(1)).passwordGrant(any(), any(), any(), anyBoolean());
        verify(cookies).writeSessionCookies(any(), any(), eq(false));
    }

    @Test
    void whenKeycloakRefusesTheOfflineScopeLoginFallsBackAndTheRecordSaysItWasNotGranted() {
        when(keycloak.passwordGrant("qa2-admin", "pw", null, true))
                .thenReturn(new KeycloakAuthClient.GrantResult.Failure(false, "invalid_scope"));
        when(keycloak.passwordGrant("qa2-admin", "pw", null, false)).thenReturn(ok());

        service.login("qa2-admin", "pw", null, true, new MockHttpServletResponse());

        AuditEvent e = loginAudit();
        assertThat(e.getNewValue()).contains("\"rememberMeRequested\":true").contains("\"offlineSessionGranted\":false");
        assertNoSecrets(e);
    }

    private static void assertNoSecrets(AuditEvent e) {
        assertThat(String.valueOf(e.getNewValue()) + e.getResourceName() + e.getFailureReason())
                .doesNotContain("SECRET-ACCESS").doesNotContain("SECRET-REFRESH").doesNotContain("pw\"");
    }
}
