# QA Remediation Plan

Source: `MANUAL_QA_REPORT.md` (final, 2026-12-10). Nothing in this plan has been implemented: no application source was modified and nothing was committed. File paths are relative to the repository root (`dms-platform/`); backend paths are under `backend/dms-core/src/main/java/com/oak/dms/` unless a full path is given.

## 1. Principles and ordering

- Fix in priority order P1 -> P4; every fix ships with the regression tests named in its entry and the whole set in section 5 must pass on a build of the final code (the QA image may differ from the working tree).
- No fix may weaken tenant isolation or an existing denial; security fixes need a negative test (the attack no longer works) and a positive test (the legitimate path still works).
- Schema changes are Flyway migrations. Migration numbers: upstream owns V138-V143 and local V138/V139/V140 collide; the next free number is V144 (verify before use).
- Product decisions PD-1..PD-9 (section 4) must be answered before the dependent item is built; items without a decision dependency can start immediately.
- Do not start any irreversible infrastructure or encryption-key work until backups are verified (QA constraint carried into remediation testing).

## 2. Summary table

| Order | ID | Item | Severity | Priority | Depends on | Size |
|---|---|---|---|---|---|---|
| 1 | QA-016 | Storage-location configuration is not validated (SSRF / path traversal / tenant-wide upload outage) | High | P1 | None. Migration for status values; decide product question PD-7 (who m | L |
| 2 | QA-002 | Tenant admins can read installation-wide monitoring and log data (cross-tenant) | High | P1 | QA-017 pattern (platform admins have no tenant context) - the monitori | S |
| 3 | QA-001 | Legal hold can be placed/lifted without document access; existence oracle | Medium-High | P1 | Product decision PD-5 (should records managers hold documents they can | S |
| 4 | QA-018 | Permanent user delete removes the Keycloak account first and then fails on foreign keys, leaving orphaned application users | Medium-High | P1 | Product decision PD-9 (erasure vs retention of authored content). Data | L |
| 5 | QA-012 | Login rate limiter trusts the client X-Forwarded-For header | Medium | P2 | Deployment knowledge of the proxy chain. | S |
| 6 | QA-019 | 126 of 264 catalogue permission codes are not enforced anywhere (catalogue vs enforcement gap) | Low | P3 | Product decision PD-2. | M |
| 7 | QA-021 | Frontend gates admin screens on deprecated legacy permission codes the backend no longer checks | Low-Medium | P3 | QA-019 decision on the catalogue. | M |
| 8 | QA-020 | Over-long filename upload is accepted (202) and then retried forever | Low-Medium | P3 | None. | S |
| 9 | QA-017 | Permission-catalogue write endpoints are unreachable by every role | Low-Medium | P3 | QA-019 decision (catalogue ownership). | M |
| 10 | QA-004 | Access token remains valid up to 30 minutes after logout | Low-Medium | P3 | Keycloak realm settings. | M |
| 11 | QA-009 | /users/email-availability reveals account existence across tenants and is unthrottled | Low-Medium | P3 | None. | S |
| 12 | QA-011 | Missing required header / multipart part returns 500 instead of 400/401 | Low | P3 | None. | S |
| 13 | QA-003 | POST /bulk-imports returns 500 on malformed input | Low | P3 | QA-011. | S |
| 14 | QA-008 | Actuator health/info/prometheus, OpenAPI and Swagger UI are anonymous on the application port | Low | P3 | Deployment/ingress. | S |
| 15 | QA-015 | Storage outage leaves uploads 202 pending with no user-visible error or alert | Low | P3 | QA-016. | M |
| 16 | QA-013 | NUL byte in upload filename -> 500; over-long/unknown type -> generic 409 | Low | P4 | QA-011. | S |
| 17 | QA-005/006/007 | Generic 409 for invalid input, unhelpful 400 for missing primitive booleans, validation before authorization | Low | P4 | None. | M |
| 18 | QA-010 | Frontend calls the watermark API on every page while the module is disabled (404) | Low | P4 | None. | S |

Size: S = under a day, M = 1-3 days, L = more than 3 days including migration and tests.

## 3. Work items

### QA-016 - Storage-location configuration is not validated (SSRF / path traversal / tenant-wide upload outage)

- **Severity / priority:** High / P1 (Security + availability)
- **QA status:** Confirmed (outage reproduced; SSRF/path-write code-verified, not exploited)
- **Evidence:** SL3-9..12 accepted file://, http://169.254.169.254/, FILE_SYSTEM basePath ../../../../etc, credentialRef ../../etc/passwd and a bucketless S3 location, all created `active`; QA-created location db1ea1cf made every QA Alpha upload return 202 pending (incident C.10-C.12). No update/deactivate/delete API.
- **Root cause:** StorageLocationServiceImpl.create hard-sets Status.active with no validation; StorageLocationResolver prefers the tenant location over the platform default; S3ObjectStorageAdapter uses endpointOverride(URI.create(endpoint)) with no allow-list; FileSystemStorageAdapter normalises keys against basePath but basePath is unrestricted; endpoint is tenant-admin writable.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/storage/controller/StorageLocationController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/storage/service/impl/StorageLocationServiceImpl.java`
  - `backend/dms-core/src/main/java/com/oak/dms/storage/StorageLocationResolver.java`
  - `backend/dms-core/src/main/java/com/oak/dms/storage/adapter/S3ObjectStorageAdapter.java`
  - `backend/dms-core/src/main/java/com/oak/dms/storage/adapter/FileSystemStorageAdapter.java`
  - `new Flyway migration (status column semantics)`
- **Implementation recommendations:**
  1. Validate on create: https only, host must resolve to public addresses (block loopback, link-local 169.254/16, RFC1918, ::1, file:, ftp:, gopher:), bucket mandatory, credentialRef must match ^[a-z0-9._-]+$ and be a key of a configured secret store.
  2. Confine FILE_SYSTEM basePath to a configured root (canonicalise and startsWith(root)); reject ".." and symlink escapes.
  3. Create as `pending`; activate only after a server-side connectivity test (put/get/delete a probe object); keep platform default as fallback if the tenant location fails.
  4. Add PUT/deactivate/DELETE endpoints (audited, refuse delete when objects reference the location); consider restricting create/activate to platform admins.
  5. Raise an alert and a user-visible status when promotion fails because a location is unreachable.
- **Dependencies:** None. Migration for status values; decide product question PD-7 (who may manage locations).
- **Acceptance criteria:**
  - Each SL3-9..12 payload returns 400 with a specific message and creates no row.
  - A valid S3 location is created pending, becomes active only after the probe passes, and uploads still succeed through the default if it later fails.
  - Update/deactivate/delete work and are audited; delete is refused when versions reference the location.
  - Static test: no URI scheme other than https reaches the S3 client.
- **Regression tests:** SL3-* matrix (rejection + zero rows), new unit tests for the endpoint validator and path confinement, IT for activation probe, upload matrix t_up.py (49 cases) after fix, SSRF test against a local canary listener.

### QA-002 - Tenant admins can read installation-wide monitoring and log data (cross-tenant)

- **Severity / priority:** High / P1 (Security / tenant isolation)
- **QA status:** Confirmed live
- **Evidence:** PLT-4-alpha.admin / PLT-4-beta.admin: GET /monitoring/* returns 200 for tenant admins; Loki lines include other tenants' login events and the platform-admin e-mail.
- **Root cause:** Monitoring endpoints are gated by shad.* permissions that tenant-admin roles hold; no tenant filter on Loki/Prometheus queries; docs say "platform admins only".
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/monitoring/MonitoringController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/monitoring/LogsService.java`
  - `backend/dms-core/src/main/java/com/oak/dms/monitoring/PrometheusClient.java`
  - `backend/dms-core/src/main/java/com/oak/dms/security/SecurityConfig.java`
- **Implementation recommendations:**
  1. Restrict monitoring/logs/alerts to hasRole(PLATFORM_ADMIN) (platform realm role) or add a mandatory tenant_id label filter to every Loki/Prometheus query.
  2. Redact e-mail addresses and tokens in returned log lines.
  3. Remove shad.* from tenant role templates.
- **Dependencies:** QA-017 pattern (platform admins have no tenant context) - the monitoring endpoints must work without tenant context.
- **Acceptance criteria:**
  - Tenant admin gets 403 on every /monitoring/* endpoint; platform admin gets 200.
  - Log lines never contain another tenant's identifiers.
- **Regression tests:** PLT-4 (both tenants), P19b shad.view-system-logs gate test updated to expect 403 for tenant roles, UI-P-5 for platform admin.

### QA-001 - Legal hold can be placed/lifted without document access; existence oracle

- **Severity / priority:** Medium-High / P1 (Security / authorization)
- **QA status:** Confirmed live (re-confirmed in Run 7 with a single-permission role)
- **Evidence:** LH-2/LH-3/LH-7, P19b: a role holding only crm.place-legal-hold gets 200 placing a hold on a document it cannot open (UI refuses the page for every role - UI-RB-*); second hold returns 409 proving existence.
- **Root cause:** LegalHoldService.place/lift look the document up with find() and never call DocumentAccessService.require (DocumentLifecycleService does).
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/checkout/LegalHoldService.java`
  - `backend/dms-core/src/main/java/com/oak/dms/checkout/DocumentCheckoutController.java`
- **Implementation recommendations:**
  1. Call DocumentAccessService.require(document, ...) before place/lift, or introduce an explicit, audited compliance-override permission that bypasses access by design.
  2. Return 404 (not 409/200) for inaccessible documents.
- **Dependencies:** Product decision PD-5 (should records managers hold documents they cannot read?).
- **Acceptance criteria:**
  - User without access: 404 on place and lift; no audit row of success.
  - Records manager with access: 200.
  - If override permission is introduced: audited with reason.
- **Regression tests:** LH-2, LH-3, LH-7, P19b crm.place-legal-hold, UI-D-6/D-8 regression.

### QA-018 - Permanent user delete removes the Keycloak account first and then fails on foreign keys, leaving orphaned application users

- **Severity / priority:** Medium-High / P1 (Data integrity / availability)
- **QA status:** Root cause confirmed in Run 8 from core logs and the schema
- **Evidence:** Core log 11:13:58, 11:14:21, 11:14:43 UTC: "Permanently deleted user ..." immediately followed by "Data integrity violation ... still referenced from table notifications" for the three qa.ap2.* users; Keycloak DB has none of them; application DB still lists them active; GET /users/{id}/platform-roles -> 502 "keycloak status=404" and the Users/Roles admin pages issue failing calls. 108 foreign-key columns to users(user_id) (foreign-key constraints) have ON DELETE NO ACTION (query in qa-evidence), so any user who ever created, owned or received anything cannot be hard-deleted.
- **Root cause:** UserServiceImpl.purgeUser calls userRepository.delete(user) (flushed at commit) and then keycloakUserService.deleteUser(keycloakId) inside the same @Transactional method; the DB failure happens at commit, after the irreversible Keycloak call. The V13 comment assumes ON DELETE SET NULL/CASCADE on every FK, but later migrations (V103 notifications and ~100 other columns) were created with the default NO ACTION.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/user/UserServiceImpl.java (purgeUser ~470-513)`
  - `backend/dms-core/src/main/java/com/oak/dms/security/keycloak/KeycloakUserService.java`
  - `backend/dms-core/src/main/resources/db/migration/ (new migration for FK rules; V13 and V103 as references)`
  - `backend/dms-core/src/main/java/com/oak/dms/user/UserController.java (platform-roles)`
- **Implementation recommendations:**
  1. Order the work: deleteAndFlush the row (or run all FK-dependent clean-up) first, then call Keycloak in a TransactionSynchronization.afterCommit, with a compensating retry/outbox if Keycloak fails.
  2. Decide per FK column: audit/created_by/updated_by -> ON DELETE SET NULL; owned content -> blocked with a clear 409 listing what must be transferred; personal data (notifications, preferences, saved searches) -> CASCADE. Add a migration + a test that lists every FK to users and asserts it has an explicit rule.
  3. Make purge return a precise 409 ("transfer ownership first") instead of a raw integrity error.
  4. Reconcile existing orphans (users whose Keycloak id returns 404): report and offer repair; make list endpoints tolerate a Keycloak 404 per user (no 502).
- **Dependencies:** Product decision PD-9 (erasure vs retention of authored content). Data cleanup of 3 QA users is QA-owned.
- **Acceptance criteria:**
  - Purge of a user with notifications/documents either succeeds fully (DB and Keycloak) or fails with 409 and leaves BOTH systems unchanged.
  - No user row exists whose Keycloak id returns 404 after any purge test.
  - Users and Roles admin pages produce zero 5xx responses.
- **Regression tests:** P-offboard / purge tests, new IT: purge user with a notification, with an owned document, with nothing; schema test over pg_constraint; UI-RT-admin-users and UI-RT-admin-roles (must pass), reconciliation query.

### QA-012 - Login rate limiter trusts the client X-Forwarded-For header

- **Severity / priority:** Medium / P2 (Security)
- **QA status:** Confirmed
- **Evidence:** RL-2: three bursts with different spoofed X-Forwarded-For values are all accepted beyond the 20/min limit.
- **Root cause:** LoginAttemptLimiter derives the client key from the first X-Forwarded-For value.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/security/auth/LoginAttemptLimiter.java`
  - `backend/dms-core/src/main/java/com/oak/dms/audit/filter/AuditRequestContextFilter.java`
  - `application.yml (server.forward-headers-strategy / trusted proxies)`
- **Implementation recommendations:**
  1. Use the container-resolved remote address behind a configured trusted-proxy list (ForwardedHeaderFilter / RemoteIpValve) and ignore the header otherwise.
  2. Add a second limiter keyed by username and a global ceiling.
- **Dependencies:** Deployment knowledge of the proxy chain.
- **Acceptance criteria:**
  - Spoofed headers no longer reset the counter; 21st attempt within a minute gets 429 regardless of header.
  - Per-username limit applies across IPs.
- **Regression tests:** RL-2, AUTH lockout tests, unit test of key resolution with/without trusted proxy.

### QA-019 - 126 of 264 catalogue permission codes are not enforced anywhere (catalogue vs enforcement gap)

- **Severity / priority:** Low / P3 (Design / authorization consistency)
- **QA status:** Re-assessed in Run 8: no missing security control found
- **Evidence:** Full inventory qa-evidence/coverage/permission_inventory.csv: 264 catalogue codes = 138 enforced + 126 not enforced (11 deprecated, 35 redundant/not honoured, 80 reserved - feature not implemented). All 80 endpoints without @PreAuthorize were checked against anonymous/no-permission results: public-by-design, self-scoped, internal-token or service-level gated.
- **Root cause:** The catalogue mirrors the full planned product ("DMS_Permission_Modules_and_Actions"); codes are meant to be added to code only when the check exists (permission-codes.ts header comment), but the role editor shows all 264.
- **Affected files:**
  - `backend/dms-core/src/main/resources/db/migration/ (catalogue seeds V7/V10/V15)`
  - `frontend/components/roles/data.ts`
  - `frontend/lib/auth/permission-codes.ts`
  - `backend/dms-core/src/main/java/com/oak/dms/security/rbac/catalog/PermissionCodes.java`
- **Implementation recommendations:**
  1. Flag the 80 reserved and 35 redundant codes in the catalogue (new column `enforced`/`status`), hide them in the role editor or label them "not enforced yet".
  2. For the 35 redundant codes choose: delete, alias into the real guard, or make the real guard accept either code (preferred for vmsbdi.* and asm.view-audit-log.*).
  3. Add a CI test that every non-reserved catalogue code is referenced by an enforcement point.
- **Dependencies:** Product decision PD-2.
- **Acceptance criteria:**
  - Role editor never offers a code that has no effect without saying so.
  - CI test fails when a new code is seeded without an enforcement reference.
- **Regression tests:** perm_final.py inventory re-run (enforced count), P19b harness for any code whose guard changes.

### QA-021 - Frontend gates admin screens on deprecated legacy permission codes the backend no longer checks

- **Severity / priority:** Low-Medium / P3 (Authorization consistency (frontend/backend))
- **QA status:** Code-verified (static analysis), not reproduced in the UI
- **Evidence:** frontend/app/admin/permissions/page.tsx:43-44, 210-211, permissions/[permissionId]/page.tsx:56, roles/matrix/page.tsx:48, nav-config.ts:241 use LEGACY_ROLE_VIEW/MANAGE (role.view/role.manage); users/[userId]/mfa and sessions pages and user-delete-dialog use user.manage; access-summary.tsx uses otua.manage-users.activate-deactivate. Classification: the five codes the frontend uses (role.view, role.manage, user.view, user.manage, otua.manage-users.activate-deactivate) are DEPRECATED_LEGACY (not enforced by any backend check); the codes the backend actually ENFORCES for the same screens are asm.roles.view-role / asm.roles.assign-permissions (PermissionController, RoleController) and otua.manage-users.* (UserController); none of the five is REDUNDANT or RESERVED. Of the 126 unenforced catalogue codes, 11 are deprecated (these five + otua.manage-users.bulk-import + five fie.* codes), 35 redundant, 80 reserved (see QA-019); 138 are actively enforced.
- **Root cause:** Frontend was not migrated with the backend granular-permission sweep; roles created after V15 with only granular codes lack the legacy codes.
- **Affected files:**
  - `frontend/lib/auth/permission-codes.ts`
  - `frontend/app/admin/permissions/page.tsx`
  - `frontend/app/admin/permissions/[permissionId]/page.tsx`
  - `frontend/app/admin/roles/matrix/page.tsx`
  - `frontend/components/dashboard/nav-config.ts`
  - `frontend/components/users/*`
  - `frontend/components/permissions/types.ts`
- **Implementation recommendations:**
  1. Replace each legacy code with the granular code the matching backend endpoint requires (asm.roles.view-role / assign-permissions, otua.manage-users.*).
  2. Delete the LEGACY_* constants once unused.
- **Dependencies:** QA-019 decision on the catalogue.
- **Acceptance criteria:**
  - A user holding only the granular codes sees exactly the controls the backend will accept; no control is shown that returns 403 and none is hidden that would succeed.
- **Regression tests:** UI role-matrix suite (ui4) extended with a granular-only role; unit tests in frontend/lib/auth.

### QA-020 - Over-long filename upload is accepted (202) and then retried forever

- **Severity / priority:** Low-Medium / P3 (Reliability)
- **QA status:** Confirmed (7 permanent pending rows)
- **Evidence:** 7 scan_results rows pending for 7+ hours, attempt_count 0, lease renewed; core log: PSQLException value too long for type character varying(255) at IngestionProcessor.process ~191 (audit_events.resource_name varchar(255)).
- **Root cause:** No filename length validation; promotion writes the filename into the audit event and fails; the failure is not classified as terminal and the attempt counter is not incremented.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/scanning/service/impl/IngestionProcessor.java`
  - `backend/dms-core/src/main/java/com/oak/dms/scanning/service/impl/IngestionGateImpl.java`
  - `backend/dms-core/src/main/java/com/oak/dms/audit/entity/AuditEvent.java`
  - `backend/dms-core/src/main/resources/db/migration/V23__create_audit_events.sql`
- **Implementation recommendations:**
  1. Reject filenames longer than 255 characters (or sanitise/truncate) at the API with 400.
  2. Truncate resource_name when writing audit events.
  3. Increment attempt_count on every failure and move to `failed` with failure_reason after N attempts for non-retryable exceptions (DataException).
- **Dependencies:** None.
- **Acceptance criteria:**
  - A 300-character filename returns 400 or is stored truncated; no row stays pending beyond the retry budget; failed rows show a reason.
- **Regression tests:** UPL-7, UPL-10 (QA-013), new IT for terminal failure; query scan_results where status=pending and age>1h must be empty.

### QA-017 - Permission-catalogue write endpoints are unreachable by every role

- **Severity / priority:** Low-Medium / P3 (Functional / design)
- **QA status:** Confirmed
- **Evidence:** P11-1a: platform admin gets 401 TENANT_CONTEXT_MISSING on POST /permission-modules; tenant admin gets 403 (9 operations).
- **Root cause:** Endpoints are hasRole(PLATFORM_ADMIN) (SecurityConfig 175-183 and @PreAuthorize) but the service/handlers need a tenant context a platform admin does not have; GlobalExceptionHandler maps it to 401 TENANT_CONTEXT_MISSING (the same pattern PlatformOverviewController had to avoid).
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/security/rbac/controller/PermissionController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/security/rbac/controller/PermissionModuleController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/security/rbac/controller/PermissionActionController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/security/SecurityConfig.java`
  - `backend/dms-core/src/main/java/com/oak/dms/common/exception/GlobalExceptionHandler.java`
- **Implementation recommendations:**
  1. Make the catalogue services tenant-agnostic for platform admins (like PlatformOverviewController) or drop the endpoints and manage the catalogue only through migrations.
- **Dependencies:** QA-019 decision (catalogue ownership).
- **Acceptance criteria:**
  - Platform admin can create/update/delete a module/action/permission (200/201/204); tenant admin 403; both audited.
- **Regression tests:** P11-1, P11-1a; 9 blocked operations move to PASS.

### QA-004 - Access token remains valid up to 30 minutes after logout

- **Severity / priority:** Low-Medium / P3 (Security)
- **QA status:** Confirmed
- **Evidence:** AUTH-12/QA004-5: replaying the access cookie after logout returns 200 until expiry; refresh token IS revoked; deactivation revokes at once.
- **Root cause:** Stateless JWT validation; no session-state/jti check on normal requests.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/security/auth/AuthController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/security/auth/AuthService.java`
  - `Keycloak realm access-token lifespan`
- **Implementation recommendations:**
  1. Reuse the deactivation revocation check for logout (denylist on sid/jti) or shorten the access-token lifespan to 5 minutes.
- **Dependencies:** Keycloak realm settings.
- **Acceptance criteria:**
  - After logout the same access token returns 401 within seconds.
- **Regression tests:** AUTH-12, QA004-*.

### QA-009 - /users/email-availability reveals account existence across tenants and is unthrottled

- **Severity / priority:** Low-Medium / P3 (Security / enumeration)
- **QA status:** Confirmed
- **Evidence:** QA009-6: 40 rapid calls all 200; response differs for existing vs new addresses.
- **Root cause:** Global lookup without tenant scoping or throttling.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/user/UserController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/user/UserServiceImpl.java`
- **Implementation recommendations:**
  1. Scope the lookup to the caller tenant, add per-user rate limit, return a uniform response where possible.
- **Dependencies:** None.
- **Acceptance criteria:**
  - Cross-tenant addresses are reported as available/unknown; 429 after the limit.
- **Regression tests:** QA009-*.

### QA-011 - Missing required header / multipart part returns 500 instead of 400/401

- **Severity / priority:** Low / P3 (Robustness)
- **QA status:** Root cause confirmed from the core log in Run 7
- **Evidence:** GP-11/12 (portal /me, /items without X-Guest-Token), BI-17 and /bulk-imports*: MissingRequestHeaderException / MissingServletRequestPartException logged as "Unhandled exception" -> 500.
- **Root cause:** GlobalExceptionHandler has no handlers for these exceptions.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/common/exception/GlobalExceptionHandler.java`
- **Implementation recommendations:**
  1. Add @ExceptionHandler for MissingRequestHeaderException (401 for auth headers, otherwise 400), MissingServletRequestPartException, MultipartException (400).
- **Dependencies:** None.
- **Acceptance criteria:**
  - All five 5xx operations return 4xx; no "Unhandled exception" log for client mistakes.
- **Regression tests:** GP-11, GP-12, BI-17, IMP-B1..B3, P-FN-U.

### QA-003 - POST /bulk-imports returns 500 on malformed input

- **Severity / priority:** Low / P3 (Robustness)
- **QA status:** Confirmed (subsumed by QA-011)
- **Evidence:** IMP-B1..B3 500 for bare csv / malformed zip / viewer.
- **Root cause:** Unhandled exceptions as QA-011; authorization after parsing for viewers.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/importexport/BulkImportController.java`
  - `backend/dms-core/src/main/java/com/oak/dms/common/exception/GlobalExceptionHandler.java`
- **Implementation recommendations:**
  1. Fix with QA-011; authorise before parsing the multipart body.
- **Dependencies:** QA-011.
- **Acceptance criteria:**
  - 400 for bad input, 403 for viewer without parsing.
- **Regression tests:** IMP-B1..B3.

### QA-008 - Actuator health/info/prometheus, OpenAPI and Swagger UI are anonymous on the application port

- **Severity / priority:** Low / P3 (Configuration / exposure)
- **QA status:** Confirmed; severity depends on deployment (code comment says production binds 127.0.0.1 and nginx does not proxy /actuator)
- **Evidence:** Anonymous 200 on /actuator/health, /actuator/info, /actuator/prometheus, /v3/api-docs, /swagger-ui.
- **Root cause:** PUBLIC_ENDPOINTS in SecurityConfig.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/security/SecurityConfig.java`
  - `application.yml (management.*)`
- **Implementation recommendations:**
  1. Move actuator to a management port bound to the internal network; disable swagger/api-docs in production profile.
- **Dependencies:** Deployment/ingress.
- **Acceptance criteria:**
  - Anonymous request through the public ingress returns 401/404 for all of them.
- **Regression tests:** QA-008 probe.

### QA-015 - Storage outage leaves uploads 202 pending with no user-visible error or alert

- **Severity / priority:** Low / P3 (Operability)
- **QA status:** Confirmed (data is retried and recovered)
- **Evidence:** 28 incident uploads auto-promoted after the fix; failure_reason only in scan_results; misleading mark/reset log text.
- **Root cause:** Retry/backoff in IngestionProcessor without surfacing state.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/scanning/service/impl/IngestionProcessor.java`
  - `backend/dms-core/src/main/java/com/oak/dms/monitoring/AlertsService.java`
- **Implementation recommendations:**
  1. Expose failure_reason and next_attempt_at in the upload status API/UI; raise a monitoring alert when pending age exceeds a threshold.
- **Dependencies:** QA-016.
- **Acceptance criteria:**
  - An unreachable location is visible to the uploader and to admins within one retry interval.
- **Regression tests:** SL3 outage scenario in a disposable tenant.

### QA-013 - NUL byte in upload filename -> 500; over-long/unknown type -> generic 409

- **Severity / priority:** Low / P4 (Robustness)
- **QA status:** Confirmed (MultipartException)
- **Evidence:** POST /documents with a NUL in the filename: MultipartException: Failed to parse multipart servlet request -> 500; UPL-7/UPL-10 generic 409.
- **Root cause:** Same missing handlers; filename not sanitised; DB constraint errors mapped to generic 409.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/common/exception/GlobalExceptionHandler.java`
  - `backend/dms-core/src/main/java/com/oak/dms/document/DocumentController.java`
- **Implementation recommendations:**
  1. Map MultipartException to 400, strip control characters, return 400 with field errors for length/FK problems.
- **Dependencies:** QA-011.
- **Acceptance criteria:**
  - 400 with a clear message for each.
- **Regression tests:** UPL-7, UPL-10, FN-U.

### QA-005/006/007 - Generic 409 for invalid input, unhelpful 400 for missing primitive booleans, validation before authorization

- **Severity / priority:** Low / P4 (API quality)
- **QA status:** Confirmed
- **Evidence:** API-1, DTY-1, SL3-7, P-DT2, 18 SWP sweep results (validation ran before authorization; PUT /pins/limit with {limit} -> generic 400).
- **Root cause:** Records with primitive booleans fail on null; @Valid resolves before @PreAuthorize; constraint violations map to 409.
- **Affected files:**
  - `backend/dms-core/src/main/java/com/oak/dms/common/exception/GlobalExceptionHandler.java`
  - `request DTO records`
- **Implementation recommendations:**
  1. Use Boolean wrappers with defaults, return field-level 400s, put method security before body binding (or use a custom argument resolver ordering), map DB length errors to 400.
- **Dependencies:** None.
- **Acceptance criteria:**
  - Unauthorised callers get 403 irrespective of body validity.
- **Regression tests:** SWP sweep, API-1, DTY-1, P-DT2.

### QA-010 - Frontend calls the watermark API on every page while the module is disabled (404)

- **Severity / priority:** Low / P4 (Frontend)
- **QA status:** Confirmed (UI-1)
- **Evidence:** GET /api/v1/watermark-templates 404 on every page; WatermarkTemplateController is @ConditionalOnProperty.
- **Root cause:** use-watermark-availability probes unconditionally.
- **Affected files:**
  - `frontend/lib/watermarks/use-watermark-availability.ts`
  - `frontend/lib/watermarks/api.ts`
- **Implementation recommendations:**
  1. Expose module availability in a config endpoint and skip the call when disabled; cache the answer.
- **Dependencies:** None.
- **Acceptance criteria:**
  - No watermark request when the module is off.
- **Regression tests:** UI-1.

## 4. Product decisions and operational work

### 4.1 Decisions required before implementation

| ID | Decision | Blocks |
|---|---|---|
| PD-1 | Tenant-admin bypass: many operations use @authz.isTenantAdmin() instead of permission codes (scanner admin, sharing settings, storage). Decide whether fine-grained codes must apply to tenant admins. | QA-019 |
| PD-2 | Fate of the 126 unenforced catalogue codes (remove, mark reserved, or implement) and whether the role editor may show reserved codes. | QA-019 |
| PD-3 | Mandatory signature on every workflow stage (V118): keep and remove the dead /approve path, or restore optional signing. | OBS-1 |
| PD-4 | Single-administrator override-release of quarantined files and HTTP 200 for refused releases. | OBS-2 |
| PD-5 | May a records manager place/lift legal holds on documents they cannot read? | QA-001 |
| PD-6 | Access-token lifetime vs revocation model (stateless JWT). | QA-004 |
| PD-7 | Who may create/activate storage locations (tenant admin vs platform admin) and whether tenants may bring their own storage at all. | QA-016 |
| PD-8 | Tenant deletion semantics (soft vs hard) and document-type deletion. | OBS-5 |
| PD-9 | User erasure vs retention of authored content (which FKs cascade, set null, or block). | QA-018 |

Recommended defaults if no decision is made: PD-1 apply fine-grained codes to tenant admins only where a code exists; PD-2 mark the 80 reserved codes as reserved and hide them; PD-3 remove plain `/approve`; PD-4 require a second approver for override-release; PD-5 require document access (QA-001 fix); PD-6 5-minute access tokens with refresh; PD-7 platform-admin-only storage locations; PD-9 `SET NULL` for authorship columns, `CASCADE` for personal data, block with 409 for owned documents.

### 4.2 Observations and operational items

| ID | Item | Action |
|---|---|---|
| OBS-1 | Plain POST /workflow/tasks/{id}/approve can never succeed by design: since V118 every stage requires a signature (WorkflowTemplateServiceImpl#applyStage forces requiresSignature=true, caller value ignored). Dead API surface and a misleading template property. | Decide PD-3; then remove the endpoint/property or restore optional signing; update OpenAPI. |
| OBS-2 | Quarantine override-release by one administrator force-releases an infected file (audited) and a refused release returns HTTP 200 {outcome:refused}. | Decide PD-4; return 409/422 for a refused release instead of 200; require two-person override if policy demands. |
| OBS-3 | Outbox event user.created has no RabbitMQ binding (NO_ROUTE) and retries until the 24 h window ends; bulk-import DLQ holds 2 old messages. | Add the `user.created` binding/consumer (or stop publishing); drain the 2 DLQ messages; alert on outbox age > 1 h. |
| OBS-4 | Create-user takes ~7.5 s; scanner job cancel returns 200 but the job stays claimed; OCR worker does not reconnect after a broker restart (needed a manual restart after the incident). | Profile create-user (7.5 s); make scanner cancel terminal; add AMQP auto-reconnect/health check to the OCR worker (`ocr-worker`). |
| OBS-5 | Tenant "delete" leaves the organisation as deactivated (3 of 6 organisations in the platform overview are QA tenants); document types cannot be deleted (DELETE returns 405). | Decide PD-8; add document-type deletion or document why not. |
| OBS-6 | Keycloak runs with the dev profile in this stack ("Profile dev activated") and the core monitoring cannot reach Prometheus from inside the container (monitoring reports reachable:false). | Run Keycloak with `start` (not `start-dev`) and a production hostname/TLS; fix Prometheus reachability from the core container (`monitoring.*` properties). |
| OBS-7 | Retention version trimming runs only in the hourly RetentionJob; POST /retention/run does not trim versions (documented behaviour, affects testability). | Document that trimming runs only in RetentionJob, or make `/retention/run` trim versions. |

### 4.3 Infrastructure (outside the codebase)

- FIRST: replace/repair the USB-attached disk that holds the dev VHDX (EXT4 journal abort ~15:40 UTC and a second I/O failure ~16:44 UTC on 2026-12-10); copy the VHDX read-only before restarting the stack; move Postgres/SeaweedFS data to healthy internal storage; schedule pg_dump + SeaweedFS snapshots with a restore test.
- Keep a verified key-store backup before any encryption test (unblocks group B2).
- Provide a mail sink (Mailpit) in the QA compose stack (unblocks B4/B5) and a Keycloak admin credential for QA (unblocks B7).
- Add the Collabora profile to the QA stack (unblocks B3).

## 5. Consolidated regression suite (run after every P1/P2 fix; full run before release)

| Area | Cases / scripts |
|---|---|
| Storage | SL3-* matrix (10 rejected payloads create zero rows), upload matrix `t_up.py` (49 cases), OCR `t_ocr.py`, outage scenario in a disposable tenant |
| Authorization | LH-2/3/7, PLT-4 (both tenants), P19b/P19c single-permission harness for every code whose guard changed, `perm_final.py` enforced count must not drop, UI role matrix ui4 (add a granular-only role) |
| Identity | purge tests (user with notification / document / nothing), reconciliation query (no application user without a Keycloak account), `pg_constraint` test over FKs to `users`, UI-RT-admin-users/roles = 0 5xx |
| Robustness | GP-11/12, BI-17, IMP-B1..B3, FN-U, UPL-7/10, SWP sweep, API-1, DTY-1 |
| Sessions | RL-2, AUTH-12/QA004-*, QA009-* |
| Workflow / retention / sharing | WF*, P17*, P18, retention restore (section 9 of the report), SHR-* |
| UI | Playwright suites ui1-ui8 (135 cases) |
| Blocked groups | B1-B9 once their prerequisites exist (report section 10) |
| Integrity | SHA-256 re-hash of all current versions; compare with `file_hash` |

## 6. Release gates

- Gate 1 (security): QA-016, QA-002, QA-001, QA-018 closed with acceptance criteria met; QA-012 closed.
- Gate 2 (stability): QA-011/013/003/020 closed (no 5xx for client mistakes, no stuck pending uploads); storage failure visible to users (QA-015).
- Gate 3 (consistency): QA-019/QA-021/QA-017 resolved or formally accepted by PD-2.
- Gate 4 (environment): healthy storage, Keycloak production mode, backups restore-tested.
- Gate 5: full regression suite green on the release build; blocked groups B1-B9 executed or formally waived with their prerequisites documented.

## 7. Suggested sequencing

1. Week 1: QA-002, QA-001, QA-012, QA-011/013/003 (small, independent) and the PD-5/PD-7/PD-9 decisions.
2. Week 1-2: QA-016 (validator, probe activation, management API) and QA-018 (purge ordering + FK migration + orphan reconciliation).
3. Week 2: QA-020, QA-015, QA-004, QA-009, QA-008, QA-010.
4. Week 2-3: QA-019/QA-021/QA-017 after PD-2; QA-005/006/007 cleanup.
5. Then run section 5 in full, unblock and run B1-B9, and re-issue the QA report.

