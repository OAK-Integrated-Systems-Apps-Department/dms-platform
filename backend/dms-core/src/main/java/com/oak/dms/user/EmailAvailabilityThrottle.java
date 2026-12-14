package com.oak.dms.user;

import com.oak.dms.common.exception.TooManyAuthAttemptsException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user cap on e-mail availability lookups (QA-009). The answer covers every tenant in the shared realm (it must - a
 * create or edit would otherwise collide silently), so unthrottled it is an account-enumeration oracle for anyone who
 * can invite users. A person filling in a form makes a handful of checks a minute; 30 is generous for that and useless
 * for harvesting. Single-instance, in-memory, like {@code LoginAttemptLimiter}.
 */
@Component
public class EmailAvailabilityThrottle {

    static final int MAX_PER_WINDOW = 30;
    private static final long WINDOW_MILLIS = 60_000;

    private record Window(long start, int count) {
    }

    private final ConcurrentHashMap<UUID, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;

    public EmailAvailabilityThrottle() {
        this(Clock.systemUTC());
    }

    EmailAvailabilityThrottle(Clock clock) {
        this.clock = clock;
    }

    /** @throws TooManyAuthAttemptsException (429) once the caller has used up the window. */
    public void checkAndRecord(UUID userId) {
        long now = clock.millis();
        Window w = windows.compute(userId, (k, old) ->
                old == null || now - old.start() > WINDOW_MILLIS ? new Window(now, 1) : new Window(old.start(), old.count() + 1));
        if (w.count() > MAX_PER_WINDOW) {
            throw new TooManyAuthAttemptsException();
        }
        if (windows.size() > 10_000) {
            windows.entrySet().removeIf(e -> now - e.getValue().start() > WINDOW_MILLIS);
        }
    }
}
