package com.oak.dms.tenant;

import com.oak.dms.common.exception.OrganisationBusyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DATABASE-BACKED (real PostgreSQL, separate connections per thread): the organisation advisory lock itself - mutual
 * exclusion, bounded waiting, bounded holding, release on rollback, and that its session settings do not leak. Skipped
 * unless a disposable database is configured (see {@link PostgresIt}).
 */
class OrganisationAdminLockIT {

    private DataSource ds;
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        ds = PostgresIt.dataSource();
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    private OrganisationAdminLock lock(Duration wait, Duration hold) {
        return new OrganisationAdminLock(new JdbcTemplate(ds), wait, hold);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void twoConnectionsForTheSameOrganisationRunOneAfterTheOther() throws Exception {
        OrganisationAdminLock lock = lock(Duration.ofSeconds(5), Duration.ofSeconds(30));
        UUID org = UUID.randomUUID();
        CountDownLatch holding = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        long[] acquiredAt = new long[2];
        Future<?> first = pool.submit(() -> tx.executeWithoutResult(s -> {
            lock.acquire(org);
            acquiredAt[0] = System.nanoTime();
            holding.countDown();
            sleep(800);
        }));
        holding.await();
        Future<?> second = pool.submit(() -> tx.executeWithoutResult(s -> {
            lock.acquire(org);
            acquiredAt[1] = System.nanoTime();
        }));
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        long waitedMs = TimeUnit.NANOSECONDS.toMillis(acquiredAt[1] - acquiredAt[0]);
        assertTrue(waitedMs >= 600, "the second connection had to wait for the first to finish, waited " + waitedMs + " ms");
    }

    @Test
    void differentOrganisationsDoNotBlockEachOther() throws Exception {
        OrganisationAdminLock lock = lock(Duration.ofSeconds(5), Duration.ofSeconds(30));
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            lock.acquire(UUID.nameUUIDFromBytes("org-a".getBytes()));
            holding.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }));
        holding.await();
        long start = System.nanoTime();
        tx.executeWithoutResult(s -> lock.acquire(UUID.nameUUIDFromBytes("org-b".getBytes())));
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(ms < 1500, "another organisation must not wait, took " + ms + " ms");
    }

    @Test
    void waitingIsBoundedAndTheCallerGetsAControlledError() throws Exception {
        OrganisationAdminLock impatient = lock(Duration.ofMillis(400), Duration.ofSeconds(30));
        OrganisationAdminLock holderLock = lock(Duration.ofSeconds(5), Duration.ofSeconds(30));
        UUID org = UUID.randomUUID();
        CountDownLatch holding = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            holderLock.acquire(org);
            holding.countDown();
            sleep(2500);
        }));
        holding.await();

        long start = System.nanoTime();
        assertThrows(OrganisationBusyException.class, () -> tx.executeWithoutResult(s -> impatient.acquire(org)));
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        holder.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(ms >= 300 && ms < 2000, "gave up after about the configured wait, took " + ms + " ms");
    }

    @Test
    void aHolderStuckInsideItsTransactionIsCutOffAndTheLockIsFreed() throws Exception {
        OrganisationAdminLock stuckHolder = lock(Duration.ofSeconds(5), Duration.ofMillis(600));
        OrganisationAdminLock waiter = lock(Duration.ofSeconds(8), Duration.ofSeconds(30));
        UUID org = UUID.randomUUID();
        CountDownLatch holding = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            stuckHolder.acquire(org);
            holding.countDown();
            sleep(4000); // a hung Keycloak call: idle inside the transaction
            new JdbcTemplate(ds).execute("SELECT 1"); // the database has ended this session by now
        }));
        holding.await();

        long start = System.nanoTime();
        tx.executeWithoutResult(s -> waiter.acquire(org));
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(ms < 3000, "the waiter got the lock when the idle holder was cut off, not after its 4 s stall: " + ms + " ms");
        assertThrows(Exception.class, () -> holder.get(10, TimeUnit.SECONDS), "the stuck holder's own work fails");
        pool.shutdownNow();
    }

    @Test
    void theLockIsReleasedWhenTheTransactionRollsBack() {
        OrganisationAdminLock lock = lock(Duration.ofSeconds(5), Duration.ofSeconds(30));
        UUID org = UUID.randomUUID();

        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> {
            lock.acquire(org);
            throw new IllegalStateException("work failed");
        }));

        long start = System.nanoTime();
        tx.executeWithoutResult(s -> lock.acquire(org));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500);
    }

    @Test
    void theSessionLimitsAreTransactionLocalAndDoNotLeakToLaterWork() throws Exception {
        try (SingleConnectionDataSource one = new SingleConnectionDataSource(ds.getConnection(), true)) {
            JdbcTemplate jdbc = new JdbcTemplate(one);
            String before = jdbc.queryForObject("SHOW lock_timeout", String.class);
            String idleBefore = jdbc.queryForObject("SHOW idle_in_transaction_session_timeout", String.class);
            new TransactionTemplate(new DataSourceTransactionManager(one)).executeWithoutResult(s ->
                    new OrganisationAdminLock(jdbc, Duration.ofSeconds(5), Duration.ofSeconds(30)).acquire(UUID.randomUUID()));

            assertEquals(before, jdbc.queryForObject("SHOW lock_timeout", String.class));
            assertEquals(idleBefore, jdbc.queryForObject("SHOW idle_in_transaction_session_timeout", String.class));
        }
    }
}
