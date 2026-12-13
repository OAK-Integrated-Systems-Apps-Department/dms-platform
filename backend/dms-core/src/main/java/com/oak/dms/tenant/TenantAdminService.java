package com.oak.dms.tenant;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.exception.AdminChangeOutcomeUnknownException;
import com.oak.dms.common.exception.EmailInUseException;
import com.oak.dms.common.exception.LastEligibleAdministratorException;
import com.oak.dms.common.exception.OrganisationBusyException;
import com.oak.dms.common.exception.ApiException;
import com.oak.dms.common.exception.InvalidUserStateException;
import com.oak.dms.common.exception.MailDeliveryException;
import com.oak.dms.common.exception.ResourceNotFoundException;
import com.oak.dms.common.exception.UsernameInUseException;
import com.oak.dms.security.auth.KeycloakAuthProperties;
import com.oak.dms.security.auth.PasswordResetService;
import com.oak.dms.security.auth.RevokedSessions;
import com.oak.dms.common.exception.KeycloakUserAlreadyExistsException;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.tenant.dto.CreateTenantAdminRequest;
import com.oak.dms.tenant.dto.TenantAdminRemovalResult;
import com.oak.dms.tenant.dto.TenantAdminPasswordResetResult;
import com.oak.dms.tenant.dto.TenantAdminResponse;
import com.oak.dms.tenant.dto.UpdateTenantAdminRequest;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.mail.MailException;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What the platform administrator can do about a tenant's administrators after provisioning
 * ({@link TenantProvisioningService}): see who they are, correct their details, and send the
 * invitation again. Every other user operation acts on the caller's own tenant only, which is why a
 * platform administrator could not reach these accounts before.
 * <p>
 * The administrators of a tenant are its users holding the TENANT_ADMIN realm role. Keycloak lists
 * the members of that role across all tenants; this narrows them to one tenant by matching
 * {@code users.keycloak_id}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantAdminService {

    private static final String TENANT_ADMIN_ROLE = "TENANT_ADMIN";
    private static final String PLATFORM_ADMIN_ROLE = "PLATFORM_ADMIN";
    /** Same ceiling as provisioning: the first administrator plus at most nine more. */
    static final int MAX_ADMINS = 10;
    /** Longest an access token issued by the realm can stay valid (realm lifespan 30 min); revoked session ids are remembered this long. */
    private static final Duration ACCESS_TOKEN_MAX_LIFETIME = Duration.ofMinutes(30);

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final KeycloakUserService keycloakUserService;
    private final PasswordResetService passwordResetService;
    private final AuditService auditService;
    private final RevokedSessions revokedSessions;
    private final KeycloakAuthProperties authProperties;
    private final OrganisationAdminLock organisationLock;
    /** A template is built per use from the application's transaction manager (same pattern as RecycleBinService). */
    private final PlatformTransactionManager transactionManager;
    /** Striped by user id: two resets of the same account run one after the other (per instance). */
    private final Object[] resetLocks = java.util.stream.Stream.generate(Object::new).limit(64).toArray();

    @Transactional(readOnly = true)
    public List<TenantAdminResponse> listAdmins(UUID tenantId) {
        requireTenant(tenantId);
        return findAdmins(tenantId).stream()
                .sorted(Comparator.comparing(User::getCreatedAt))
                .map(TenantAdminService::toResponse)
                .toList();
    }

    /**
     * Adds another administrator to an organisation that already exists: a new account in the organisation, granted
     * TENANT_ADMIN, then invited by email to set its password - the same steps provisioning takes.
     * <p>
     * <b>Order and consistency.</b> The membership check, the Keycloak account/role and the database row happen inside
     * one database transaction that first takes the organisation lock ({@link OrganisationAdminLock}, bounded wait).
     * Keycloak is not transactional, so the outcome of that transaction is classified before anything is undone:
     * <ul>
     *   <li>the work threw -> nothing was committed, and the Keycloak account created by this call is deleted;</li>
     *   <li>the work finished but the commit threw -> the outcome is <em>unknown</em>: the row is looked up. Found: it
     *       committed and the addition continues as a success. Not found: confirmed not committed, so the Keycloak
     *       account is deleted. The lookup itself failing: nothing is deleted, the failure is audited as unknown and a
     *       controlled error asks the caller to check the list.</li>
     * </ul>
     * The invitation email is sent only after persistence is confirmed. If it fails the administrator exists and the
     * result carries {@code INVITATION_NOT_SENT}; "Resend invitation" is the recovery. Success and failure audit
     * records are written after the transaction, so neither can be rolled back with the work.
     */
    public TenantAdminResponse addAdmin(UUID tenantId, CreateTenantAdminRequest request) {
        Tenant tenant = requireTenant(tenantId);
        AtomicReference<UUID> createdKeycloakId = new AtomicReference<>();
        AtomicReference<User> finished = new AtomicReference<>();
        User saved;
        try {
            saved = new TransactionTemplate(transactionManager).execute(status -> {
                User created = addAdminLocked(tenant, request, createdKeycloakId);
                finished.set(created);
                return created;
            });
        } catch (RuntimeException failure) {
            saved = settleFailedAddition(tenant, request, failure, createdKeycloakId.get(), finished.get());
        }
        List<String> warnings = new ArrayList<>();
        try {
            passwordResetService.issueForNewUser(saved);
        } catch (RuntimeException mailFailure) {
            log.error("Invitation email to new administrator {} of tenant {} could not be sent; the account exists and "
                    + "the invitation can be resent: {}", saved.getUserId(), tenantId, mailFailure.getMessage());
            warnings.add("INVITATION_NOT_SENT");
        }
        log.info("Platform admin added tenant admin {} to tenant {}, warnings={}", saved.getUserId(), tenantId, warnings);
        if (!recordAdminChange(AuditActionCatalog.TENANT_ADMIN_ADDED, tenant, saved, AuditOutcome.SUCCESS, warnings)) {
            warnings.add("AUDIT_NOT_RECORDED");
        }
        return toResponse(saved).withWarnings(warnings);
    }

    /**
     * Decides what a failed transaction means for the addition. Returns the user when the row turned out to be committed
     * after all; otherwise audits the failure, undoes the Keycloak account when that is safe, and throws.
     */
    private User settleFailedAddition(Tenant tenant, CreateTenantAdminRequest request, RuntimeException failure,
                                      UUID createdKeycloakId, User finishedWork) {
        UUID tenantId = tenant.getTenantId();
        RuntimeException surfaced = failure instanceof DataIntegrityViolationException ? new EmailInUseException() : failure;
        String code = null;
        if (finishedWork != null && createdKeycloakId != null) {
            // The work completed; only the commit failed, so what happened to the row is unknown until it is looked up.
            try {
                Optional<User> committed = userRepository.findByKeycloakIdAndDeletedFalse(createdKeycloakId);
                if (committed.isPresent()) {
                    log.warn("The commit of a new administrator in tenant {} reported an error but the row exists; "
                            + "treating the addition as done: {}", tenantId, failure.getMessage());
                    return committed.get();
                }
            } catch (RuntimeException lookupFailure) {
                log.error("Could not confirm whether new administrator {} of tenant {} was committed; the Keycloak "
                        + "account is NOT deleted - reconcile manually: {}", createdKeycloakId, tenantId,
                        lookupFailure.getMessage());
                surfaced = new AdminChangeOutcomeUnknownException();
                code = "OUTCOME_UNKNOWN";
                recordAddFailure(tenant, request, surfaced, code);
                throw surfaced;
            }
            code = "COMMIT_FAILED";
        }
        if (createdKeycloakId != null) {
            deleteKeycloakAccountQuietly(createdKeycloakId, tenantId);
        }
        recordAddFailure(tenant, request, surfaced, code);
        throw surfaced;
    }

    private User addAdminLocked(Tenant tenant, CreateTenantAdminRequest request, AtomicReference<UUID> createdKeycloakId) {
        UUID tenantId = tenant.getTenantId();
        organisationLock.acquire(tenantId);
        if (findAdmins(tenantId).size() >= MAX_ADMINS) {
            throw new InvalidUserStateException(
                    "An organisation can have at most " + MAX_ADMINS + " administrators.");
        }
        String email = request.email().strip();
        String username = request.username().strip().toLowerCase(Locale.ROOT);
        String firstName = request.firstName().strip();
        String lastName = request.lastName() == null || request.lastName().isBlank() ? null : request.lastName().strip();

        // A throwaway id stands in for "the account being excluded": there is no account yet, so any hit is a clash.
        UUID nobody = UUID.randomUUID();
        if (userRepository.existsByTenantIdAndUsernameIgnoreCase(tenantId, username)
                || keycloakUserService.usernameTakenByAnotherAccount(username, nobody)) {
            throw new UsernameInUseException();
        }
        if (userRepository.existsByTenantIdAndEmailIgnoreCaseAndUserIdNot(tenantId, email, nobody)
                || keycloakUserService.emailTakenByAnotherAccount(email, nobody)) {
            throw new EmailInUseException();
        }

        UUID keycloakId;
        try {
            keycloakId = keycloakUserService.createUser(username, email, firstName, lastName, tenantId);
        } catch (KeycloakUserAlreadyExistsException e) {
            throw new EmailInUseException();
        }
        createdKeycloakId.set(keycloakId);
        keycloakUserService.assignPlatformRealmRole(keycloakId, TENANT_ADMIN_ROLE);
        return userRepository.saveAndFlush(User.builder()
                .tenantId(tenantId)
                .keycloakId(keycloakId)
                .email(email)
                .username(username)
                .firstName(firstName)
                .lastName(lastName)
                .displayName(User.displayName(firstName, lastName))
                .status(User.UserStatus.active)
                .build());
    }

    /**
     * Takes administrator access away from someone: the TENANT_ADMIN role is removed and their sessions are ended so the
     * access stops now. The account, its documents and its other roles stay - this is a demotion, not a deletion.
     * Refused for platform administrators, and when it would leave the organisation without an <em>eligible</em>
     * administrator (see {@link #isEligible}). The check and the role removal happen under the organisation lock, so two
     * removals cannot both pass the check. Nothing is written to the database by the removal itself, so if the
     * transaction's commit fails after the role was removed the removal still stands (Keycloak holds the result) and
     * continues. Refusals and failures are audited after the transaction; sessions are ended after it.
     */
    public TenantAdminRemovalResult removeAdmin(UUID tenantId, UUID userId) {
        Tenant tenant = requireTenant(tenantId);
        AtomicReference<User> target = new AtomicReference<>();
        AtomicBoolean roleRemoved = new AtomicBoolean();
        AtomicBoolean roleRemovalStarted = new AtomicBoolean();
        User admin;
        try {
            admin = new TransactionTemplate(transactionManager).execute(status -> {
                organisationLock.acquire(tenantId);
                List<User> admins = findAdmins(tenantId);
                User found = admins.stream().filter(u -> u.getUserId().equals(userId)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Tenant administrator", userId));
                target.set(found);
                if (keycloakUserService.listRealmRoleMemberIds(PLATFORM_ADMIN_ROLE).contains(found.getKeycloakId())) {
                    throw new ResourceNotFoundException("Tenant administrator", userId);
                }
                if (!leavesAnEligibleAdministrator(admins, found)) {
                    throw new LastEligibleAdministratorException();
                }
                roleRemovalStarted.set(true);
                keycloakUserService.removePlatformRealmRole(found.getKeycloakId(), TENANT_ADMIN_ROLE);
                roleRemoved.set(true);
                return found;
            });
        } catch (RuntimeException failure) {
            if (roleRemoved.get()) {
                log.warn("The transaction around a completed admin removal in tenant {} ended with an error; the role "
                        + "is already removed, so the removal continues: {}", tenantId, failure.getMessage());
                admin = target.get();
            } else {
                recordRemovalFailure(tenant, userId, target.get(), failure, roleRemovalStarted.get());
                throw failure;
            }
        }
        List<String> warnings = new ArrayList<>();
        endSessions(admin, warnings);
        log.info("Platform admin removed admin access of {} in tenant {}, warnings={}", userId, tenantId, warnings);
        if (!recordAdminChange(AuditActionCatalog.TENANT_ADMIN_REMOVED, tenant, admin, AuditOutcome.SUCCESS, warnings)) {
            warnings.add("AUDIT_NOT_RECORDED");
        }
        return new TenantAdminRemovalResult(true, List.copyOf(warnings));
    }

    /** Audits a refused or failed removal; not-found is not audited (nothing to attribute, and it would be noise). */
    private void recordRemovalFailure(Tenant tenant, UUID userId, User found, RuntimeException failure,
                                      boolean roleRemovalStarted) {
        String code;
        AuditOutcome outcome = AuditOutcome.FAILURE;
        if (failure instanceof LastEligibleAdministratorException) {
            code = "LAST_ELIGIBLE_ADMIN";
            outcome = AuditOutcome.DENIED;
        } else if (failure instanceof OrganisationBusyException) {
            code = "ORGANISATION_BUSY";
        } else if (failure instanceof ResourceNotFoundException) {
            return;
        } else {
            code = roleRemovalStarted ? failureCode(failure) : "UNEXPECTED_ERROR";
        }
        recordAdminEvent(AuditActionCatalog.TENANT_ADMIN_REMOVED, tenant, userId,
                found == null ? null : found.getDisplayName(), found == null ? null : found.getEmail(),
                outcome, List.of(), code);
    }

    /**
     * An administrator counts toward the minimum only if they could actually run the organisation: status active (the
     * DMS record), account activation complete (they signed in or chose their own password - an unaccepted invitation
     * does not count), and Keycloak agrees they can sign in (enabled, no pending required action, not locked).
     */
    private boolean isEligible(User admin) {
        return admin.getStatus() == User.UserStatus.active
                && isActivated(admin)
                && keycloakUserService.canSignIn(admin.getKeycloakId());
    }

    static boolean isActivated(User user) {
        return user.isVerified() || user.getLastPasswordChangedAt() != null;
    }

    /** True when somebody eligible other than {@code removing} would still administer the organisation. */
    boolean leavesAnEligibleAdministrator(List<User> admins, User removing) {
        return admins.stream()
                .filter(u -> !u.getUserId().equals(removing.getUserId()))
                .anyMatch(this::isEligible);
    }

    /** Failed additions are audited too: who, which organisation, a safe code - never the exception text. */
    private void recordAddFailure(Tenant tenant, CreateTenantAdminRequest request, RuntimeException failure,
                                  String specificCode) {
        try {
            auditService.event(AuditActionCatalog.TENANT_ADMIN_ADDED)
                    .platformLevel()
                    .objectType(AuditObjectTypes.USER)
                    .resourceName(request.username() == null ? null : request.username().strip().toLowerCase(Locale.ROOT))
                    .outcome(AuditOutcome.FAILURE)
                    .failureReason(specificCode != null ? specificCode : addFailureCode(failure))
                    .newValue(Map.of(
                            "tenantId", tenant.getTenantId(),
                            "tenantName", tenant.getTenantName(),
                            "targetEmail", request.email() == null ? "" : request.email().strip()))
                    .log();
        } catch (RuntimeException e) {
            log.error("AUDIT NOT RECORDED: failed administrator addition in tenant {}: {}", tenant.getTenantId(), e.getMessage());
        }
    }

    private static String addFailureCode(RuntimeException failure) {
        if (failure instanceof UsernameInUseException) {
            return "USERNAME_IN_USE";
        }
        if (failure instanceof EmailInUseException) {
            return "EMAIL_IN_USE";
        }
        if (failure instanceof OrganisationBusyException) {
            return "ORGANISATION_BUSY";
        }
        if (failure instanceof InvalidUserStateException) {
            return "ADMIN_LIMIT_REACHED";
        }
        return failureCode(failure);
    }

    private void deleteKeycloakAccountQuietly(UUID keycloakId, UUID tenantId) {
        try {
            keycloakUserService.deleteUser(keycloakId);
        } catch (RuntimeException cleanupFailure) {
            log.error("Failed to clean up orphaned Keycloak user {} after a failed admin add in tenant {}; "
                    + "manual cleanup required in the Keycloak console", keycloakId, tenantId, cleanupFailure);
        }
    }

    private boolean recordAdminChange(String action, Tenant tenant, User admin, AuditOutcome outcome,
                                      List<String> warnings) {
        return recordAdminEvent(action, tenant, admin.getUserId(), admin.getDisplayName(), admin.getEmail(), outcome,
                warnings, null);
    }

    /** Audit record for adding or removing an administrator; a failure to write it is logged and reported, never thrown. */
    private boolean recordAdminEvent(String action, Tenant tenant, UUID targetUserId, String targetName, String targetEmail,
                                     AuditOutcome outcome, List<String> warnings, String failureReason) {
        try {
            Map<String, Object> details = new java.util.LinkedHashMap<>();
            details.put("tenantId", tenant.getTenantId());
            details.put("tenantName", tenant.getTenantName());
            details.put("targetUserId", targetUserId);
            if (targetEmail != null) {
                details.put("targetEmail", targetEmail);
            }
            details.put("warnings", warnings);
            var event = auditService.event(action)
                    .platformLevel()
                    .objectType(AuditObjectTypes.USER)
                    .objectId(targetUserId)
                    .resourceName(targetName)
                    .outcome(outcome)
                    .newValue(details);
            if (failureReason != null) {
                event.failureReason(failureReason);
            }
            event.log();
            return true;
        } catch (RuntimeException e) {
            log.error("AUDIT NOT RECORDED: {} for user {} in tenant {}, outcome {}: {}", action, targetUserId,
                    tenant.getTenantId(), outcome, e.getMessage());
            return false;
        }
    }

    @Transactional
    public TenantAdminResponse updateAdmin(UUID tenantId, UUID userId, UpdateTenantAdminRequest request) {
        requireTenant(tenantId);
        User admin = requireAdmin(tenantId, userId);
        Map<String, Object> previous = Map.of(
                "firstName", admin.getFirstName(),
                "lastName", admin.getLastName() == null ? "" : admin.getLastName(),
                "email", admin.getEmail(),
                "username", admin.getUsername());

        // Keycloak keeps usernames in lower case; a change of letter case alone is no change.
        String requestedUsername = request.username() == null || request.username().isBlank()
                ? null : request.username().strip().toLowerCase(Locale.ROOT);
        String newUsername = requestedUsername == null || requestedUsername.equalsIgnoreCase(admin.getUsername())
                ? null : requestedUsername; // null = unchanged
        if (newUsername != null) {
            // Two accounts can't share a username - within the organisation, or anywhere in the realm, or be another
            // account's email (people sign in with either).
            if (userRepository.existsByTenantIdAndUsernameIgnoreCaseAndUserIdNot(tenantId, newUsername, userId)
                    || keycloakUserService.usernameTakenByAnotherAccount(newUsername, admin.getKeycloakId())) {
                throw new UsernameInUseException();
            }
            admin.setUsername(newUsername);
        }

        String requested = request.email().strip();
        String newEmail = requested.equalsIgnoreCase(admin.getEmail()) ? null : requested; // null = unchanged
        if (newEmail != null) {
            if (userRepository.existsByTenantIdAndEmailIgnoreCaseAndUserIdNot(tenantId, newEmail, userId)
                    || keycloakUserService.emailTakenByAnotherAccount(newEmail, admin.getKeycloakId())) {
                throw new EmailInUseException();
            }
            admin.setEmail(newEmail);
        }
        admin.setFirstName(request.firstName().strip());
        admin.setLastName(request.lastName() == null || request.lastName().isBlank() ? null : request.lastName().strip());
        admin.setDisplayName(User.displayName(admin.getFirstName(), admin.getLastName()));
        admin.setUpdatedAt(OffsetDateTime.now());

        // The row first, flushed, so a clash fails here; then Keycloak. If Keycloak refuses, the
        // transaction rolls the row back and the two never disagree (same order as UserServiceImpl).
        User saved;
        try {
            saved = userRepository.saveAndFlush(admin);
        } catch (DataIntegrityViolationException e) {
            // The unique (organisation, username) and (organisation, email) rows: only a race gets here, the checks above
            // having already looked. Say which one was being changed.
            throw newUsername != null && newEmail == null ? new UsernameInUseException() : new EmailInUseException();
        }
        try {
            keycloakUserService.updateProfile(saved.getKeycloakId(), saved.getFirstName(), saved.getLastName(), newEmail,
                    newUsername);
        } catch (KeycloakUserAlreadyExistsException e) {
            throw newUsername != null && newEmail == null ? new UsernameInUseException() : new EmailInUseException();
        }
        log.info("Platform admin updated tenant admin {} of tenant {}", userId, tenantId);

        auditService.event(AuditActionCatalog.USER_UPDATED)
                .platformLevel()
                .objectType(AuditObjectTypes.USER)
                .objectId(saved.getUserId())
                .resourceName(saved.getDisplayName())
                .outcome(AuditOutcome.SUCCESS)
                .previousValue(previous)
                .newValue(Map.of(
                        "firstName", saved.getFirstName(),
                        "lastName", saved.getLastName() == null ? "" : saved.getLastName(),
                        "email", saved.getEmail(),
                        "username", saved.getUsername(),
                        "tenantId", tenantId))
                .log();
        return toResponse(saved);
    }

    /**
     * Sends the invitation (set-password) email again - for an administrator who has not signed in
     * yet, typically after their email address was corrected.
     */
    @Transactional
    public void resendInvite(UUID tenantId, UUID userId) {
        requireTenant(tenantId);
        User admin = requireAdmin(tenantId, userId);
        if (admin.isVerified()) {
            throw new InvalidUserStateException("This administrator has already set up their account.");
        }
        try {
            passwordResetService.issueForNewUser(admin);
        } catch (RuntimeException mailFailure) {
            log.error("Invitation email to tenant admin {} could not be sent: {}", admin.getEmail(), mailFailure.getMessage(), mailFailure);
            throw new MailDeliveryException("The invitation could not be sent by email. Check the mail settings (SMTP) and try again.");
        }
    }

    /**
     * Resets a tenant administrator's password on behalf of the platform administrator: mails them a link to choose
     * their own (the existing admin-reset mechanism, which also makes every earlier reset or invitation link unusable).
     * Afterwards the administrator's sessions are ended (online sessions, offline "remember me" tokens, and the
     * still-valid access tokens). Their authenticator-app enrolment and roles are not touched, and no password is set,
     * read or returned.
     * <p>
     * The target must be a current administrator of exactly this organisation and not a platform administrator;
     * anything else is "not found".
     * <p>
     * Partial failure: only sending the email can fail the request. Once the email is sent, a failing follow-up step is
     * reported as a warning in the result and in the audit record - never as a failed reset. Not
     * {@code @Transactional}: a failed attempt is audited, so that record must not roll back with it. Resets of the
     * same account are serialised within this instance.
     */
    public TenantAdminPasswordResetResult sendPasswordResetLink(UUID tenantId, UUID userId) {
        Tenant tenant = requireTenant(tenantId);
        User admin = requireAdmin(tenantId, userId);
        if (keycloakUserService.listRealmRoleMemberIds(PLATFORM_ADMIN_ROLE).contains(admin.getKeycloakId())) {
            throw new ResourceNotFoundException("Tenant administrator", userId);
        }
        synchronized (lockFor(userId)) {
            // 1. The reset itself. A failure here is the request's failure.
            try {
                passwordResetService.issueForAdminReset(admin);
            } catch (MailException mailFailure) {
                log.error("Password reset email to tenant admin {} could not be sent: {}", userId, mailFailure.getMessage());
                recordAudit(tenant, admin, AuditOutcome.FAILURE, "MAIL_DELIVERY_FAILED", List.of());
                throw new MailDeliveryException(
                        "The reset email could not be sent. Check the mail settings (SMTP) and try again.");
            } catch (RuntimeException failure) {
                recordAudit(tenant, admin, AuditOutcome.FAILURE, failureCode(failure), List.of());
                throw failure;
            }

            // 2. Follow-ups. The email is sent; each one reports for itself.
            List<String> warnings = new ArrayList<>();
            endSessions(admin, warnings);
            log.info("Platform admin sent a password reset link to tenant admin {} of tenant {}, warnings={}", userId,
                    tenantId, warnings);
            if (!recordAudit(tenant, admin, AuditOutcome.SUCCESS, null, warnings)) {
                warnings.add("AUDIT_NOT_RECORDED");
            }
            return new TenantAdminPasswordResetResult(true, List.copyOf(warnings));
        }
    }

    /**
     * Ends the administrator's sessions. Order matters: the session ids are listed and their access tokens refused
     * first (in memory, cannot fail), so a failing Keycloak logout afterwards still leaves the old access tokens dead.
     */
    private void endSessions(User admin, List<String> warnings) {
        try {
            Instant until = Instant.now().plus(ACCESS_TOKEN_MAX_LIFETIME);
            keycloakUserService.listSessionIds(admin.getKeycloakId())
                    .forEach(sessionId -> revokedSessions.revoke(sessionId, until));
        } catch (RuntimeException e) {
            log.error("Could not list the sessions of tenant admin {} to refuse their access tokens: {}", admin.getUserId(), e.getMessage());
            warnings.add("ACCESS_TOKENS_NOT_REVOKED");
        }
        try {
            keycloakUserService.logoutUser(admin.getKeycloakId());
            keycloakUserService.revokeOfflineTokens(admin.getKeycloakId(), authProperties.getClientId());
        } catch (RuntimeException e) {
            log.error("Could not end the sessions of tenant admin {}: {}", admin.getUserId(), e.getMessage());
            warnings.add("SESSIONS_NOT_ENDED");
        }
    }

    private Object lockFor(UUID userId) {
        return resetLocks[Math.floorMod(userId.hashCode(), resetLocks.length)];
    }

    /** A fixed code for the audit record - never the exception message, which could carry detail from Keycloak or the mail server. */
    private static String failureCode(RuntimeException failure) {
        if (failure instanceof MailDeliveryException) {
            return "MAIL_DELIVERY_FAILED";
        }
        if (failure instanceof ApiException api) {
            return api.getStatus().name();
        }
        return "UNEXPECTED_ERROR";
    }

    /** Writes the audit record; an audit failure is logged (ids only) and reported, never allowed to mask the outcome. */
    private boolean recordAudit(Tenant tenant, User admin, AuditOutcome outcome, String failureReason,
                                List<String> warnings) {
        try {
            var event = auditService.event(AuditActionCatalog.TENANT_ADMIN_PASSWORD_RESET)
                    .platformLevel()
                    .objectType(AuditObjectTypes.USER)
                    .objectId(admin.getUserId())
                    .resourceName(admin.getDisplayName())
                    .outcome(outcome)
                    .newValue(Map.of(
                            "tenantId", tenant.getTenantId(),
                            "tenantName", tenant.getTenantName(),
                            "targetUserId", admin.getUserId(),
                            "targetEmail", admin.getEmail(),
                            "method", "EMAIL_LINK",
                            "warnings", warnings));
            if (failureReason != null) {
                event.failureReason(failureReason);
            }
            event.log();
            return true;
        } catch (RuntimeException e) {
            log.error("AUDIT NOT RECORDED: tenant admin password reset link for user {} in tenant {}, outcome {}: {}",
                    admin.getUserId(), tenant.getTenantId(), outcome, e.getMessage());
            return false;
        }
    }

    private List<User> findAdmins(UUID tenantId) {
        List<UUID> members = keycloakUserService.listRealmRoleMemberIds(TENANT_ADMIN_ROLE);
        if (members.isEmpty()) {
            return List.of();
        }
        return userRepository.findAllByTenantIdAndKeycloakIdInAndDeletedFalse(tenantId, members);
    }

    private User requireAdmin(UUID tenantId, UUID userId) {
        return findAdmins(tenantId).stream()
                .filter(user -> user.getUserId().equals(userId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Tenant administrator", userId));
    }

    private Tenant requireTenant(UUID tenantId) {
        return tenantRepository.findByTenantIdAndDeletedFalse(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant", tenantId));
    }

    private static TenantAdminResponse toResponse(User user) {
        return new TenantAdminResponse(user.getUserId(), user.getUsername(), user.getEmail(), user.getFirstName(),
                user.getLastName(), user.getDisplayName(), user.getStatus().name(), user.isVerified(),
                user.getLastLoginAt(), user.getCreatedAt(), isActivated(user), List.of());
    }
}
