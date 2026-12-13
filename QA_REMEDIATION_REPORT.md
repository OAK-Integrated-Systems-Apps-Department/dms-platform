# QA Remediation Report (living document)

Authorization: user-approved remediation of confirmed QA findings (see `MANUAL_QA_REPORT.md`, `QA_REMEDIATION_PLAN.md`).
Constraints: nothing committed or pushed; runtime/integration testing is blocked until the dev stack runs on healthy storage
(USB disk failed twice on 2026-12-10, no restart attempted). Unit tests run with `./mvnw -o test` on the C: drive.
Persistent checklist: `qa-evidence/REMEDIATION_CHECKLIST.md`. Status: Pending, In Progress, Implemented (code + unit tests), Verified (runtime evidence), Blocked, Failed.
**Nothing is "Verified" yet**: no runtime evidence exists until the stack is restored.

| ID | Severity | Status | Unit tests |
|---|---|---|---|
| QA-002 | High | Implemented | MonitoringAuthorizationTest |
| QA-001 | Medium-High | Implemented | LegalHoldServiceAccessTest |
| QA-012 | Medium | Implemented | ClientIpTest |
| QA-016 | High | Implemented | StorageLocationValidatorTest, StorageLocationProbeTest |
| QA-018 | Medium-High | Implemented | UserServiceImplPurgeTest |
| QA-020 | Low-Medium | Implemented | UploadFilenameValidationTest, AuditResourceNameTruncationTest |
| QA-011 / QA-003 / QA-013 (handlers) | Low | Implemented | GlobalExceptionHandlerClientErrorTest |
| QA-009 | Low-Medium | Implemented | EmailAvailabilityThrottleTest |
| QA-008 | Low | Implemented (springdoc off in prod; actuator unchanged, see notes) | config only |
| QA-019 | Low | Implemented | PermissionEnforcementCatalogTest |
| QA-021 | Low-Medium | Implemented (frontend; type-check clean except pre-existing .next errors) | none (no frontend test runner executed) |
| QA-017 | Low-Medium | Implemented | PermissionCatalogPlatformAdminTest |
| OBS-3 (outbox user.created) | Operational | Implemented | RabbitMqConfigUserEventsTest |
| OBS-4 (OCR worker reconnect) | Operational | Implemented (create-user latency, scanner cancel not addressed) | ocr-worker tests/test_supervisor.py |
| QA-015 | Low | Implemented (message/flag; no alert rule) | IngestionTicketMapperStalledTest |
| QA-004 | Low-Medium | Implemented (per-instance denylist) | RevokedSessionFilterTest |
| QA-005/006/007 | Low | Partially implemented (409->400 for bad values; named field on bad body); validation-before-authorization not changed | GlobalExceptionHandlerClientErrorTest |
| QA-010 | Low | Implemented | none (tsc only) |
| others | | Pending | |

## QA-002 - cross-tenant monitoring (High) - Implemented
- Root cause: monitoring/logs endpoints gated by `shad.*` permissions that TENANT_ADMIN holds implicitly; data (Prometheus/Loki) is installation-wide.
- Change: `MonitoringController` - every endpoint `@PreAuthorize("hasRole('PLATFORM_ADMIN')")`. Frontend `use-monitoring-access.ts` and nav entry made platform-only so the UI matches.
- Files: `monitoring/MonitoringController.java`, `frontend/lib/auth/use-monitoring-access.ts`, `frontend/components/dashboard/nav-config.ts`; test `monitoring/MonitoringAuthorizationTest.java`.
- Migrations: none. Backward compat: roles holding `shad.*` keep the codes (now inert here; see QA-019). Tenant admins lose access by design.
- Security: closes cross-tenant log/metric disclosure. Residual: log-line redaction not added (platform admin only now).
- Remaining: runtime check that tenant admin gets 403 on all 7 endpoints, platform admin 200; Next.js panel proxy route `app/monitoring/panels` relies on `/panel-auth` (now platform-only).

## QA-001 - legal hold without document access (Medium-High) - Implemented
- Root cause: `LegalHoldService` looked documents up by tenant only; the permission says what, not which documents.
- Change: `find()` now calls `documentAccessService.require(forCaller(), document, view)` -> 404 when the caller cannot see the document (removes the existence oracle). Product default for PD-5 applied (view access required; edit not required) - **needs approval**.
- Files: `checkout/LegalHoldService.java`; test `checkout/LegalHoldServiceAccessTest.java`.
- Remaining: runtime test LH-2/3/7 with records manager without folder access.

