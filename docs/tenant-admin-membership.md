# Add / remove tenant administrators - review and hardening (separate from the password-reset QA)

Feature (deployed 2026-12-13 14:08 UTC, written outside the password-reset work): `POST /api/v1/tenants/{id}/admins` (add) and
`DELETE /api/v1/tenants/{id}/admins/{userId}` (remove access), both `hasRole('PLATFORM_ADMIN')` + the caller's own password (and MFA code if enrolled).

## Review findings (code review; no runtime test of these endpoints has been run)
| # | Severity | Finding | Status |
|---|---|---|---|
| 1 | High | `removeAdmin` counted admins then removed the role with no lock: two simultaneous removals in a two-admin organisation could leave zero | fixed (uncommitted, not deployed) |
| 2 | Medium | "Last administrator" counted locked/disabled accounts; the only active admin could be removed leaving only an unusable one (server and UI) | fixed |
| 3 | Low | 10-admin ceiling in `addAdmin` was check-then-act (concurrent adds could exceed it) | fixed |
| 4 | Low | failed additions left no audit record | fixed |
Confirmed sound: platform-admin-only + password/MFA confirmation, organisation isolation (target must be in that organisation's admin list), platform-admin accounts refused (404),
no promotion of existing members, Keycloak account cleanup on failure, session/offline-token revocation on removal (warnings, not failure), audit of removals incl. failures.

## Changes
- **Locking (works across instances):** both operations run inside a `TransactionTemplate` transaction that first takes `pg_advisory_xact_lock(7331, hash(tenantId))` - the same Postgres
  advisory-lock mechanism the audit hash chain uses (single 64-bit key there; two 32-bit keys here, so no clash). No migration, no new dependency. Lock order is fixed (organisation lock, then
  the audit chain lock), so no deadlock. A hash collision between two organisations only makes them wait for each other.
- **Transaction boundaries:** the lock-holding transaction contains the membership check and the Keycloak role/account change (Keycloak is not transactional). Session ending and **all audit
  records are written after the transaction**, so a rollback cannot erase a failure record and an audit failure cannot turn a completed change into an error. Keycloak account cleanup
  runs on any failure including a failed commit; `DataIntegrityViolationException` still maps to "email in use".
- **Active-administrator rule:** removal is refused unless another administrator with status `active` remains (`TenantAdminService.leavesAnActiveAdministrator`); locked/disabled admins can
  themselves be removed while an active one stays. The 10-admin ceiling still counts every administrator. Frontend `canRemoveAdmin` mirrors the rule per administrator; the server is authoritative.
- **Failed additions** are audited (`TENANT_ADMIN_ADDED`, FAILURE, platform-level so the actor is the platform admin through the actor fix) with a safe code: `USERNAME_IN_USE`, `EMAIL_IN_USE`,
  `ADMIN_LIMIT_REACHED`, `MAIL_DELIVERY_FAILED`, or `UNEXPECTED_ERROR`/status name - never exception text; details: organisation, target username and email.
- **Other lifecycle operations reviewed:** `UserServiceImpl.deactivateUser` already refuses tenant-administrator accounts (and purge refuses them); deactivated users leave the admin list. Locked/disabled
  status can still arise out of band (brute-force lock, Keycloak console) - now handled by the active-only rule. No other endpoint removes TENANT_ADMIN.

## Tests (all pass)
`TenantAdminMembershipTest` 22 (incl. real-thread races: two removals -> exactly one succeeds; three adds under the ceiling -> exactly one; both fail when the lock is taken out - verified by mutation),
`TenantAdminEndpointsGuardTest` 4 (PLATFORM_ADMIN rule on add/remove/reset; no confirmation -> service untouched), `TenantAdminPasswordResetTest` 15, `ControllerAuthorizationCoverageTest`;
frontend `organisations.test.tsx` + `remove-admin-dialog.test.tsx` (admin folder 72 pass): add dialog, remove dialog, only-active-admin protection (locked/disabled other admin), `canRemoveAdmin` rule; tsc, eslint clean.

## Limitations / deployment
- Needs a dms-core and frontend rebuild + redeploy (owner approval); no migration.
- The lock-holding transaction spans Keycloak calls (short, but holds a DB connection). The advisory lock does not protect against changes made directly in Keycloak.
- Database-backed ITs (`TenantAdministrationIT`, ...) were not run; no runtime test of add/remove has been done (it would modify real or QA accounts - needs explicit approval).
- Session revocation still relies on the per-instance in-memory `RevokedSessions` list.

## Final consistency review (before deployment)
| Check | Result | Basis |
|---|---|---|
| Advisory lock taken inside the right transaction | OK by construction | `pg_advisory_xact_lock(7331, hash)` runs first inside `TransactionTemplate.execute`; transaction-scoped, released on commit/rollback; `JdbcTemplate` and JPA share the connection of the `JpaTransactionManager` (same assumption the audit chain lock already relies on). **Not runtime-verified.** |
| Counts re-read after the lock | OK | `findAdmins` (Keycloak role members + DB rows) is called after the lock, per statement under Postgres READ COMMITTED |
| Cross-instance protection | **By design, NOT verified.** | Advisory locks live in Postgres, so instances sharing the database serialise; no evidence beyond the Postgres semantics - there is no database-backed test or two-instance run |
| Rollback + Keycloak cleanup | OK in mock tests | rollback asserted on failure, no commit; cleanup also after a failed commit; mocks only |
| Failed-add audit survives rollback | OK by construction, mock-tested | written after `execute` returns, outside the rolled-back transaction (the service is not called from an outer transaction) |
| Lock ordering / deadlock | No cycle found | order is always organisation lock -> (audit chain lock). Inside the lock-holding transaction nothing writes audit (`issueForNewUser` does not audit), and audit is written after it ends; different organisations use different keys. Residual risks: no `lock_timeout` (a hung Keycloak call keeps the lock and one pooled connection - pool 10, connection timeout 20 s); waiters each hold a pooled connection; a 32-bit hash collision only adds waiting |
| Lifecycle operations and the invariant | Mostly preserved | admins cannot be deactivated or purged; locked/disabled handled by the active-only rule; direct Keycloak edits are outside any protection |
| Frontend vs backend rule | Equivalent | both: another administrator with status `active`; UI reads the same list, server is authoritative (stale list -> server refusal shown in the dialog) |
| Password reset / authentication behaviour | Unchanged | the reset methods were not edited (15 tests pass); the added constructor fields do not alter them |
Mocked vs database-backed: the concurrency tests use real threads, but the "database lock" is a JVM `ReentrantLock` inside a stub transaction manager. They prove the service performs its check and change inside the transaction and re-evaluates
under it (mutation-verified: they fail without the lock); they do **not** prove the Postgres lock, cross-instance exclusion, real rollback, or Keycloak behaviour. **Recommended before relying on it:** a database-backed IT on a
throwaway database (two threads, two connections, add/remove races) - not written or run.
Low-risk edge cases: a commit that fails after succeeding server-side would delete the Keycloak account of a committed row; the invitation email can be sent before a failed commit; a failed commit after role removal produces no
failure audit (the role removal already happened).
**Fixed during this review:** the service now builds its `TransactionTemplate` from the injected `PlatformTransactionManager` (the pattern `RecycleBinService` and `ExportJobWorker` already use) instead of requiring a
`TransactionTemplate` bean, removing a context-startup risk that no unit test could reveal. 24 membership tests (incl. rollback/commit assertions and a failed-commit case), all pass.
**Open design point:** "eligible" administrators are counted by status `active` only; an invited administrator who has not yet set a password (`verified=false`) still counts, so removing the only working administrator is allowed
while an unaccepted invitation remains. Recommended: also require `verified` (server and UI) - awaiting your decision.

## Deployment (prepared, not run): `scratchpad/deploy-membership.sh`
Preflight (swap, disk, I/O errors, OOM, container health, Flyway 154), rollback tags `local-dms-core:rollback-20261213-membership` / `local-frontend:rollback-20261213-membership` (current images
734cdc1c7741 / 9b038ed15b29; older fallbacks `rollback-20261213-pwreset`), `build --no-deps` then `up -d --no-deps --no-build` for dms-core, then separately for frontend; rollback = re-tag and `up -d --no-deps --no-build`.

## Second hardening round (2026-12-13, uncommitted, not deployed)
**1. Eligible administrator.** An administrator counts toward the minimum only if (`TenantAdminService.isEligible`): DMS status `active`; **activated** (`verified` - they signed in once - or `lastPasswordChangedAt` set - they chose their own password; a pending
invitation is neither); and Keycloak agrees they can sign in (`KeycloakUserService.canSignIn`: enabled, no pending required action - which breaks the password login - and not locked by brute-force detection; fails closed if Keycloak cannot be read).
Removal of anyone is refused with `LastEligibleAdministratorException` (409) unless another eligible administrator remains; the refusal is audited (`LAST_ELIGIBLE_ADMIN`, DENIED). The list DTO gained `activated` and `warnings`; the UI rule is
`status === "active" && activated` (it cannot see Keycloak, so the server stays authoritative). Lifecycle review: deactivation and purge of administrator accounts are already refused; locked/disabled/pending/blocked accounts are now handled by the rule;
direct changes in Keycloak remain outside any protection.
**2. Bounded lock and connection use** (`OrganisationAdminLock`, new component, no migration/dependency/global setting): per transaction, `SET LOCAL lock_timeout` (default 5 s, `dms.tenant-admins.lock-wait`) bounds waiting - on expiry the caller gets
`OrganisationBusyException` (409, "another change ... is in progress, nothing was changed") and the attempt is audited (`ORGANISATION_BUSY`); `SET LOCAL idle_in_transaction_session_timeout` (default 30 s, `dms.tenant-admins.lock-hold-idle`) bounds holding - a holder idle in its
transaction (e.g. a hung Keycloak call) has its session ended by PostgreSQL, which frees the lock and the pooled connection. Pool size and global DB settings are untouched. **Review finding:** the Keycloak admin client has no connect/read timeouts configured
(`KeycloakAdminConfig`), so a hung Keycloak still hangs the request thread itself; the database-side cap only frees the lock. Adding client timeouts is recommended but is a global change and was not made.
**3. Cross-system consistency.** Addition: the transaction holds the lock, the membership check, the Keycloak account/role and the row. After it: (a) body threw -> nothing committed, the Keycloak account created by the call is deleted;
(b) body finished but commit threw -> **unknown outcome**, reconciled by looking the row up by Keycloak id: found -> treated as done and nothing is deleted; absent -> confirmed not committed, account deleted, audited `COMMIT_FAILED`; lookup fails ->
nothing is deleted, audited `OUTCOME_UNKNOWN`, controlled error (`AdminChangeOutcomeUnknownException`, "check the administrators before trying again"). **The invitation email is sent only after persistence is confirmed.** If it fails the administrator exists and the
response carries `warnings: ["INVITATION_NOT_SENT"]` (UI warning toast; recovery = the existing "Resend invitation"); success is audited with the warning. Removal: the role is removed under the lock; if the commit then errors the removal still stands (Keycloak holds the
result) and continues to session ending and the success audit; refusals/failures (last eligible, busy, role-removal failure) are audited, not-found is deliberately not. All audit records are written after the transaction.
**4. Tests - actual database-backed integration tests (real PostgreSQL 18, disposable container, run 2026-12-13):** `OrganisationAdminLockIT` 6/6 (mutual exclusion across two connections, other organisations unaffected, bounded wait with controlled error,
a stalled holder cut off by the idle limit and the lock freed, release on rollback, session limits do not leak) and `TenantAdminMembershipPostgresIT` 7/7 (real service + real lock + real PostgreSQL transactions: two simultaneous removals -> exactly one;
four simultaneous additions at nine admins -> exactly one, ceiling held; unaccepted invitation is not a replacement; real rollback of an inserted row with Keycloak cleanup and the audit row surviving; commit that really committed but reported an error -> reconciled
as success, nothing deleted; commit that did not commit -> confirmed absent, account deleted; waiting behind another connection -> `OrganisationBusyException`, audited, then success once free). Mutation check: with the advisory lock removed, 5 of the 13 failed
(including all the race and timeout tests). The ITs are skipped unless `ADMIN_LOCK_IT_URL` points to a disposable database (they refuse any URL containing `dms_core_db`); in this round they ran against a throwaway `postgres:18-alpine` container on tmpfs (port 55432, 256 MB cap), removed afterwards. They do **not** cover real Keycloak, the real
`users`/`audit_events` schema or the audit hash chain (stand-ins write scratch tables), and **no two-backend-instance run was made** - cross-instance protection rests on the lock living in PostgreSQL, which the multi-connection tests exercise.
Mocked tests: `TenantAdminMembershipTest` 35 (incl. eligibility, post-commit email, ambiguous commits, busy lock, audits), `TenantAdminEndpointsGuardTest` 4, `TenantAdminPasswordResetTest` 15. Frontend admin folder 74, login 25, tsc/eslint clean.
**5. Regression:** password-reset (15 + `PasswordResetAuditTest` 7), Remember me (`AuthServiceRememberMeAuditTest` 3, `AuthCookieServiceTest` 3), audit actor (`AuditActorResolutionTest` 12), `ControllerAuthorizationCoverageTest` all pass.
**Remaining limitations / deployment:** needs dms-core and frontend rebuild + redeploy (no migration; two optional properties with defaults); not run: the full Spring-context ITs, any real-Keycloak run, any runtime test of add/remove on the stack; no Keycloak client timeouts;
swap was 3,930/4,096 MB at 14:3x UTC - recheck before building. Password-reset QA still needs the platform-admin sign-in in the browser tab (see the password-reset report).

## Release runbook: administrator membership + password reset + audit improvements (prepared 2026-12-13, NOT executed)
Script: `C:\Users\LOQ\AppData\Local\Temp\claude\s\000613675165\scratchpad\deploy-dms-admin-release.sh` (stages: `preflight snapshot tag build-backend deploy-backend verify-backend build-frontend deploy-frontend verify-frontend rollback-backend rollback-frontend`).
Run from WSL: `bash /mnt/c/Users/LOQ/AppData/Local/Temp/claude/s/000613675165/scratchpad/deploy-dms-admin-release.sh <stage>`; one stage at a time; `preflight` is read-only and was run (below).

### What is in the build (working tree vs HEAD `1d22c4f9`; nothing committed)
Backend (production): `TenantAdminService` (send reset link, add/remove administrators, eligibility, reconciliation), `TenantController` (3 endpoints), `TenantAdminResponse` (+`activated`, `warnings`), `TenantAdminPasswordResetResult`,
`TenantAdminRemovalResult`, `CreateTenantAdminRequest`, `OrganisationAdminLock`, `OrganisationBusyException`, `AdminChangeOutcomeUnknownException`, `LastEligibleAdministratorException`, `AuditService` + `AuthenticatedPlatformAdmin` (platform-admin actor),
`AuditActionCatalog` (`TENANT_ADMIN_PASSWORD_RESET`, `PASSWORD_RESET_REJECTED`; `TENANT_ADMIN_ADDED/REMOVED` already present), `PasswordResetService` (rejection audit), `AuthService` (Remember-me audit fields), `KeycloakUserService` (sessions/offline tokens, `canSignIn`).
Frontend (production): `organisations.tsx`, `reset-admin-password-dialog.tsx`, `remove-admin-dialog.tsx`, `lib/tenants/admin-api.ts`, `lib/audit-events/audit-action-catalog.ts`. Everything else in the diff is tests and docs.
**No database migration** (no file under `db/migration` changed; Flyway stays 154|153|0). No change to `pom.xml`, `package.json`, Dockerfiles, compose files, `application.yml` or `.env`.
**Two new optional properties** (defaults apply if unset; nothing needs to be added to the environment):
| Property | Default | Purpose |
|---|---|---|
| `dms.tenant-admins.lock-wait` | `5s` | longest an add/remove waits for the organisation's administrator lock before failing with a clear 409 and changing nothing |
| `dms.tenant-admins.lock-hold-idle` | `30s` | longest the lock holder may sit idle inside its transaction (e.g. a hung Keycloak call) before PostgreSQL ends that session, freeing the lock and connection |
Image builds skip tests (`-DskipTests`), so the test evidence above was produced beforehand against the working tree.

### Preflight 2026-12-13 14:58-14:59 UTC (read-only; scripted check re-run: PASSED)
| Check | Result |
|---|---|
| RAM | 5,928 MB total, **2,499 MB available** |
| Swap | **3,930 / 4,096 MB used, 166 MB free (96%)** - mostly cold pages: clamd 952 MB, OCR python 914 + 913 MB, java 448 + 221 MB |
| Disk | WSL 895 GB free of 1 TB (7% used); Windows C: 102 GB free; Docker build cache 37.5 GB (26.7 GB reclaimable - **not pruned**, standing rule) |
| CPU | load 0.45 / 0.59 / 0.58 on 4 cores |
| Kernel log | I/O errors 0, OOM events 0, killed processes 0 |
| Containers | 16 running, all healthy where a healthcheck exists, 0 restarts; no leftover test container |
| Deployed images | `oakdms-core` = `local-dms-core:latest` = **734cdc1c7741**, `oakdms-frontend` = `local-frontend:latest` = **9b038ed15b29** (both started 14:08:09Z) |
| Flyway | **154 \| 153 rows \| 0 failed**; backend `/actuator/health` UP; frontend `/login` 200 |
| Rollback tags | present: `local-dms-core:rollback-20261213-pwreset` = d092e70dd464, `local-frontend:rollback-20261213-pwreset` = 136a737b1e35 (plus `-authz`, `authz-v1`, `pre-authz-backup`, `unverified-20261213`). **Absent: the `-membership` tags - they were never created (the earlier script was never run); the `tag` stage creates them from the current images and refuses to overwrite** |
**Assessment: CONDITIONAL GO.** No critical check fails (I/O 0, OOM 0, health, Flyway, disk, RAM >= 1.5 GB). The one weak point is swap at 96% with 166 MB free; the previous two builds completed under the same pressure (swap 3.8-3.9 GB). Mitigations built into the script:
builds run one service at a time, `preflight` aborts below 1,500 MB available RAM or 100 MB free swap, and a watchdog aborts the *build* (never the running stack) if available RAM < 600 MB or swap free < 40 MB. Swap is mostly cold pages, so the
usual failure mode is a slow build, not a kill; if you want more margin, free memory first by closing non-essential applications on Windows (no container is to be stopped for this).

### Procedure (manual, in this order; stop at the first failure)
```
S=/mnt/c/Users/LOQ/AppData/Local/Temp/claude/s/000613675165/scratchpad/deploy-dms-admin-release.sh
wsl -d Ubuntu -- bash $S preflight          # read-only; must end with PREFLIGHT OK
wsl -d Ubuntu -- bash $S snapshot           # records image ids + start times of all other services
wsl -d Ubuntu -- bash $S tag                # creates *-membership rollback tags (no overwrite)
wsl -d Ubuntu -- bash $S build-backend      # sequential: backend first (Maven in Docker, tests skipped)
wsl -d Ubuntu -- bash $S deploy-backend     # recreates ONLY dms-core; waits for healthy
wsl -d Ubuntu -- bash $S verify-backend     # health, Flyway 154, 0 startup errors, new classes present, others unrestarted
#  -> run the backend QA checklist items below before continuing
wsl -d Ubuntu -- bash $S preflight          # re-check memory before the second build
wsl -d Ubuntu -- bash $S build-frontend
wsl -d Ubuntu -- bash $S deploy-frontend    # recreates ONLY frontend
wsl -d Ubuntu -- bash $S verify-frontend
```
(Equivalent underlying commands, from `infra/local`: `docker compose -p local -f docker-compose.yml -f docker-compose.frontend-prod.yml build --no-deps <svc>` then `... up -d --no-deps --no-build <svc>` for `dms-core` and then `frontend`.)
**Rollback:** `bash $S rollback-backend` (re-tags `local-dms-core:rollback-20261213-membership` as `latest`, recreates only dms-core) and `bash $S rollback-frontend` (same for the frontend, tag `local-frontend:rollback-20261213-membership`). Each can be done independently.
Manual equivalent: `docker tag local-dms-core:rollback-20261213-membership local-dms-core:latest && docker compose -p local -f docker-compose.yml -f docker-compose.frontend-prod.yml up -d --no-deps --no-build dms-core` (and `local-frontend` / `frontend`).
Deeper fallbacks (before the add/remove code and the audit fixes): `local-dms-core:rollback-20261213-pwreset`, `local-frontend:rollback-20261213-pwreset`. No migration is part of this release, so no database rollback exists or is needed. The currently deployed images stay on disk under their `-membership` tags.

### Post-deployment QA checklist (disposable accounts only; every step needing a password or email waits for the owner)
1. Startup and migration state: `verify-backend` / `verify-frontend` output clean (healthy, 0 errors, Flyway 154|153|0, other services not restarted).
2. Platform administrator signed in **in the automation tab** (check identity first; the tab was QA2 Admin2 on 2026-12-13). Wrong-password probe -> `PASSWORD_CONFIRMATION_FAILED` and a send -> `TENANT_ADMIN_PASSWORD_RESET` rows show the platform administrator, not "System".
3. Password reset: send to QA2 Admin2 (owner types their password); old token invalidated, new token created; owner redeems in a fresh Incognito window -> `PASSWORD_RESET_COMPLETED`; owner submits the same (now used) form/link again -> `PASSWORD_RESET_REJECTED` (`TOKEN_USED`), one row only, no token/password in any record.
4. Remember me: owner signs in as QA2 with Remember me -> `LOGIN_SUCCESS` new value `rememberMeRequested=true, offlineSessionGranted=true` and one Keycloak offline session; a login without it -> both false. A reset while signed in -> 0 online and 0 offline sessions afterwards; the Incognito window ends up signed out.
5. Eligibility and invitation recovery (only on the disposable organisation, only with approval to create/remove accounts): with one working admin plus one never-activated invited admin, removing the working admin is refused (`LAST_ELIGIBLE_ADMIN` audited); after the invited admin activates, removal succeeds and the sessions of the removed admin end; adding an administrator while mail is unavailable (only if a safe way exists) returns `INVITATION_NOT_SENT` and "Resend invitation" recovers.
6. Tenant administrator calling add/remove/reset -> 403 `ACCESS_DENIED` audited with the caller as actor (already shown for reset on 2026-12-13).
7. A failed/refused add (e.g. duplicate username) -> `TENANT_ADMIN_ADDED` FAILURE row with a safe code and the platform administrator as actor.
8. Final: no unexpected container restarts, core log free of tokens/`X-Confirm`, swap and RAM recorded.

### Known limitations (unchanged by this release)
- **Keycloak admin-client network timeouts are not configured** (`KeycloakAdminConfig` uses the library defaults): a hung Keycloak can still hang the request thread; the new `lock-hold-idle` limit only guarantees the database lock and connection are freed. Recommended follow-up (global change, not made): connect/read timeouts on the admin client.
- **No real two-backend-instance runtime test exists.** Cross-instance protection rests on the lock being a PostgreSQL advisory lock; it was exercised across separate database connections against a disposable PostgreSQL, not across two running dms-core instances, and not against real Keycloak or the real `users`/`audit_events` schema.
- Session revocation (`RevokedSessions`) is per backend instance and in memory; the per-user reset lock in `TenantAdminService.sendPasswordResetLink` is per instance; the reset-rejection de-duplication window is per instance.
- Direct changes made in Keycloak (roles, enabled flag) bypass the administrator-count protection.
- `OrganisationAdminLockIT` / `TenantAdminMembershipPostgresIT` skip themselves unless `ADMIN_LOCK_IT_URL` points to a disposable database.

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
