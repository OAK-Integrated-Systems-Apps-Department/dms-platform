package com.oak.dms.security.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.entity.AuditEvent;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.helper.AuditRecordHasher;
import com.oak.dms.audit.helper.AuditValueRedactor;
import com.oak.dms.audit.repository.AuditEventRepository;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.InvalidResetTokenException;
import com.oak.dms.common.exception.KeycloakPasswordPolicyException;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Audit coverage of redeeming an emailed password-reset link: completed, rejected, and what is deliberately not recorded. */
class PasswordResetAuditTest {

    private static final String RAW_TOKEN = "raw-token-value-that-must-never-be-recorded";
    private static final String NEW_PASSWORD = "Sup3r-Secret-New-Pw!";

    private PasswordResetTokenRepository tokens;
    private UserRepository users;
    private KeycloakUserService keycloak;
    private AuditEventRepository auditRows;
    private PasswordResetService service;
    private User user;
    private final UUID tenantId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        tokens = mock(PasswordResetTokenRepository.class);
        users = mock(UserRepository.class);
        keycloak = mock(KeycloakUserService.class);
        auditRows = mock(AuditEventRepository.class);
        when(auditRows.findTopByOrderByOccurredAtDescIdDesc()).thenReturn(Optional.empty());
        when(auditRows.save(any(AuditEvent.class))).thenAnswer(i -> i.getArgument(0));
        AuditRecordHasher hasher = mock(AuditRecordHasher.class);
        when(hasher.hash(any())).thenReturn("hash");
        AuditService audit = new AuditService(auditRows, hasher, new AuditValueRedactor(new ObjectMapper()), mock(JdbcTemplate.class));

        user = mock(User.class);
        when(user.getUserId()).thenReturn(UUID.randomUUID());
        when(user.getTenantId()).thenReturn(tenantId);
        when(user.getKeycloakId()).thenReturn(UUID.randomUUID());
        when(user.getUsername()).thenReturn("qa2-admin");
        when(user.getDisplayName()).thenReturn("QA2 Admin");
        when(users.findById(user.getUserId())).thenReturn(Optional.of(user));

        service = new PasswordResetService(users, keycloak, tokens, null, mock(PasswordChangedMailer.class), null, audit);
    }

    private PasswordResetToken storedToken(OffsetDateTime expiresAt, OffsetDateTime usedAt) {
        PasswordResetToken t = PasswordResetToken.builder().id(UUID.randomUUID()).userId(user.getUserId())
                .tokenHash("h").expiresAt(expiresAt).usedAt(usedAt).kind(PasswordResetToken.TokenKind.PASSWORD_RESET).build();
        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.of(t));
        when(tokens.findAllByUserIdAndUsedAtIsNull(any())).thenReturn(List.of());
        return t;
    }

    private List<AuditEvent> saved() {
        ArgumentCaptor<AuditEvent> c = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditRows, org.mockito.Mockito.atLeast(0)).save(c.capture());
        return c.getAllValues();
    }

    @Test
    void completedResetIsAuditedAgainstTheUserNeverWithSecrets() {
        storedToken(OffsetDateTime.now().plusMinutes(10), null);

        service.resetPassword(RAW_TOKEN, NEW_PASSWORD);

        List<AuditEvent> events = saved();
        assertEquals(1, events.size());
        AuditEvent e = events.get(0);
        assertEquals(AuditActionCatalog.PASSWORD_RESET_COMPLETED, e.getAction());
        assertEquals(AuditOutcome.SUCCESS, e.getOutcome());
        assertEquals(user.getUserId(), e.getActorId());
        assertEquals(tenantId, e.getTenantId());
        assertNoSecrets(e);
    }

    @Test
    void aUsedLinkIsRejectedAndAudited() {
        storedToken(OffsetDateTime.now().plusMinutes(10), OffsetDateTime.now().minusMinutes(1));

        assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));

        AuditEvent e = onlyEvent();
        assertEquals(AuditActionCatalog.PASSWORD_RESET_REJECTED, e.getAction());
        assertEquals(AuditOutcome.DENIED, e.getOutcome());
        assertEquals("TOKEN_USED", e.getFailureReason());
        assertEquals(user.getUserId(), e.getObjectId());
        assertNoSecrets(e);
        verify(keycloak, never()).setPassword(any(), anyString());
    }

    @Test
    void anExpiredLinkIsRejectedAndAudited() {
        storedToken(OffsetDateTime.now().minusMinutes(1), null);

        assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));

        assertEquals("TOKEN_EXPIRED", onlyEvent().getFailureReason());
    }

    @Test
    void aTokenTheSystemNeverIssuedIsRejectedWithoutAnAuditRecord() {
        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.empty());

        assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));
        assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(null, NEW_PASSWORD));

        assertTrue(saved().isEmpty(), "no owner to attach to, and unauthenticated callers must not be able to grow the audit table");
    }

    @Test
    void repeatedSubmissionsOfTheSameRejectedLinkProduceOneRecord() {
        storedToken(OffsetDateTime.now().plusMinutes(10), OffsetDateTime.now().minusMinutes(1));

        for (int i = 0; i < 5; i++) {
            assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));
        }

        assertEquals(1, saved().size());
    }

    @Test
    void thePasswordPolicyRejectionIsAuditedAsAFailureAndLeavesTheLinkUsable() {
        PasswordResetToken t = storedToken(OffsetDateTime.now().plusMinutes(10), null);
        doThrow(new WebApplicationException(Response.status(400).build())).when(keycloak).setPassword(any(), anyString());

        assertThrows(KeycloakPasswordPolicyException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));

        AuditEvent e = onlyEvent();
        assertEquals(AuditActionCatalog.PASSWORD_RESET_REJECTED, e.getAction());
        assertEquals(AuditOutcome.FAILURE, e.getOutcome());
        assertEquals("PASSWORD_POLICY", e.getFailureReason());
        assertFalse(t.isUsed());
        assertNoSecrets(e);
    }

    @Test
    void anAuditFailureNeverChangesTheRejectionTheCallerSees() {
        storedToken(OffsetDateTime.now().plusMinutes(10), OffsetDateTime.now().minusMinutes(1));
        when(auditRows.save(any(AuditEvent.class))).thenThrow(new IllegalStateException("audit store down"));

        assertThrows(InvalidResetTokenException.class, () -> service.resetPassword(RAW_TOKEN, NEW_PASSWORD));
    }

    private AuditEvent onlyEvent() {
        List<AuditEvent> events = saved();
        assertEquals(1, events.size());
        return events.get(0);
    }

    private static void assertNoSecrets(AuditEvent e) {
        String all = String.join(" ", String.valueOf(e.getNewValue()), String.valueOf(e.getPreviousValue()),
                String.valueOf(e.getFailureReason()), String.valueOf(e.getResourceName()), String.valueOf(e.getReason()));
        assertFalse(all.contains(RAW_TOKEN));
        assertFalse(all.contains(NEW_PASSWORD));
    }
}
