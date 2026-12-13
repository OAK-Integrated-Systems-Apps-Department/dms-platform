package com.oak.dms.security.rbac;

import com.oak.dms.audit.helper.AuditEventBuilder;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.security.auth.TenantContext;
import com.oak.dms.security.rbac.dto.CreatePermissionRequest;
import com.oak.dms.security.rbac.entity.Permission;
import com.oak.dms.security.rbac.entity.PermissionAction;
import com.oak.dms.security.rbac.entity.PermissionModule;
import com.oak.dms.security.rbac.mapper.PermissionMapper;
import com.oak.dms.security.rbac.repository.PermissionActionRepository;
import com.oak.dms.security.rbac.repository.PermissionModuleRepository;
import com.oak.dms.security.rbac.repository.PermissionRepository;
import com.oak.dms.security.rbac.repository.RolePermissionRepository;
import com.oak.dms.security.rbac.service.impl.PermissionServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Answers;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA-017: a platform administrator (no tenant, no users row) can create a shared catalogue permission. */
class PermissionCatalogPlatformAdminTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void createWithoutTenantContextCreatesSharedPermission() {
        TenantContext.clear();
        PermissionRepository permissions = mock(PermissionRepository.class);
        PermissionActionRepository actions = mock(PermissionActionRepository.class);
        PermissionModuleRepository modules = mock(PermissionModuleRepository.class);
        AuditService audit = mock(AuditService.class);
        when(audit.event(anyString())).thenReturn(mock(AuditEventBuilder.class, Answers.RETURNS_SELF));
        PermissionAction action = PermissionAction.builder().actionId(UUID.randomUUID()).moduleId(UUID.randomUUID())
                .actionCode("A").actionName("A").build();
        when(actions.findByActionIdAndDeletedFalse(action.getActionId())).thenReturn(Optional.of(action));
        when(modules.findByModuleIdAndDeletedFalse(action.getModuleId()))
                .thenReturn(Optional.of(PermissionModule.builder().moduleId(action.getModuleId()).moduleCode("M").moduleName("M").build()));
        when(permissions.save(any(Permission.class))).thenAnswer(c -> c.getArgument(0));
        PermissionServiceImpl service = new PermissionServiceImpl(permissions, actions, modules,
                mock(RolePermissionRepository.class), mock(PermissionMapper.class), audit);

        service.createPermission(new CreatePermissionRequest("x.y.z", "Name", "Desc", action.getActionId()));

        ArgumentCaptor<Permission> saved = ArgumentCaptor.forClass(Permission.class);
        verify(permissions).save(saved.capture());
        assertThat(saved.getValue().getTenantId()).isNull();
        assertThat(saved.getValue().getCreatedBy()).isNull();
    }
}
