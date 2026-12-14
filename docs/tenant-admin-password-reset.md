# Tenant administrator password reset (platform administration)

A platform administrator can send a tenant administrator a password reset link from
**Platform Administration → Organisations → (organisation) → Edit → Administrators → Reset password**.
Email reset is the only method: there is no temporary password and no change to the sign-in flow.

## Behaviour
The dialog shows the organisation, the administrator's name and registered email, asks for the platform administrator's own
password (and authenticator code when they have one), and has one action: **Send password reset link**.

1. The existing admin-reset mechanism (`PasswordResetService.issueForAdminReset`) emails the administrator a link to the
   DMS `/update-password` page where they choose their own password. Issuing a link makes every earlier unused reset or
   invitation link unusable (DMS-owned tokens; code-verified), so outstanding links are invalidated by the send itself.
2. Then the administrator's sessions are ended: their session ids are listed and added to `RevokedSessions` (still-valid
   access tokens, validated offline, are refused for up to 30 minutes), Keycloak's user logout ends the online sessions, and
   Keycloak's revoke-consent call revokes their offline ("remember me") tokens. The sessions end when the email is sent, not
   when the link is used.
3. Authenticator-app enrolment, roles and the password itself are not touched; no password is set, read, logged or returned.

## API
`POST /api/v1/tenants/{tenantId}/admins/{userId}/reset-password` (no body) → `200 { resetEmailSent, warnings[] }`

| Status / code | Meaning |
|---|---|
| 200, `warnings` empty | email sent, sessions ended, audit written |
| 200 with `warnings` | email **was sent**; a follow-up did not complete: `SESSIONS_NOT_ENDED`, `ACCESS_TOKENS_NOT_REVOKED`, `AUDIT_NOT_RECORDED` |
| 401/403 | no session / not a platform administrator / wrong or missing `X-Confirm-Password` (and `X-Confirm-Totp` when the account has an authenticator) |
| 404 | organisation unknown, user is not an administrator of *this* organisation, or the user is a platform administrator |
| 502 `MAIL_DELIVERY_FAILED` | the email could not be sent; sessions are left alone |
| 502 (Keycloak) | Keycloak unavailable while resolving the administrator |

## Security properties
- **Authorization**: `hasRole('PLATFORM_ADMIN')` like every other platform operation on `/tenants/{id}/admins`; no permission
  code and no migration were added (platform administrators hold every permission implicitly, and a new code would only be
  assignable to tenant roles, where it means nothing).
- **Confirmation and rate limiting**: `PasswordConfirmation.require` (own password, Keycloak brute-force lockout, 20
  requests/min per IP, authenticator code when enrolled) runs before any work.
- **Target validation**: the target must be in the organisation's TENANT_ADMIN set and must not hold PLATFORM_ADMIN;
  anything else is a 404. The acting administrator can never be the target.
- **Partial failure**: only sending the email can fail the request. After it, each follow-up step reports for itself (warnings
  in the result and in the audit record); an audit failure is logged with ids only and reported, never allowed to mask the
  outcome, and a failing failure-audit does not mask the original error.
- **Concurrency**: requests for the same account run one after the other (striped lock, this instance only).
- **Audit**: `TENANT_ADMIN_PASSWORD_RESET` (module ASM, severity HIGH), platform-level, actor = the signed-in platform
  administrator, object = the target; details `tenantId`, `tenantName`, `targetUserId`, `targetEmail`, `method` (`EMAIL_LINK`),
  `warnings`; outcome SUCCESS or FAILURE with a fixed `failureReason` (`MAIL_DELIVERY_FAILED`, an HTTP status name or
  `UNEXPECTED_ERROR`). The service is deliberately not `@Transactional`, so failures are audited.
- **No secrets** in logs, audit records or responses; the audit request filter does not read the confirmation headers.

## Limitations
- `RevokedSessions` is in memory per instance (existing design): access-token refusal does not survive a backend restart and is
  not shared between instances; Keycloak sessions and refresh tokens do not depend on it. The deployment is a single backend
  instance. The 30-minute window equals the local realm's access-token lifespan; check production's.
- The per-user lock and the IP rate limit are per instance.
- Whether Keycloak's revoke-consent call ends offline tokens is verified only by QA scenario Q4.
- A login with the old password between "list sessions" and "logout" could create one session whose access token is not
  refused (its refresh token and session are ended by the logout).

## Tests
- Backend (mock-only): `TenantAdminPasswordResetTest` (15): send, session and access-token revocation, audit content, email
  failure, each partial failure, audit failure, no change to password/roles/authenticator, wrong organisation, platform-admin
  target, only the target's sessions, serialised concurrent requests. Also `ControllerAuthorizationCoverageTest`,
  `ValidationBeforeAuthorizationTest`.
- Frontend: `reset-admin-password-dialog.test.tsx` (9) and the reset-button case in `organisations.test.tsx`.
- Not covered by automated tests: real Keycloak (logout, offline-token revocation) and real SMTP - see the QA plan.

## Preflight record (2026-12-13, 12:57-13:15 UTC; read-only except the two rollback tags)

