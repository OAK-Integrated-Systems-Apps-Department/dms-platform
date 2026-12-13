package com.oak.dms.security.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** QA-004: after logout the still-unexpired access token no longer works. */
class RevokedSessionFilterTest {

    private final RevokedSessions sessions = new RevokedSessions();
    private final RevokedSessionFilter filter = new RevokedSessionFilter(sessions);

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static Jwt token(String sid) {
        return Jwt.withTokenValue("t").header("alg", "none").claim("sid", sid).subject("u")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(900)).build();
    }

    private MockHttpServletResponse run(Jwt jwt) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/users/me"), response, new MockFilterChain());
        return response;
    }

    @Test
    void sessionIsRefusedOnceSignedOut() throws Exception {
        Jwt jwt = token("sid-1");
        assertThat(run(jwt).getStatus()).isEqualTo(200);

        sessions.revoke(RevokedSessionFilter.sessionKey(jwt), jwt.getExpiresAt());

        assertThat(run(jwt).getStatus()).isEqualTo(401);
    }

    @Test
    void otherSessionsOfTheSameUserAreUnaffected() throws Exception {
        Jwt signedOut = token("sid-1");
        sessions.revoke(RevokedSessionFilter.sessionKey(signedOut), signedOut.getExpiresAt());

        assertThat(run(token("sid-2")).getStatus()).isEqualTo(200);
    }
}
