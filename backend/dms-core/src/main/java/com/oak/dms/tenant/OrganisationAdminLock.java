package com.oak.dms.tenant;

import com.oak.dms.common.exception.OrganisationBusyException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

/**
 * Serialises changes to one organisation's administrator set across every backend instance, with bounded waiting.
 * <p>
 * It is a transaction-scoped Postgres advisory lock ({@code pg_advisory_xact_lock(namespace, hash(tenantId))}, released
 * on commit or rollback; the audit hash chain uses the same mechanism with a single 64-bit key). Two session-local,
 * transaction-scoped limits keep it from being held or waited on indefinitely, without touching any global setting:
 * <ul>
 *   <li>{@code lock_timeout}: how long to wait for the lock; on expiry the caller gets {@link OrganisationBusyException}
 *       and nothing has changed;</li>
 *   <li>{@code idle_in_transaction_session_timeout}: if the lock holder sits idle inside its transaction longer than
 *       this (for instance a Keycloak call that hangs), the database ends that session, which releases the lock and the
 *       pooled connection. The holder's own request then fails and is reconciled by the caller.</li>
 * </ul>
 * Must be called inside a transaction, and always before the audit chain lock is taken, so the lock order is fixed.
 */
@Slf4j
@Component
public class OrganisationAdminLock {

    /** First key of the two-key advisory lock; cannot clash with the audit chain's single 64-bit key. */
    static final int NAMESPACE = 7_331;
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private final JdbcTemplate jdbc;
    private final Duration waitLimit;
    private final Duration holdLimit;

    @Autowired
    public OrganisationAdminLock(JdbcTemplate jdbc,
                                 @Value("${dms.tenant-admins.lock-wait:5s}") Duration waitLimit,
                                 @Value("${dms.tenant-admins.lock-hold-idle:30s}") Duration holdLimit) {
        this.jdbc = jdbc;
        this.waitLimit = waitLimit;
        this.holdLimit = holdLimit;
    }

    public void acquire(UUID tenantId) {
        try {
            jdbc.execute("SET LOCAL lock_timeout = " + waitLimit.toMillis());
            jdbc.execute("SET LOCAL idle_in_transaction_session_timeout = " + holdLimit.toMillis());
            jdbc.execute("SELECT pg_advisory_xact_lock(" + NAMESPACE + ", " + tenantId.hashCode() + ")");
        } catch (DataAccessException e) {
            if (isLockTimeout(e)) {
                log.warn("Gave up waiting for the administrator lock of tenant {} after {} ms", tenantId, waitLimit.toMillis());
                throw new OrganisationBusyException();
            }
            throw e;
        }
    }

    private static boolean isLockTimeout(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
