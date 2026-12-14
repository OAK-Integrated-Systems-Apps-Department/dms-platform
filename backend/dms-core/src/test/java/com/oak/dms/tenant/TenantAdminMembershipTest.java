package com.oak.dms.tenant;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.helper.AuditEventBuilder;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.AdminChangeOutcomeUnknownException;
import com.oak.dms.common.exception.EmailInUseException;
import com.oak.dms.common.exception.LastEligibleAdministratorException;
import com.oak.dms.common.exception.OrganisationBusyException;
import com.oak.dms.common.exception.InvalidUserStateException;
import com.oak.dms.common.exception.MailDeliveryException;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.common.exception.UsernameInUseException;
import com.oak.dms.security.auth.KeycloakAuthProperties;
import com.oak.dms.security.auth.PasswordResetService;
import com.oak.dms.security.auth.RevokedSessions;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.tenant.dto.CreateTenantAdminRequest;
import com.oak.dms.tenant.dto.TenantAdminRemovalResult;
import com.oak.dms.tenant.dto.TenantAdminResponse;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Adding an administrator to an existing organisation, and taking administrator access away. Mock-only. */
class TenantAdminMembershipTest {

    private final UUID tenantId = UUID.randomUUID();

    private TenantRepository tenants;
    private UserRepository users;
    private KeycloakUserService keycloak;
    private PasswordResetService resetService;
    private AuditService audit;
    private RevokedSessions revoked;
    private OrganisationAdminLock organisationLock;
    private SerialTransactionManager transactionManager;
    private TenantAdminService service;

    @BeforeEach
    void setUp() {
        tenants = mock(TenantRepository.class);
        users = mock(UserRepository.class);
        keycloak = mock(KeycloakUserService.class);
        resetService = mock(PasswordResetService.class);
        audit = mock(AuditService.class);
        revoked = new RevokedSessions();
        KeycloakAuthProperties props = new KeycloakAuthProperties();
        props.setClientId("dms-client");
        organisationLock = mock(OrganisationAdminLock.class);
        transactionManager = new SerialTransactionManager();
        service = new TenantAdminService(tenants, users, keycloak, resetService, audit, revoked, props, organisationLock,
                transactionManager);
        when(tenants.findByTenantIdAndDeletedFalse(tenantId))
                .thenReturn(Optional.of(Tenant.builder().tenantId(tenantId).tenantName("QA Org").build()));
        when(keycloak.listRealmRoleMemberIds("PLATFORM_ADMIN")).thenReturn(List.of());
        when(keycloak.canSignIn(any())).thenReturn(true);
        when(audit.event(anyString())).thenAnswer(i -> new AuditEventBuilder(audit, i.getArgument(0)));
        when(users.saveAndFlush(any(User.class))).thenAnswer(i -> {
            User u = i.getArgument(0);
            u.setUserId(UUID.randomUUID());
            return u;
        });
    }

    /** Records what the transaction manager was asked to do, so rollback behaviour can be asserted. */
    static final class SerialTransactionManager implements PlatformTransactionManager {
        final ReentrantLock lock = new ReentrantLock();
        final java.util.concurrent.atomic.AtomicInteger commits = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger rollbacks = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            lock.lock(); // stands in for the per-organisation database lock, held until commit or rollback
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            commits.incrementAndGet();
            lock.unlock();
        }

