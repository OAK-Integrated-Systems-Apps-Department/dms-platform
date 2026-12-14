package com.oak.dms.tenant;

import com.oak.dms.audit.helper.AuditEventBuilder;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.InvalidUserStateException;
import com.oak.dms.common.exception.LastEligibleAdministratorException;
import com.oak.dms.common.exception.OrganisationBusyException;
import com.oak.dms.security.auth.KeycloakAuthProperties;
import com.oak.dms.security.auth.PasswordResetService;
import com.oak.dms.security.auth.RevokedSessions;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.tenant.dto.CreateTenantAdminRequest;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DATABASE-BACKED, with the limits stated plainly. Real: PostgreSQL transactions, rollback and commit, the real
 * {@link OrganisationAdminLock} across separate connections, real {@link TenantAdminService} code. Simulated: Keycloak
 * (a stateful in-memory fake), the user repository (reads/writes a scratch table through the same transaction), the
 * mail sender, and audit persistence (a stub that writes a scratch row on its own connection - so a row that exists
 * after a failed operation proves the audit was written outside the rolled-back transaction). Not covered: real
 * Keycloak, the real {@code users}/{@code audit_events} schema and the audit hash chain. Skipped unless a disposable
 * database is configured (see {@link PostgresIt}).
 */
class TenantAdminMembershipPostgresIT {

    private DataSource ds;
    private JdbcTemplate jdbc;
    private final UUID tenantId = UUID.randomUUID();

    private UserRepository users;
    private KeycloakUserService keycloak;
    private PasswordResetService mail;
    private AuditService audit;
    private final Set<UUID> keycloakMembers = ConcurrentHashMap.newKeySet();
    private final List<UUID> deletedKeycloakAccounts = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile boolean failAfterInsert;