## QA-012 - login rate limit bypass (Medium) - Implemented
- Root cause: limiter keyed on the leftmost (client-controlled) `X-Forwarded-For` entry.
- Change: new `security/auth/ClientIp` takes the entry `dms.security.trusted-proxy-hops` (default 1, env `TRUSTED_PROXY_HOPS`) from the right; 0 ignores the header. Used by `LoginAttemptLimiter`, `AuditRequestContextFilter`, `PasswordResetService`. `WatermarkRateLimiter` unchanged (its own documented bounded-risk design; follow-up to unify).
- Files: `ClientIp.java`, `LoginAttemptLimiter.java`, `AuditRequestContextFilter.java`, `PasswordResetService.java`, `application.yml`; test `ClientIpTest`.
- Deployment note: set hops to the real number of proxies; with no proxy set 0.

## QA-016 - unsafe storage locations (High) - Implemented
- Change so far: `StorageLocationValidator` (wired in `StorageLocationServiceImpl.createLocation`): https-only, resolved addresses must be public (blocks loopback/link-local/RFC1918/ULA/CGNAT), no URL credentials, mandatory bucket, `credentialRef` `[a-z0-9._-]` without `..`, `..` in basePath refused, FILE_SYSTEM confined to `dms.storage.filesystem-root` (disabled when blank). New 422 `InvalidStorageLocationException`. Properties `dms.storage.allow-insecure-endpoints`, `dms.storage.filesystem-root`.
- **Dev impact:** local stacks registering `http://` SeaweedFS via the API must set `STORAGE_ALLOW_INSECURE_ENDPOINTS=true`. The platform default location (bootstrap) is unaffected.
- Also: `createLocation` probes (write, exists, delete) before saving; failure -> 422 STORAGE_LOCATION_UNREACHABLE and nothing is persisted (`StorageLocationProbeTest`). Resolver unchanged (a saved location is known-good at save time). Pending: runtime verification; update/deactivate API is not added (PD-7 decision).

## QA-018 - purge deleted Keycloak first, then failed on FKs (Medium-High) - Implemented
- Root cause: `purgeUser` deleted in Keycloak before the DB delete was flushed; 108 FKs to `users` are NO ACTION so the commit-time delete failed, leaving orphan application users.
- Change: `UserServiceImpl.purgeUser` flushes the DB delete first; `DataIntegrityViolationException` -> 409 `InvalidUserStateException` ("deactivate instead"); Keycloak delete only after the flush succeeds (a Keycloak failure rolls the DB delete back). **No cascade, no migration** - ownership, authorship, audit, notifications and workflow history are preserved by design.
- Consequence/decision (PD-9, needs approval): a user who owns, authored or received anything cannot be purged; deactivation is the supported path. If purge-with-anonymisation is wanted, a later migration should make authorship columns `SET NULL` and add a user anonymisation step.
- Existing orphans (3 QA users) left untouched; reconcile with a manual Keycloak re-create or DB soft-delete after approval.
- Test: `UserServiceImplPurgeTest` (refusal leaves Keycloak untouched; success orders DB delete -> flush -> Keycloak).

## QA-020 - over-long filename retried forever (Low-Medium) - Implemented
- Change: `IngestionGateImpl.requireUsableFilename` (>255 chars or control characters -> 400 `INVALID_FILENAME`); `AuditEventBuilder.resourceName` truncates to 255; `IngestionProcessor` treats `DataIntegrityViolationException` as terminal (`failed` with reason, staging purged) instead of retrying. Tests as listed.
- Remaining: IT for terminal failure; also QA-015 visibility (below).

## QA-011 / QA-003 / QA-013 - 5xx for client mistakes (Low) - Implemented (handlers)
- Change: `GlobalExceptionHandler` now maps `MissingRequestHeaderException` (401 for `X-Guest-Token`, else 400), `MissingServletRequestPartException` and `MultipartException` (400). Covers `/public/portal/*` without token, bulk-import missing part, NUL-byte filename multipart parse failure. `MaxUploadSizeExceededException` keeps its own handler. Test: `GlobalExceptionHandlerClientErrorTest`.
- Remaining runtime check: bulk-import malformed mapping JSON path (QA-003) - confirm no other exception type produces 500.

## QA-009 - e-mail availability oracle (Low-Medium) - Implemented
- Change: `EmailAvailabilityThrottle` (30 lookups/min per caller, 429 `AUTH_RATE_LIMITED`) applied in `UserController.emailAvailability`. The lookup stays realm-wide on purpose (create/edit collide realm-wide); scoping it to the tenant would make the form lie. Product note: creating a user also reveals a clash, so the throttle - not scoping - is the control. Test `EmailAvailabilityThrottleTest`.

