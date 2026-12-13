package com.oak.dms.security.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Refuses a request whose access token belongs to a session that has been signed out (QA-004). Runs right after bearer authentication. */
@Component
@RequiredArgsConstructor
public class RevokedSessionFilter extends OncePerRequestFilter {

    private final RevokedSessions revokedSessions;

    /** The token's session id, or its id when the realm omits {@code sid}. */
    public static String sessionKey(Jwt jwt) {
        String sid = jwt.getClaimAsString("sid");
        return sid != null && !sid.isBlank() ? sid : jwt.getId();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt
                && revokedSessions.isRevoked(sessionKey(jwt))) {
            SecurityContextHolder.clearContext();
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":401,\"error\":\"Unauthorized\",\"code\":\"SESSION_ENDED\","
                    + "\"message\":\"This session has been signed out.\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
