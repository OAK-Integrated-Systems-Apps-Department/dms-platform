package com.oak.dms.security.auth;

import com.oak.dms.common.exception.TooManyAuthAttemptsException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coarse, fixed-window rate limiter keyed by client IP, applied to the
 * public {@code /api/v1/auth/*} endpoints as defense in depth alongside
 * Keycloak's own per-username brute-force protection - which does nothing
 * to stop one IP from cycling through many different usernames, or from
 * hammering {@code /mfa-required} to enumerate accounts. Not a substitute
 * for it: Keycloak remains the source of truth for locking an individual
 * account after repeated bad attempts.
 * <p>
 * Deliberately simple and single-instance: state lives in a
 * {@link ConcurrentHashMap} with no persistence or cross-node
 * coordination. That's adequate for a single dms-core instance behind a
 * load balancer with sticky sessions or one replica; if dms-core is ever
 * horizontally scaled without sticky routing, replace this with a shared
 * store (e.g. Redis + a fixed-window or token-bucket key) so the limit
 * applies across instances rather than per-instance.
 */
@Component
public class LoginAttemptLimiter {

    private static final int MAX_ATTEMPTS_PER_WINDOW = 20;
    private static final long WINDOW_MILLIS = 60_000; // 1 minute

    private final ConcurrentHashMap<String, Window> windowsByIp = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int trustedProxyHops;

    @Autowired
    public LoginAttemptLimiter(@Value("${dms.security.trusted-proxy-hops:1}") int trustedProxyHops) {
        this(Clock.systemUTC(), trustedProxyHops);
    }

    LoginAttemptLimiter(Clock clock) {
        this(clock, 1);
    }

    LoginAttemptLimiter(Clock clock, int trustedProxyHops) {
        this.clock = clock;
        this.trustedProxyHops = trustedProxyHops;
    }

    /** @throws TooManyAuthAttemptsException if the calling IP has exceeded the window's attempt budget. */
    public void checkAndRecord(HttpServletRequest request) {
        String ip = clientIp(request);
        long now = clock.millis();
        Window window = windowsByIp.computeIfAbsent(ip, k -> new Window(now));

        synchronized (window) {
            if (now - window.startMillis.get() > WINDOW_MILLIS) {
                window.startMillis.set(now);
                window.count.set(0);
            }
            if (window.count.incrementAndGet() > MAX_ATTEMPTS_PER_WINDOW) {
                throw new TooManyAuthAttemptsException();
            }
        }

        opportunisticCleanup(now);
    }

    /** See {@link ClientIp}: a client-supplied X-Forwarded-For must not pick the bucket (QA-012). */
    private String clientIp(HttpServletRequest request) {
        return ClientIp.resolve(request, trustedProxyHops);
    }

    /**
     * Bounds the map's growth without a background thread: on roughly 1 in
     * 500 requests, sweep out windows that are long stale. Best-effort,
     * not exact - fine for a rate limiter, not fine for anything that
     * needs precise accounting.
     */
    private void opportunisticCleanup(long now) {
        if (now % 500 != 0) {
            return;
        }
        windowsByIp.entrySet().removeIf(e -> now - e.getValue().startMillis.get() > WINDOW_MILLIS * 5);
    }

    private static final class Window {
        final AtomicLong startMillis;
        final AtomicLong count = new AtomicLong(0);

        Window(long startMillis) {
            this.startMillis = new AtomicLong(startMillis);
        }
    }
}
