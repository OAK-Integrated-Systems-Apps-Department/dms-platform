package com.oak.dms.security.auth;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sessions that were signed out, remembered until their access token would have expired anyway (QA-004).
 * <p>
 * Access tokens are validated offline (signature + expiry), so signing out revoked the refresh token but the access
 * token kept working for the rest of its lifespan (up to 30 minutes in the realm). Logout now records the token's
 * session id ({@code sid}, falling back to {@code jti}) here and {@link RevokedSessionFilter} refuses any request that
 * still presents it. Entries expire with the token, so the map stays small.
 * <p>
 * In-memory and per instance, like {@code LoginAttemptLimiter}: with several instances behind a load balancer without
 * sticky routing, back this with the shared store (Redis) so a logout on one instance is seen by all. Shortening the
 * Keycloak access-token lifespan (to about 5 minutes) is the complementary, deployment-level control.
 */
@Component
public class RevokedSessions {

    private final ConcurrentHashMap<String, Instant> revokedUntil = new ConcurrentHashMap<>();
    private final Clock clock;

    public RevokedSessions() {
        this(Clock.systemUTC());
    }

    RevokedSessions(Clock clock) {
        this.clock = clock;
    }

    public void revoke(String sessionId, Instant tokenExpiry) {
        if (sessionId == null || sessionId.isBlank() || tokenExpiry == null) {
            return;
        }
        Instant now = clock.instant();
        if (!tokenExpiry.isAfter(now)) {
            return; // already unusable
        }
        revokedUntil.put(sessionId, tokenExpiry);
        if (revokedUntil.size() > 1000) {
            revokedUntil.values().removeIf(until -> !until.isAfter(now));
        }
    }

    public boolean isRevoked(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Instant until = revokedUntil.get(sessionId);
        if (until == null) {
            return false;
        }
        if (!until.isAfter(clock.instant())) {
            revokedUntil.remove(sessionId);
            return false;
        }
        return true;
    }
}
