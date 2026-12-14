package com.oak.dms.tenant;

import com.oak.dms.tenant.dto.CreateTenantRequest;
import com.oak.dms.tenant.dto.ProvisionTenantRequest;
import com.oak.dms.tenant.dto.TenantProvisioningResponse;
import com.oak.dms.tenant.dto.CreateTenantAdminRequest;
import com.oak.dms.tenant.dto.TenantAdminRemovalResult;
import com.oak.dms.tenant.dto.TenantAdminResponse;
import com.oak.dms.tenant.dto.TenantAdminPasswordResetResult;
import com.oak.dms.tenant.dto.UpdateTenantAdminRequest;
import com.oak.dms.tenant.dto.UpdateTenantRequest;
import com.oak.dms.common.dto.PageResponse;
import com.oak.dms.tenant.dto.TenantResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import com.oak.dms.security.auth.PasswordConfirmation;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * Tenant lifecycle is a platform-administration concern: creating and
 * listing tenants is restricted to PLATFORM_ADMIN. Reading a single tenant
 * is also allowed for any member of that tenant (tenantSecurity.isSameTenant);
 * updating it is also allowed for that tenant's own admins (isSameTenant plus
 * authz.isTenantAdmin), who may only rename it.
 */
@RestController
@RequestMapping("/api/v1/tenants")
@RequiredArgsConstructor
@Tag(name = "Tenants", description = "Platform-level tenant management")
public class TenantController {

    private final TenantService tenantService;
    private final TenantProvisioningService tenantProvisioningService;
    private final TenantAdminService tenantAdminService;
    private final PasswordConfirmation passwordConfirmation;
    private final com.oak.dms.editing.PlatformEditingAccess platformEditingAccess;