    @BeforeEach
    void setUp() {
        ds = PostgresIt.dataSource();
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE IF NOT EXISTS it_admin_users (user_id uuid PRIMARY KEY, keycloak_id uuid NOT NULL, "
                + "tenant_id uuid NOT NULL, verified boolean NOT NULL)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS it_audit (id bigserial PRIMARY KEY, tenant_id uuid, action text, outcome text, reason text)");
        keycloakMembers.clear();
        deletedKeycloakAccounts.clear();
        failAfterInsert = false;

        users = mock(UserRepository.class);
        when(users.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(any(), any())).thenAnswer(i -> {
            Collection<UUID> ids = i.getArgument(1);
            return jdbc.query("SELECT user_id, keycloak_id, verified FROM it_admin_users WHERE tenant_id = ?",
                    (rs, n) -> row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3)), i.<UUID>getArgument(0))
                    .stream().filter(u -> ids.contains(u.getKeycloakId())).toList();
        });
        when(users.findByKeycloakIdAndDeletedFalse(any())).thenAnswer(i -> jdbc.query(
                "SELECT user_id, keycloak_id, verified FROM it_admin_users WHERE keycloak_id = ?",
                (rs, n) -> row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3)),
                i.<UUID>getArgument(0)).stream().findFirst());
        when(users.saveAndFlush(any(User.class))).thenAnswer(i -> {
            User u = i.getArgument(0);
            u.setUserId(UUID.randomUUID());
            jdbc.update("INSERT INTO it_admin_users VALUES (?, ?, ?, ?)", u.getUserId(), u.getKeycloakId(), u.getTenantId(), true);
            Thread.sleep(40);
            if (failAfterInsert) {
                throw new IllegalStateException("flush failed after the insert");
            }
            return u;
        });

        keycloak = mock(KeycloakUserService.class);
        when(keycloak.listRealmRoleMemberIds("PLATFORM_ADMIN")).thenReturn(List.of());
        when(keycloak.listRealmRoleMemberIds("TENANT_ADMIN")).thenAnswer(i -> new ArrayList<>(keycloakMembers));
        when(keycloak.canSignIn(any())).thenReturn(true);
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenAnswer(i -> UUID.randomUUID());
        doAnswer(i -> {
            keycloakMembers.add(i.getArgument(0));
            return null;
        }).when(keycloak).assignPlatformRealmRole(any(), anyString());
        doAnswer(i -> {
            Thread.sleep(40);
            keycloakMembers.remove(i.<UUID>getArgument(0));
            return null;
        }).when(keycloak).removePlatformRealmRole(any(), anyString());
        doAnswer(i -> {
            deletedKeycloakAccounts.add(i.getArgument(0));
            return null;
        }).when(keycloak).deleteUser(any());

        mail = mock(PasswordResetService.class);

        audit = mock(AuditService.class);
        when(audit.event(anyString())).thenAnswer(i -> new AuditEventBuilder(audit, i.getArgument(0)));
        doAnswer(i -> {
            AuditEventBuilder b = i.getArgument(0);
            // a different connection with autocommit: if this ran inside a transaction that then rolled back, the row would vanish
            try (Connection c = ds.getConnection()) {
                c.setAutoCommit(true);
                new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c, true)).update(
                        "INSERT INTO it_audit (tenant_id, action, outcome, reason) VALUES (?, ?, ?, ?)",
                        tenantId, b.action(), String.valueOf(b.outcome()), b.failureReason());
            }
            return null;
        }).when(audit).persist(any());
    }

    @AfterEach
    void cleanUp() {
        if (jdbc != null) {
            jdbc.update("DELETE FROM it_admin_users WHERE tenant_id = ?", tenantId);
            jdbc.update("DELETE FROM it_audit WHERE tenant_id = ?", tenantId);
        }
    }

    private User row(UUID userId, UUID keycloakId, boolean verified) {
        User u = new User();
        u.setUserId(userId);
        u.setKeycloakId(keycloakId);
        u.setTenantId(tenantId);
        u.setVerified(verified);
        u.setStatus(User.UserStatus.active);
        u.setEmail(userId + "@example.test");
        u.setDisplayName("Admin " + userId.toString().substring(0, 4));
        return u;
    }

    private UUID seedAdmin(boolean verified) {
        UUID userId = UUID.randomUUID();
        UUID keycloakId = UUID.randomUUID();
        jdbc.update("INSERT INTO it_admin_users VALUES (?, ?, ?, ?)", userId, keycloakId, tenantId, verified);
        keycloakMembers.add(keycloakId);
        return userId;
    }

    private TenantAdminService service(PlatformTransactionManager tm, Duration lockWait) {
        TenantRepository tenants = mock(TenantRepository.class);
        when(tenants.findByTenantIdAndDeletedFalse(tenantId))
                .thenReturn(Optional.of(Tenant.builder().tenantId(tenantId).tenantName("IT Org").build()));
        KeycloakAuthProperties props = new KeycloakAuthProperties();
        props.setClientId("dms-client");
        return new TenantAdminService(tenants, users, keycloak, mail, audit, new RevokedSessions(), props,
                new OrganisationAdminLock(jdbc, lockWait, Duration.ofSeconds(30)), tm);
    }

    private TenantAdminService service() {
        return service(new DataSourceTransactionManager(ds), Duration.ofSeconds(10));
    }

    private int adminRows() {
        return jdbc.queryForObject("SELECT count(*) FROM it_admin_users WHERE tenant_id = ?", Integer.class, tenantId);
    }

    private int auditRows(String outcome, String reason) {
        return jdbc.queryForObject("SELECT count(*) FROM it_audit WHERE tenant_id = ? AND outcome = ? AND coalesce(reason,'') = ?",
                Integer.class, tenantId, outcome, reason == null ? "" : reason);
    }

    private static CreateTenantAdminRequest request(int n) {
        return new CreateTenantAdminRequest("new" + n + "@example.test", "new" + n, "New", "Admin");
    }

    private UUID userIdOf(UUID seeded) {
        return seeded;
    }

    // ---- concurrency with the real database lock ------------------------------------------------------------

    @Test
    void twoSimultaneousRemovalsLeaveOneAdministrator() throws Exception {
        UUID a = seedAdmin(true);
        UUID b = seedAdmin(true);
        TenantAdminService service = service();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (UUID target : List.of(a, b)) {
            results.add(pool.submit(() -> {
                go.await();
                try {
                    service.removeAdmin(tenantId, target);
                    return true;
                } catch (LastEligibleAdministratorException refused) {
                    return false;
                }
            }));
        }
        go.countDown();
        int removed = 0;
        for (Future<Boolean> f : results) {
            removed += f.get(20, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdownNow();

        assertEquals(1, removed);
        assertEquals(1, keycloakMembers.size());
        assertEquals(1, auditRows("DENIED", "LAST_ELIGIBLE_ADMIN"));
    }

    @Test
    void simultaneousAdditionsNeverExceedTheCeiling() throws Exception {
        for (int i = 0; i < TenantAdminService.MAX_ADMINS - 1; i++) {
            seedAdmin(true);
        }
        TenantAdminService service = service();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            int k = n;
            results.add(pool.submit(() -> {
                go.await();
                try {
                    service.addAdmin(tenantId, request(k));
                    return true;
                } catch (InvalidUserStateException full) {
                    return false;
                }
            }));
        }
        go.countDown();
        int accepted = 0;
        for (Future<Boolean> f : results) {
            accepted += f.get(30, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdownNow();

        assertEquals(1, accepted);
        assertEquals(TenantAdminService.MAX_ADMINS, adminRows());
        assertEquals(3, auditRows("FAILURE", "ADMIN_LIMIT_REACHED"));
    }

    // ---- eligibility --------------------------------------------------------------------------------------------

    @Test
    void anUnacceptedInvitationIsNotAReplacementForTheOnlyWorkingAdministrator() {
        UUID working = seedAdmin(true);
        seedAdmin(false);

        assertThrows(LastEligibleAdministratorException.class, () -> service().removeAdmin(tenantId, working));

        assertEquals(2, keycloakMembers.size());
        assertEquals(1, auditRows("DENIED", "LAST_ELIGIBLE_ADMIN"));
    }

    // ---- rollback, reconciliation, audit ----------------------------------------------------------------------

    @Test
    void aFailureAfterTheInsertRollsTheRowBackDeletesTheKeycloakAccountAndStillAudits() {
        seedAdmin(true);
        failAfterInsert = true;

        assertThrows(IllegalStateException.class, () -> service().addAdmin(tenantId, request(1)));

        assertEquals(1, adminRows(), "the inserted row was rolled back by PostgreSQL");
        assertEquals(1, deletedKeycloakAccounts.size());
        assertEquals(1, auditRows("FAILURE", "UNEXPECTED_ERROR"), "the audit row exists although the transaction rolled back");
    }

    @Test
    void aCommitThatReallyCommittedButReportedAnErrorIsReconciledAsSuccessAndNothingIsDeleted() {
        seedAdmin(true);
        DataSourceTransactionManager real = new DataSourceTransactionManager(ds);
        PlatformTransactionManager lying = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition d) { return real.getTransaction(d); }
            @Override public void commit(TransactionStatus s) { real.commit(s); throw new IllegalStateException("ack lost after commit"); }
            @Override public void rollback(TransactionStatus s) { real.rollback(s); }
        };

        var added = service(lying, Duration.ofSeconds(10)).addAdmin(tenantId, request(2));

        assertEquals(2, adminRows());
        assertTrue(deletedKeycloakAccounts.isEmpty(), "a committed account must never be deleted");
        assertEquals(List.of(), added.warnings());
        assertEquals(1, auditRows("SUCCESS", null));
    }

    @Test
    void aCommitThatDidNotCommitIsConfirmedByTheDatabaseAndTheAccountIsDeleted() {
        seedAdmin(true);
        DataSourceTransactionManager real = new DataSourceTransactionManager(ds);
        PlatformTransactionManager failing = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition d) { return real.getTransaction(d); }
            @Override public void commit(TransactionStatus s) { real.rollback(s); throw new IllegalStateException("commit refused"); }
            @Override public void rollback(TransactionStatus s) { real.rollback(s); }
        };

        assertThrows(IllegalStateException.class, () -> service(failing, Duration.ofSeconds(10)).addAdmin(tenantId, request(3)));

        assertEquals(1, adminRows());
        assertEquals(1, deletedKeycloakAccounts.size());
        assertEquals(1, auditRows("FAILURE", "COMMIT_FAILED"));
    }

    // ---- bounded waiting end to end --------------------------------------------------------------------------

    @Test
    void anAdditionWaitingBehindAnotherConnectionGivesUpCleanlyThenSucceedsOnceItIsFree() throws Exception {
        seedAdmin(true);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> new org.springframework.transaction.support.TransactionTemplate(
                new DataSourceTransactionManager(ds)).executeWithoutResult(s -> {
            new OrganisationAdminLock(jdbc, Duration.ofSeconds(5), Duration.ofSeconds(30)).acquire(tenantId);
            holding.countDown();
            try {
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }));
        holding.await();

        assertThrows(OrganisationBusyException.class,
                () -> service(new DataSourceTransactionManager(ds), Duration.ofMillis(400)).addAdmin(tenantId, request(4)));
        assertEquals(1, adminRows());
        assertTrue(deletedKeycloakAccounts.isEmpty());
        assertEquals(1, auditRows("FAILURE", "ORGANISATION_BUSY"));

        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();
        service().addAdmin(tenantId, request(5));
        assertEquals(2, adminRows());
    }
}
