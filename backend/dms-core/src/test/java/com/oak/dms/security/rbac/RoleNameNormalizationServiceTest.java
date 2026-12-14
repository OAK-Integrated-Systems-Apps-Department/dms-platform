package com.oak.dms.security.rbac;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.DuplicateResourceException;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.security.rbac.dto.CreateRoleRequest;
import com.oak.dms.security.rbac.dto.UpdateRoleRequest;
import com.oak.dms.security.rbac.entity.Role;
import com.oak.dms.security.rbac.mapper.RoleMapper;
import com.oak.dms.security.rbac.repository.RoleRepository;
import com.oak.dms.security.rbac.repository.UserRoleRepository;
import com.oak.dms.security.rbac.service.impl.RoleServiceImpl;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;

/** Role names are saved in canonical form; an explicit save normalizes even an unedited legacy name. */
class RoleNameNormalizationServiceTest {

    private final UUID tenant = UUID.randomUUID();
    private final UUID roleId = UUID.randomUUID();
    private final RoleRepository roles = mock(RoleRepository.class);
    private final KeycloakUserService keycloak = mock(KeycloakUserService.class);
    private final RoleServiceImpl service = new RoleServiceImpl(roles, mock(RoleMapper.class), keycloak,
            mock(UserRoleRepository.class), mock(AuditService.class, Answers.RETURNS_DEEP_STUBS));

    @BeforeEach
    void caller() {
        TenantContext.set(tenant, UUID.randomUUID());
        when(roles.save(any(Role.class))).thenAnswer(i -> i.getArgument(0));
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private Role legacy(String name) {
        Role r = Role.builder().roleId(roleId).tenantId(tenant).roleName(name).build();
        when(roles.findByRoleIdAndTenantIdAndDeletedFalse(roleId, tenant)).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void createStoresTheCanonicalName() {
        service.createRole(new CreateRoleRequest("senior___manager", null, null));
        ArgumentCaptor<Role> saved = ArgumentCaptor.forClass(Role.class);
        verify(roles).save(saved.capture());
        assertThat(saved.getValue().getRoleName()).isEqualTo("SENIOR MANAGER");
        verify(keycloak).createRealmRole(tenant, "SENIOR MANAGER", null);
    }

    @Test
    void createRejectsAnotherSpellingOfAnExistingRole() {
        when(roles.existsByNormalizedNameInTenant(tenant, "ASSISTANT MANAGER")).thenReturn(true);
        assertThatThrownBy(() -> service.createRole(new CreateRoleRequest("assistant_manager", null, null)))
                .isInstanceOf(DuplicateResourceException.class);
        verify(roles, never()).save(any());
    }

    @Test
    void savingALegacyRoleUnchangedNormalizesItAndKeepsItsIdentity() {
        Role role = legacy("Assitant_Manager");
        service.updateRole(roleId, new UpdateRoleRequest("Assitant_Manager", "d", UpdateRoleRequest.Status.active));
        assertThat(role.getRoleName()).isEqualTo("ASSITANT MANAGER");
        assertThat(role.getRoleId()).isEqualTo(roleId);
        verify(keycloak).renameRealmRole(tenant, "Assitant_Manager", "ASSITANT MANAGER");
    }

    @Test
    void savingAnAlreadyCanonicalNameDoesNotTouchKeycloak() {
        legacy("DOCUMENT REVIEWER");
        service.updateRole(roleId, new UpdateRoleRequest("document_reviewer", "d", UpdateRoleRequest.Status.active));
        verify(keycloak, never()).renameRealmRole(any(), anyString(), anyString());
    }

    @Test
    void normalizationThatCollidesWithAnotherRoleIsRejectedAndNothingChanges() {
        Role role = legacy("Assitant_Manager");
        when(roles.existsByNormalizedNameInTenantExcluding(tenant, "ASSITANT MANAGER", roleId)).thenReturn(true);
        assertThatThrownBy(() -> service.updateRole(roleId,
                new UpdateRoleRequest("Assitant_Manager", "d", UpdateRoleRequest.Status.active)))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("ASSITANT MANAGER")
                .hasMessageContaining("conflicts with an existing role");
        assertThat(role.getRoleName()).isEqualTo("Assitant_Manager");
        verify(keycloak, never()).renameRealmRole(any(), anyString(), anyString());
        verify(roles, never()).save(any());
    }
}