    @PostMapping
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Provision a new tenant")
    public ResponseEntity<TenantResponse> createTenant(@Valid @RequestBody CreateTenantRequest request) {
        TenantResponse response = tenantService.createTenant(request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + response.tenantId())).body(response);
    }

    @PostMapping("/provision")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Onboard a new client: creates the tenant and its first TENANT_ADMIN user together, "
            + "atomically. Prefer this over POST /api/v1/tenants when the tenant needs a working admin - "
            + "no other endpoint can create a user in a tenant other than the caller's own. Administrators can "
            + "be added later with POST /api/v1/tenants/{tenantId}/admins.")
    public ResponseEntity<TenantProvisioningResponse> provisionTenant(
            @Valid @RequestBody ProvisionTenantRequest request, HttpServletRequest http) {
        passwordConfirmation.require(http);
        TenantProvisioningResponse response = tenantProvisioningService.provisionTenant(request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + response.tenant().tenantId()))
                .body(response);
    }

    /** Which organisations the platform administrator has allowed online editing - one call for the whole list. */
    public record OnlineEditingAllowed(java.util.List<UUID> tenantIds) {
    }

    public record OnlineEditingRequest(boolean allowed) {
    }

    public record OnlineEditingResult(UUID tenantId, boolean allowed) {
    }

    @GetMapping("/online-editing")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "The organisations the platform administrator has allowed to use online editing")
    public OnlineEditingAllowed onlineEditingAllowed() {
        return new OnlineEditingAllowed(platformEditingAccess.allowedTenants());
    }

    @PutMapping("/{tenantId}/online-editing")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Allow or stop online editing for an organisation",
            description = "While allowed, the organisation's own administrator can turn it on or off for its people; "
                    + "while not, nobody there gets the editor and its settings page is not shown. Needs the platform "
                    + "administrator's own password (X-Confirm-Password). Audited.")
    public OnlineEditingResult setOnlineEditing(@PathVariable UUID tenantId,
                                                @RequestBody OnlineEditingRequest request, HttpServletRequest http) {
        passwordConfirmation.require(http);
        return new OnlineEditingResult(tenantId, platformEditingAccess.setAllowed(tenantId, request.allowed()));
    }

    @GetMapping("/{tenantId}/admins")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "List a tenant's administrators (the users holding TENANT_ADMIN)")
    public List<TenantAdminResponse> listTenantAdmins(@PathVariable UUID tenantId) {
        return tenantAdminService.listAdmins(tenantId);
    }

    @PostMapping("/{tenantId}/admins")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Add another administrator to an existing tenant",
            description = "Creates a new account in the tenant, grants it TENANT_ADMIN and emails an invitation to set a "
                    + "password. At most 10 administrators per tenant. Needs the platform administrator's own password "
                    + "(X-Confirm-Password). Audited.")
    public ResponseEntity<TenantAdminResponse> addTenantAdmin(@PathVariable UUID tenantId,
                                                              @Valid @RequestBody CreateTenantAdminRequest request,
                                                              HttpServletRequest http) {
        passwordConfirmation.require(http);
        TenantAdminResponse created = tenantAdminService.addAdmin(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/admins/" + created.userId()))
                .body(created);
    }

    @DeleteMapping("/{tenantId}/admins/{userId}")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Take administrator access away from a tenant administrator",
            description = "Removes the TENANT_ADMIN role and ends their sessions. The account and its documents stay. "
                    + "Refused for the tenant's only administrator. Needs the platform administrator's own password "
                    + "(X-Confirm-Password). Audited.")
    public TenantAdminRemovalResult removeTenantAdmin(@PathVariable UUID tenantId, @PathVariable UUID userId,
                                                      HttpServletRequest http) {
        passwordConfirmation.require(http);
        return tenantAdminService.removeAdmin(tenantId, userId);
    }

    @PutMapping("/{tenantId}/admins/{userId}")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Correct a tenant administrator's name or email")
    public TenantAdminResponse updateTenantAdmin(@PathVariable UUID tenantId, @PathVariable UUID userId,
                                                 @Valid @RequestBody UpdateTenantAdminRequest request,
                                                 HttpServletRequest http) {
        passwordConfirmation.require(http);
        return tenantAdminService.updateAdmin(tenantId, userId, request);
    }

    @PostMapping("/{tenantId}/admins/{userId}/resend-invite")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Send the invitation email again to an administrator who has not set up their account")
    public void resendTenantAdminInvite(@PathVariable UUID tenantId, @PathVariable UUID userId) {
        tenantAdminService.resendInvite(tenantId, userId);
    }

    @PostMapping("/{tenantId}/admins/{userId}/reset-password")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Send a tenant administrator a password reset link",
            description = "Emails the administrator a link to choose a new password (the existing admin-reset mechanism; "
                    + "earlier links stop working) and ends all of their existing sessions. Keeps their authenticator app "
                    + "and roles. Needs the platform administrator's own password (X-Confirm-Password). Audited; no "
                    + "password or token is returned or recorded. The result lists any follow-up step that did not complete.")
    public TenantAdminPasswordResetResult sendTenantAdminPasswordResetLink(@PathVariable UUID tenantId,
                                                                           @PathVariable UUID userId,
                                                                           HttpServletRequest http) {
        passwordConfirmation.require(http);
        return tenantAdminService.sendPasswordResetLink(tenantId, userId);
    }

    @GetMapping("/{tenantId}")
    @PreAuthorize("hasRole('PLATFORM_ADMIN') or @tenantSecurity.isSameTenant(#tenantId)")
    @Operation(summary = "Get a tenant by id")
    public TenantResponse getTenant(@PathVariable UUID tenantId) {
        return tenantService.getTenant(tenantId);
    }

    @GetMapping
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "List all tenants")
    public PageResponse<TenantResponse> listTenants(
            Pageable pageable,
            @org.springframework.web.bind.annotation.RequestParam(value = "includeDeactivated",
                    defaultValue = "false") boolean includeDeactivated) {
        return PageResponse.from(tenantService.listTenants(pageable, includeDeactivated));
    }

    @org.springframework.web.bind.annotation.PostMapping("/{tenantId}/reactivate")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @Operation(summary = "Bring a deactivated tenant back - not once its encryption keys were destroyed")
    public TenantResponse reactivateTenant(@PathVariable UUID tenantId) {
        return tenantService.reactivateTenant(tenantId);
    }

    @PutMapping("/{tenantId}")
    @PreAuthorize("hasRole('PLATFORM_ADMIN') or (@tenantSecurity.isSameTenant(#tenantId) and @authz.isTenantAdmin())")
    @Operation(summary = "Update a tenant")
    public TenantResponse updateTenant(@PathVariable UUID tenantId, @Valid @RequestBody UpdateTenantRequest request,
                                       HttpServletRequest http) {
        // Reaching here means the caller is a platform administrator, or the tenant administrator of this very
        // organisation (an ordinary member of it is refused above). A platform administrator confirms with their
        // own password and may change every field. An organisation's own administrator is not asked for a
        // password, but may only rename the organisation: the subscription tier and the lifecycle status are
        // platform-level, so changing either is refused (403) before anything is saved.
        if (isPlatformAdmin()) {
            passwordConfirmation.require(http);
            return tenantService.updateTenant(tenantId, request);
        }
        return tenantService.renameOwnTenant(tenantId, request);
    }

    private static boolean isPlatformAdmin() {
        org.springframework.security.core.Authentication authentication =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_PLATFORM_ADMIN".equals(a.getAuthority()));
    }

    @DeleteMapping("/{tenantId}")
    @PreAuthorize("hasRole('PLATFORM_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Deactivate (soft-delete) a tenant")
    public void deactivateTenant(@PathVariable UUID tenantId, HttpServletRequest http) {
        passwordConfirmation.require(http);
        tenantService.deactivateTenant(tenantId);
    }
}
