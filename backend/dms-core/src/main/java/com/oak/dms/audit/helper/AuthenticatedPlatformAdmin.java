package com.oak.dms.audit.helper;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/**
 * The signed-in platform administrator, read from the trusted, signature-validated JWT of the current request.
 * <p>
 * A platform administrator has no tenant-scoped {@code users} row, so {@code TenantContext} never binds a user for them;
 * without this, every audit event they cause fell back to the reserved "System" actor. The identity here comes only from
 * the validated token ({@code sub} = their Keycloak id, {@code preferred_username}) - never from the request body,
 * headers or parameters - and only for a caller holding the PLATFORM_ADMIN role, so a tenant user whose profile is
 * missing is still not attributed from a token. Returns {@code null} outside a request (scheduled jobs, async work: the
 * security context is thread-bound and not propagated), which is exactly when "System" is the right actor.
 */
public record AuthenticatedPlatformAdmin(UUID id, String username) {

    private static final String PLATFORM_ADMIN_AUTHORITY = "ROLE_PLATFORM_ADMIN";

    public static AuthenticatedPlatformAdmin currentOrNull() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            return null;
        }
        boolean platformAdmin = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(PLATFORM_ADMIN_AUTHORITY::equals);
        if (!platformAdmin || jwt.getSubject() == null) {
            return null;
        }
        UUID id;
        try {
            id = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
        String username = jwt.getClaimAsString("preferred_username");
        if (username == null || username.isBlank()) {
            username = jwt.getClaimAsString("name");
        }
        return new AuthenticatedPlatformAdmin(id, username == null || username.isBlank() ? "Platform administrator" : username);
    }
}