### Rollback tags (created, guarded: aborted unless running ids and `latest` matched)
| Tag | Image |
|---|---|
| `local-dms-core:rollback-20261213-pwreset` | `d092e70dd464` (running backend) |
| `local-frontend:rollback-20261213-pwreset` | `136a737b1e35` (running frontend) |
All earlier tags unchanged (`rollback-20261213-authz` core `d092e70dd464` / frontend `59c80bea954b`, `authz-v1` `88f475fce2e6`, `pre-authz-backup` `4b97e37cedde`, `unverified-20261213` `e07423d6818f`). `oakdms-core` (`d76afaa5176f`, started 09:46:03Z) and `oakdms-frontend` (`2fd6d298b233`, started 11:49:24Z) are unchanged, 0 restarts.

### Environment
| Check | Result |
|---|---|
| Containers | 11 `oakdms-*` containers checked with health: all running and healthy, 0 restarts (the rest have no healthcheck) |
| RAM | 5.9 GB total, ~3.6 GB used, **~2.3 GB available**, 118 MB free |
| Swap | **3,798 of 4,096 MB used (93 %), 297 MB free**; swap-in 20 KB/s, swap-out 0 (not thrashing now) |
| Disk | 59 GB used of 1 TB; Docker build cache 35.9 GB (25.5 GB reclaimable, not touched) |
| Kernel | I/O errors 0, OOM events 0 |
| Flyway (`dms_core_db`) | latest installed version **154**, 153 rows, 0 failed (other databases on the server are test databases) |

