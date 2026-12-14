package com.oak.dms.tenant;

import com.oak.dms.common.exception.PasswordConfirmationException;
import com.oak.dms.security.auth.PasswordConfirmation;
import com.oak.dms.tenant.dto.CreateTenantAdminRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The three tenant-administrator write endpoints (add, remove, send reset link) are platform-administrator only and
 * ask for the caller's own password before the service is touched.
 */
class TenantAdminEndpointsGuardTest {

    private final TenantAdminService service = mock(TenantAdminService.class);
    private final PasswordConfirmation confirmation = mock(PasswordConfirmation.class);
    private final TenantController controller = new TenantController(
            mock(TenantService.class), mock(TenantProvisioningService.class), service, confirmation,
            mock(com.oak.dms.editing.PlatformEditingAccess.class));
    private final HttpServletRequest http = mock(HttpServletRequest.class);
    private final UUID tenant = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();

    @Test
    void everyWriteEndpointIsRestrictedToPlatformAdministrators() throws Exception {
        for (String name : new String[] {"addTenantAdmin", "removeTenantAdmin", "sendTenantAdminPasswordResetLink"}) {
            Method method = null;
            for (Method m : TenantController.class.getDeclaredMethods()) {
                if (m.getName().equals(name)) {
                    method = m;
                }
            }
            assertNotNull(method, name);
            PreAuthorize rule = method.getAnnotation(PreAuthorize.class);
            assertNotNull(rule, name + " must carry @PreAuthorize");
            assertEquals("hasRole('PLATFORM_ADMIN')", rule.value(), name);
        }
    }

    @Test
    void addWithoutTheConfirmationNeverReachesTheService() {
        doThrow(new PasswordConfirmationException(PasswordConfirmationException.REQUIRED, "x")).when(confirmation).require(any());

        assertThrows(PasswordConfirmationException.class, () -> controller.addTenantAdmin(tenant,
                new CreateTenantAdminRequest("a@example.test", "ada", "Ada", null), http));
        verifyNoInteractions(service);
    }

    @Test
    void removeWithoutTheConfirmationNeverReachesTheService() {
        doThrow(new PasswordConfirmationException(PasswordConfirmationException.REQUIRED, "x")).when(confirmation).require(any());

        assertThrows(PasswordConfirmationException.class, () -> controller.removeTenantAdmin(tenant, user, http));
        verifyNoInteractions(service);
    }

    @Test
    void resetLinkWithoutTheConfirmationNeverReachesTheService() {
        doThrow(new PasswordConfirmationException(PasswordConfirmationException.REQUIRED, "x")).when(confirmation).require(any());

        assertThrows(PasswordConfirmationException.class,
                () -> controller.sendTenantAdminPasswordResetLink(tenant, user, http));
        verifyNoInteractions(service);
    }
}