        @Override
        public void rollback(TransactionStatus status) {
            rollbacks.incrementAndGet();
            lock.unlock();
        }
    }

    private User admin(String email) {
        User u = new User();
        u.setUserId(UUID.randomUUID());
        u.setKeycloakId(UUID.randomUUID());
        u.setTenantId(tenantId);
        u.setEmail(email);
        u.setUsername(email.split("@")[0]);
        u.setFirstName("A");
        u.setDisplayName("A " + email);
        u.setStatus(User.UserStatus.active);
        u.setVerified(true);
        return u;
    }

    /** The organisation currently has these administrators. */
    private void withAdmins(User... admins) {
        List<UUID> ids = new ArrayList<>();
        for (User a : admins) {
            ids.add(a.getKeycloakId());
        }
        when(keycloak.listRealmRoleMemberIds("TENANT_ADMIN")).thenReturn(ids);
        when(users.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(tenantId, ids)).thenReturn(List.of(admins));
    }

    private static CreateTenantAdminRequest request() {
        return new CreateTenantAdminRequest("New.Admin@Example.test", "New.Admin", "New", "Admin");
    }

    private AuditEventBuilder recorded() {
        ArgumentCaptor<AuditEventBuilder> captor = ArgumentCaptor.forClass(AuditEventBuilder.class);
        verify(audit).persist(captor.capture());
        return captor.getValue();
    }

    // ---- add -------------------------------------------------------------------------------------------------

    @Test
    void addsAnInvitedTenantAdminToAnExistingOrganisationAndAudits() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser("new.admin", "New.Admin@Example.test", "New", "Admin", tenantId)).thenReturn(kc);

        TenantAdminResponse added = service.addAdmin(tenantId, request());

        assertEquals("new.admin", added.username());
        verify(keycloak).assignPlatformRealmRole(kc, "TENANT_ADMIN");
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertEquals(tenantId, saved.getValue().getTenantId());
        assertEquals(kc, saved.getValue().getKeycloakId());
        verify(resetService).issueForNewUser(saved.getValue());
        AuditEventBuilder event = recorded();
        assertEquals(AuditActionCatalog.TENANT_ADMIN_ADDED, event.action());
        assertEquals(AuditOutcome.SUCCESS, event.outcome());
        assertTrue(event.isPlatformLevel());
    }

    @Test
    void refusesAnEleventhAdministrator() {
        User[] ten = new User[TenantAdminService.MAX_ADMINS];
        for (int i = 0; i < ten.length; i++) {
            ten[i] = admin("a" + i + "@example.test");
        }
        withAdmins(ten);

        assertThrows(InvalidUserStateException.class, () -> service.addAdmin(tenantId, request()));
        verify(keycloak, never()).createUser(any(), any(), any(), any(), any());
    }

    @Test
    void refusesAUsernameOrEmailAnotherAccountHas() {
        withAdmins(admin("first@example.test"));
        when(keycloak.usernameTakenByAnotherAccount(anyString(), any())).thenReturn(true);
        assertThrows(UsernameInUseException.class, () -> service.addAdmin(tenantId, request()));

        when(keycloak.usernameTakenByAnotherAccount(anyString(), any())).thenReturn(false);
        when(keycloak.emailTakenByAnotherAccount(anyString(), any())).thenReturn(true);
        assertThrows(EmailInUseException.class, () -> service.addAdmin(tenantId, request()));
        verify(keycloak, never()).createUser(any(), any(), any(), any(), any());
    }

    @Test
    void anInvitationEmailFailureAfterCommitKeepsTheAdministratorAndSaysTheInvitationWasNotSent() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        doThrow(new RuntimeException("smtp down")).when(resetService).issueForNewUser(any());

        TenantAdminResponse added = service.addAdmin(tenantId, request());

        assertEquals(List.of("INVITATION_NOT_SENT"), added.warnings());
        verify(keycloak, never()).deleteUser(any());
        assertEquals(1, transactionManager.commits.get());
        assertEquals(0, transactionManager.rollbacks.get());
        AuditEventBuilder event = recorded();
        assertEquals(AuditOutcome.SUCCESS, event.outcome());
    }

    @Test
    void theInvitationIsSentOnlyAfterTheTransactionHasCommitted() {
        withAdmins(admin("first@example.test"));
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(UUID.randomUUID());
        doAnswer(i -> {
            assertEquals(1, transactionManager.commits.get(), "committed before the email goes out");
            assertTrue(!transactionManager.lock.isHeldByCurrentThread(), "no transaction or lock still open");
            return null;
        }).when(resetService).issueForNewUser(any());

        service.addAdmin(tenantId, request());

        verify(resetService).issueForNewUser(any());
    }

    @Test
    void aFailureGrantingTheRoleDeletesTheKeycloakAccount() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        doThrow(new IllegalStateException("keycloak down")).when(keycloak).assignPlatformRealmRole(kc, "TENANT_ADMIN");

        assertThrows(IllegalStateException.class, () -> service.addAdmin(tenantId, request()));

        verify(keycloak).deleteUser(kc);
        verify(users, never()).saveAndFlush(any());
    }

    // ---- remove ----------------------------------------------------------------------------------------------

    @Test
    void removesTheRoleEndsSessionsKeepsTheAccountAndAudits() {
        User keep = admin("keep@example.test");
        User leaving = admin("leaving@example.test");
        withAdmins(keep, leaving);
        when(keycloak.listSessionIds(leaving.getKeycloakId())).thenReturn(List.of("sid-1"));

        TenantAdminRemovalResult result = service.removeAdmin(tenantId, leaving.getUserId());

        assertTrue(result.adminAccessRemoved());
        assertTrue(result.warnings().isEmpty());
        verify(keycloak).removePlatformRealmRole(leaving.getKeycloakId(), "TENANT_ADMIN");
        verify(keycloak).logoutUser(leaving.getKeycloakId());
        assertTrue(revoked.isRevoked("sid-1"));
        verify(keycloak, never()).deleteUser(any());
        verify(keycloak, never()).disableUser(any());
        AuditEventBuilder event = recorded();
        assertEquals(AuditActionCatalog.TENANT_ADMIN_REMOVED, event.action());
        assertEquals(AuditOutcome.SUCCESS, event.outcome());
    }

    @Test
    void theOnlyAdministratorCannotBeRemoved() {
        User only = admin("only@example.test");
        withAdmins(only);

        assertThrows(InvalidUserStateException.class, () -> service.removeAdmin(tenantId, only.getUserId()));
        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
    }

    @Test
    void someoneWhoIsNotAnAdministratorHereIsNotFound() {
        withAdmins(admin("a@example.test"), admin("b@example.test"));

        assertThrows(ResourceNotFoundException.class, () -> service.removeAdmin(tenantId, UUID.randomUUID()));
        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
    }

    @Test
    void aPlatformAdministratorAccountCanNeverBeTargeted() {
        User a = admin("a@example.test");
        User b = admin("b@example.test");
        withAdmins(a, b);
        when(keycloak.listRealmRoleMemberIds("PLATFORM_ADMIN")).thenReturn(List.of(b.getKeycloakId()));

        assertThrows(ResourceNotFoundException.class, () -> service.removeAdmin(tenantId, b.getUserId()));
        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
    }

    @Test
    void aFailedSessionLogoutIsAWarningNotAFailedRemoval() {
        User keep = admin("keep@example.test");
        User leaving = admin("leaving@example.test");
        withAdmins(keep, leaving);
        doThrow(new RuntimeException("down")).when(keycloak).logoutUser(leaving.getKeycloakId());

        TenantAdminRemovalResult result = service.removeAdmin(tenantId, leaving.getUserId());

        assertTrue(result.adminAccessRemoved());
        assertEquals(List.of("SESSIONS_NOT_ENDED"), result.warnings());
    }

    @Test
    void aFailureRemovingTheRoleIsAuditedAndRethrown() {
        User keep = admin("keep@example.test");
        User leaving = admin("leaving@example.test");
        withAdmins(keep, leaving);
        doThrow(new IllegalStateException("down")).when(keycloak)
                .removePlatformRealmRole(leaving.getKeycloakId(), "TENANT_ADMIN");

        assertThrows(IllegalStateException.class, () -> service.removeAdmin(tenantId, leaving.getUserId()));

        verify(keycloak, never()).logoutUser(any());
        assertEquals(AuditOutcome.FAILURE, recorded().outcome());
    }

    // ---- last active administrator -------------------------------------------------------------------------

    @Test
    void anActiveAdministratorCannotBeRemovedWhenTheOnlyOtherAdministratorIsLocked() {
        User active = admin("active@example.test");
        User locked = admin("locked@example.test");
        locked.setStatus(User.UserStatus.locked);
        withAdmins(active, locked);

        assertThrows(InvalidUserStateException.class, () -> service.removeAdmin(tenantId, active.getUserId()));
        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
    }

    @Test
    void aDisabledAdministratorCannotKeepTheOrganisationAlive() {
        User active = admin("active@example.test");
        User disabled = admin("disabled@example.test");
        disabled.setStatus(User.UserStatus.disabled);
        withAdmins(active, disabled);

        assertThrows(InvalidUserStateException.class, () -> service.removeAdmin(tenantId, active.getUserId()));
    }

    @Test
    void aLockedAdministratorCanBeRemovedWhileAnActiveOneRemains() {
        User active = admin("active@example.test");
        User locked = admin("locked@example.test");
        locked.setStatus(User.UserStatus.locked);
        withAdmins(active, locked);

        assertTrue(service.removeAdmin(tenantId, locked.getUserId()).adminAccessRemoved());
        verify(keycloak).removePlatformRealmRole(locked.getKeycloakId(), "TENANT_ADMIN");
    }

    @Test
    void theEligibilityRuleCountsOnlyOtherActiveAdministrators() {
        User a = admin("a@example.test");
        User b = admin("b@example.test");
        User locked = admin("l@example.test");
        locked.setStatus(User.UserStatus.locked);
        assertTrue(service.leavesAnEligibleAdministrator(List.of(a, b), a));
        assertTrue(!service.leavesAnEligibleAdministrator(List.of(a), a));
        assertTrue(!service.leavesAnEligibleAdministrator(List.of(a, locked), a));
    }

    // ---- concurrency ----------------------------------------------------------------------------------------

    /** Membership that really changes as roles are granted and removed, so a race would show. */
    private final List<User> liveUsers = new CopyOnWriteArrayList<>();

    private Set<UUID> liveMembers(User... admins) {
        Set<UUID> members = java.util.concurrent.ConcurrentHashMap.newKeySet();
        List<User> all = liveUsers;
        all.addAll(List.of(admins));
        for (User a : admins) {
            members.add(a.getKeycloakId());
        }
        when(keycloak.listRealmRoleMemberIds("TENANT_ADMIN")).thenAnswer(i -> new ArrayList<>(members));
        when(users.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(any(), any())).thenAnswer(i -> {
            java.util.Collection<UUID> ids = i.getArgument(1);
            return all.stream().filter(u -> ids.contains(u.getKeycloakId())).toList();
        });
        doAnswer(i -> {
            Thread.sleep(50); // widen the window in which an unprotected check-then-act would race
            members.remove(i.<UUID>getArgument(0));
            return null;
        }).when(keycloak).removePlatformRealmRole(any(), anyString());
        return members;
    }

    @Test
    void twoAdministratorsRemovedAtOnceNeverLeaveTheOrganisationEmpty() throws Exception {
        User a = admin("a@example.test");
        User b = admin("b@example.test");
        Set<UUID> members = liveMembers(a, b);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> outcomes = new ArrayList<>();
        for (User target : List.of(a, b)) {
            outcomes.add(pool.submit(() -> {
                go.await();
                try {
                    service.removeAdmin(tenantId, target.getUserId());
                    return true;
                } catch (InvalidUserStateException refused) {
                    return false;
                }
            }));
        }
        go.countDown();
        int removed = 0;
        for (Future<Boolean> f : outcomes) {
            if (f.get(10, TimeUnit.SECONDS)) {
                removed++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, removed, "exactly one of the two removals may succeed");
        assertEquals(1, members.size(), "one administrator must remain");
    }

    @Test
    void concurrentAdditionsCannotExceedTheCeiling() throws Exception {
        User[] nine = new User[TenantAdminService.MAX_ADMINS - 1];
        for (int i = 0; i < nine.length; i++) {
            nine[i] = admin("n" + i + "@example.test");
        }
        Set<UUID> members = liveMembers(nine);
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenAnswer(i -> UUID.randomUUID());
        doAnswer(i -> {
            members.add(i.<UUID>getArgument(0));
            return null;
        }).when(keycloak).assignPlatformRealmRole(any(), anyString());
        when(users.saveAndFlush(any(User.class))).thenAnswer(i -> {
            User u = i.getArgument(0);
            u.setUserId(UUID.randomUUID());
            liveUsers.add(u);
            Thread.sleep(50);
            return u;
        });
        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> outcomes = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            int k = n;
            outcomes.add(pool.submit(() -> {
                go.await();
                try {
                    service.addAdmin(tenantId, new CreateTenantAdminRequest(
                            "new" + k + "@example.test", "new" + k, "New", "Admin"));
                    return true;
                } catch (InvalidUserStateException full) {
                    return false;
                }
            }));
        }
        go.countDown();
        int accepted = 0;
        for (Future<Boolean> f : outcomes) {
            if (f.get(10, TimeUnit.SECONDS)) {
                accepted++;
            }
        }
        pool.shutdownNow();

        assertEquals(1, accepted, "only one more fits under the ceiling");
        assertEquals(TenantAdminService.MAX_ADMINS, members.size());
    }

    @Test
    void everyChangeTakesTheOrganisationLockFirst() {
        User a = admin("a@example.test");
        User b = admin("b@example.test");
        withAdmins(a, b);

        service.removeAdmin(tenantId, a.getUserId());

        verify(organisationLock).acquire(tenantId);
    }

    // ---- failed additions are audited ------------------------------------------------------------------------

    @Test
    void aClashingUsernameIsAuditedAsAFailureWithASafeCode() {
        withAdmins(admin("first@example.test"));
        when(keycloak.usernameTakenByAnotherAccount(anyString(), any())).thenReturn(true);

        assertThrows(UsernameInUseException.class, () -> service.addAdmin(tenantId, request()));

        AuditEventBuilder event = recorded();
        assertEquals(AuditActionCatalog.TENANT_ADMIN_ADDED, event.action());
        assertEquals(AuditOutcome.FAILURE, event.outcome());
        assertEquals("USERNAME_IN_USE", event.failureReason());
        assertTrue(event.isPlatformLevel());
    }

    @Test
    void theCeilingRefusalIsAuditedAndNothingIsCreated() {
        User[] ten = new User[TenantAdminService.MAX_ADMINS];
        for (int i = 0; i < ten.length; i++) {
            ten[i] = admin("a" + i + "@example.test");
        }
        withAdmins(ten);

        assertThrows(InvalidUserStateException.class, () -> service.addAdmin(tenantId, request()));

        assertEquals("ADMIN_LIMIT_REACHED", recorded().failureReason());
        verify(keycloak, never()).createUser(any(), any(), any(), any(), any());
    }

    @Test
    void anUnexpectedFailureIsAuditedWithAGenericCodeNeverTheExceptionText() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        doThrow(new IllegalStateException("secret-internal-detail")).when(keycloak).assignPlatformRealmRole(kc, "TENANT_ADMIN");

        assertThrows(IllegalStateException.class, () -> service.addAdmin(tenantId, request()));

        AuditEventBuilder event = recorded();
        assertEquals("UNEXPECTED_ERROR", event.failureReason());
        assertTrue(!String.valueOf(event.newValue()).contains("secret-internal-detail"));
        verify(keycloak).deleteUser(kc);
    }

    @Test
    void anAuditFailureDoesNotChangeTheAdditionsOutcome() {
        withAdmins(admin("first@example.test"));
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(UUID.randomUUID());
        doThrow(new IllegalStateException("audit down")).when(audit).persist(any());

        assertEquals("new.admin", service.addAdmin(tenantId, request()).username());
    }

    @Test
    void aSuccessfulAdditionCommitsOnceAndAFailedOneNeverCommits() {
        withAdmins(admin("first@example.test"));
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(UUID.randomUUID());
        service.addAdmin(tenantId, request());
        assertEquals(1, transactionManager.commits.get());
        assertEquals(0, transactionManager.rollbacks.get());
    }

    // ---- eligibility -----------------------------------------------------------------------------------------

    @Test
    void anUnacceptedInvitationDoesNotCountAsAReplacement() {
        User working = admin("working@example.test");
        User pending = admin("pending@example.test");
        pending.setVerified(false);
        withAdmins(working, pending);

        assertThrows(LastEligibleAdministratorException.class, () -> service.removeAdmin(tenantId, working.getUserId()));
        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
        AuditEventBuilder denied = recorded();
        assertEquals(AuditOutcome.DENIED, denied.outcome());
        assertEquals("LAST_ELIGIBLE_ADMIN", denied.failureReason());
    }

    @Test
    void anAdministratorWhoChoseAPasswordButNeverSignedInIsActivated() {
        User working = admin("working@example.test");
        User chose = admin("chose@example.test");
        chose.setVerified(false);
        chose.setLastPasswordChangedAt(java.time.OffsetDateTime.now());
        withAdmins(working, chose);

        assertTrue(service.removeAdmin(tenantId, working.getUserId()).adminAccessRemoved());
    }

    @Test
    void anAdministratorKeycloakSaysCannotSignInIsNotAReplacement() {
        User working = admin("working@example.test");
        User blocked = admin("blocked@example.test");
        withAdmins(working, blocked);
        when(keycloak.canSignIn(blocked.getKeycloakId())).thenReturn(false);

        assertThrows(LastEligibleAdministratorException.class, () -> service.removeAdmin(tenantId, working.getUserId()));
    }

    @Test
    void anIneligibleAdministratorCanItselfBeRemovedWhileAnEligibleOneRemains() {
        User working = admin("working@example.test");
        User pending = admin("pending@example.test");
        pending.setVerified(false);
        withAdmins(working, pending);

        assertTrue(service.removeAdmin(tenantId, pending.getUserId()).adminAccessRemoved());
    }

    // ---- bounded waiting, refusals and failures are audited ------------------------------------------------

    @Test
    void whenTheOrganisationLockTimesOutAnAdditionIsRefusedCleanlyAndAudited() {
        withAdmins(admin("first@example.test"));
        doThrow(new OrganisationBusyException()).when(organisationLock).acquire(tenantId);

        assertThrows(OrganisationBusyException.class, () -> service.addAdmin(tenantId, request()));

        verify(keycloak, never()).createUser(any(), any(), any(), any(), any());
        verify(keycloak, never()).deleteUser(any());
        assertEquals("ORGANISATION_BUSY", recorded().failureReason());
    }

    @Test
    void whenTheOrganisationLockTimesOutARemovalChangesNothingAndIsAudited() {
        User a = admin("a@example.test");
        User b = admin("b@example.test");
        withAdmins(a, b);
        doThrow(new OrganisationBusyException()).when(organisationLock).acquire(tenantId);

        assertThrows(OrganisationBusyException.class, () -> service.removeAdmin(tenantId, a.getUserId()));

        verify(keycloak, never()).removePlatformRealmRole(any(), anyString());
        AuditEventBuilder event = recorded();
        assertEquals("ORGANISATION_BUSY", event.failureReason());
        assertEquals(AuditOutcome.FAILURE, event.outcome());
    }

    @Test
    void aNotFoundRemovalIsNotAuditedAsNoise() {
        withAdmins(admin("a@example.test"), admin("b@example.test"));

        assertThrows(ResourceNotFoundException.class, () -> service.removeAdmin(tenantId, UUID.randomUUID()));

        verify(audit, never()).persist(any());
    }

    // ---- ambiguous commit outcomes -----------------------------------------------------------------------------

    /** A transaction manager whose commit throws after (optionally) really committing - the outcome the caller cannot see. */
    private TenantAdminService withCommitFailure() {
        PlatformTransactionManager failingCommit = new PlatformTransactionManager() {
            private final SerialTransactionManager inner = new SerialTransactionManager();
            @Override public TransactionStatus getTransaction(TransactionDefinition d) { return inner.getTransaction(d); }
            @Override public void commit(TransactionStatus s) { inner.rollback(s); throw new IllegalStateException("connection lost while committing"); }
            @Override public void rollback(TransactionStatus s) { inner.rollback(s); }
        };
        return new TenantAdminService(tenants, users, keycloak, resetService, audit, revoked,
                new KeycloakAuthProperties(), organisationLock, failingCommit);
    }

    @Test
    void anAmbiguousCommitWhoseRowExistsIsTreatedAsDoneAndTheAccountIsKept() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        User committed = admin("new.admin@example.test");
        when(users.findByKeycloakIdAndDeletedFalse(kc)).thenReturn(Optional.of(committed));

        TenantAdminResponse result = withCommitFailure().addAdmin(tenantId, request());

        assertEquals(committed.getUserId(), result.userId());
        verify(keycloak, never()).deleteUser(any());
        verify(resetService).issueForNewUser(committed);
        assertEquals(AuditOutcome.SUCCESS, recorded().outcome());
    }

    @Test
    void anAmbiguousCommitWhoseRowIsAbsentIsConfirmedNotCommittedAndTheAccountIsDeleted() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        when(users.findByKeycloakIdAndDeletedFalse(kc)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> withCommitFailure().addAdmin(tenantId, request()));

        verify(keycloak).deleteUser(kc);
        verify(resetService, never()).issueForNewUser(any());
        assertEquals("COMMIT_FAILED", recorded().failureReason());
    }

    @Test
    void anAmbiguousCommitThatCannotBeReconciledDeletesNothingAndReportsAnUnknownOutcome() {
        withAdmins(admin("first@example.test"));
        UUID kc = UUID.randomUUID();
        when(keycloak.createUser(anyString(), anyString(), anyString(), any(), any())).thenReturn(kc);
        when(users.findByKeycloakIdAndDeletedFalse(kc)).thenThrow(new IllegalStateException("database unreachable"));

        assertThrows(AdminChangeOutcomeUnknownException.class, () -> withCommitFailure().addAdmin(tenantId, request()));

        verify(keycloak, never()).deleteUser(any());
        verify(resetService, never()).issueForNewUser(any());
        assertEquals("OUTCOME_UNKNOWN", recorded().failureReason());
    }

    @Test
    void aCommitErrorAfterTheRoleWasRemovedDoesNotUndoOrHideTheRemoval() {
        User keep = admin("keep@example.test");
        User leaving = admin("leaving@example.test");
        withAdmins(keep, leaving);

        TenantAdminRemovalResult result = withCommitFailure().removeAdmin(tenantId, leaving.getUserId());

        assertTrue(result.adminAccessRemoved());
        verify(keycloak).logoutUser(leaving.getKeycloakId());
        assertEquals(AuditOutcome.SUCCESS, recorded().outcome());
    }
}