### Release delta beyond the deployed images (file times against the image build times)
Backend files newer than the backend image (09:45:57Z), at the time of the preflight: `AuditActionCatalog`, `PasswordResetService`, `KeycloakUserService`, `TenantAdminService`, `TenantController` and three new classes. **After the switch to email-only, the delta is:** `AuditActionCatalog`, `KeycloakUserService`, `TenantAdminService`, `TenantController`, new `TenantAdminPasswordResetResult` (and the test); `PasswordResetService` is back to its deployed content. Frontend files newer than the frontend image (11:49:17Z): the dialog and its test, `organisations.tsx` and its test, `audit-action-catalog.ts`, `admin-api.ts`. **Nothing else.** No migration, no new permission code. (File-time evidence; the images' contents themselves cannot be diffed.)

### Keycloak realm `oak-dms` (read through the admin CLI inside the Keycloak container, read-only, temporary CLI config removed; Keycloak 26.7.0; realm not modified)
| Setting | Value | Consequence |
|---|---|---|
| Access-token lifespan | 1800 s | the 30-minute `RevokedSessions` window exactly covers it |
| SSO session idle / max | 8 h / 10 h | |
| Offline session idle / max | 30 days / max lifespan **not enabled** | "remember me" refresh tokens live as long as they are used within 30 days; they must be revoked explicitly (see Q4) |
| Refresh-token rotation | off (`revokeRefreshToken` false) | |
| **Password policy** | **none configured** | **password-policy enforcement cannot be runtime-verified here; the "policy rejected" path is covered by unit tests only** |
| Brute force | on (30 failures, 15 min max wait) | applies to the platform administrator's confirmation password |
| MFA | OTP is conditional: required at sign-in only for users who have an authenticator (direct-grant and browser flows); enrolment is not forced (CONFIGURE_TOTP not a default action) | "MFA preservation" = the authenticator credential must still exist after the reset |
Offline-token revocation: not verifiable without a disposable account holding an offline session; the supported revoke-consent call is implemented and is checked by scenario Q4.

## Disposable QA plan (needs approval; no accounts created, no emails sent)
Prerequisites: a mailbox you own and can read (the local SMTP is real Gmail), approved to receive test mail; a disposable
organisation `QA PWRESET (DISPOSABLE)` provisioned from the platform screens with two administrators on plus-addressed
variants of that mailbox (A: no authenticator; B: authenticator enrolled by the owner); a second browser profile for the QA
administrator's sessions. Nothing runs against operational organisations. Cleanup is a separate approval.
| # | Scenario | Expected |
|---|---|---|
| Q1 | Send the link for A | mail arrives; the link sets a new password; sending again makes the first link unusable; audit EMAIL_LINK, no token |
| Q2 | A signed in twice (normal and "remember me") in the second profile; send the link | the open session is refused on its next call; `/auth/refresh` with the old cookies fails for both, including the offline one; the platform administrator's own session is unaffected |
| Q3 | Send the link for B | authenticator and TENANT_ADMIN role still present afterwards |
| Q4 | Authorization rejection | wrong organisation id, a platform administrator's user id, a non-admin user id, missing/wrong confirmation password, missing authenticator code, expired session, a tenant administrator calling the endpoint: all refused, nothing sent |
| Q5 | SMTP failure | with the owner's approval, temporarily break SMTP for the QA run only: the mail error is returned, sessions untouched |
| Q6 | Audit and logs | success and failure rows show actor, organisation, target, method, warnings and no secrets; the backend log and audit rows contain no token or password |
Not testable here: password-policy enforcement (the realm has no policy) and any temporary-password behaviour (removed).

## Deployment commands (prepared, NOT run; sequential; WSL; run from `infra/local`)
```
cd /mnt/c/Users/LOQ/Documents/DMS/dms-platform/infra/local
DC="docker compose -p local -f docker-compose.yml -f docker-compose.frontend-prod.yml"
# 0. snapshot all local-* tags (guard input) and verify rollback tags + running ids as in pwtag.sh; abort on any difference
# 1. backend build only (no dependency builds): swap watchdog kills only this build below ~200 MB free swap
$DC build --no-deps dms-core
# 2. only local-dms-core:latest may have moved; verify, abort otherwise (frontend tags, rollback tags unchanged)
# 3. recreate only the backend, without building, without touching its dependencies
$DC up -d --no-deps --no-build dms-core
# 4. verify: healthy, /actuator/health UP, Flyway still 154 with 0 failed, no startup errors, 10 other containers untouched
# 5. only then the frontend
$DC build --no-deps frontend
$DC up -d --no-deps --no-build frontend
# 6. verify: healthy, platform admin sign-in, Organisations > administrators shows Reset password
```
`--no-deps` stops compose from building or recreating other services; the earlier tag drift came from `up --build`. Rollback: `docker tag local-dms-core:rollback-20261213-pwreset local-dms-core:latest` (and the frontend equivalent), then `$DC up -d --no-deps --no-build <service>`.

## Deployment status (verified 2026-12-13 13:18 UTC)
Deployed by the owner with the images built at 13:16-13:17 UTC; verified read-only afterwards.
| | Image | Container | Started |
|---|---|---|---|
| Backend `local-dms-core:latest` | `15fb201473bc` | `oakdms-core` `577ebf91caf9` | 13:17:30Z, healthy, 0 restarts |
| Frontend `local-frontend:latest` | `0e3b3899e967` | `oakdms-frontend` `bd77f63aa127` | 13:17:30Z, healthy, 0 restarts |
Rollback: `local-dms-core:rollback-20261213-pwreset` = `d092e70dd464`, `local-frontend:rollback-20261213-pwreset` = `136a737b1e35`
(the previous deployed images). Flyway 154, 153 rows, 0 failed; startup log: 0 errors, "No migration necessary". `oakdms-keycloak-bootstrap`
re-ran as a dependency (exit 0, idempotent); no other container was recreated. Image content checked inside the running containers:
backend has `sendPasswordResetLink` and `TenantAdminPasswordResetResult`, and no temporary-password method, request class or
mismatch exception; frontend bundle has "Send password reset link" and none of the removed strings.

## Runtime verification results
### UI (platform administrator signed in; disposable organisation `QA AUTHZ ISOLATION (DISPOSABLE)`; nothing submitted)
| Check | Result |
|---|---|
| Organisations > Edit > Administrators shows **Reset password** on the administrator card | PASSED |
| Dialog "Send password reset link" shows organisation, administrator name, registered email | PASSED |
| No method choice (0 radio buttons), no temporary or confirm-password fields; the only input is "Your password" (`current-password`) | PASSED |
| "Send password reset link" disabled until the password is entered; disabled again when emptied | PASSED |
| Authenticator-code field | appears only when the account needs a code (server answers `PASSWORD_OTP_REQUIRED`); not shown here, **not exercised** |
| "Go back" closes the dialog; 0 reset requests were sent | PASSED |

### Authorization and confirmation probes (API, from the signed-in session, no credentials extracted)
| Probe | Result |
|---|---|
| unauthenticated POST | 401 (earlier, 13:18Z) |
| platform administrator, no confirmation password | 403 `PASSWORD_REQUIRED` |
| platform administrator, wrong confirmation password | 403 `PASSWORD_INCORRECT`; audit `PASSWORD_CONFIRMATION_FAILED` (DENIED) 13:24:15Z; no `TENANT_ADMIN_PASSWORD_RESET` row, no email |

### Q1-Q6 status
Pending the owner's confirmation of the disposable mailbox and account; they cannot be run without the platform administrator typing their own
password into the dialog, and without a second, isolated browser session for the QA administrator (one browser, one cookie jar here:
scenarios that need it stay **unverified** rather than worked around). SMTP failure is covered by `TenantAdminPasswordResetTest` only.

### Runtime QA, link #1 (2026-12-13 13:26:37 UTC; disposable organisation, administrator `QA2 Admin`, owner-approved mailbox)
| Check | Result |
|---|---|
| Send (owner typed their own confirmation password) | HTTP 200, dialog closed, backend log "sent a password reset link ... warnings=[]" |
| Audit | `TENANT_ADMIN_PASSWORD_RESET` SUCCESS for `QA2 Admin` - but **actor recorded as "System"** (defect, below) |
| Keycloak (read-only admin CLI) | QA2 Admin: online sessions 0, offline sessions 0, no required actions, realm roles `TENANT_ADMIN` + default roles, credentials: password only. (Session counts before the reset were not measured.) |
| Secrets | the core log for the window holds no token, `X-Confirm`, or password text |
| Still to do (waiting for the owner): arrival of the email, session ended in the Incognito window, second link, older link rejected, newer link accepted, sign-in with the new password | pending |
Not verifiable: MFA preservation (QA2 Admin has no authenticator), a tenant administrator calling the endpoint (single browser), SMTP failure (automated tests only).

## Audit actor defect: platform administrators recorded as "System"
**Found at runtime** on `TENANT_ADMIN_PASSWORD_RESET` and the existing `PASSWORD_CONFIRMATION_FAILED`: the actor was `System`
(`00000000-...-0001`, type SYSTEM) although a platform administrator was signed in.
**Root cause (central, not password-reset specific):** `AuditService.resolveActor` takes the actor from `TenantContext`, which only
holds users that have a tenant-scoped `users` row. A platform administrator has none, so no user was ever bound and the method fell
through to its "no bound user = automated work" fallback. Every platform-level event caused by a platform administrator (organisation
provisioning/lifecycle, key shredding, online-editing allowance, failed confirmations, administrator edits) had the same problem.
**Fix (uncommitted, not yet built or deployed):** `AuditService.resolveActor` keeps its order - explicit actor, then bound tenant user -
and, before falling back to System, asks the new `AuthenticatedPlatformAdmin.currentOrNull()`. That reads only the signature-validated JWT
of the current request (`sub` = Keycloak id, `preferred_username`) and only when the caller holds `ROLE_PLATFORM_ADMIN`; the event is then
`USER`/that id/that username. Nothing comes from the request body, headers or parameters. Still System: no request or token (scheduled and
async work), `TenantContext.isBackgroundJob()`, an explicit `systemActor()`, a non-platform-admin token without a tenant profile, and a
subject that is not an id. Tenant-level attribution, impersonation (a bound user wins), the target fields (`objectId`, `resourceName`,
details) and `tenant_id` (null for platform-level events) are unchanged. `actor_id` is not a foreign key, so using the Keycloak id is safe.
Existing rows are not rewritten (they keep "System"; the hash chain is untouched). All explicit `systemActor()` callers reviewed:
retention, version retention, key rotation, notification delivery, outbox relay, share events, workflow SLA - all genuinely automated.
**Tests:** `AuditActorResolutionTest` (12, mock-only): reset event and failed confirmation name the platform administrator (not System, not
the target), another platform-level operation, bound tenant user unchanged, bound user wins over a platform-admin token, no context = System,
explicit `systemActor()` wins, background job stays System, explicit actor wins, tenant user without a profile stays System, non-id subject
stays System, no token text in the record. `TenantAdminPasswordResetTest` (15) and `ControllerAuthorizationCoverageTest` still pass.
**Remaining runtime verification:** after the next deployment, repeat one send and one wrong-confirmation probe as the platform administrator
and check that the platform audit page shows the administrator's username as the actor. The existing `SystemActorAuditIT` (needs a database)
was not run here.

### Runtime QA, link #2 and link redemption (2026-12-13, 13:34-13:40 UTC)
| Check | Result | Evidence |
|---|---|---|
| Second send (owner typed the confirmation password) | PASSED | HTTP 200; log `warnings=[]`; audit `TENANT_ADMIN_PASSWORD_RESET` SUCCESS 13:34:59Z (actor "System": known defect) |
| First email arrived; the Incognito QA2 session was signed out after the first send | owner-reported | after send #1, Keycloak held 0 online and 0 offline sessions for QA2 Admin |
| Sessions remain ended after send #2; `TENANT_ADMIN` role and password credential unchanged | PASSED | Keycloak read-only: 0 online, 0 offline sessions; realm roles default + `TENANT_ADMIN`; credentials: password only; required actions none |
| Older link rejected; newer link set a password; sign-in with "Remember me" worked | **owner-reported, NOT corroborated server-side** | no backend log line for a rejected token, a completed self-service reset or a QA2 sign-in; `lastLoginAt` still `09:58:20Z`; Keycloak shows no online or offline session for QA2 Admin and none realm-wide offline |
| Offline ("remember me") session recovery | **unverified** | cannot be shown: no offline session exists for QA2 Admin after the owner's reported sign-in |
| Secrets | PASSED | no token/`X-Confirm`/password text in the core log |
Open question for the owner: the links or sign-in may have gone to a different host or environment than this stack (nothing reached this backend). Until clarified, redemption, older-link invalidation and the post-reset sign-in must be treated as unverified runtime results; the older-link rule itself is code-verified (`invalidateOutstandingTokens`).

## Investigation of the missing redemption (2026-12-13, read-only)
Configuration is consistent: `FRONTEND_BASE_URL=http://localhost:3000`, the frontend bundle calls `http://localhost:8080`, QA2 Admin belongs to the
disposable organisation. Server evidence: token #1 `used_at` equals the creation time of token #2 (invalidated by the re-send, not redeemed); token #2
is unused; QA2's Keycloak password credential dates from the original 08:49 UTC setup; `lastLoginAt` is unchanged (09:58:20); no online or offline
session; no "completed via self-service" log line. **Redemption, older-link rejection (not loggable), new-password sign-in, and Remember-me recovery
remain UNVERIFIED.** Cause of the owner's different observation: not established.
**`USER_UPDATED` 13:28:30 (`QA2 Admin` -> `QA2 Admin2`, last name only):** made from a `superadmin@gmail.com` session (session hash `c1495f46`,
Keycloak session started about 11:06 UTC), not QA2 Admin and not the session that sent the links; actor shows "System" (the audit defect). Intent unknown;
not reverted.

## Password-reset audit coverage (uncommitted, not deployed)
Review: completion was already audited (`PASSWORD_RESET_COMPLETED`, actor = the user, tenant-level) and logged; rejected redemptions were not.
Added `PASSWORD_RESET_REJECTED` (ASM, MEDIUM; frontend catalog label added) through the central `AuditService`:
- written for a stored token that is already used (`TOKEN_USED`) or expired (`TOKEN_EXPIRED`) -> outcome DENIED, and for a realm-policy rejection of the
  new password (`PASSWORD_POLICY`, token stays usable) -> FAILURE; tenant, actor and target are the token's owner;
- **not** written for a token the system never issued (no owner to attach to; would let anonymous callers grow the audit table) - an info log without the
  token is written instead; the validate (page-load) endpoint is not audited;
- at most one record per token and reason per 10 minutes per instance (bounded map); the existing 20/min per-IP limiter still applies;
- the HTTP response is identical for every rejection (no account-existence signal) and an audit failure never changes it; `resetPassword` is now
  `@Transactional(noRollbackFor = {InvalidResetTokenException, KeycloakPasswordPolicyException})` so the rejection record commits (nothing else is written on those paths);
- records never contain the token, hash, new password, confirmation credentials or MFA codes.
Tests: `PasswordResetAuditTest` 7 pass (completed, used, expired, unknown token = no record, repeats = one record, policy failure, audit failure does not
change the response); `AuditActorResolutionTest` 12, `TenantAdminPasswordResetTest` 15, `ControllerAuthorizationCoverageTest` pass; admin + audit-events vitest 60 pass.
Limit: the dedupe window is per backend instance. Requires a backend rebuild to take effect (not done).

## Fresh QA run baseline (2026-12-13 13:43 UTC)
Platform admin session valid (admins endpoint 200 from the signed-in tab). QA2 Admin (`qa2-admin`, QA AUTHZ ISOLATION (DISPOSABLE), name `QA2 Admin2`):
password credential created 08:49:45Z; DMS lastLogin 09:58:20Z; Keycloak online sessions 0, offline sessions 0; realm roles default + `offline_access` +
`uma_authorization` + `TENANT_ADMIN`; no required actions; reset tokens: NEW_USER (used 08:49:45), PASSWORD_RESET #1 (invalidated 13:34:50), #2 (unused, expires 14:04:50).

## Fresh QA run results (2026-12-13, localhost:3000, disposable QA2 Admin)
| Scenario | Result | Evidence |
|---|---|---|
| Send fresh link | PASSED | audit `TENANT_ADMIN_PASSWORD_RESET` SUCCESS 13:53:41Z; log without warnings; new token 13:53:35Z (exp 14:23:35Z); previous token invalidated at the same instant; no secrets in log |
| Redeem newest link (fresh Incognito, same machine) | PASSED | token used 13:55:23Z; Keycloak password credential created 13:55:23Z (was 08:49:45Z); `PASSWORD_RESET_COMPLETED` SUCCESS (actor QA2 Admin2); log "completed via self-service flow" |
| Roles/required actions through reset | PASSED | `TENANT_ADMIN` + default roles unchanged; no required actions; credential password-only |
| Older link rejected | owner-reported only | rejection is not logged/audited by the deployed build (audit fix pending) |
| Sign-in with new password + Remember me; new online/offline sessions; `lastLoginAt`; login audit | **NOT CORROBORATED** | owner reports success; at 13:57Z Keycloak held 0 online and 0 offline sessions, `lastLoginAt` still 09:58:20Z, no login audit row or log line |
| Old Remember-me session does not recover | UNVERIFIED | no offline session exists before or after |
| MFA preservation | UNVERIFIED | QA2 Admin has no authenticator |
| Tenant-administrator caller rejected | UNVERIFIED at runtime | automated tests only |
| SMTP failure | UNVERIFIED at runtime | automated tests only |
| Audit actor "System" for platform admins; missing rejection audit | defects, fixes in working tree | not built/deployed |
Open anomaly: the redemption reached this stack, yet the reported sign-in leaves no trace here; cause not established.

### Login verification (2026-12-13 13:58-13:59 UTC) - supersedes "NOT CORROBORATED" above
| Check | Baseline (13:57Z) | After login | Result |
|---|---|---|---|
| DMS `lastLoginAt` | 09:58:20Z | 13:58:15Z | PASSED |
| Audit | - | `LOGIN_SUCCESS` SUCCESS 13:58:15Z, actor QA2 Admin2; log "Successful login for user 'qa2-admin'" | PASSED |
| Keycloak online sessions | 0 | 1 (started 13:58:15Z, `rememberMe=false`) | PASSED (new session) |
| Keycloak offline sessions | 0 | **0** | **Remember-me session not evidenced** |
| Roles | `TENANT_ADMIN` + defaults | unchanged | PASSED |
| Password credential | created 13:55:23Z | unchanged (13:55:23Z) | PASSED (sign-in used the new password) |
Discrepancy: a Remember-me login is expected to create an offline session; none exists and the online session reports `rememberMe=false`. Either the option was
not ticked or Remember me was not honoured - not yet determined. Unrelated rows in the window: `LOGOUT` 13:58:09Z (actor System: no bound user on that request) and
`ACCESS_DENIED` 13:57:34Z for another user (Hansaka Sudusinghe) - not part of this flow.

### Remember me - root cause and final results (2026-12-13)
**Root cause of the "missing" offline session: none (expected behaviour).** The owner confirmed the 13:58:15Z login was done *without* Remember me and the 14:00:49Z login *with* it.
- 13:58:15Z (no Remember me): 1 online session, no offline session, `lastLoginAt` 13:58:15Z, audit `LOGIN_SUCCESS`.
- 14:00:49Z (Remember me): Keycloak offline session for QA2 Admin on `oak-dms-web` created 14:00:49Z (client offline-session count 1); no online session
  (offline grant). **PASSED: Remember-me login and offline-session creation after a reset.**
- Keycloak's `rememberMe` session flag is the realm's browser-form option (realm `rememberMe=false`) and is always false for this app's password grant; the app's Remember me =
  `offline_access` scope (offline token/session, 30-day idle) + a persistent 30-day refresh cookie (`AuthService`, `KeycloakAuthClient`, `AuthCookieService`). There is no separate
  app-managed persistent session. Roles unchanged (`TENANT_ADMIN`, `offline_access`); credential unchanged since 13:55:23Z. Not a password-reset regression (login code untouched by this feature).
**Added (no change to authentication behaviour; uncommitted, not deployed):** `LOGIN_SUCCESS` now also records `rememberMeRequested` and `offlineSessionGranted` (flags only; false when
Keycloak refuses the scope and login falls back). Tests: `AuthServiceRememberMeAuditTest` (3: granted, not requested, scope refused = fallback; no tokens in the record), existing
`AuthCookieServiceTest` (3), frontend login tests +3 (unticked sends false, ticked sends true, ticked survives the one-time-code step; 25 pass), tsc/eslint clean.
**Final status of the fresh run:** passed - send, token creation/invalidation, redemption, completion audit, new-password sign-in, new sessions, roles preserved, Remember-me offline session.
Unverified at runtime: older-link rejection (owner-observed only; deployed build does not log it), MFA preservation, tenant-administrator caller rejection, real SMTP failure, audit actor and
rejection/remember-me audit fields (need the pending backend deployment).

### Deployment verification (2026-12-13 15:04 UTC, owner-run release)
Deployed: `oakdms-core` image **6a4f924a6001** (started 15:03:47Z, healthy, 0 restarts), `oakdms-frontend` image **2498ca8944fc** (started 15:03:48Z, healthy, 0 restarts). Flyway 154|153|0, "No migration necessary", `Started DmsCoreApplication in 21 s`, 0 ERROR lines,
`/actuator/health` UP, frontend `/login` 200, jar contains the new classes (3/3), frontend bundle contains the reset copy. The 14 other containers: start times unchanged (07:0x UTC), 0 restarts. Kernel I/O errors 0, OOM 0.
**Findings:** (1) the `-membership` rollback tags were never created (the `tag` stage was not run) and the previously deployed images (734cdc1c7741 core, 9b038ed15b29 frontend) **no longer exist** (containerd image store removed them on re-tag) - rollback to the pre-release state is impossible; the only fallbacks are
`rollback-20261213-pwreset` (core d092e70dd464 = before password reset; frontend 136a737b1e35). (2) swap 4,034 / 4,096 MB (61 MB free) after the builds. (3) No `snapshot` state file exists, so the script's "others unchanged" comparison cannot run; the comparison was done by hand against the 07:0x start times.
**Runtime QA status:** not started - the browser tab's session was still QA2 Admin2 (not the platform administrator) at 15:04Z; the tab was signed out (QA2 session ended) and is at the login page awaiting the platform administrator's own sign-in.

### Release tags created and verified (2026-12-13 ~15:10 UTC, owner-approved)
`local-dms-core:release-20261213-admin` -> **6a4f924a6001** and `local-frontend:release-20261213-admin` -> **2498ca8944fc**; both IDs equal the images the running `oakdms-core` / `oakdms-frontend` containers use (checked by full image id). Created without overwriting anything; existing
`rollback-20261213-pwreset` (core d092e70dd464, frontend 136a737b1e35), `-authz`, `authz-v1`, `pre-authz-backup` and `unverified-20261213` tags are unchanged; no image removed or pruned; nothing rebuilt or restarted.

### INCIDENT 2026-12-13 - previous release images lost during deployment
- **What:** the owner-run release rebuilt `dms-core` and `frontend` (15:03 UTC) without first running the `tag` stage or `snapshot`. The images running before it - core **734cdc1c7741**, frontend **9b038ed15b29** - carried only the `latest` tag. Docker here uses the containerd image
  store, which deletes an image when its last tag moves; both are gone (`docker image inspect` fails; no dangling copy). The `rollback-20261213-membership` tags were never created.
- **Impact:** rollback to the pre-release state (which included the earlier password-reset send/audit-actor build) is impossible. The newest remaining fallbacks, `rollback-20261213-pwreset`, are the *authorization-era* images from before the password-reset feature existed (core d092e70dd464, frontend 136a737b1e35); rolling back to them would remove
  the password-reset feature entirely. No data was lost, the release itself deployed healthy (Flyway unchanged, 0 errors, other services untouched) and is now preserved under the `release-20261213-admin` tags.
- **Cause:** a procedural gap, not a software fault: nothing enforced "tag before build", and the earlier script printed the tag step but did not require it.
- **Corrective actions:** (1) release tags created (above). (2) `deploy-dms-admin-release.sh` now enforces the prerequisites (below). (3) Rule: never run `build`/`up` for a service whose running image has no non-`latest` tag.
- **Residual risk:** the lost images cannot be recovered; a rollback within this release window means redeploying the `release-20261213-admin` images (i.e. nothing older than them is available except the authz-era fallbacks).

### Runbook change: rollback tagging and snapshots are now mandatory
Future runs of `deploy-dms-admin-release.sh` (`scratchpad/deploy-dms-admin-release.sh`) refuse `build-*` and `deploy-*` unless `require_prereqs` passes:
1. a deployment snapshot exists (`dms-release.state`, stored next to the script, not in /tmp) **and matches what is running** (a stale snapshot from an earlier deployment is rejected: "re-run snapshot");
2. for both `dms-core` and `frontend`, the image currently running has at least one tag **other than `latest`** (the script names it, or stops with "run: tag - rebuilding would DELETE it").
Procedure order is therefore fixed: `preflight` -> `snapshot` -> `tag` (new unused `ROLLBACK_LABEL=rollback-YYYYMMDD-<name>`, never overwrites) -> `build-*` -> `deploy-*` -> `verify-*`; `check-prereqs` runs the guard on its own. Also fixed in this revision: the snapshot variables with hyphenated container names
(now `START_<name_with_underscores>`), and Windows line endings in the script. Tested read-only 2026-12-13: without a snapshot the guard stops ("no deployment snapshot ... run: snapshot"); with the current snapshot it reports both running images preserved under their `release-20261213-admin` tags; `verify-frontend` shows unchanged services.

### Runtime QA on release 6a4f924a6001 / 2498ca8944fc - progress (2026-12-13 15:09-15:15 UTC)
| Scenario | Result | Evidence |
|---|---|---|
| Platform administrator identity in automation tab | **PASSED** | no-password POST to the reset endpoint returned 403 `PASSWORD_REQUIRED` at 15:09:14Z (the platform-only path; QA2 Admin2 got plain `ACCESS_DENIED`) |
| Tenant-admin session ended before hand-over | PASSED | `LOGOUT` QA2 Admin2 15:04:47Z |
| Remember me audit metadata (not ticked) | **PASSED** (false case) | `LOGIN_SUCCESS` 15:09:02Z new_value `{"rememberMeRequested":false,"offlineSessionGranted":false}`; true case still needs a QA2 Remember-me login |
| Platform-admin `LOGIN_SUCCESS` actor | **DEFECT (confirmed, low-medium)** | the row is actor_type SYSTEM / "System" (resource_name carries `superadmin@gmail.com`). Cause: login runs unauthenticated, so neither TenantContext nor the security context holds the user when `AuthService.login` audits; the actor fix only covers authenticated requests. Pre-existing (earlier platform logins 13:21Z, 11:09Z show the same); tenant users resolve correctly. Not fixed - needs a small `AuthService` change (pass an explicit actor for users without a tenant profile) and a redeploy; awaiting owner decision |
| Wrong-password probe -> `PASSWORD_CONFIRMATION_FAILED` actor | not yet run | waiting for owner approval (a failed confirmation may count toward lock-out) |
| Reset send + session revocation, redemption, `PASSWORD_RESET_REJECTED`, Remember-me true case | not yet run | each needs owner password entry / email delivery - awaiting approval |
| Add / activate / resend / remove / last-eligible protection | not yet run | awaiting approval; creates/removes accounts (disposable org only) |

### Wrong-confirmation probe and LOGIN_SUCCESS actor fix (2026-12-13 15:11-15:25 UTC)
**Lock-out policy checked first (Keycloak realm `oak-dms`, read-only look at the realm settings):** brute-force protection on, `permanentLockout=false`, `failureFactor=30`, temporary lock-outs only (wait 60 s, +60 s per further failure, max 900 s), quick-login check 1000 ms; no failure counters existed for any user. One wrong attempt cannot lock the account; the DMS IP limiter allows 20/window. Attempt approved and run once, not retried.
| Scenario | Result | Evidence |
|---|---|---|
| Wrong confirmation password -> `PASSWORD_CONFIRMATION_FAILED`, actor = platform administrator | **PASSED** | HTTP 403 `PASSWORD_INCORRECT` at 15:11:08Z; audit row DENIED, actor_type USER, actor "superadmin@gmail.com" (was "System"/"QA2 Admin2" before the fix); no password in the row |
**Defect fixed in the working tree (NOT deployed): platform-administrator `LOGIN_SUCCESS` recorded as "System".** `AuthService.login` now takes the actor, for an account with no tenant profile, from the access token Keycloak issued for the just-verified password grant, only if it carries the `PLATFORM_ADMIN` realm role (`platformAdminIdentity`: `sub` + `preferred_username`); never from request data. Tenant users still use their profile; an unreadable token or a token without the role falls back to System; Remember-me flags and `authMethod` are unchanged; historical rows are untouched.
Regression tests `AuthServiceLoginActorAuditTest` (5: platform admin, non-admin token, unreadable token, tenant user unaffected, genuine automation still System) pass together with `AuthServiceRememberMeAuditTest` 3, `PasswordResetAuditTest` 7, `AuditActorResolutionTest` 12. Runtime verification needs a rebuild + a fresh platform login (not done; no rebuild without approval).

### Investigation: QA2 sign-in never reached the backend (2026-12-13 15:15-15:25 UTC, read-only, no code changed)
Findings: frontend container serves the deployed build (image 2498ca8944fc, Next.js ready, `/login` 200, no service worker registered); backend healthy and reachable; the login form only checks "not empty" client-side; the form calls `http://localhost:8080` **directly from the browser** (`NEXT_PUBLIC_API_BASE_URL`), first `GET /auth/mfa-required`, then `POST /auth/login`.
From the platform-admin tab (origin `http://localhost:3000`) the same calls work (`mfa-required` for qa2-admin -> 200 `{"mfaRequired":false}`, 0.75 s). The QA2 account is healthy: enabled, password credential only (13:55:23Z), no OTP, no required action, no brute-force counter, role `TENANT_ADMIN`. Backend/Keycloak logs show no QA2 attempt (neither success nor failure), so the request never arrived.
**CORS allows only `http://localhost:3000`** (`CORS_ALLOWED_ORIGINS`): a preflight from `http://127.0.0.1:3000` or a LAN address gets 403 and the browser never sends the login - silently, with nothing in any server log. Root cause is therefore in the browser/entry address, not the form, proxy, backend or deployed assets; the exact address in the Incognito window is unconfirmed. Status: password-reset QA remains **blocked** until a genuine QA2 login is verified.

### Discrepancy resolved: the Incognito sign-in was a different account (2026-12-13 15:28 UTC, read-only)
Same backend: one `oakdms-core` (port 8080), one Keycloak (8081), one audit table; the owner's other sign-ins (platform admin 15:09:02 and 15:28:03) appear in the same log/audit/Keycloak data, so browser and QA environment are connected to the same instance. For the Incognito attempt the backend recorded `LOGIN_SUCCESS` **15:27:49Z for `hansakasudusinghe@gmail.com` (account `hansaka`, display name "Hansaka Sudusinghe")**, with LOGOUT 15:27:46 and 15:27:53 around it - **not `qa2-admin`**
(`hansakasudusinghe+qa2admin@gmail.com`). `rememberMeRequested=false`, `offlineSessionGranted=false` on that row; no QA2 login, session or offline session exists. The QA2 baseline therefore remains unverified and password-reset QA stays paused; no account was touched. The platform-admin tab is still the platform administrator (403 `PASSWORD_REQUIRED` at 15:29Z).

### QA2 Remember-me baseline verified; shared-cookie blocker (2026-12-13 15:30-15:36 UTC)
| Scenario | Result | Evidence |
|---|---|---|
| QA2 Admin2 sign-in with Remember me ticked | **PASSED** | `LOGIN_SUCCESS` 15:30:08Z actor QA2 Admin2 (USER), resource `qa2-admin`, `{"rememberMeRequested":true,"offlineSessionGranted":true}`; Keycloak: **1 offline session** (created 15:30:08Z), role `TENANT_ADMIN` unchanged, user active in the disposable tenant, `last_login_at` 15:30:08Z |
| Online session | n/a by design | a Remember-me (offline_access) password grant leaves **0 online sessions + 1 offline session** (as recorded 14:00:49Z). The previous sign-in at 15:29:45Z without Remember me had 1 online session (`rememberMeRequested=false`, correct: the box was not ticked) and was ended by the owner's sign-out |
| Platform-admin tab after QA2 sign-in | **BLOCKED** | the automation tab (1556576657) now renders the dashboard as "QA2 Admin2" and the platform-only probe returns plain 403 - the owner's "Incognito" window evidently shares the automation tab's cookie jar, so signing in as QA2 replaced the platform-admin session. A reset needs the platform administrator in the tab and QA2 signed in in a **separate** cookie jar |