## QA-008 - anonymous Swagger/OpenAPI/actuator (Low) - Implemented (partial by design)
- Change: `springdoc.*.enabled=${SPRINGDOC_ENABLED:true}`; `infra/production/docker-compose.yml` sets `SPRINGDOC_ENABLED=false`. Production nginx already does not proxy `/actuator` or `/swagger-ui`. `/actuator/health|info|prometheus` stay public on the internal port because Prometheus and the container HEALTHCHECK scrape without credentials - **needs a decision** (scrape token) if the app port is ever exposed. Not runtime-verified.

## QA-019 - 126 ineffective permission codes in the role editor (Low) - Implemented
- Change: `PermissionEnforcement` (126 codes: 11 deprecated, 35 redundant, 80 reserved, from the QA inventory); `PermissionResponse.enforcement` (mapper); frontend store/type + role editor labels ("(not enforced yet)", "(not honoured - enforced by another permission)", "(deprecated)"). **Nothing deleted, hidden or ignored** - existing roles unchanged. Test `PermissionEnforcementCatalogTest` (counts + no `hasPermission/hasAnyPermission` guard on a labelled code).
- Not done: aliasing the 35 redundant codes into the real guards (product decision PD-2), DB column for status.

## QA-021 - frontend gates on deprecated codes (Low-Medium) - Implemented
- Change: Permission catalogue pages, nav entry and `usePermissionCatalog` gate on `asm.manage-roles-permissions.view-role` / `...assign-permissions` (exactly what `PermissionController` checks) instead of `role.view/role.manage`; `LEGACY_ROLE_*` kept but documented deprecated. Other legacy references found were comments only.
- Verification: `tsc --noEmit` shows only pre-existing generated `.next` route-type errors. No Playwright run (stack down).

## QA-017 - catalogue write APIs unreachable (Low-Medium) - Implemented
- Root cause: services called `TenantContext.getUserId()/getTenantId()`, which throw for a platform admin (no tenant, no users row) -> 401 TENANT_CONTEXT_MISSING; controllers already `hasRole('PLATFORM_ADMIN')`.
- Change: `TenantContext.getUserIdOrNull()`; module/action/permission services use null-safe ids (`created_by` is nullable); `PermissionServiceImpl.createPermission` with no tenant creates a shared permission; platform admin may update/delete shared permissions (tenants still cannot; delete still refused while granted to roles). Test `PermissionCatalogPlatformAdminTest`.
- Remaining: runtime check of the 9 operations (blocked group B1), audit rows with null actor.

## OBS-3 - `user.created` outbox event unroutable (Operational) - Implemented
- Root cause: the relay publishes mandatory; no queue was bound for `user.*`, so each event returned unroutable and was retried until its 24 h window ended.
- Change: `RabbitMqConfig` declares durable `dms-core.q.user-events` bound to `user.#`, bounded (24 h TTL, 10 000 msgs, drop-head) because nothing consumes it yet. New queue name -> no conflict with existing broker state. Test `RabbitMqConfigUserEventsTest`. The 2 old messages in the bulk-import DLQ are untouched (data preservation) - operator decision.
- Remaining runtime check: publish a user and confirm outbox row reaches `published`.

## OBS-4 - OCR worker does not reconnect (Operational) - Implemented
- Root cause: `lifespan` called `consumer.start()` once; a broker outage at that moment left the readiness flag False forever (and the flag was never reset on later loss). aio-pika's robust connection handles mid-life drops, but not a failed first attach.
- Change: new `ocr_worker/supervisor.py` (`supervise`: retry with 2-30 s back-off, rebuild when `is_connected` turns False); consumers expose `name`/`is_connected` and `stop()` is safe on a half-open connection; `main.py` runs one supervisor per consumer and `/readyz` reads live `is_connected` (bulk-import consumer still excluded from readiness). Tests `tests/test_supervisor.py` (2 pass; run outside the repo conftest because sqlalchemy/aio_pika are not installed locally).
- Not addressed: create-user latency (7.5 s), scanner job-cancel staying claimed - tracked as open observations.

## QA-015 - stalled uploads look like normal progress (Low) - Implemented (partial)
- Change: `IngestionTicketMapper` reports a pending upload older than 5 min as delayed (`retrying=true`, message "taking longer than expected ... contact your administrator") instead of "being scanned" forever. Together with QA-016 (a bad location can no longer be saved) and QA-020 (terminal failure) this closes the observed outage mode.
- Not done: Prometheus/`AlertsService` rule for pending age (needs a metric; infra change) - open.

