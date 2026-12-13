package com.oak.dms.security.auth;

import com.oak.dms.audit.catalog.AuditActionCatalog;
import com.oak.dms.audit.catalog.AuditObjectTypes;
import com.oak.dms.audit.enums.AuditOutcome;
import com.oak.dms.audit.service.AuditService;
import com.oak.dms.common.config.BrandingProperties;
import com.oak.dms.common.exception.InvalidResetTokenException;
import com.oak.dms.common.exception.KeycloakPasswordPolicyException;
import com.oak.dms.common.mail.BrandedMailLayout;
import com.oak.dms.common.mail.BrandedMailSender;
import com.oak.dms.security.keycloak.KeycloakUserService;
import com.oak.dms.user.User;
import com.oak.dms.user.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.WebApplicationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.time.Duration;
import java.util.UUID;

/**
 * Self-service "forgot password" flow, entirely on dms-core's own domain:
 * request a reset at {@code /reset-password}, land on our own
 * {@code /update-password?token=...} page from the emailed link, submit a
 * new password there. Deliberately does not use Keycloak's
 * {@code executeActionsEmail(["UPDATE_PASSWORD"])} - that sends the
 * person to Keycloak's own hosted required-action page, which is exactly
 * the redirect this class exists to avoid. Keycloak remains the actual
 * credential store; only the token issuance/verification step moves into
 * dms-core.
 * <p>
 * {@link #issueForAdminReset} is the same underlying token/email
 * mechanism, used by {@code UserServiceImpl#resetPassword} when an
 * administrator triggers "Reset password" for a specific user from User
 * Management - so both entry points land the user on the same custom
 * {@code /update-password} page instead of one going through dms-core
 * and the other through Keycloak's UI.
 * <p>
 * {@link #issueForNewUser} is the same mechanism again, used by
 * {@code UserServiceImpl#createUser} right after a brand-new account is
 * provisioned. Newly-created Keycloak users get an unguessable temporary
 * password nobody is ever told (see
 * {@link com.oak.dms.security.keycloak.KeycloakUserService#createUser}),
 * so this is effectively how their account is activated - deliberately
 * not via Keycloak's own {@code executeActionsEmail(["VERIFY_EMAIL",
 * "UPDATE_PASSWORD"])}, which would send Keycloak's default-themed email
 * and land the person on Keycloak's own hosted page instead of dms-core's
 * branded one.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    /** 256 bits of entropy, URL-safe - long enough that guessing is infeasible even at scale. */
    private static final int TOKEN_BYTES = 32;

    private final UserRepository userRepository;
    private final KeycloakUserService keycloakUserService;
    private final PasswordResetTokenRepository tokenRepository;
    private final BrandedMailSender mailSender;
    private final PasswordChangedMailer passwordChangedMailer;
    private final BrandingProperties branding;
    private final AuditService auditService;

    @Value("${dms.security.trusted-proxy-hops:1}")
    private int trustedProxyHops;

    @Value("${app.frontend-base-url}")
    private String frontendBaseUrl;

    @Value("${app.password-reset.token-ttl-minutes}")
    private long tokenTtlMinutes;

    @Value("${app.password-reset.mail-from}")
    private String mailFrom;

    /**
     * Always completes the same way regardless of whether {@code usernameOrEmail}
     * matches an account - same "never leak account existence" contract as
     * {@link AuthService#isMfaRequired}. Any failure (no match, Keycloak
     * lookup error, mail-send error) is logged and swallowed here rather
     * than surfaced to {@link AuthController}, which is what lets the
     * controller return an identical response either way.
     */
    @Transactional
    public void requestReset(String usernameOrEmail, HttpServletRequest request) {
        try {
            Optional<UserRepresentation> keycloakUser = findKeycloakUser(usernameOrEmail);
            if (keycloakUser.isEmpty()) {
                log.info("Password reset requested for an unrecognized username/email");
                return;
            }
            UUID keycloakId = UUID.fromString(keycloakUser.get().getId());
            Optional<User> dmsUser = userRepository.findByKeycloakIdAndDeletedFalse(keycloakId);
            if (dmsUser.isEmpty()) {
                // Exists in Keycloak but not (or no longer) as an active DMS
                // user - e.g. deactivated. Same silent no-op as "no match"
                // above, for the same enumeration-safety reason.
                log.info("Password reset requested for a Keycloak account with no active DMS user");
                return;
            }

            User user = dmsUser.get();
            issueTokenAndSendEmail(user, clientIp(request), EmailKind.SELF_SERVICE);

            // No TenantContext bound here - same reasoning as
            // #resetPassword's own PASSWORD_RESET_COMPLETED call below:
            // this endpoint is public, so tenant/actor come explicitly
            // from the now-resolved user rather than context defaults.
            // The two "no match" branches above return before this point
            // and are deliberately never audited - logging an event tied
            // to an unresolved/nonexistent account would be either
            // impossible (no tenant/actor to attach it to) or itself a
            // way to leak account existence via the audit trail, which is
            // exactly what this method's own doc comment says every
            // branch here must avoid.
            auditService.event(AuditActionCatalog.PASSWORD_RESET_REQUESTED)
                    .tenantId(user.getTenantId())
                    .actor(user.getUserId(), user.getDisplayName())
                    .objectType(AuditObjectTypes.USER)
                    .objectId(user.getUserId())
                    .resourceName(user.getUsername())
                    .outcome(AuditOutcome.SUCCESS)
                    .log();
        } catch (Exception e) {
            // Never let a lookup/send failure distinguish this response
            // from the success path, or surface as a 500 that would do
            // the same via timing/error-shape.
            log.warn("Password reset request failed (treated as a silent no-op): {}", e.getMessage());
        }
    }

    /**
     * Admin-triggered equivalent of {@link #requestReset}: called from
     * {@code UserServiceImpl#resetPassword} once the caller has already
     * resolved and tenant-verified the target {@link User}, so there's no
     * lookup step and - unlike {@code requestReset} - no need to hide
     * whether a match was found. A failure here is a real failure and is
     * allowed to propagate so the admin sees it (e.g. as a toast), rather
     * than being swallowed the way an unauthenticated caller's request
     * must be.
     */
    @Transactional
    public void issueForAdminReset(User user) {
        issueTokenAndSendEmail(user, null, EmailKind.ADMIN_RESET);
    }

    /**
     * Called from {@code UserServiceImpl#createUser} immediately after a
     * new account is provisioned - this is the invited user's only route
     * to setting a real password and signing in, so unlike
     * {@link #issueForAdminReset} a send failure here is left to propagate
     * (same reasoning as that method's own doc comment: there's a real
     * person on the other end of this call who needs to know it worked).
     */
    @Transactional
    public void issueForNewUser(User user) {
        issueTokenAndSendEmail(user, null, EmailKind.NEW_USER);
    }

    /**
     * Used by the frontend to show "link invalid/expired" before
     * rendering the form and, when valid, which of the two
     * {@code /update-password} interfaces to show - see
     * {@link PasswordResetToken.TokenKind}.
     */
    @Transactional(readOnly = true)
    public Optional<PasswordResetToken.TokenKind> validateToken(String rawToken) {
        return findValidToken(rawToken).map(PasswordResetToken::getKind);
    }

    /**
     * Redeems the token: sets the new password in Keycloak, marks this
     * token (and any other outstanding ones for the same user) used, so
     * a token can never be replayed even if the confirmation email was
     * somehow intercepted after use.
     *
     * @throws InvalidResetTokenException if the token is unknown, already used, or expired
     * @throws KeycloakPasswordPolicyException if Keycloak rejects the new password
     */
    // noRollbackFor: the rejection audit rows written below must commit even though the request ends in an exception
    // (nothing else has been written on those paths).
    @Transactional(noRollbackFor = {InvalidResetTokenException.class, KeycloakPasswordPolicyException.class})
    public void resetPassword(String rawToken, String newPassword) {
        Optional<PasswordResetToken> stored = rawToken == null || rawToken.isBlank()
                ? Optional.empty()
                : tokenRepository.findByTokenHash(hash(rawToken));
        PasswordResetToken token = stored
                .filter(t -> !t.isUsed())
                .filter(t -> !t.isExpired(OffsetDateTime.now()))
                .orElse(null);
        if (token == null) {
            auditRejected(stored.orElse(null),
                    stored.map(t -> t.isUsed() ? "TOKEN_USED" : "TOKEN_EXPIRED").orElse(null));
            throw new InvalidResetTokenException();
        }
        User user = userRepository.findById(token.getUserId()).orElseThrow(InvalidResetTokenException::new);

        try {
            keycloakUserService.setPassword(user.getKeycloakId(), newPassword);
        } catch (WebApplicationException e) {
            int status = e.getResponse() != null ? e.getResponse().getStatus() : -1;
            if (status == 400) {
                // Realm password policy rejected it (too short/weak/reused/etc.) -
                // the token itself stays valid so the person can just try again.
                auditRejected(token, "PASSWORD_POLICY");
                throw new KeycloakPasswordPolicyException();
            }
            throw e;
        }

        recordPasswordChanged(user);

        token.setUsedAt(OffsetDateTime.now());
        tokenRepository.save(token);
        invalidateOutstandingTokens(user.getUserId());

        // No TenantContext bound here - this endpoint is public (the
        // person redeeming the token isn't authenticated yet), same
        // reasoning as AuthService#login's LOGIN_SUCCESS event - so
        // tenant/actor are passed explicitly from the now-resolved user
        // rather than relying on AuditService's context-based defaults.
        auditService.event(AuditActionCatalog.PASSWORD_RESET_COMPLETED)
                .tenantId(user.getTenantId())
                .actor(user.getUserId(), user.getDisplayName())
                .objectType(AuditObjectTypes.USER)
                .objectId(user.getUserId())
                .resourceName(user.getUsername())
                .outcome(AuditOutcome.SUCCESS)
                .log();

        log.info("Password reset completed via self-service flow for user {}", user.getUserId());

        // First password of an invited account = the account is now usable, so
        // this is the moment to welcome them (separate from the invite mail).
        if (token.getKind() == PasswordResetToken.TokenKind.NEW_USER) {
            sendWelcomeEmail(user);
        } else {
            passwordChangedMailer.send(user.getEmail(), user.getFirstName());
        }
    }

    /**
     * Best-effort: the password is already set, so a mail failure must not
     * turn a successful activation into an error for the person.
     */
    private void sendWelcomeEmail(User user) {
        try {
            String productName = branding.getProductName();
            String loginUrl = frontendBaseUrl + "/login";
            BrandedMailLayout.Content content = BrandedMailLayout.Content.of(
                            "Welcome to " + productName + "!", List.of(
                                    "Hi " + user.getFirstName() + ",",
                                    "Your password is set and your account is ready. "
                                            + productName + " is your secure home for documents - upload, "
                                            + "find, share and approve them, all in one place.",
                                    "Sign in with your username or email and the password you just chose."))
                    .withButton("Sign in to " + productName, loginUrl)
                    .withNote("Your username: " + user.getUsername()
                            + "\nNeed help? Contact your administrator.");
            BrandedMailLayout layout = new BrandedMailLayout(branding);
            mailSender.send(mailFrom, user.getEmail(), "Welcome to " + productName,
                    layout.html(content), layout.text(content));
        } catch (Exception e) {
            log.warn("Could not send the welcome email to user {}: {}", user.getUserId(), e.getMessage());
        }
    }

    /**
     * Best-effort, mirroring {@code AuthService#recordLastLogin}'s own
     * reasoning: the Keycloak credential write in {@link #resetPassword}
     * has already succeeded by the time this is called, so a failure
     * persisting this timestamp locally shouldn't be reported back as a
     * failed password reset - the person's password really did change
     * either way.
     */
    private void recordPasswordChanged(User user) {
        try {
            user.setLastPasswordChangedAt(OffsetDateTime.now());
            userRepository.save(user);
        } catch (Exception e) {
            log.warn("Could not record last password change for user {}: {}", user.getUserId(), e.getMessage());
        }
    }

    private static final Duration REJECTION_AUDIT_WINDOW = Duration.ofMinutes(10);
    private static final int REJECTION_AUDIT_MAX_TRACKED = 2_000;
    /** token id + reason -> when a rejection was last audited; keeps one record per window, per instance. */
    private final Map<String, Long> recentRejections = new ConcurrentHashMap<>();

    /**
     * Audits a rejected redemption only when the submitted token matches a stored one (so the owning user and tenant are
     * known): a token the system never issued has nobody to attach the event to, and recording those would let anyone grow
     * the audit table. It is logged without the token instead. One record per token and reason per window, so repeated
     * clicks or a script cannot flood the trail. The caller's response is identical for every rejection, and an audit
     * failure never changes it. Never records the token, the submitted password or any hash.
     */
    private void auditRejected(PasswordResetToken token, String reason) {
        if (token == null || reason == null) {
            log.info("Password reset rejected: the link is not recognised");
            return;
        }
        long now = System.currentTimeMillis();
        long windowMs = REJECTION_AUDIT_WINDOW.toMillis();
        if (recentRejections.size() > REJECTION_AUDIT_MAX_TRACKED) {
            recentRejections.values().removeIf(at -> now - at >= windowMs);
        }
        boolean[] record = {false};
        recentRejections.compute(token.getId() + ":" + reason, (k, previous) -> {
            if (previous == null || now - previous >= windowMs) {
                record[0] = true;
                return now;
            }
            return previous;
        });
        if (!record[0]) {
            return;
        }
        try {
            User user = userRepository.findById(token.getUserId()).orElse(null);
            if (user == null) {
                return;
            }
            auditService.event(AuditActionCatalog.PASSWORD_RESET_REJECTED)
                    .tenantId(user.getTenantId())
                    .actor(user.getUserId(), user.getDisplayName())
                    .objectType(AuditObjectTypes.USER)
                    .objectId(user.getUserId())
                    .resourceName(user.getUsername())
                    .outcome("PASSWORD_POLICY".equals(reason) ? AuditOutcome.FAILURE : AuditOutcome.DENIED)
                    .failureReason(reason)
                    .log();
        } catch (RuntimeException e) {
            log.warn("Could not record a rejected password reset for user {}: {}", token.getUserId(), e.getMessage());
        }
    }

    private Optional<PasswordResetToken> findValidToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return tokenRepository.findByTokenHash(hash(rawToken))
                .filter(t -> !t.isUsed())
                .filter(t -> !t.isExpired(OffsetDateTime.now()));
    }

    private void invalidateOutstandingTokens(UUID userId) {
        List<PasswordResetToken> outstanding = tokenRepository.findAllByUserIdAndUsedAtIsNull(userId);
        OffsetDateTime now = OffsetDateTime.now();
        outstanding.forEach(t -> t.setUsedAt(now));
        tokenRepository.saveAll(outstanding);
    }

    /**
     * Shared by {@link #requestReset}, {@link #issueForAdminReset}, and
     * {@link #issueForNewUser}: invalidates the user's other outstanding
     * tokens (so an
     * already-emailed link can never be redeemed once a newer reset has
     * been issued), stores a new one, and emails the link. {@code requestedIp}
     * is null for the admin-triggered path - there's no end-user request
     * to attribute it to, only the admin's own authenticated action,
     * which is already captured elsewhere in the audit trail.
     */
    private void issueTokenAndSendEmail(User user, String requestedIp, EmailKind kind) {
        String rawToken = generateToken();
        PasswordResetToken token = PasswordResetToken.builder()
                .userId(user.getUserId())
                .tokenHash(hash(rawToken))
                .expiresAt(OffsetDateTime.now().plusMinutes(tokenTtlMinutes))
                .requestedIp(requestedIp)
                .kind(toTokenKind(kind))
                .build();

        invalidateOutstandingTokens(user.getUserId());
        tokenRepository.save(token);

        sendEmail(user, rawToken, kind);
    }

    /**
     * Exact-match lookup by username, then by email - see
     * {@link KeycloakUserService#findByUsernameOrEmail}. Usernames are no
     * longer the account's email ({@link KeycloakUserService#createUser}
     * takes them separately), so a username-only search missed everyone
     * who typed their email here.
     */
    private Optional<UserRepresentation> findKeycloakUser(String usernameOrEmail) {
        return keycloakUserService.findByUsernameOrEmail(usernameOrEmail);
    }

    /**
     * Which of the three flows in this class triggered the email - only
     * changes the subject/body copy below. All three land the person on
     * the exact same {@code /update-password?token=...} page and go
     * through the exact same token issuance/redemption code. Persisted on
     * the token as the coarser {@link PasswordResetToken.TokenKind} (see
     * {@link #toTokenKind}) so {@code /update-password} can tell
     * "welcome, set your password" apart from "reset your password" once
     * the link is actually clicked - unlike this enum, which never
     * survives past the email send.
     */
    private enum EmailKind {
        SELF_SERVICE,
        ADMIN_RESET,
        NEW_USER
    }

    /**
     * {@code SELF_SERVICE} and {@code ADMIN_RESET} both collapse to
     * {@code PASSWORD_RESET} - end users experience the two identically,
     * so {@code /update-password} only needs to distinguish "setting a
     * password for the first time" from "everything else".
     */
    private static PasswordResetToken.TokenKind toTokenKind(EmailKind kind) {
        return kind == EmailKind.NEW_USER
                ? PasswordResetToken.TokenKind.NEW_USER
                : PasswordResetToken.TokenKind.PASSWORD_RESET;
    }

    private void sendEmail(User user, String rawToken, EmailKind kind) {
        String link = frontendBaseUrl + "/update-password?token=" + rawToken;
        String productName = branding.getProductName();
        String greeting = "Hi " + user.getFirstName() + ",";
        String expiry = "This link expires in " + tokenTtlMinutes + " minutes.";

        String subject;
        BrandedMailLayout.Content content;
        if (kind == EmailKind.NEW_USER) {
            subject = "Welcome to " + productName + " - set your password";
            content = BrandedMailLayout.Content.of("Welcome to " + productName, List.of(
                            greeting,
                            "An account has been created for you. Choose a password to finish setting it up "
                                    + "and sign in."))
                    .withButton("Set your password", link)
                    .withNote(expiry + " If you were not expecting this, you can safely ignore this email.");
        } else {
            subject = "Reset your " + productName + " password";
            content = BrandedMailLayout.Content.of("Reset your password", List.of(
                            greeting,
                            "We received a request to reset your " + productName + " password. "
                                    + "Choose a new one using the button below."))
                    .withButton("Reset password", link)
                    .withNote(expiry + " If you did not request this, you can safely ignore this email - "
                            + "your password will stay as it is.");
        }

        BrandedMailLayout layout = new BrandedMailLayout(branding);
        mailSender.send(mailFrom, user.getEmail(), subject, layout.html(content), layout.text(content));
    }

    private static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is guaranteed available on every standard JVM.
            throw new IllegalStateException(e);
        }
    }

    /** Same trusted-proxy rule as {@link LoginAttemptLimiter}, for the audit trail only. */
    private String clientIp(HttpServletRequest request) {
        return ClientIp.resolve(request, trustedProxyHops);
    }
}
