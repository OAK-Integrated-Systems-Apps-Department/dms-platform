package com.oak.dms.user;

import com.oak.dms.audit.helper.AuditEventBuilder;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.InvalidUserStateException;
import com.oak.dms.outbox.OutboxEventPublisher;
import com.oak.dms.security.auth.AuthorizationService;
import com.oak.dms.security.auth.PasswordResetService;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.signature.service.SigningKeyService;
import com.oak.dms.tenant.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA-018: a permanent delete never removes the Keycloak account unless the database delete has already succeeded. */
class UserServiceImplPurgeTest {

    private static final UUID TENANT = UUID.randomUUID();

    private final UserRepository users = mock(UserRepository.class);
    private final KeycloakUserService keycloak = mock(KeycloakUserService.class);
    private final AuditService audit = mock(AuditService.class);
    private final AuthorizationService authz = mock(AuthorizationService.class);
    private final SigningKeyService signing = mock(SigningKeyService.class);
    private final UserServiceImpl service = new UserServiceImpl(users, mock(UserMapper.class), keycloak,
            mock(PasswordResetService.class), mock(OutboxEventPublisher.class), authz, mock(TenantRepository.class), audit,
            signing, mock(com.oak.dms.department.repository.DepartmentRepository.class));

    private User user;

    @BeforeEach
    void setUp() {
        TenantContext.set(TENANT, UUID.randomUUID());
        user = User.builder().userId(UUID.randomUUID()).tenantId(TENANT).keycloakId(UUID.randomUUID())
                .username("u").email("u@example.com").firstName("U").status(User.UserStatus.active).build();
        when(users.findById(user.getUserId())).thenReturn(Optional.of(user));
        when(authz.isTenantAdmin()).thenReturn(true);
        when(keycloak.getPlatformRealmRoles(user.getKeycloakId())).thenReturn(java.util.List.of());
        when(audit.event(anyString())).thenReturn(mock(AuditEventBuilder.class, Answers.RETURNS_SELF));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void referencedUserIsRefusedAndKeycloakIsLeftAlone() {
        doThrow(new DataIntegrityViolationException("fk notifications")).when(users).flush();

        assertThatThrownBy(() -> service.purgeUser(user.getUserId())).isInstanceOf(InvalidUserStateException.class)
                .hasMessageContaining("deactivate instead");

        verify(keycloak, never()).deleteUser(user.getKeycloakId());
    }

    @Test
    void unreferencedUserIsDeletedInDatabaseBeforeKeycloak() {
        service.purgeUser(user.getUserId());

        InOrder order = inOrder(users, keycloak);
        order.verify(users).delete(user);
        order.verify(users).flush();
        order.verify(keycloak).deleteUser(user.getKeycloakId());
    }
}