## QA-004 - access token valid after logout (Low-Medium) - Implemented (per-instance)
- Change: `RevokedSessions` + `RevokedSessionFilter` (after bearer auth, before `TenantContextFilter`); `AuthService.logout` records the verified token's `sid` (or `jti`) until the token's own expiry; later requests with it get 401 `SESSION_ENDED`. Other sessions of the same user are unaffected. Test `RevokedSessionFilterTest`.
- Limits: in-memory, so multi-instance deployments need a shared store (Redis) or a shorter Keycloak access-token lifespan (~5 min, realm setting - infra, not changed). Tokens issued without a `sid`/`jti` are not covered.

## QA-005/006/007 - API quality (Low) - Partially implemented
- Change: `GlobalExceptionHandler`: DB value errors (SQLSTATE 22001/22003/22P02) -> 400 instead of generic 409; unreadable body names the offending field (e.g. missing primitive boolean). Unique/FK violations stay 409.
- Not changed: validation running before authorization (inherent in Spring MVC argument binding; only leaks validation messages to authenticated callers) - documented limitation, would need a pre-binding authorization filter.

## QA-010 - watermark probe on every page (Low) - Implemented
- Change: `use-watermark-availability.ts` remembers a 404 ("module off") in sessionStorage for 30 min so full page loads stop probing; enabled/403 answers are never cached beyond the existing query cache.

## Test results (unit level, 2026-12-11)
- `./mvnw -o test` (backend/dms-core): 1521 tests; **all new and existing pure unit tests pass**. 1 failure was mine (`PresetShareUnusedTest` counted `PermissionEnforcement.java` as a user of a reserved code) - test updated to allow the labelling file, re-run green. The remaining 58 errors are environmental: Spring-context and migration tests that need PostgreSQL (`password authentication failed for user "postgres"` / ApplicationContext load) - the dev DB is on the failed USB disk and was deliberately not started. They are **not evidence of regression and not evidence of success**: Spring bean wiring of the new components (`RevokedSessionFilter`, `StorageLocationValidator`, `EmailAvailabilityThrottle`, `LoginAttemptLimiter` constructor, MapStruct `enforcement` mapping) is compile-checked only.
- Frontend: `tsc --noEmit` clean apart from pre-existing generated `.next` route-type errors; no Playwright/vitest run.
- ocr-worker: `tests/test_supervisor.py` 2 passed (outside the repo conftest).

## Status summary (nothing is "Verified" - no runtime evidence yet)
| Status | Items |
|---|---|
| Implemented | QA-002, QA-001, QA-012, QA-016, QA-018, QA-020, QA-011/013/003 (handlers), QA-009, QA-008 (springdoc), QA-019, QA-021, QA-017, OBS-3, OBS-4 (reconnect), QA-015, QA-004, QA-010 |
| Partially implemented | QA-005/006/007 (validation-before-authorization not changed), QA-008 (actuator stays public internally), QA-015 (no alert rule), OBS-4 (create-user latency, scanner-cancel open) |
| Blocked (runtime) | All verification: API/Playwright/permission regression suites and the 25 blocked operations incl. retention restore - dev stack down, disk replacement + VHDX copy needed |
| Not started (decision needed) | OBS-1 (dead /approve), OBS-2 (200 for refused release), OBS-5 (undeletable document type), OBS-6 (Keycloak start-dev, Prometheus reachability), OBS-7 (/retention/run does not trim), PD-1..PD-9 beyond the defaults noted per item |

## Product decisions requiring approval (defaults applied are marked)
- PD-5 (applied: view access required for legal hold), PD-9 (applied: block purge with 409 for referenced users, no cascade), PD-7 (not applied: storage-location management still tenant-admin; validation + probe added), PD-2 (applied minimal: label only, no removal/aliasing), PD-1, PD-3, PD-4, PD-6 (token lifespan), PD-8 (document-type deletion) - untouched.

## Remaining blockers and next steps
1. Replace/repair the USB disk, copy the VHDX read-only, restart the stack on healthy storage.
2. Run on a throwaway DB (`DB_URL`): the 58 context/migration tests, then the API/permission/workflow regression suites (`qa-evidence/scripts`), Playwright ui1-ui8, then the 25 blocked groups; mark each item Verified only with that evidence.
3. Decisions above; set `TRUSTED_PROXY_HOPS`, `STORAGE_FILESYSTEM_ROOT`/`STORAGE_ALLOW_INSECURE_ENDPOINTS` (dev stack registering http SeaweedFS needs the latter) per environment.
4. Orphaned QA users (QA-018 residue) and the 7 stuck pending uploads: handle manually after approval.

## Production readiness assessment
Code-level remediation of every P1/P2 finding exists with unit tests, but **none is runtime-verified**, the environment is unstable, and several decisions remain open. Verdict: **not yet ready for production** - ready for a full regression cycle once healthy infrastructure is available. No file was committed or pushed; all changes are uncommitted in the working tree alongside the pre-existing uncommitted work.
