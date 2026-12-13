# Authorization and access-handling review - CONSOLIDATED REPORT

> **How to read this file.** Part A (below) is the consolidated, current-status report: read it first. Everything after it ("Detailed evidence", sections 1-29) is the **unchanged historical record**, in the order the work was done; where an older section says "unverified", "blocked" or "not deployed", Part A states the current status and wins. Status words are used strictly: **deployed** (running in the containers), **working tree** (uncommitted source, not in any running image), **tested** (an automated test ran green), **verified** (observed in a real browser or against the real server), **simulated**, **blocked**, **unverified**. No credential, token or cookie is recorded anywhere in this file. Nothing was committed, pushed, merged, rebuilt or redeployed by this work.
>
> Consolidated 2026-12-13. Facts below (images, containers, test runs) were re-checked that day unless a row says otherwise.

# PART A - CONSOLIDATED STATUS

## A1. Executive summary

**Decision: NOT production ready.** The authorization model held up in every live test; the open mandatory blockers concern the release process, rollback and storage, and four fixes that are not yet deployed. No authorization bypass is known.

| Question | Answer |
|---|---|
| Overall authorization status | Implemented in the proxy (real HTTP 403), route boundary, sidebar, action controls and the backend (474 endpoint mappings: 402 carry `@PreAuthorize`, the other 72 reviewed one by one and enforced by `ControllerAuthorizationCoverageTest`). **No authorization bypass was found in any live test.** |
| Deployed versions (re-checked 2026-12-13 ~11:24 UTC) | Frontend `local-frontend:latest` = **`59c80bea954b`**; backend `local-dms-core:latest` = **`d092e70dd464`**. Containers `oakdms-frontend` and `oakdms-core` were created 09:45-09:46 UTC, are healthy, 0 restarts: unchanged since the user's `docker compose up -d --build`. |
| Confirmed security results (deployed build) | Cross-tenant isolation both directions (about 40 reads, 27 lists/searches, 10 write attempts incl. mixed own+foreign): 404/403 identical to a random id, no foreign data, both tenants unchanged. Role/permission enforcement for limited, viewer, OCR-only and custom roles. Impersonation identity switches without stale data. Permission revocation and restoration reach an open page (through tab refocus). A real natural token expiry recovered with one shared refresh. Platform admin pages, platform audit and tenant-only API restrictions. |
| Outstanding defects | **F-3, F-4, F-7, F-8 (and its shell-polling extension) are fixed in the working tree only**: not deployed, not verified in production. F-8 is still live on the deployed build. |
| Infrastructure risks | Database VM disk on a USB drive that previously had I/O errors, **no verified offline backup**; swap 3.3 of 4 GB used; **no backend rollback image**; **scanner code and migrations V147-V154 are inside the deployed backend**. |
| Today's automated checks (current working tree) | `tsc` clean, `eslint` clean (whole frontend), **vitest 111 files / 1,377 tests pass**; backend named authorization tests pass (A4). Backend full suite and integration tests were **not** run. |

## A2. Findings register

Severity is for the stated impact. "Resolved" is claimed **only** where the fix is deployed **and** was verified there.

| ID | Title / severity | Root cause | Impact | Affected components | Implemented | Deployed | Automated | Runtime verified | Remaining action |
|---|---|---|---|---|---|---|---|---|---|
| **F-1** | Platform admin pages stuck on "Checking your access…", about 12 request cycles/s. **High** (availability; no data exposed) | `/users/me` answers 401 `TENANT_CONTEXT_MISSING` for a platform admin; the errored query was retried on every mount and reset to "pending", so `RouteAccessBoundary` unmounted and remounted the page in a loop | Organisations and System Monitoring unusable; request amplification | `lib/auth/use-current-user.ts` (`retryOnMount:false`), `lib/api-error.ts` (`isNoTenantContext`), `route-access-boundary.tsx` | Yes | **Yes** (in the 09:46 build; behaviour confirmed) | `route-access-boundary.platform-admin.test.tsx` (red before, green after) and others (A4) | **Verified** on the deployed build: 4 routes settle in under 5 s, `/users/me` once per load, no loop over 100-200 s (section 28). No longer soak, no focus-change run | Re-check in final regression. **Resolved (observed)** |
| **F-2** | Mixed-resource export gave no hint that items were left out. **Low** (no disclosure, misleading UX) | Response carried no requested/exported counts | A user selecting own and not-permitted documents was not told | `ExportJobResponse` (`requestedCount`, `unavailableCount`), `exportOutcomeMessage`, `upload-manager.ts` | Yes | **Yes** | `ExportJobResponseTest` 5, `export-outcome.test.ts` 6 | **Verified** both tenants: API (202, 2/1, `EXPORT_EMPTY` 400 for foreign-only, no foreign id) and UI message plus ZIP contents (section 26.3) | None. **Resolved (observed)** |
| **F-3** | Access Denied page 38-59 px too tall while impersonating. **Low** | `min-height: calc(100dvh - 10rem)` ignores the 45 px impersonation banner | Needless vertical scrollbar | `access-denied-view.tsx`, `impersonation-banner.tsx`, new `shell-banner.ts` | Yes | **No** | 4 + 1 tests (jsdom cannot measure layout) | Defect seen live (927 px in an 889 px viewport); **fix not verified on screen** | Deploy, then measure with impersonation on desktop and the 390x844 frame |
| **F-4** | Every page load by a limited user called `GET /users/{id}/platform-roles` and got 403. **Low** | `useIsTenantAdmin` used the per-user endpoint that needs a users permission | 403 noise in audit and network log; no data | `lib/auth/use-is-tenant-admin.ts` (now `/users/me/platform-roles`) | Yes | **No** | `use-is-tenant-admin.test.tsx` 4 | Defect seen live; **fix not verified** | Deploy; as `qa-limited` confirm no such request; tenant admin still sees Delete user |
| **F-5** | Whole working tree deployed. **Process, High** | The planned frontend-only / authorization-only scope was not followed by the build | Scanner code ships in `dms-core`; the previous backend image `6cef861bc2eb` no longer exists, so **no image rollback** for the backend | deployment, `dms-core` | n/a | n/a (it is the current state) | n/a | Confirmed (startup log, `docker images`) | Tag current images now; decide scanner scope (A8, A10) |
| **F-6** | Database VM disk on USB, no verified offline backup. **High** (data loss) | WSL `D:\WSL\Ubuntu\ext4.vhdx` (63 GB) sits on a USB NVMe that previously produced I/O errors | Loss of all dev data on disk failure; instability under builds | infrastructure | n/a | n/a | n/a | Confirmed; I/O errors 0 at every check (absence of errors, not proof of health) | Offline copy, then move to the internal disk (C: has about 106 GB free); needs your approval |
| **F-7** | Bulk Delete dialog dropped the "N will be skipped" notice when exactly one document was eligible. **Low-Medium** (UX; the backend still protected the others) | Notice text was built only when more than one document was eligible | User confirms `Delete "X"?` without being told the other selected items are left alone | `document-browser.tsx` | Yes | **No** | 2 new tests (14 in the file); **not run red before the fix** | Defect seen live; **fix not verified** | Deploy; repeat the mixed delete with one eligible of three |
| **F-8** | Platform admin session refreshed every ~5 s and the shell polled tenant-only endpoints. **Medium** (operational amplification; no bypass) | (a) a 401 `TENANT_CONTEXT_MISSING` (authenticated, no tenant) was treated as an expired session: refresh plus retry; (b) the shell always polled `/notifications`, `/notifications/unread-count`, `/workflow/tasks/my/count` | 24 refreshes in about 112 s and about 15 requests per 35 s on an idle page; token churn against dms-core and Keycloak | (a) `lib/api-fetch.ts`; (b) `use-notifications.ts`, `use-my-task-count.ts`, `app-sidebar.tsx`, `app-topbar.tsx`, `nav-config.ts`, `types.ts`, new `tenant-only-gate.tsx` on `/inbox`, `/mentions`, `/tasks` | Yes (both parts) | **No** | `api-fetch.refresh` +2 (31 in `lib/api-fetch*`), `tenant-shell-polling` 6 (4 fail without the fix), `tenant-only-gate` 3 | Defect seen live (section 28); **fix not verified** | Deploy; as platform admin confirm 0 requests to those endpoints and 0 `/auth/refresh` over minutes; tenant users keep badges |
| E-1 | Bulk bar offered Move/Delete without per-document eligibility. Medium | The bar checked only the global permission | Buttons shown that the backend would reject | `document-browser.tsx`, `lib/documents/bulk-selection.ts` | Yes | **Yes** | `bulk-selection.test.ts` 10 + component tests | **Verified**: all-eligible, none-eligible, mixed (Move dialog and Delete toast) | None (F-7 is a residual wording defect) |
| E-2 | Role names such as `A_B` and `A B` could duplicate; rename could break assignment. Medium | No canonical name | Duplicate-looking roles | `RoleNames`, `RoleServiceImpl`, `RoleRepository`, `role-name.ts` | Yes | **Yes** | `RoleNamesTest` 4, `RoleNameNormalizationServiceTest` 5, `AuthorizationServiceRoleNamesTest` 4 | **Verified**: create, 3 duplicate spellings (409), rename keeps roleId/assignment/permission. **Legacy underscore role not exercised** | See A6 |
| E-3 | OCR review-queue probe on every page for users without the permission. Low | Probe not gated | A 403 per page load | `use-ocr-availability` | Yes | **Yes** | 5 tests | **Verified** (0 requests as `qa-limited`, 200 as `qa-ocr`) | None |
| E-4 | Permission changes did not reach open pages. Medium | No revalidation | Revoked access stayed on screen | `permission-sync.ts`, `use-permission-sync.ts`, `identity-epoch.ts` | Yes | **Yes** | `permission-sync.test.tsx` (revoke, restore, identity switch, stale response) | **Verified through tab refocus**, both directions; **the 60-s poll was not observed** | See A6 |
| E-5 | 400 returned before 403 for malformed bodies from unauthorised callers. Info | Spring binds and validates before method security | Status inconsistency; no data and no action | all `@Valid` handlers | Not changed (documented FOLLOW-UP) | n/a | `ValidationBeforeAuthorizationTest` 3 | Verified live | Accept, or schedule a controller-layer interceptor |

## A3. Authorization coverage: deployed runtime versus automated tests

**[R]** observed on the deployed build (browser or HTTP). **[T]** automated test only. **[S]** simulated.

| Area | Runtime result | Automated tests |
|---|---|---|
| Platform administrators | **[R]** identity (`/users/me` 401 `TENANT_CONTEXT_MISSING`; platform endpoints 200); Organisations (7 rows) and System Monitoring render; platform audit 200; 9 tenant-only APIs 401; tenant pages show Access Denied with no data request. **Open (F-8):** the deployed build still polls tenant endpoints and refreshes the session every few seconds | F-1 suites; F-8 suites (working tree) |
| Tenant administrators | **[R]** full menu (266 permissions); bulk Move/Delete; export; role create/rename/normalise; impersonation start/stop | route boundary, sidebar, role tests |
| Ordinary tenant members | **[R]** `qa2-member` (tenant 2): scoped lists and the isolation matrix | [T] member denied without the page mounting |
| Limited members (0 permissions) | **[R]** sidebar Dashboard, My Tasks, Inbox, Mentions; 11 restricted endpoints 403, 5 allowed 200; every restricted route Access Denied | [T] guards |
| Custom roles | **[R]** `QA LIMITED MEMBER`, `QA OCR REVIEWER`, `QA DOCUMENT VIEWER`, `QA REVOCATION TEST`, `QA NORM DEPLOY TEST` assigned and removed; effective permissions read from `/users/me` | role and permission tests |
| Document viewers | **[R]** no Move/Delete/Download in the bulk bar or row menu; mixed eligibility with a temporary role | bulk-selection and 14 component tests |
| OCR reviewers | **[R]** Review Queue and Saved reviews only; documents, search, admin 403; plain-text breadcrumb | probe tests |
| Impersonation | **[R]** limited, OCR, viewer, revoke, admin: no stale menu or data; banner and "Return to Admin"; foreign-user impersonation 404; a platform admin cannot impersonate (by design) | identity-epoch and sync tests |
| Permission revocation and restoration | **[R] through window refocus only.** Revoke saved 10:50:54 UTC, Access Denied at 10:52:51 (tab hidden, refetch on becoming visible). Restore saved 11:04:15, `/users/me` refetched 11:04:25, sidebar back 11:04:30. Documents body recovery and the 60-s poll **not observed**. A second revoke (11:02:42) was **not measured** (my observer was stopped too early). Earlier "restores that did not persist" were not a defect: the audit trail shows no grant from the second session, and the same role screen worked when I used it | [T] revoke, restore, denied-to-granted for both guards |
| Cross-tenant isolation | **[R]** both directions (sections 22, 25.3) | backend integration test exists but was not run (needs a database) |
| Route and API authorization | **[R]** 90 routes classified, real HTTP 403 for restricted areas (proxy), 474 endpoint mappings classified; live status matrices for limited, viewer, OCR, platform and cross-tenant callers | `ControllerAuthorizationCoverageTest`, `server-access.test.ts`, boundary tests |
| Sidebar, breadcrumbs, action visibility | **[R]** per account (above); breadcrumb ancestors without access are plain text | nav-visibility tests |
| Bulk Move/Delete | **[R]** all-eligible, none-eligible, mixed (Move dialog "...You have permission to move 1 document. The remaining 2 documents will be skipped."; Delete toast "Deleted 1 document. 2 documents skipped (no permission)."); **F-7 defect seen** | 14 component tests |
| Mixed export | **[R]** API in both tenants and the UI message "1 of 2 selected items included. 1 was not available to you and was left out."; ZIP held only the permitted document and its metadata | 5 + 6 |
| Role-name normalisation | **[R]** create, duplicate (3 spellings, 409), rename keeps roleId/assignment/permission. **Legacy underscore role not exercised** | 13 backend tests |
| Protected content and cache handling | **[R]** after revocation 11 rows became 0, no document titles in the page text, `GET /documents` 403; identity switches left no stale data | `permission-sync` tests (cache removal, stale response discard) |
| Session expiration and refresh | **[R] real natural expiry** (34 min): 6 parallel 401, exactly 1 refresh, all retried, no UI error, no loop. **[S]** invalid refresh token: `/session-expired`, then login, no loop. **Real server-side refresh-token rejection: not verified** | `api-fetch.refresh` (single flight, terminal-failure suppression, F-8 rule) |
| Platform administrator shell polling | **[R] defect observed on the deployed build** (24 refreshes in 112 s). Fix in the working tree | 9 new tests; red/green proven for the polling part |

## A4. Automated test summary

Counts are **per command and not additive**: the full-suite figure already contains every targeted run.

| Check | Result | When / on what |
|---|---|---|
| `tsc --noEmit` (whole frontend) | clean | today, after the last code change (F-8 shell polling) |
| `eslint .` (whole frontend) | clean | today, same tree |
| **Full frontend vitest** | **111 files, 1,377 tests, all pass** (81 s) | today, same tree. **Supersedes** earlier full runs (100/1,301, 102/1,323, 104/1,337), which pre-date later changes |
| Targeted: session refresh and F-8 refresh rule, `lib/api-fetch*` | 3 files, 31 pass | after F-8 |
| Targeted: tenant-only shell polling and page gate | 6 + 3 pass (4 of the 6 fail with the fix removed) | after the F-8 extension |
| Targeted: Access Denied recovery (`permission-gate`, `guarded-route`) | 11 pass, including the two new denied-to-granted cases | after those tests were added |
| Targeted: permission synchronisation (`lib/auth/permission-sync.test.tsx`) | passes within the full suite | full run today |
| Targeted: F-3 banner and Access Denied | 10 pass | F-3 round |
| Targeted: F-4 `use-is-tenant-admin` | 4 pass | F-4 round |
| Targeted: bulk actions (F-7) | 14 pass | F-7 round; the new F-7 tests were not run red before the fix |
| Targeted: mixed export message | 6 pass | export round |
| Backend named tests (mock-only, no database), run today with `mvnw -o -Dtest=...` | `RoleNamesTest` 4, `AuthorizationServiceRoleNamesTest` 4, `RoleNameNormalizationServiceTest` 5, `ExportJobResponseTest` 5, `DocumentMoveDeleteGuardTest` 5, `ValidationBeforeAuthorizationTest` 3, `ControllerAuthorizationCoverageTest` 1: **0 failures, 0 errors** | today, current working tree |
| **Not run** | backend full suite; all `*IT` integration tests (need a throwaway database, not allowed this round); `scan-gateway` tests; `ocr-worker` Python tests; any end-to-end browser suite | n/a |

## A5. Deployment status

**Currently deployed (re-verified 2026-12-13, about 11:24 UTC):** frontend **`59c80bea954b`** (`local-frontend:latest`, container `oakdms-frontend`), backend **`d092e70dd464`** (`local-dms-core:latest`, container `oakdms-core`); both healthy, 0 restarts; every `oakdms-*` container is healthy or has no healthcheck. Rollback images: frontend `local-frontend:authz-v1` (`88f475fce2e6`) and `pre-authz-backup` (`4b97e37cedde`). **Backend: none.** Flyway is at 154 (no migration ran in the 09:46 deploy).

### A5.1 Rollback image tags created (2026-12-13, 11:32:27 UTC)

Only `docker tag` was run (no rebuild, redeploy, restart, stop, recreate, prune, database or infrastructure change).

| Rollback tag | Full image ID | Image built | Protects |
|---|---|---|---|
| `local-frontend:rollback-20261213-authz` | `sha256:59c80bea954bedae3f4407f77b8cf36adeaef0d703f939a0a96545b6752feace` | 2026-12-13 15:15:01 +0530 | running `oakdms-frontend` |
| `local-dms-core:rollback-20261213-authz` | `sha256:d092e70dd464c5bd6ea493cd462a0c399c36a7f250e1a49e88dcd1a1787d6b61` | 2026-12-13 15:15:50 +0530 | running `oakdms-core` |

Verification: (1) before tagging, the running containers' full image IDs equalled the expected `59c80bea954b` / `d092e70dd464`, both `healthy`, `running`; (2) neither target tag existed (checked first; the script aborts if one does); (3) after tagging, each rollback tag resolves to exactly the same image ID as its container (`MATCH` for both) and as `:latest`; (4) containers unchanged: `oakdms-frontend` id `c9402b6ea85b...c095f`, started 2026-12-13T09:46:04Z, restarts 0, healthy; `oakdms-core` id `d76afaa5176f...6b1d`, started 2026-12-13T09:46:03Z, restarts 0, healthy; (5) existing tags preserved: `local-frontend:authz-v1` (`88f475fce2e6`), `local-frontend:pre-authz-backup` (`4b97e37cedde`), plus both `:latest` tags.

**What these tags do and do not protect.** They protect the **currently deployed** versions (the authorization build **including the scanner code**, Flyway schema 154) against a later bad build: a future `docker compose up -d --build` moves `:latest` but not these tags, so they can be redeployed. They are **not** the missing pre-scanner backend: image `6cef861bc2eb` is gone, and no backend image from before the scanner work exists. Rolling back to a backend without the scanner code is still impossible from images (it would need a rebuild from the earlier commit, and a schema 154 database restore or matching rollback scripts). The tags are stored in the same WSL disk as the containers (finding F-6): until the offline VHDX backup exists they do not protect against loss of that disk. `docker save` archives and a `pg_dump` have **not** been made yet. Do not run `docker image prune`/`docker system prune` before the next build.

**Deployed and verified:** F-1, F-2 (API and UI), role-name normalisation (create, duplicate, rename), OCR probe gating, bulk Move/Delete eligibility (all-eligible, none-eligible, mixed), proxy real-403, route boundary and sidebar gating, permission synchronisation by refocus, natural token expiry with one shared refresh, cross-tenant isolation (a backend property, re-tested on this build).

**Not deployed (working tree only).** Frontend sources changed after the 09:46 build (by file timestamp; **no backend source changed after the build**):
- **F-3** Access Denied layout with the impersonation banner: `access-denied-view.tsx`, `impersonation-banner.tsx`, `shell-banner.ts`.
- **F-4** `use-is-tenant-admin.ts`.
- **F-7** `document-browser.tsx` delete-dialog notice.
- **F-8** `lib/api-fetch.ts`: `TENANT_CONTEXT_MISSING` does not refresh or retry.
- **F-8 extension (shell polling):** `use-notifications.ts`, `use-my-task-count.ts`, `app-sidebar.tsx`, `app-topbar.tsx`, `nav-config.ts`, `types.ts`, `tenant-only-gate.tsx`, `app/inbox|mentions|tasks/page.tsx`.
- **Password screens:** `update-password-page-content.tsx` ("Back to login" removed from the set-password and "Password updated" screens, tick icon centred).
- Test-only additions: Access Denied recovery tests and the F-3/F-4/F-7/F-8 tests.
- Touched together at 16:07 by a formatting pass: `access-denied-page.tsx`, `not-found-view.tsx` (a 1-line diff), `not-found.css`. Review before release.

**The wider working tree (222 changed paths, about 115 modified tracked files) is mostly not authorization work and ships with any rebuild:** scanner intake and `scan-gateway`, `scanintake/` and `scanning/*`, migrations V147-V154 with rollbacks, `infra/local` and `infra/production`, `backend/Dockerfile`, `.github/workflows` (OCR accuracy gate, gateway release), the OCR worker supervisor, other reports (`MANUAL_QA_REPORT.md`, `QA_REMEDIATION_*`, `SCANNER_GATEWAY_VERIFICATION_REPORT.md`), `docs/DMS-Scanner-Integration-Guide.md` and two stray screenshots (`docs/Screenshot 2026-12-13 141945.png`, `...141956.png`) that should not be released.

## A6. Remaining unverified scenarios

| Scenario | Why it is unverified | Steps to close |
|---|---|---|
| Continuous visible-tab 60-second permission polling | The monitored tab was hidden for most of each run (the poll runs only while the tab is visible, by design); the observed changes were refocus catch-ups | Put the monitored tab in its own Chrome window that stays visible and unobscured; change the role from a second window or profile; compare the audit time with the UI change; expect about 60 s plus latency and no `visibilitychange` in the log |
| Live Documents page content recovery after restore | Observation stopped seconds after the sidebar returned; the body still read Access Denied at the last sample | Same run; keep observing until rows are back; expect the rows to reload with no manual refresh |
| Real server-side refresh-token rejection | One cookie jar, HttpOnly cookies, no Keycloak changes allowed | Use a second isolated browser profile: sign in, revoke that session server-side (for example, an admin deactivates the disposable QA user), then trigger a protected call; expect one failed refresh, `/session-expired`, login, no loop |
| Legacy underscore role-name normalisation | Creating a legacy role needs a direct database or Keycloak write (not allowed); `Assitant_Manager` must not be touched | In a throwaway database, seed a role `LEGACY_TEST_ROLE`, then save it unchanged, rename it and create a duplicate; expect the canonical name, the same roleId and 409 on the duplicate |
| Live permission-denied toast de-duplication | Restricted routes render Access Denied before any fetch, so no UI path produced repeated 403 toasts | Needs a deliberate 403-producing action (a permission revoked while the page is open); expect one toast per message |
| F-3 visual | Not deployed; jsdom cannot measure layout | After deploy, as an impersonated restricted user: document height equals the viewport (no scrollbar) on desktop and in the 390x844 frame; also a non-impersonated restricted user |
| F-4 network | Not deployed | After deploy, `qa-limited` page loads show 0 requests to `/users/{id}/platform-roles`; the tenant admin still sees Delete user |
| F-7 confirmation | Not deployed | After deploy, select 3 documents (1 eligible) and Delete: the dialog shows the skipped notice and the toast reports 2 skipped |
| F-8 refresh and shell polling | Not deployed | After deploy, as platform admin for at least 5 min: 0 requests to `/notifications*` and `/workflow/tasks/my/count`, 0 `/auth/refresh`, no bell, no My Tasks/Inbox/Mentions, `/inbox` Access Denied; as tenant admin and `qa-limited` the badges and bell populate; impersonation and sign-out/in leave no stale badge |
| Not re-run this round | Feature-disabled behaviour; restricted breadcrumbs; a second revocation measurement | Include in the final regression |

## A7. Infrastructure and release risks

**Confirmed facts:**
1. **No verified offline backup of the database VM disk** (`D:\WSL\Ubuntu\ext4.vhdx`, 63 GB); the only copy is the live file.
2. **WSL storage is on a USB NVMe** that earlier produced I/O errors. `dmesg` shows 0 at every check this round: absence of errors, not a repair.
3. **Swap 3.3 of 4 GB used, about 150 MB RAM free** (5.9 GB total): marginal for sequential Maven and Next.js image builds.
4. **No backend rollback image** (`6cef861bc2eb` was untagged and replaced at the rebuild) **Partly mitigated 2026-12-13:** `local-dms-core:rollback-20261213-authz` now protects the current backend (A5.1); the pre-scanner backend remains unrecoverable from images.
5. **Scanner changes are in the deployed backend** (the whole tree was built).
6. **Flyway:** V147-V154 were applied on 2026-12-10/11 by earlier deployments (not by the 09:46 build). They are scanner, department-access and gateway tables plus a scanner-management permission (V149). Local numbering must be reconciled with upstream before any merge (project memory: upstream owns V138-V143; next free number V155). Rollback scripts exist for V149-V154 only, not V147/V148.

**Monitoring observation, not investigated (not to be treated as a failure):** System Monitoring reports **5 of 11 services up**. Down: Alert delivery, Container metrics, Grafana, Host metrics, PostgreSQL (exporter), Redis (exporter). The running container list contains no Grafana, host or container metrics, or exporter containers, so these are probably optional monitoring components absent from the local stack, but that was not checked against the compose files. The services that matter to the application (DMS backend, RabbitMQ, Prometheus, Loki, log shipper) report Up.

## A8. Final deployment checklist (NOT executed)

1. **Storage:** stop writes; take an offline copy of the VHDX (`wsl --shutdown` only with your approval); verify it; move WSL to the internal disk; confirm `dmesg` clean. Do not build before this.
2. **Resources:** free memory (leave the stopped `dmc-*`, `central-province-db-1` and `dms-it-pg` stopped); confirm RAM available, swap well below 3 GB, and disk free.
3. **Working-tree and release scope:** decide explicitly whether scanner work, `infra/*`, `backend/Dockerfile`, workflows, V147-V154 and docs belong in this release; remove the stray screenshots; review `git diff`; separate the authorization change set (A5) from the rest; reconcile migration numbering with upstream.
4. **Verified rollback preparation (before building):** the two image tags **were created and verified on 2026-12-13** (`local-frontend:rollback-20261213-authz`, `local-dms-core:rollback-20261213-authz`, A5.1); still to do: keep `authz-v1` and `pre-authz-backup`; `docker save` both to the internal disk; `pg_dump` of `dms_core_db`; record Flyway version 154.
5. **Automated validation:** `tsc`, `eslint`, full vitest, backend unit suite and integration tests against a **throwaway** database (`DB_URL`), `scan-gateway` and `ocr-worker` tests.
6. **Sequential builds:** `dms-core` first, then the frontend; never in parallel.
7. **Controlled deployment:** recreate only `oakdms-core`, then `oakdms-frontend`; no `down`; no volume changes.
8. **Post-deployment health:** both healthy; `/actuator/health` UP; Flyway "no migration necessary" (or exactly the expected new version); restart counts 0; `dmesg` 0; no errors in logs.
9. **Final regression:** F-3, F-4, F-7, F-8 checks and the A6 closure runs (visible-tab polling, platform admin soak of at least 5 min with request counts), cross-tenant matrix, mixed eligibility, mixed export, session scenarios, role-name normalisation.
10. **Rollback compatibility with the current schema:** rolling back to `d092e70dd464` is safe (schema 154). Any backend older than the scanner work may not start against schema 154 and would need the matching rollback scripts (none for V147/V148) and a database restore. Frontend rollback to `authz-v1` or `pre-authz-backup` needs no schema change but loses the fixes in A5's deployed list.

## A9. QA cleanup checklist (nothing deleted; do not clean up until the final regression is signed off)

**Preserve until final regression is complete: OAK (operational tenant, QA items only)**
- Users: `qa-limited`, `qa-ocr`, `qa-viewer`, `qa-revoke` (emails `@example.invalid`).
- Roles: `QA LIMITED MEMBER` (0 permissions), `QA OCR REVIEWER` (1), `QA DOCUMENT VIEWER` (1), `QA REVOCATION TEST` (view and pin; both restored), `QA NORM DEPLOY TEST` (5 permissions, unassigned; the temporary rename was reverted).
- Folder `QA ISO T1 FOLDER 7731`; documents `QA ISO T1 DOC 7731` (2 versions), `QA DISPOSABLE A`, `B`, `C`, `D` (C and D inside the folder, restored after the deletion tests), `QA VIEWER OWN DOC` (owned by `qa-viewer`, restored from the recycle bin).
- Export jobs created by the export tests, including the mixed-export job whose ZIP was downloaded.
- Audit events cannot be removed and will remain.

**Preserve: second tenant (created by the platform admin):** organisation `QA AUTHZ ISOLATION (DISPOSABLE)` (tenant `5126c7ef-c4e8-4d32-9d34-69bd91f9a45f`, domain `qa-authz-isolation.test`); users `qa2-admin`, `qa2-member`; roles `QA2 ROLE VIEWER`, `SPOOF ROLE 584`; folder `QA ISO T2 FOLDER 9942`; document `QA ISO T2 DOC 9942`; its export job. Invitations went to plus-aliases of your mailbox.

**On your machine:** `documents-2026-12-13.zip` in Downloads (disposable content); the two screenshots in `docs/` are not QA data and should be removed from the release.

**Never touch:** real OAK data, `QA Alpha`, `QA Beta`, the 3 deactivated organisations, role `Assitant_Manager`, users `hansakauser2` and `hansaka`.

**Cleanup order after sign-off (through the app only):** unassign roles from the four QA users, deactivate or delete them, delete the five QA roles, delete and purge the QA documents and folder, deactivate then delete the QA organisation (which removes the tenant-2 users, roles and data); then confirm user, role and document counts equal the pre-QA baseline (section 19.4).

## A10. Final release decision

**Not production ready.** (Update: the owner has deferred the backups, see A11, and a frontend-only deployment plan is prepared, see A12; neither changes this decision, because deferring a backup accepts a risk, it does not remove it.) Authorization behaviour is strong in everything exercised, but releasing now would ship scanner code and migrations without a backend rollback image or a verified backup, on storage with a failure history, with four fixes (F-3, F-4, F-7, F-8) that exist only in the working tree.

| Category | Items |
|---|---|
| **Mandatory release blockers** | (1) **F-6** verified offline backup and a move off the USB disk. (2) **F-5** release-scope decision on scanner code, V147-V154, infra and workflows. The current backend now has a rollback tag (A5.1, done); the pre-scanner backend still has none, and `docker save` archives and a `pg_dump` are still outstanding. (3) **F-8** deploy and verify; until then the deployed platform-admin session refreshes every few seconds. (4) Deployed regression of F-3, F-4 and F-7 (A6). (5) Backend full suite and integration tests against a throwaway database (not run). (6) Memory headroom for the builds. |
| **Non-blocking improvements** | Authorize-before-bind interceptor (E-5); a dedicated OCR capability endpoint; investigate or disable the absent monitoring components; rollback scripts for V147/V148; run the F-7 tests red once; remove stray files. |
| **Unverified scenarios needing acceptance or further testing** | 60-s visible-tab polling, Documents content recovery, real refresh-token rejection, legacy role normalisation, live toast de-duplication (these four do not weaken enforcement, because the server decides every request, so they could be accepted with a documented limitation); F-3 visual and F-4, F-7, F-8 deployed behaviour (to be verified, not accepted). |
| **Operational and infrastructure risks** | A7 items 1-6 (confirmed) and the monitoring observation (uninvestigated). |

**Recommended order of next actions**
1. ~~Tag the current images as rollback images~~ (done, A5.1). Still to do: `docker save` the tagged images to the internal disk and take a `pg_dump` (no deployment, no downtime).
2. Offline VHDX copy and move off the USB disk (needs your explicit approval).
3. Decide the release scope (A8 step 3); run the backend unit and integration suites on a throwaway database.
4. Free memory; build sequentially; deploy backend, then frontend.
5. Run the final regression (A6 closure steps, with a dedicated visible window for the polling test).
6. Re-assess; only then clean up the QA resources.

## A11. Owner-deferred items (recorded 2026-12-13)

The owner instructed that the following be recorded as **explicitly deferred** and asked to proceed with deployment preparation. Scope as understood by this report (the instruction said "these" without a list): the three safety items that were still outstanding after the rollback tags were made. **If this scope is wrong, correct this table.**

| Deferred item | Status | Risk accepted by deferring |
|---|---|---|
| F-6: offline copy of `D:\WSL\Ubuntu\ext4.vhdx` and move off the USB disk | **Deferred by owner** | The only copy of all dev data (database, documents, Keycloak realm, search index) is a 63 GB file on a USB NVMe that previously produced I/O errors. A disk fault, or a failure during a build's heavy write load, can destroy it with no recovery. A build raises I/O and memory pressure on exactly this disk. |
| `docker save` archives of the rollback-tagged images | **Deferred by owner** | The rollback tags (A5.1) live on the same disk as the containers: they do not survive loss of that disk, and a `docker system prune` or image cleanup would remove them. |
| `pg_dump` of `dms_core_db` | **Deferred by owner** | No logical backup exists. A bad migration, a data-corrupting bug or the disk failing leaves nothing to restore. (A frontend-only deploy does not touch the database, which limits exposure for this deployment only.) |

Not covered by the deferral and still true: the pre-scanner backend image does not exist (no backend downgrade path); the swap is 3.3 of 4 GB used; this report's decision stays **NOT production ready** (the deferral accepts risk for a **local QA environment deployment**; it does not clear F-5/F-6 as release blockers for a production release). Stop condition for the deployment: any new disk I/O error aborts it.

## A12. Final deployment preparation (frontend only) - PLAN, NOT EXECUTED, awaiting owner approval

Prepared 2026-12-13 ~11:35 UTC. Nothing was built, deployed, restarted, pruned, committed or pushed in preparing it. QA resources untouched.

### A12.1 Is a backend rebuild necessary?
**No.** Backend files changed after the 09:45 `dms-core` build: **none** (file-timestamp check over every changed path; the latest backend file predates the build). Every remaining fix (F-3, F-4, F-7, F-8 and its shell-polling extension, the password screens) is frontend-only; F-8 needs no new API behaviour (the backend already answers 401 `TENANT_CONTEXT_MISSING`). The running `oakdms-core` (`d092e70dd464`, rollback tag `local-dms-core:rollback-20261213-authz`) is left alone. No new migration (Flyway stays at 154), so the database is not touched. Avoiding the backend build also avoids the Maven build's memory load and any re-evaluation of the scanner scope for this deployment.

### A12.2 Release scope for this deployment (frontend image only)
Build context is `frontend/` only (`.dockerignore` excludes `node_modules`, `.next`, `.git`, `*.md`, `.env*`), so **nothing outside `frontend/` enters the image**: `docs/` (including the two stray `docs/Screenshot 2026-12-13 141945.png` / `...141956.png`), the scanner work, `infra/`, `.github/`, the report files and all backend files are excluded by construction.
Frontend changes the new image will contain beyond the running one (changed after the 15:15 build; confirmed by timestamp): F-3 (`access-denied-view.tsx`, `impersonation-banner.tsx`, `shell-banner.ts`); F-4 (`use-is-tenant-admin.ts`); F-7 (`document-browser.tsx`); F-8 (`lib/api-fetch.ts`); shell polling (`use-notifications.ts`, `use-my-task-count.ts`, `app-sidebar.tsx`, `app-topbar.tsx`, `nav-config.ts`, `types.ts`, `components/auth/tenant-only-gate.tsx`, `app/inbox|mentions|tasks/page.tsx`); password screens (`update-password-page-content.tsx`); plus tests (not in the image).
Because the image is built from the whole `frontend/` working tree, it also contains every earlier undeployed or deployed frontend change in that tree (all verified against the same tree by today's `tsc`, `eslint` and 1,377-test run).
**Formatting-touched files** (`access-denied-page.tsx`, `access-denied-view.tsx`, `not-found-view.tsx`, `not-found.css`, mtime 16:07:12): reviewed. `not-found-view.tsx` differs from `HEAD` only by Tailwind class **ordering** on one link (no class added or removed, no behaviour change); `not-found.css` has **no content diff** against `HEAD`; the two access-denied files are the new Access Denied view (already in scope). `prettier --check` passes for all four. No action needed.
**Stray screenshots:** left in place (no deletion was requested); they are untracked, outside every build context, and must be excluded when the commit is prepared (do not `git add docs/Screenshot*`). They were never part of an image.
**Not part of this release (stay uncommitted, undeployed):** scanner intake and `scan-gateway`, V147-V154 (already applied by an earlier deploy), `infra/local`, `infra/production`, `backend/Dockerfile`, `.github/workflows`, OCR worker supervisor, other reports.

### A12.3 Environment check (2026-12-13 11:34 UTC)
| Check | Result |
|---|---|
| Disk I/O errors (`dmesg`) | **0** |
| RAM / swap | 5.9 GB total, **172 MB free**, 1.9 GB available including cache; **swap 3.26 of 4.0 GB used** (marginal; a Next.js production build is the largest allocation in the plan) |
| WSL root filesystem | 59 GB used of 1,007 GB (898 GB free); Windows `C:` 103 GB free, `D:` (USB, hosts the VHDX) 175 GB free |
| Docker | images 20.6 GB (2.6 GB reclaimable), volumes 4.6 GB, **build cache 35.6 GB** - **no pruning will be done** |
| Containers | `oakdms-frontend` and `oakdms-core` healthy, restarts 0, started 09:46:04Z / 09:46:03Z; `oakdms-postgres` healthy since 07:03 |
| Rollback tags | `local-frontend:rollback-20261213-authz` = `59c80bea954b`, `local-dms-core:rollback-20261213-authz` = `d092e70dd464`, `local-frontend:authz-v1` = `88f475fce2e6`, `local-frontend:pre-authz-backup` = `4b97e37cedde`: all preserved |
| Compose project | `local`, working dir `infra/local`, files `docker-compose.yml` + `docker-compose.frontend-prod.yml` (exactly what the running containers record). A third file `/tmp/port-override.yml` appears in `docker compose ls` but **no longer exists** and is **not** needed: the two-file configuration resolves to the same published ports (frontend 3000, core 8080) and the same build args as the running frontend. Compose files predate the 15:15 build (modified 2026-12-11), so the running containers match them. |
| Compose dry run | `up --dry-run -d --no-deps frontend` touches only the frontend; the whole-stack dry run would only start the one-shot `keycloak-bootstrap` (so `--no-deps` and a named service are mandatory to keep everything else untouched) |

Residual risk: the build shares the VM with 16 running containers on 172 MB of free RAM and a nearly full swap. A memory spike can make the kernel kill a process (possibly another container). The owner deferred the backups (A11), so this risk is accepted, not mitigated. Watch `free -m` and `dmesg` during the build; abort on any I/O error.

### A12.4 Minimum deployment commands (run from Windows PowerShell; nothing here is executed yet)
Pre-flight (abort if either check fails; the second must print `0`):
```
wsl -d Ubuntu -- bash -c "free -m | sed -n 1,3p; dmesg | grep -ciE 'i/o error|buffer i/o|ext4-fs error|blk_update_request'"
```
Build **only** the frontend, then replace **only** the frontend container:
```
wsl -d Ubuntu --cd /mnt/c/Users/LOQ/Documents/DMS/dms-platform/infra/local -- bash -c "docker compose -f docker-compose.yml -f docker-compose.frontend-prod.yml build frontend"
wsl -d Ubuntu --cd /mnt/c/Users/LOQ/Documents/DMS/dms-platform/infra/local -- bash -c "docker compose -f docker-compose.yml -f docker-compose.frontend-prod.yml up -d --no-deps frontend"
```
Immediately verify (expected: new frontend image id; **core container id, start time `09:46:03Z`, restarts 0 unchanged**; frontend healthy; `:latest` moved, rollback tags unchanged):
```
wsl -d Ubuntu -- bash -c "docker ps --filter name=oakdms-frontend --format '{{.Status}}'; docker inspect -f '{{.Name}} {{.Image}} {{.State.StartedAt}} {{.RestartCount}} {{.State.Health.Status}}' oakdms-frontend oakdms-core; docker images --format '{{.Repository}}:{{.Tag}} {{.ID}}' | grep local-"
```
Before building, re-run `tsc`, `eslint` and the full vitest run if any frontend file changes after today's run (current tree: clean, 111 files / 1,377 tests).
**Frontend rollback (if the new build misbehaves; core untouched):**
```
wsl -d Ubuntu -- bash -c "docker tag local-frontend:rollback-20261213-authz local-frontend:latest"
wsl -d Ubuntu --cd /mnt/c/Users/LOQ/Documents/DMS/dms-platform/infra/local -- bash -c "docker compose -f docker-compose.yml -f docker-compose.frontend-prod.yml up -d --no-deps --no-build --force-recreate frontend"
```
(`--no-build` makes compose reuse the re-tagged `local-frontend:latest`.) The rollback tag itself is never modified. Sessions survive a frontend swap (cookies belong to the backend), so no one is signed out.

### A12.5 Post-deployment regression checklist (new build; each item records PASS/FAIL with request counts)
Accounts: tenant admin (signed in by the owner), impersonation of QA users from it, and the **platform admin signed in manually by the owner**. Keep the QA resources.

**F-8 refresh suppression and platform-admin shell polling** (platform admin, tab visible, at least 5 minutes, count via the browser's resource timing):
1. `/admin/organisations` and `/admin/monitoring` render; no "Checking your access…" beyond the first load.
2. Requests to `/notifications`, `/notifications/unread-count`, `/workflow/tasks/my/count`: **0** in total.
3. `POST /auth/refresh`: **0** (only the by-design `/users/me` 401 once per page load).
4. Sidebar has **no** My Tasks, Inbox, Mentions; no notification bell in the top bar; no zero badge or spinner; Organisations, System Monitoring, Search Index, External Sharing items unchanged.
5. `/inbox`, `/mentions`, `/tasks` show Access Denied in the normal layout with **0** data requests.
6. Platform audit `GET /platform/audit-events` 200; tenant-only APIs (`/documents`, `/users`, ...) 401 `TENANT_CONTEXT_MISSING`, still **no** refresh.
7. Genuine expiry still refreshes once (tenant session; the expiry run needs a lapsed token, or accept the `lib/api-fetch.refresh` unit coverage and re-run the 34-minute park if time allows).
8. Tenant admin and `qa-limited` (impersonated): My Tasks, Inbox, Mentions, bell and unread/task badges present and populated; their requests continue at the normal cadence; stop impersonation, then sign out and back in: no stale badge or data.

**F-4:** impersonate `qa-limited` and `qa-ocr`; load `/`, `/inbox`, `/admin/users`: **0** requests to `/users/{id}/platform-roles` (only `/users/me/platform-roles` 200); tenant admin still sees "Delete user" in the Users table.

**F-3:** impersonate `qa-limited`, open `/documents` (Access Denied): `document.documentElement.scrollHeight <= innerHeight` (no vertical scrollbar) with the banner; `--shell-banner-h` is set on `<html>` while impersonating and removed after "Return to Admin"; repeat in the 390x844 frame and (not impersonating) as a restricted user if one can sign in.

**F-7:** impersonate `qa-viewer` with the temporary role `QA NORM DEPLOY TEST` (view/create/move/delete/access-assign; remove the assignment afterwards, as before), select 3 documents of which exactly 1 is eligible, Delete: the dialog description **includes the skipped notice** and says "It moves to the recycle bin..."; the result toast "Deleted 1 document. 2 documents skipped (no permission)."; a single document deleted alone shows no notice; restore the document afterwards.

**Not regressed:** the earlier deployed behaviours (F-1 pages, mixed export, role-name normalisation, bulk eligibility, permission sync, cross-tenant spot check of 3 reads) re-checked briefly; password screens (`/update-password` with a valid token if one is available, else only the invalid-link state).
**Still open after this run** (cannot be closed by it): visible-tab 60-second poll, Documents content recovery after restore, real refresh-token rejection, legacy underscore role, live toast dedupe.

### A12.7 Execution attempt 2026-12-13 11:38-11:40 UTC: build ABORTED by the safety watchdog, nothing deployed
Owner approved A12.4. Pre-checks were clean (I/O errors 0, OOM 0, 1.8 GB available RAM, swap 3.27 of 4.1 GB used, rollback tag `local-frontend:rollback-20261213-authz` = `59c80bea954b`); a snapshot of all 12 `oakdms-*` containers was taken first. `docker compose ... build frontend` was started under a watchdog that kills only that build if I/O errors, OOM events appear or swap free drops under 120 MB.
**Result:** within about 75 s of the build starting, swap free fell 827 -> 614 -> 275 -> 121 -> 0 MB (available RAM fell from 1.8 GB to 0.9 GB); the watchdog stopped the build at 11:39:54 UTC. **No image was produced, the frontend was not recreated, nothing was deployed.** Disk I/O errors 0, OOM kills 0, no service failure. Afterwards: all 12 `oakdms-*` containers identical to the snapshot (ids, start times, restart counts, health); `local-frontend:latest` still `59c80bea954b`; all rollback tags intact; swap 3.97 of 4.10 GB used (126 MB free) with RAM recovering (1.5 GB free). Flyway untouched (no backend action).
**Conclusion:** the frontend build needs more memory than the VM can give while the 12-container stack runs (the 09:46 build apparently ran closer to the edge). Retrying as is would risk the kernel killing a running container. Open options (each needs the owner): (a) temporarily free memory by stopping non-essential containers (not done; ClamAV and OCR were previously declared off-limits); (b) raise the WSL memory/swap limit in `.wslconfig` (infrastructure change, requires a WSL restart); (c) build when swap has recovered and nothing else is busy and accept the risk with the watchdog; (d) build the image elsewhere (not available here).

### A12.6 Approval gate
Waiting for the owner's approval of A12.4. Nothing in A12.4 has been run.

## A13. Owner-run frontend deployment: verification (2026-12-13, from 11:50 UTC)

The owner deployed manually after the aborted attempt (A12.7). Verified, not assumed:

### A13.1 Deployment facts
| Item | Result |
|---|---|
| Frontend | container `oakdms-frontend` **recreated 11:49:21 UTC** (id `2fd6d298b233`, started 11:49:24Z, restarts 0, **healthy**); running image **`136a737b1e35`** (built 2026-12-13 17:19:17 +0530 = 11:49:17 UTC). Previous image `59c80bea954b` preserved as `local-frontend:rollback-20261213-authz` |
| Backend | container `oakdms-core` **NOT recreated**: id `d76afaa5176f`, image `d092e70dd464`, created 09:45:57Z, started 09:46:03Z, restarts 0, healthy; `/actuator/health` UP |
| Other containers | **all 10 other `oakdms-*` containers unchanged** (same ids, images, start times 07:01-07:06Z, restarts 0, healthy): clamav, gotenberg, loki, ocr-worker, opensearch, postgres, prometheus, rabbitmq, redis, seaweedfs |
| **Anomaly to know about** | `local-dms-core:latest` now points at a **different image, `e07423d6818f`** (shown with the same 15:15:50 creation time) than the one running (`d092e70dd464`). The owner's deployment command evidently also rebuilt `dms-core` (it is a dependency of `frontend`) but did not recreate the container. **A later plain `docker compose up -d` would recreate `oakdms-core` from `e07423d6818f`**, an image not verified in this report (same source, no backend file changed after the first build, but a different image id). `local-dms-core:rollback-20261213-authz` = `d092e70dd464` still protects the running backend |
| Rollback tags | all present: `local-frontend:rollback-20261213-authz` (`59c80bea954b`), `local-dms-core:rollback-20261213-authz` (`d092e70dd464`), `local-frontend:authz-v1` (`88f475fce2e6`), `local-frontend:pre-authz-backup` (`4b97e37cedde`) |
| Flyway | schema **154** (max version 154, 153 history rows, **0 failed**, latest `installed_on` 2026-12-11 07:21): **no migration applied**, none unexpected |
| Host | `dmesg` I/O errors **0**, OOM kills **0**; RAM 5.9 GB (769 MB free, 2.4 GB available); **swap 3.92 of 4.10 GB used (173 MB free)** - still critically thin; WSL root 59 GB used of 1,007 GB |

### A13.2 Platform administrator, new frontend (owner signed in as superadmin; tab visible; observation 5.6 min)
| Check | Result |
|---|---|
| **F-8 shell polling** | **PASSED.** After load of `/admin/organisations`: requests to `/notifications`, `/notifications/unread-count`, `/workflow/tasks/my/count` = **0** for 340 s (the page made 13 requests at load and **none** afterwards; the old build made ~15 per 35 s). A synthetic focus/visibility event produced no tenant request |
| **F-8 refresh suppression** | **PASSED.** One `/auth/refresh` (200) in 5.6 min at t = 291 s, i.e. the app's own 5-minute proactive session timer, **not** caused by a 401 (the only 401 on the page was the by-design `/users/me` at load). **Legitimate: 1 refresh. Unnecessary (caused by missing tenant context): 0** (previously 24 in 112 s). Direct calls to tenant-only APIs (`/documents`, `/notifications/unread-count`) -> 401 `TENANT_CONTEXT_MISSING` and **no refresh** followed (0 refresh entries) |
| Navigation and bell | **PASSED.** Sidebar: Dashboard, Policies, Search Index, External Sharing, System Monitoring, Organisations, Settings; **no My Tasks, Inbox, Mentions, and no notification bell**; no zero badge or spinner |
| Tenant-only pages | **PASSED.** `/inbox`, `/tasks` show Access Denied with 0 data requests (only `/users/me` 401, `/users/me/identity`, `/users/me/platform-roles`) |
| Platform pages | **PASSED.** Organisations renders; System Monitoring renders (5 of 11 services answering, unchanged observation) with 5 monitoring calls 200 and 0 tenant polling; `/platform/audit-events` 200; `/platform/overview` 200 |
| F-1 on this build | **PASSED** again (no loading loop; one `/users/me` per page load) |
The superadmin session was then signed out by me to continue with tenant sessions (the owner will have to sign in again for any further platform check).

### A13.4 Backend image-tag drift corrected (2026-12-13, after A13.1)
Only `docker tag` was run (no backend container recreated or restarted, nothing rebuilt, no prune). Guards in the script (it aborts if any fails): the running `oakdms-core` image is `d092e70dd464` (**yes**); `local-dms-core:latest` is `e07423d6818f` (**yes**); the rollback tag equals the running image (**yes**); the target tag did not already exist (**yes**).
| Tag | Full image ID | Meaning |
|---|---|---|
| `local-dms-core:latest` | `sha256:d092e70dd464c5bd6ea493cd462a0c399c36a7f250e1a49e88dcd1a1787d6b61` | **restored** to the verified running image (a later `compose up` will not swap the backend) |
| `local-dms-core:rollback-20261213-authz` | same `d092e70dd464...` | unchanged |
| `local-dms-core:unverified-20261213` | `sha256:e07423d6818f4ac0456d7fd6a96d643b405ba3d59e697090cf741dbcf3ab4d2b` | the image built by the owner's deploy command; preserved, **never run, not verified**; do not deploy without verifying |
After: `oakdms-core` still `d092e70dd464`, created 09:45:57Z, started 09:46:03Z, restarts 0, healthy; `latest == running` confirmed.

### A13.5 Tenant-side regression on the new frontend `136a737b1e35` (OAK tenant admin signed in by the owner in the monitored tab, 12:00-12:10 UTC)
| Check | Result |
|---|---|
| Session | `/users/me` 200, Hansaka Sudusinghe, 266 permissions, not impersonating |
| **Tenant bell, badges, task count** | **PASSED.** Bell title "Notifications - 15 unread" = API `unread-count` 15; Inbox badge 15; task count 0 so no My Tasks badge (hidden at zero, as designed). Polling continues for a tenant user: in 44 s `/notifications` x2, `/notifications/unread-count` x2, `/workflow/tasks/my/count` x3, all 200 (plus one proactive `/auth/refresh` 200 on the fresh session) |
| **F-4** | **PASSED.** Impersonating `qa-limited` on `/documents` and (mobile frame) `/admin/users`: **0** requests to `/users/{id}/platform-roles`, **0** 403 responses; only `/users/me/platform-roles` 200 x2 |
| **F-3** | **PASSED.** Impersonating `qa-limited` on `/documents` (Access Denied): document height 889 px = viewport 889 px, **no vertical scroll** (was 927/889), `--shell-banner-h` = 55 px; mobile frame 390x844: no vertical (was 59 px) or horizontal overflow, variable 76 px; variable cleared after "Return to Admin" |
| **F-7** | **PASSED.** `qa-viewer` with the temporary role `QA NORM DEPLOY TEST`, 3 documents selected (1 own, 2 not): dialog `Delete "QA VIEWER OWN DOC"?` reads "3 documents selected. You have permission to delete 1 document. The remaining 2 documents will be skipped. It moves to the recycle bin, where it can be restored until it's deleted for good."; result toast "Deleted 1 document. 2 documents skipped (no permission)."; the 2 others remained. Cleanup: `QA VIEWER OWN DOC` restored (`DOCUMENT_RESTORED`), temporary role removed (`USER_ROLE_REVOKED`); `qa-viewer` has only `QA DOCUMENT VIEWER` again |
| **Identity transitions / stale cache** | **PASSED.** admin (bell 15, full menu) -> `qa-limited` (bell no count, 0 unread, reduced menu, banner) -> "Return to Admin" (bell 15 again, full menu, banner variable cleared, no limited-user data) -> `qa-viewer` -> admin -> `qa-revoke`. Earlier runs also covered platform admin <-> tenant sign-out/in with no stale badge or menu |

### A13.6 Automated permission-synchronisation test (runtime, visible tab, 12:17-12:20 UTC)
Method and limitation: all browser sessions share one cookie jar, and the API's CORS policy allows only `http://localhost:3000`, so a truly separate second session was not possible without extracting credentials (not done). Instead the monitored tab impersonated `qa-revoke` on `/documents`; a script ended the impersonation for about 200 ms, changed the role through the supported API as the OAK tenant admin, then restarted the impersonation. Neither window contained any application request (0 requests), and the script never refreshed, refetched, or fired focus events. The tab stayed visible and focused throughout, and the observer recorded **no** focus, blur, or visibility events during the measurement, so both syncs are attributable to the 60-second poll. The 200 ms impersonation toggle is the one deviation from a fully isolated session.

| Step | Result |
|---|---|
| Initial role grants | View/download a document + Pin document |
| Initial page | Documents heading, sidebar link, 11 rows |
| Revoke (`DELETE /roles/{id}/permissions/{rp}` 204) | Audit `ROLE_PERMISSION_REVOKED` **12:17:53.433 UTC** |
| UI reaction | `/users/me` poll at 12:18:53.022; sidebar link gone, 0 rows, **Access Denied** shown, one toast, at **12:18:53.246**. **Revocation latency 59.8 s** |
| Restore (`POST /roles/{id}/permissions` 201) | Audit `ROLE_PERMISSION_ASSIGNED` **12:19:08.592 UTC** |
| UI reaction | `/users/me` poll at 12:19:53; Documents heading and link back at 12:19:53.433, **11 rows loaded at 12:19:53.597** with no navigation or refresh. **Restoration latency 44.8 s** (the poll fired 44.8 s after the save, within the 60 s period) |
| Requests over 2.4 min | 43 application requests: `/users/me` x6, `/users/me/platform-roles` x4, `/notifications` x7, `/notifications/unread-count` x7, `/workflow/tasks/my/count` x9, plus the reloaded documents page data on recovery. All 200 except the pre-existing `/watermark-templates` 404 for a user without that permission |
| Cleanup | Impersonation ended; role verified to hold Pin + View again |

**Result: PASSED (runtime).** This closes the previously unverified items: 60-second poll attribution, Documents content recovery without refresh, and Access Denied recovery after restoration. Earlier tests already showed the same behaviour on refocus.

### A13.7 Session regression coverage
| Scenario | Evidence | Status |
|---|---|---|
| Genuine expiry, single shared refresh, refresh failure leading to session-expired navigation, protected content removal, 403 toast dedupe, concurrent refresh | Existing component and unit tests (`lib/api-fetch*`, `lib/auth`, `app/session-expired`, permission-gate/guarded-route): 18 files, 239 tests pass (re-run 17:50 local). Natural token expiry with one shared refresh was observed at runtime earlier | Automated: PASSED. Runtime: natural expiry PASSED earlier; **refresh-token rejection and live toast dedupe remain unverified at runtime** because forcing them would need session invalidation on the one shared browser session (the admin session), which was forbidden |
| Logout and subsequent login, platform-admin and tenant switching | Observed at runtime with the owner signing in; no stale menu, bell, or badges | PASSED |
| Impersonation start/end, identity cache isolation | Runtime: admin to `qa-limited` to admin to `qa-viewer` to admin to `qa-revoke` to admin; bell, menu, and banner variable were correct on every transition | PASSED |
| Legacy underscore role-name behaviour | No supported disposable fixture exists without direct DB changes | Not run |

Resource check at the end: I/O errors 0, OOM 0; swap about 3.8/4.1 GB used (still critically high).
### A13.3 Status of the former "still to run" list
Completed and recorded in A13.5 (F-3, F-4, F-7, tenant bell/badges/tasks, identity transitions), A13.6 (60-s poll, Access Denied and Documents recovery) and A13.7 (session regression coverage).
**Still open after this round:** runtime refresh-token rejection and live toast dedupe (need a second isolated browser session; not available), legacy underscore role-name fixture, backend full suite / `*IT` / scan-gateway / ocr-worker tests not run, F-5 (whole tree incl. scanner code deployed), F-6 and the owner-deferred backups (A11), swap near full (about 3.8/4.1 GB). **Release decision unchanged: NOT production ready.** No confirmed new application defect was found in this round.

---

## A14. Final implementation closure (2026-12-13)

### A14.1 Authorization implementation status vs production readiness
- **Authorization implementation: complete for the frontend and backend items in the register.** Nothing in the register is open as an authorization code defect.
- **Production readiness: NOT ready.** Reasons are release-scope, infrastructure and verification gaps (A14.5), not authorization code.

### A14.2 Findings: final status
| ID | Status | Runtime evidence | Automated coverage |
|---|---|---|---|
| F-1 | **Deployed, runtime verified** | No-tenant-context handling observed OK, platform admin and tenant paths | unit/component tests |
| F-2 | Deployed, runtime verified (earlier round) | role-name normalization live create/duplicate/rename | `RoleNamesTest`, `RoleNameNormalizationServiceTest`, `AuthorizationServiceRoleNamesTest` |
| F-3 | **Deployed, runtime verified** | A13.5: no vertical scroll at 1568x889 (889=889) and 390x844; `--shell-banner-h` set while impersonating, cleared after | `access-denied-view`, `impersonation-banner` tests |
| F-4 | **Deployed, runtime verified** | A13.5: 0 requests to `/users/{id}/platform-roles`, 0 403s | `use-is-tenant-admin.test.tsx` |
| F-7 | **Deployed, runtime verified** | A13.5: dialog notice + toast "Deleted 1 document. 2 documents skipped (no permission)."; document restored, temp role removed | `document-browser.bulk-actions.test.tsx` (14) |
| F-8 | **Deployed, runtime verified** | A13.2: platform admin, 5.6 min visible: 0 tenant polls, 1 legitimate refresh (was 24 in 112 s); A13.5: tenant polling intact | `tenant-shell-polling`, `tenant-only-gate`, `api-fetch.refresh` tests |
| F-5, F-6 | Open, **not authorization defects** (release scope / infrastructure) | see A14.5 | n/a |

### A14.3 Permission synchronisation (runtime, exact timings; details in A13.6)
- Revoke saved 12:17:53.433 UTC (`ROLE_PERMISSION_REVOKED`); sidebar link removed, rows removed, Access Denied shown 12:18:53.246 -> **59.8 s**.
- Restore saved 12:19:08.592 UTC (`ROLE_PERMISSION_ASSIGNED`); sidebar link and **11 Documents rows returned automatically** 12:19:53.433/.597 -> **44.8 s**, no navigation or refresh.
- Tab visible and focused throughout; no focus/blur/visibility events recorded, so both syncs came from the 60 s poll.
- **Disclosure: no two isolated authenticated sessions were used.** All sessions share one cookie jar and the API CORS policy allows only `http://localhost:3000`; a second session would have needed extracted credentials. Instead the monitored tab impersonating `qa-revoke` was **temporarily switched back to the admin identity for about 200 ms (199 ms revoke, 211 ms restore)** by `impersonation/stop`, the role change was made as the OAK tenant admin through the supported API, and impersonation was restarted. No application request occurred inside either window, and no refetch, focus event or refresh was triggered by the test. The impersonation cookie change is the only deviation from a fully isolated test.

### A14.4 Runtime verification vs automated coverage
- **Runtime-verified:** everything in A14.2/A14.3, cross-tenant isolation both ways, role/permission enforcement, mixed bulk move/delete/export, natural token expiry with one shared refresh, identity transitions, platform-admin shell.
- **Automated only (component/unit):** session-expired navigation, protected-content removal on expiry, concurrent refresh sharing, 403 toast dedupe, refresh failure handling (18 files, 239 tests green on 2026-12-13); full frontend suite 111 files / 1,377 tests green earlier the same day; named backend mock-only tests green.

### A14.5 Remaining unverified scenarios and their impact
| Scenario | Why not verified | Impact |
|---|---|---|
| Real refresh-token rejection in a browser | needs a second isolated session; invalidating the shared one would sign out the admin | Covered by unit tests only; a regression in the live redirect path would be missed |
| Live permission-denied toast dedupe | same constraint | Duplicate toast risk is low (unit-tested), cosmetic |
| Legacy underscore role-name fixture | no supported fixture without DB edits | Legacy-name edge case unproven live; normalization itself verified |
| Backend full suite, all `*IT`, scan-gateway and ocr-worker tests | heavy; swap ~3.8/4.1 GB | Backend regressions outside the named tests are unknown; the deployed backend contains scanner code |
| Two-isolated-session sync test | see A14.3 | Result is valid for the polling mechanism; cross-session cookie effects not exercised |
| Observed but not investigated: 3x 404 on `/tenants/{id}/admins` (likely deactivated orgs), `/watermark-templates` 404 for a user without that permission | not part of the authorization scope, no defect demonstrated | None demonstrated; noted only |
No speculative fixes were made for these.

### A14.6 Release blockers (all remain open)
1. **F-5 scanner release scope:** the deployed backend/frontend images were built from a tree that includes unreviewed scanner code (migrations V147, V149-V154, `scanintake`, `scan-gateway`, ocr-worker changes); there is no pre-scanner backend image. Authorization changes must be separated from it before release.
2. **F-6 / A11 deferred backups:** dev Postgres lives on a VHDX on a USB NVMe that has shown I/O errors; no offline VHDX backup, `pg_dump` or `docker save` archives (owner-deferred).
3. **Resources:** swap ~3.8/4.1 GB used; local builds already aborted once (A12.7).
4. **Test debt:** backend full suite and ITs not run (A14.5).
5. Rollback images are tagged (A5.1) but the backend rollback image is the same as the running image.

### A14.7 Known unresolved authorization implementation defects
**None known.** All register items F-1..F-4, F-7, F-8 are fixed, deployed and runtime-verified; F-5/F-6 are release/infrastructure items. This is a statement about demonstrated defects, not a guarantee for the unverified scenarios in A14.5.

### A14.8 Working-tree diff review (222 changed paths; nothing committed)
Classification is by path and by reading names; files marked (mixed) contain both kinds of change and need hunk-level staging (`git add -p`).
**Authorization-related:**
- Backend `dms-core`: `security/auth/{AuthService,LoginAttemptLimiter,PasswordResetService,TenantContext,ClientIp,RevokedSessionFilter,RevokedSessions}`, `security/rbac/**` (`PermissionCodes`, `PermissionEnforcement`, `RoleNames`, `RoleRepository`, `RoleServiceImpl`, permission services/DTO/mapper), `folder/{AccessGrantedEvent,AccessPrincipals,DocumentAccess*,FolderAccess*,FolderRepository}`, `document/{DocumentController,DocumentRepository,DocumentService,DocumentServiceImpl,DocumentVersionPromoter,OwnerFilter}` (mixed), `common/exception/GlobalExceptionHandler`, `audit/**` catalog and filter, `importexport/dto/ExportJobResponse`, `notification/listener/AccessGrantedNotificationListener`, plus tests `security/**`, `folder/*`, `checkout/LegalHoldServiceAccessTest`, `monitoring/MonitoringAuthorizationTest`, `importexport/dto/*`.
- Frontend: `lib/api-fetch.ts`, `lib/api-error.ts`, `lib/auth/**`, `lib/export-jobs/api.ts`, `lib/folders/api.ts`, `lib/notifications/use-notifications.ts`, `lib/workflow/use-my-task-count.ts`, `lib/documents/bulk-selection.ts`, `stores/{permissions-store,roles-store}.ts`, `components/admin/permission-gate.tsx`, `components/auth/tenant-only-gate.tsx`, `components/errors/access-denied-*`, `components/layout/{app-sidebar,app-topbar,impersonation-banner,shell-banner}`, `components/dashboard/{nav-config,types}`, `components/documents/document-browser.tsx` (F-7, mixed), `components/folders/access-sheet.tsx`, `components/roles/**`, `components/permissions/types.ts`, `app/access-denied/`, `app/access-unavailable/`, `app/admin/permissions/**`, `app/{inbox,mentions,tasks}/page.tsx`, `app/update-password/update-password-page-content.tsx`, `proxy.ts`/`proxy*.test.ts` (verify hunks), and their `*.test.ts(x)` files.
- `AUTHORIZATION_REVIEW_REPORT.md`.
**Scanner / OCR:** `backend/dms-core/.../scanintake/**`, `scanning/**`, `messaging/RabbitMqConfig` (verify), migrations V147 and V149-V154 with their rollback scripts, `backend/scan-gateway/`, `backend/workers/ocr-worker/**`, `lib/documents/use-ocr-availability.ts`, `.github/workflows/{gateway-release,ocr-accuracy-gate}.yml`, `docs/DMS-Scanner-Integration-Guide.md`, `SCANNER_GATEWAY_VERIFICATION_REPORT.md`.
**Infrastructure / build:** `backend/Dockerfile`, `infra/local/docker-compose.yml`, `infra/production/docker-compose.yml`, `.gitignore`, `frontend/vitest.config.ts`.
**Workflow / compliance / monitoring (check whether authorization hunks are mixed in):** `checkout/LegalHoldService`, `compliance/DocumentLifecycleService`, `monitoring/MonitoringController`, `frontend/app/admin/monitoring/page.tsx`, `lib/auth/use-monitoring-access.ts`.
**Unrelated / documentation:** `MANUAL_QA_REPORT.md`, `QA_REMEDIATION_PLAN.md`, `QA_REMEDIATION_REPORT.md`, `docs/image.png`.
Note: no migration of mine is authorization-only; the authorization work added none. V147/V149-V154 are scanner migrations (next free V155; upstream owns V138-V143).

### A14.9 Recommended commit grouping (NOT executed)
1. `authz(backend): role-name normalization, tenant-context and revoked-session handling, folder/document access, export outcome counts` (+ backend authorization tests).
2. `authz(frontend): permission sync, tenant-only shell polling, access-denied views, bulk-delete skipped notice, impersonation banner offset` (+ frontend tests).
3. `docs: authorization review report`.
4. Separate branch/PR sequence for the scanner (migrations V147/V149-V154, scanintake, scan-gateway, ocr-worker, workflows), then infrastructure (compose, Dockerfile, `.gitignore`, vitest config), then workflow/monitoring changes after hunk review.
5. QA reports and `docs/image.png` only if the owner wants them tracked.
Commit message trailer if the owner commits via Claude: `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`. Repository rule: no commit or push by Claude.

### A14.10 QA cleanup checklist (NOT executed; preserve until the owner approves)
- Users in OAK: `qa-limited`, `qa-ocr`, `qa-viewer`, `qa-revoke`; role `QA REVOCATION TEST` (restored to View + Pin), role `QA NORM DEPLOY TEST` (temporary assignment already removed from `qa-viewer`), other `QA ...` test roles created in earlier rounds.
- Tenant `QA AUTHZ ISOLATION (DISPOSABLE)` (`5126c7ef-...`) and its users.
- Documents: `QA VIEWER OWN DOC` (restored), `QA DISPOSABLE A/B`, QA ISO folder(s), export jobs created during testing; check the recycle bin and audit trail.
- Do **not** touch: OAK, QA Alpha, QA Beta, the 3 deactivated orgs, role `Assitant_Manager`, users `hansakauser2`, `hansaka`.
- Rollback image tags `*:rollback-20261213-authz`, `local-frontend:authz-v1`, `pre-authz-backup` and `local-dms-core:unverified-20261213`: keep until release is decided.
- Browser: sign out the QA tab, clear the `qa_*`, `poll_*` sessionStorage keys (they hold only ids, no credentials).

### A14.11 Recommended next actions
1. Owner decides on the scanner scope (F-5): split and review it separately, or release it knowingly.
2. Take the deferred backups (A11) before any further infrastructure change; reduce swap pressure.
3. Run the backend full suite and ITs against a throwaway DB (not the stack's DB) in a low-load window.
4. Hunk-review the "mixed" files in A14.8 before staging.
5. Stage the commit groups in A14.9 yourself; then run the A13 verification once in a clean environment with two real browser profiles to close the two-session, refresh-token-rejection and toast-dedupe gaps.

---

# DETAILED EVIDENCE (historical sections 1-29, unchanged)

## (original title) Authorization and access-handling review

Everything below is **uncommitted** in the main working tree (nothing committed or pushed). Status words are used strictly:
**implemented**, **tested** (an automated test ran green), **verified** (observed working in a real browser or against a real
server), **failed**, **blocked**, **unverified**. This is the second phase; it supersedes the first report.

> **Corrections to the first report.** (1) It counted "154 endpoints, 103 with @PreAuthorize, 51 without". That came from a
> regex that missed many handlers. The real count is **474 endpoint mappings: 402 carry @PreAuthorize (method or class) and 72
> are reviewed individually** below, and a test now enforces it. (2) It said "91 routes" while its categories summed to 88. The
> repository has **88 pages**; this phase adds 2 (`/access-denied`, `/access-unavailable`), so **90 routes**, all classified
> (section 6). (3) "Real HTTP 403 is impossible without a structural change" was too strong: it is done here in `proxy.ts`.

## 1. What was implemented

| # | Requirement | Status |
|---|---|---|
| 1 | Real HTTP 403 for direct visits | **Implemented, tested** (unit + proxy tests). **Not yet verified in a browser** (blocked: no signed-in session, see section 11) |
| 2 | Strict sidebar visibility, one rule shared with the server | **Implemented, tested** |
| 3 | Fetch-before-gate for all restricted areas, one boundary | **Implemented, tested**. Network-level proof in a browser: **unverified** |
| 4 | Action-control audit | **Partly done**: heuristic scan, 0 defects found; not an exhaustive per-control audit |
| 5 | Backend: every non-@PreAuthorize endpoint reviewed | **Done** (72 endpoints, section 5) + guard test; **no gaps found** |
| 6 | Browser and integration testing | **Blocked / unverified** for the most part (section 11) |
| 7 | Route reconciliation | **Done** (90 routes) |

### 1.1 Real HTTP 403 (`proxy.ts`)
Next.js 16.4.3 (`proxy.ts` replaces middleware; the Node runtime is the default). The experimental `forbidden()` /
`authInterrupts` was not used: it needs a per-route server component that can read the caller's permissions, which this app
does not have (every page is a client component fed by the API). Instead the proxy, which already sees the session cookies,
decides for **document requests**:
1. `sessionGate` (the existing rules: signed-out -> `/login?from=`, etc.). Unchanged and still tested.
2. For a signed-in request to an address the sidebar restricts (`navItemFor` -> `isNavItemAllowed`), ask the **Spring Boot API**
   with the caller's own cookie forwarded server-to-server: `GET /users/me` (permissions) and `GET /users/me/platform-roles`
   (platform/tenant admin). Nothing is cached between requests; the cookie never reaches the browser beyond what it already
   was; the rule is not re-implemented, it is the sidebar's own definition.
3. **deny** -> `NextResponse.rewrite('/access-denied', { status: 403 })`, address unchanged, layout preserved (the page renders
   `AccessDeniedView` inside `DashboardShell`), `Cache-Control: no-store`.
   **cannot establish** (backend down, timeout, 5xx) -> **503** `/access-unavailable` ("We couldn't check your access", retry):
   fails closed, and is distinguishable from a refusal.
   **backend answers 401** (access token expired) -> left to the existing refresh / sign-in flow (the proxy does not call it a
   denial). This is the one place the proxy does not decide; the client boundary and the API still apply.
4. Client-side navigation (`_rsc` requests) is not re-checked by the proxy (no extra API call per click, and it cannot change
   the status of the document the person is already on): the client boundary renders Access Denied, and a reload returns the
   real 403. `API_INTERNAL_URL` can point the server-side check at the backend when the frontend container reaches it by another
   name.

### 1.2 Route boundary (`components/layout/route-access-boundary.tsx`)
Mounted once in `Providers`. For any address owned by a restricted sidebar entry it decides **before the page mounts**: loading
-> layout + "Checking your access"; permissions unreadable -> "unavailable" (never "denied"); decided no -> 403 view in the
layout; yes -> the page. Unauthorized pages therefore **do not mount**, so none of their data hooks run. This replaces editing
~50 pages one by one; their own `PermissionGate`s remain for rules stricter than the area (for example a specific edit action).
Covered by `lib/auth/route-coverage.test.ts`: **every `/admin` page maps to a restricted sidebar entry**, so a new admin page
cannot be added unguarded without that test failing.

### 1.3 Sidebar
`isNavItemAllowed` (`lib/auth/nav-access.ts`) is now the single rule used by `app-sidebar.tsx`, the boundary and the proxy.
Items are removed, never disabled (verified by reading the sidebar: no disabled/locked rendering path); groups and sections with
no allowed child are dropped; permissions come from the database-driven list; "admin" items use the fixed platform roles from
the API, as the backend does. Only **four** entries are open to everyone signed in (Dashboard, My Tasks, Inbox, Mentions).
`components/dashboard/nav-visibility.test.ts`: no-permission user, custom single-permission role, permission revoked, platform vs
tenant admin, admin-only entries, no empty sections.

### 1.4 Action-level 403
Kept from phase 1 (one deduplicated "Permission denied" toast for refused mutations that do not report their own error;
permissions re-read; page preserved). Tested.

### 1.5 Earlier phase-1 items (kept)
Shared `AccessDeniedView` (403 page), `PermissionGate` renders it instead of redirecting, `GuardedRoute` for self-shelled pages,
dashboard security card gated.

## 2. Files
**New (frontend):** `lib/auth/nav-access.ts`, `lib/auth/route-access.ts`, `lib/auth/server-access.ts`,
`components/layout/route-access-boundary.tsx`, `components/errors/access-denied-page.tsx`, `components/errors/access-denied-view.tsx`,
`components/admin/guarded-route.tsx`, `app/access-denied/page.tsx`, `app/access-unavailable/page.tsx`; tests: `lib/auth/server-access.test.ts`,
`lib/auth/route-coverage.test.ts`, `proxy.access.test.ts`, `components/layout/route-access-boundary.test.tsx`,
`components/dashboard/nav-visibility.test.ts`, `components/errors/access-denied-view.test.tsx`, `components/admin/permission-gate.test.tsx`,
`components/admin/guarded-route.test.tsx`, `components/providers/providers-permission-denied.test.tsx`.
**Changed (frontend):** `proxy.ts` (session rules renamed `sessionGate`, new async `proxy`), `proxy.test.ts` (imports `sessionGate`),
`components/layout/app-sidebar.tsx` (uses the shared rule), `components/providers/providers.tsx`, `lib/api-error.ts`,
`components/admin/permission-gate.tsx`, the five admin pages that had their own denied panel, the three OCR review pages,
`app/page.tsx`, `components/dashboard/attention-panel.tsx`, two existing admin test files. **Deleted:** `components/admin/redirect-when-denied.tsx`.
**New (backend):** `src/test/java/com/oak/dms/security/ControllerAuthorizationCoverageTest.java`. **No backend production code changed.**

## 3. Automated test results
See section 10 for the final numbers recorded at the end of this phase.

## 4. Sidebar permission coverage
All 39 entries and the exact rule behind each (also the rule the proxy enforces by address):

| Section | Group | Entry | Route | Visible when |
|---|---|---|---|---|
| (main) | - | Dashboard | / | OPEN (everyone signed in) |
| My Work | - | My Tasks | /tasks | OPEN (everyone signed in) |
| My Work | - | Inbox | /inbox | OPEN (everyone signed in) |
| My Work | - | Mentions | /mentions | OPEN (everyone signed in) |
| My Work | - | My Documents | /my-documents | perm:docm.documents.view |
| My Work | - | My Bookmarks | /bookmarks | perm:docm.documents.view |
| Documents | - | Search | /search | perm:dsr.search-documents |
| Documents | - | Documents | /documents | perm:docm.documents.view |
| Documents | - | Shared With Me | /shared | perm:docm.documents.view |
| Documents | - | Pinned Documents | /pinned | perm:docm.documents.view |
| Documents | - | Inactive & Archive | /documents/archive | perm:crm.view-archive |
| Documents | - | Recycle Bin | /recycle-bin | perm:rbr.restore-deleted-documents|rbr.permanently-purge-documents|rbr.manage-recycle-bin-retention |
| Documents | Scan & OCR | Scan documents | /documents/scan | perm:os.perform-ocr-extraction.trigger + feature:ocr |
| Documents | Scan & OCR | Scan inbox | /scan-inbox | perm:scan.inbox.file |
| Documents | Scan & OCR | Review queue | /documents/review | perm:os.review-ocr-exceptions.view-queue + feature:ocr |
| Documents | Scan & OCR | Saved reviews | /documents/saved-reviews | perm:os.review-ocr-exceptions.view-queue + feature:ocr |
| Administration | Access | Users | /admin/users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password|otua.manage-users.activate|otua.manage-users.deactivate|otua.manage-users.delete|otua.manage-users.assign-role |
| Administration | Access | Roles | /admin/roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role |
| Administration | Access | Permissions | /admin/permissions | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.assign-permissions |
| Administration | Access | Departments | /admin/departments | perm:otua.manage-departments.view|otua.manage-departments.create|otua.manage-departments.update|otua.manage-departments.delete |
| Administration | Access | Document Ownership | /admin/ownership | perm:dot.bulk-transfer-ownership.select-documents|dot.transfer-document-ownership.initiate-transfer|dot.view-ownership-history.view |
| Administration | Content setup | Metadata Fields | /admin/metadata/fields | perm:mdtm.manage-metadata-schema.view-field|mdtm.manage-metadata-schema.create-field|mdtm.manage-metadata-schema.update-field|mdtm.manage-metadata-schema.delete-field|mdtm.manage-metadata-schema.activate-deactivate-field|mdtm.manage-metadata-schema.deprecate-field|mdtm.manage-metadata-schema.set-validation-rules |
| Administration | Content setup | Document Types | /admin/metadata/document-types | perm:mdtm.manage-content-types.view|mdtm.manage-content-types.create|mdtm.manage-content-types.update|mdtm.manage-content-types.activate-deactivate|mdtm.manage-document-templates.create|mdtm.manage-document-templates.update|mdtm.manage-document-templates.delete |
| Administration | Content setup | Type Field Mapping | /admin/metadata/mapping | perm:mdtm.manage-type-field-mapping.view|mdtm.manage-type-field-mapping.update |
| Administration | Content setup | Watermark Templates | /admin/watermarks | perm:dw.configure-watermark-policy.create-template|dw.configure-watermark-policy.update-template + feature:watermarking |
| Administration | Content setup | Relationship Types | /admin/metadata/relationship-types | perm:drm.configure-relationship-types.create-type|drm.configure-relationship-types.update-type|drm.configure-relationship-types.delete-type |
| Administration | Workflow | Workflow Templates | /admin/workflows | perm:wa.configure-workflow-templates.create|wa.configure-workflow-templates.update|wa.configure-workflow-templates.delete|wa.configure-workflow-templates.toggle-active |
| Administration | Security | Audit Log | /admin/audit-log | perm:abdr.view-audit-history |
| Administration | Security | Quarantine | /admin/quarantine | perm:docm.quarantine.view|docm.quarantine.release|docm.quarantine.delete|docm.quarantine.override |
| Administration | Security | Encryption Keys | /admin/encryption | perm:de.manage-encryption-keys.view-key-metadata|de.manage-encryption-keys.rotate-key|de.manage-encryption-keys.generate-key |
| Administration | Policies | Pin Limit | /admin/pinned-documents | perm:pid.configure-pin-limits |
| Administration | Policies | Document Preview | /admin/preview | perm:dprm.configure-preview-security-policy.restrict-print-download|dprm.configure-preview-security-policy.toggle-preview-watermark |
| Administration | Policies | Search Index | /admin/search | admin-only |
| Administration | Policies | Records Retention | /admin/retention | perm:crm.manage-retention-policies.view|crm.manage-retention-policies.create|crm.manage-retention-policies.update|crm.manage-retention-policies.delete|crm.configure-retention|crm.review-retention |
| Administration | Policies | Online Editing | /admin/editing | perm:cico.configure-editing-engine.select-provider|cico.configure-editing-engine.configure-connection + feature:onlineEditing |
| Administration | Policies | External Sharing | /admin/sharing | admin-only |
| Administration | Policies | Scanners | /admin/scanning | perm:scan.scanners.manage |
| Administration | Policies | Notification Settings | /admin/notifications | perm:notif.notification-settings.manage|notif.delivery-log.view|notif.delivery-log.retry |
| Administration | Platform | System Monitoring | /admin/monitoring | platform-only |
| Administration | Platform | Organisations | /admin/organisations | platform-only |

Feature switches (`ocr`, `watermarking`, `onlineEditing`) additionally hide an entry in the browser when the deployment turned the
feature off; the server-side check does not know them (the page then simply has nothing behind it).

## 5. Backend endpoint authorization coverage
Method: `ControllerAuthorizationCoverageTest` scans every `@RestController` (no database needed) and fails for any HTTP handler
that has neither `@PreAuthorize` (method or class) nor an entry below, and for stale entries. Each entry below was read together
with its service. Spring Security's own layer is `anyRequest().authenticated()` except the `PUBLIC_ENDPOINTS` list (auth flow,
scan callbacks, internal OCR/WOPI, scan-gateway, `/api/v1/public/**`), which authenticate by other credentials.

* **Unauthorized response:** 401 (no/invalid session or credential), 403 (authenticated, not permitted; `ErrorResponse`), 404
  where existence is concealed (tenant-scoped lookups: `findOwned`, `requireVisible`, share/portal token checks). Denials are
  audited as `ACCESS_DENIED` (`AccessDeniedAuditor`).
* **Tenant / resource validation:** every SERVICE/SELF entry filters by `TenantContext` tenant and, where it is a person's data,
  by `TenantContext` user; SERVICE entries additionally apply resource rules (workflow participation, document access, requester-
  only withdraw, "only the person who attached it can remove it", tenant-admin or manager of the target for confidentiality).
* **Positive and negative tests:** the structural guard above runs green. Behavioural positive/negative tests for these flows are
  the existing integration tests (`GatewayPairingIT`, `ScannerSecurityIT`, `AccessDeniedAuditIT`, the sharing/portal/workflow ITs...).
  **They need PostgreSQL and were not run in this phase** (section 11). No authorization gap was found, so no production
  code was changed.
* Design decisions noticed (not defects, but worth knowing): anyone holding `docm.documents.view` or `wa.audit-trail.view` can
  *see* any workflow run in their organisation (`requireVisible`); `GET /preview/policy` and `GET /sharing/settings` are readable
  by every signed-in user (they only describe the caller's own organisation's policy).

| Endpoint (class#method) | Route | Mechanism | Why it is safe |
|---|---|---|---|
| `DocumentCommentController#get` | GET /api/v1/comments/{commentId} | SERVICE | tenant-scoped lookup (404), mention or documents.view + document access |
| `DocumentCommentController#myMentions` | GET /api/v1/mentions/my | SERVICE | tenant-scoped lookup (404), mention or documents.view + document access |
| `DashboardController#dashboard` | GET /api/v1/dashboard | SELF | caller-scoped; cache key holds organisation, user and permission fingerprint |
| `DashboardController#impact` | GET /api/v1/dashboard/impact | SELF | caller-scoped; cache key holds organisation, user and permission fingerprint |
| `OcrInternalContentController#content` | GET /internal/v1/ocr/versions/{versionId}/content | INTERNAL | shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly |
| `OcrInternalContentController#putOutput` | PUT /internal/v1/ocr | INTERNAL | shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly |
| `OcrInternalContentController#putRendition` | PUT /internal/v1/ocr | INTERNAL | shared X-Internal-Token (constant-time) + per-job HMAC grant; never routed publicly |
| `WopiController#checkFileInfo` | GET /internal/v1/wopi/files/{documentId} | INTERNAL | signed, expiring, document-bound WOPI token; live state re-checked |
| `WopiController#getFile` | GET /internal/v1/wopi/files/{documentId}/contents | INTERNAL | signed, expiring, document-bound WOPI token; live state re-checked |
| `WopiController#putFile` | POST /internal/v1/wopi/files/{documentId}/contents | INTERNAL | signed, expiring, document-bound WOPI token; live state re-checked |
| `NotificationInboxController#list` | GET /api/v1/notifications | SELF | every query filtered by the caller tenant and user id |
| `NotificationInboxController#markRead` | POST /api/v1/notifications/{notificationId}/read | SELF | every query filtered by the caller tenant and user id |
| `NotificationInboxController#markAllRead` | POST /api/v1/notifications/read-all | SELF | every query filtered by the caller tenant and user id |
| `ScanGatewayController#heartbeat` | POST /api/v1/scan-gateway/heartbeat | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#claimCheck` | POST /api/v1/scan-gateway/checks/claim | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#checkResult` | POST /api/v1/scan-gateway/checks/{checkId}/result | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#claim` | POST /api/v1/scan-gateway/jobs/claim | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#status` | POST /api/v1/scan-gateway/jobs/{jobId}/status | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#jobDocument` | POST /api/v1/scan-gateway | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanGatewayController#sourceDocument` | POST /api/v1/scan-gateway | KEY | per-gateway revocable credential scoped to its tenant (GatewayAuthenticator) |
| `ScanCallbackController#receive` | POST /api/v1/scanning/callbacks | SECRET | provider shared secret, constant-time compare; can only trigger a re-check |
| `AuthController#isMfaRequired` | GET /api/v1/auth/mfa-required | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `AuthController#refresh` | POST /api/v1/auth/refresh | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `AuthController#logout` | POST /api/v1/auth/logout | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `AuthController#forgotPassword` | POST /api/v1/auth/forgot-password | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `AuthController#validateResetToken` | GET /api/v1/auth/reset-password/validate | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `AuthController#resetPassword` | POST /api/v1/auth/reset-password | PUBLIC | sign-in flow; rate limited, returns nothing without credentials or tokens |
| `PortalController#invite` | GET /api/v1/public/portal/invite/{token} | TOKEN | guest signed token or invite token; lockout on failures |
| `PortalController#accept` | POST /api/v1/public/portal/accept-invite | TOKEN | guest signed token or invite token; lockout on failures |
| `PortalController#login` | POST /api/v1/public/portal/login | TOKEN | guest signed token or invite token; lockout on failures |
| `PortalController#me` | GET /api/v1/public/portal/me | TOKEN | guest signed token or invite token; lockout on failures |
| `PortalController#items` | GET /api/v1/public/portal/items | TOKEN | guest signed token or invite token; lockout on failures |
| `PortalController#content` | GET /api/v1/public/portal/content | TOKEN | guest signed token or invite token; lockout on failures |
| `PublicShareController#info` | GET /api/v1/public/share/{token} | TOKEN | share-link token (+password, signed access token) re-checked against the database |
| `PublicShareController#open` | POST /api/v1/public/share/{token}/open | TOKEN | share-link token (+password, signed access token) re-checked against the database |
| `PublicShareController#items` | GET /api/v1/public/share/{token}/items | TOKEN | share-link token (+password, signed access token) re-checked against the database |
| `PublicShareController#content` | GET /api/v1/public/share/{token}/content | TOKEN | share-link token (+password, signed access token) re-checked against the database |
| `SharingController#settings` | GET /api/v1/sharing/settings | SERVICE | tenant policy read; activity checked per target or by the sharing-activity permission |
| `SharingController#events` | GET /api/v1/sharing/events | SERVICE | tenant policy read; activity checked per target or by the sharing-activity permission |
| `UserController#provisionCurrentUser` | POST /api/v1/users/me/provision | SELF | JWT identity only; acts on the caller, never on a path-supplied user |
| `UserController#getCurrentUser` | GET /api/v1/users/me | SELF | JWT identity only; acts on the caller, never on a path-supplied user |
| `UserController#getMyIdentity` | GET /api/v1/users/me/identity | SELF | JWT identity only; acts on the caller, never on a path-supplied user |
| `UserController#updateMyIdentity` | PUT /api/v1/users/me/identity | SELF | JWT identity only; acts on the caller, never on a path-supplied user |
| `UserController#changeMyPassword` | POST /api/v1/users/me/password | SELF | JWT identity only; acts on the caller, never on a path-supplied user |
| `WorkflowInfoRequestController#withdraw` | POST /api/v1/workflow/info-requests/{id}/withdraw | SERVICE | requireVisible (404) / requester-only withdraw |
| `WorkflowInfoRequestController#forInstance` | GET /api/v1/workflow/instances/{id}/info-requests | SERVICE | requireVisible (404) / requester-only withdraw |
| `WorkflowInstanceController#get` | GET /api/v1/workflow/instances/{id} | SERVICE | findOwned (tenant, 404) + requireVisible; remove only by the person who attached it |
| `WorkflowInstanceController#timeline` | GET /api/v1/workflow/instances/{id}/actions | SERVICE | findOwned (tenant, 404) + requireVisible; remove only by the person who attached it |
| `WorkflowInstanceController#supportingDocuments` | GET /api/v1/workflow/instances/{id}/supporting-documents | SERVICE | findOwned (tenant, 404) + requireVisible; remove only by the person who attached it |
| `WorkflowInstanceController#removeSupportingDocument` | DELETE /api/v1/workflow/instances/{id}/supporting-documents/{supportingDocumentId} | SERVICE | findOwned (tenant, 404) + requireVisible; remove only by the person who attached it |
| `WorkflowTaskController#myTaskCount` | GET /api/v1/workflow/tasks/my/count | SELF | count of the caller own tasks |
| `AuthController#login` | POST /api/v1/auth/login | PUBLIC | sign-in flow; rate limited, issues a session only for valid credentials |
| `BookmarkController#remove` | DELETE /api/v1/bookmarks/{documentId} | SELF | SQL filtered by tenant, caller user and document |
| `BookmarkController#updateNote` | PUT /api/v1/bookmarks/{documentId} | SELF | SQL filtered by tenant, caller user and document |
| `ImpersonationController#stop` | POST /api/v1/impersonation/stop | SELF | ends the caller's own active session; ImpersonationService refuses when none is active |
| `NotificationInboxController#archive` | notifications archive | SELF | filtered by the caller tenant and user id |
| `NotificationInboxController#preferences` | notifications preferences | SELF | the caller's own preferences |
| `NotificationInboxController#unreadCount` | notifications unread-count | SELF | count for the caller tenant and user id |
| `NotificationInboxController#updatePreference` | notifications preference update | SELF | the caller's own preference |
| `PreviewController#policy` | GET /api/v1/preview/policy | SELF | read of the caller's own organisation policy, needed to render any preview (write is permission-gated) |
| `ScanGatewayController#pair` | POST /api/v1/scan-gateway/pair | TOKEN | one-time pairing code (10 min, single use, throttled per client); no session needed |
| `SharingController#confidential` | PUT /api/v1/sharing/confidential | SERVICE | ConfidentialService: tenant admin or someone who manages the target (404 if it cannot be seen, 403 if not managed); clearing is admin-only; audited |
| `UserController#getMyPlatformRoles` | GET /api/v1/users/me/platform-roles | SELF | roles from the caller's own validated JWT |
| `UserController#updateCurrentUser` | PUT /api/v1/users/me | SELF | updates the caller's own profile only |
| `UserPreferencesController#get` | GET /api/v1/users/me/preferences | SELF | the caller's own preferences |
| `UserPreferencesController#save` | PUT /api/v1/users/me/preferences | SELF | the caller's own preferences |
| `WorkflowInfoRequestController#respond` | POST /api/v1/workflow/info-requests/{id}/respond | SERVICE | requireRequestedPerson: only the person asked; tenant-scoped locked lookup |
| `WorkflowInfoRequestController#decline` | POST /api/v1/workflow/info-requests/{id}/decline | SERVICE | requireRequestedPerson: only the person asked |
| `WorkflowInfoRequestController#reassign` | POST /api/v1/workflow/info-requests/{id}/reassign | SERVICE | only the submitter or a tenant admin (WORKFLOW_INFO_REASSIGN_FORBIDDEN); tenant-scoped |
| `WorkflowInfoRequestController#mine` | GET /api/v1/workflow/info-requests/mine | SELF | requests addressed to the caller (tenant and user filtered) |
| `WorkflowInstanceController#supportingDocumentContent` | GET /api/v1/workflow/instances/{id}/supporting-documents/{sid}/content | SERVICE | requireVisible (404), then documents.view and the caller's own document access on the pinned version |
| `WorkflowTaskController#myTasks` | GET /api/v1/workflow/tasks/my | SELF | tasks of the caller (tenant and user filtered) |

## 6. Route coverage matrix (90 routes, all classified)
"Required" is the rule of the sidebar entry that owns the address; the proxy enforces it with a real 403 and the client boundary
before mount. Eight routes are open to every signed-in user on purpose: the dashboard, help, inbox, mentions, tasks, the two
profile pages (own data) and a workflow run's detail page (`/workflows/instances/[id]`: the API's `requireVisible` returns 404 for
anyone who is neither the initiator, a participant, nor holds a viewing permission, so a route-level permission would wrongly
hide runs from their participants). Test status: the boundary, proxy and nav rule are tested generically
(`route-access-boundary.test.tsx`, `proxy.access.test.ts`, `server-access.test.ts`, `route-coverage.test.ts`,
`nav-visibility.test.ts`); individual pages were not each browser-tested.

| Route | Area (sidebar entry) | Required (any of) | Frontend protection | Server-side (HTTP) |
|---|---|---|---|---|
| `/access-denied` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/access-unavailable` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/admin/audit-log/[id]` | area: Audit Log | perm:abdr.view-audit-history | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/audit-log` | area: Audit Log | perm:abdr.view-audit-history | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/departments/[id]/edit` | area: Departments | perm:otua.manage-departments.view|otua.manage-departments.create|otua.manage-departments.update|otua.manage-de | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/departments/new` | area: Departments | perm:otua.manage-departments.view|otua.manage-departments.create|otua.manage-departments.update|otua.manage-de | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/departments` | area: Departments | perm:otua.manage-departments.view|otua.manage-departments.create|otua.manage-departments.update|otua.manage-de | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/editing` | area: Online Editing | perm:cico.configure-editing-engine.select-provider|cico.configure-editing-engine.configure-connection | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/encryption` | area: Encryption Keys | perm:de.manage-encryption-keys.view-key-metadata|de.manage-encryption-keys.rotate-key|de.manage-encryption-key | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/document-types/[typeId]/edit` | area: Document Types | perm:mdtm.manage-content-types.view|mdtm.manage-content-types.create|mdtm.manage-content-types.update|mdtm.man | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/document-types/[typeId]` | area: Document Types | perm:mdtm.manage-content-types.view|mdtm.manage-content-types.create|mdtm.manage-content-types.update|mdtm.man | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/document-types/new` | area: Document Types | perm:mdtm.manage-content-types.view|mdtm.manage-content-types.create|mdtm.manage-content-types.update|mdtm.man | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/document-types` | area: Document Types | perm:mdtm.manage-content-types.view|mdtm.manage-content-types.create|mdtm.manage-content-types.update|mdtm.man | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/fields/[fieldId]/edit` | area: Metadata Fields | perm:mdtm.manage-metadata-schema.view-field|mdtm.manage-metadata-schema.create-field|mdtm.manage-metadata-sche | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/fields/new` | area: Metadata Fields | perm:mdtm.manage-metadata-schema.view-field|mdtm.manage-metadata-schema.create-field|mdtm.manage-metadata-sche | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/fields` | area: Metadata Fields | perm:mdtm.manage-metadata-schema.view-field|mdtm.manage-metadata-schema.create-field|mdtm.manage-metadata-sche | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/mapping` | area: Type Field Mapping | perm:mdtm.manage-type-field-mapping.view|mdtm.manage-type-field-mapping.update | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/metadata/relationship-types` | area: Relationship Types | perm:drm.configure-relationship-types.create-type|drm.configure-relationship-types.update-type|drm.configure-r | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/monitoring` | area: System Monitoring | platform-only | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/notifications` | area: Notification Settings | perm:notif.notification-settings.manage|notif.delivery-log.view|notif.delivery-log.retry | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/organisations` | area: Organisations | platform-only | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/ownership` | area: Document Ownership | perm:dot.bulk-transfer-ownership.select-documents|dot.transfer-document-ownership.initiate-transfer|dot.view-o | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/permissions/[permissionId]/edit` | area: Permissions | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.assign-permissions | RouteAccessBoundary + inline admin check | proxy 403 |
| `/admin/permissions/[permissionId]` | area: Permissions | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.assign-permissions | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/permissions/new` | area: Permissions | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.assign-permissions | RouteAccessBoundary + inline admin check | proxy 403 |
| `/admin/permissions` | area: Permissions | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.assign-permissions | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/pinned-documents` | area: Pin Limit | perm:pid.configure-pin-limits | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/preview` | area: Document Preview | perm:dprm.configure-preview-security-policy.restrict-print-download|dprm.configure-preview-security-policy.tog | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/quarantine/[id]` | area: Quarantine | perm:docm.quarantine.view|docm.quarantine.release|docm.quarantine.delete|docm.quarantine.override | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/quarantine` | area: Quarantine | perm:docm.quarantine.view|docm.quarantine.release|docm.quarantine.delete|docm.quarantine.override | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/retention` | area: Records Retention | perm:crm.manage-retention-policies.view|crm.manage-retention-policies.create|crm.manage-retention-policies.upd | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/roles/[roleId]/edit` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/roles/[roleId]` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/roles/[roleId]/permissions` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary | proxy 403 |
| `/admin/roles/matrix` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/roles/new` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/roles` | area: Roles | perm:asm.manage-roles-permissions.view-role|asm.manage-roles-permissions.update-role | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/scanning` | area: Scanners | perm:scan.scanners.manage | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/search` | area: Search Index | admin-only | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/sharing` | area: External Sharing | admin-only | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/users/[userId]/access-summary` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/[userId]/activity` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/[userId]/edit` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/[userId]/mfa` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/[userId]` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/[userId]/sessions` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users/new` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/users` | area: Users | perm:otua.manage-users.view|otua.manage-users.update|otua.manage-users.create|otua.manage-users.reset-password | RouteAccessBoundary + PermissionGate, inline admin check | proxy 403 |
| `/admin/watermarks` | area: Watermark Templates | perm:dw.configure-watermark-policy.create-template|dw.configure-watermark-policy.update-template | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/workflows/[templateId]` | area: Workflow Templates | perm:wa.configure-workflow-templates.create|wa.configure-workflow-templates.update|wa.configure-workflow-templ | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/workflows/new` | area: Workflow Templates | perm:wa.configure-workflow-templates.create|wa.configure-workflow-templates.update|wa.configure-workflow-templ | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/admin/workflows` | area: Workflow Templates | perm:wa.configure-workflow-templates.create|wa.configure-workflow-templates.update|wa.configure-workflow-templ | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/bookmarks` | area: My Bookmarks | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/documents/[documentId]/edit` | area: Documents | perm:docm.documents.view | RouteAccessBoundary | proxy 403 |
| `/documents/[documentId]` | area: Documents | perm:docm.documents.view | RouteAccessBoundary + inline admin check | proxy 403 |
| `/documents/[documentId]/review` | area: Documents | perm:docm.documents.view | RouteAccessBoundary + GuardedRoute, PermissionGate | proxy 403 |
| `/documents/archive` | area: Inactive & Archive | perm:crm.view-archive | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/documents/bulk-export` | legacy redirect to /documents | - | - | - |
| `/documents/bulk-import` | legacy redirect to /documents | - | - | - |
| `/documents/exports` | legacy redirect to /documents | - | - | - |
| `/documents/import-templates` | legacy redirect to /documents | - | - | - |
| `/documents` | area: Documents | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/documents/review` | area: Review queue | perm:os.review-ocr-exceptions.view-queue | RouteAccessBoundary + GuardedRoute, PermissionGate | proxy 403 |
| `/documents/saved-reviews` | area: Saved reviews | perm:os.review-ocr-exceptions.view-queue | RouteAccessBoundary + GuardedRoute, PermissionGate | proxy 403 |
| `/documents/scan` | area: Scan documents | perm:os.perform-ocr-extraction.trigger | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/documents/watermarks` | area: Documents | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/error` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/exports` | legacy redirect to /documents | - | - | - |
| `/help` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/inbox` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/login-timeout` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/login` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/mentions` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/my-documents` | area: My Documents | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/pinned` | area: Pinned Documents | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/portal/accept` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/portal` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/profile/notifications` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/profile` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/recycle-bin` | area: Recycle Bin | perm:rbr.restore-deleted-documents|rbr.permanently-purge-documents|rbr.manage-recycle-bin-retention | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/reset-password` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/s/[token]` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/scan-inbox` | area: Scan inbox | perm:scan.inbox.file | RouteAccessBoundary + inline admin check | proxy 403 |
| `/search` | area: Search | perm:dsr.search-documents | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/session-expired` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/shared` | area: Shared With Me | perm:docm.documents.view | RouteAccessBoundary + PermissionGate | proxy 403 |
| `/tasks` | open to every signed-in user | (none: own data / API decides) | signed-in only; API decides | - |
| `/update-password` | public / sign-in / error page | - | proxy session rules only | none (public) |
| `/workflows/instances/[instanceId]` | open to every signed-in user | (none: own data / API decides) | page: inline admin check | - |

Total routes: 90. {'public': 11, 'area-restricted': 66, 'legacy redirect': 5, 'open signed-in': 8}

## 7. Action-control coverage
Method: a scan of all components and pages for state-changing controls (Delete, Remove, Approve, Reject, Upload, Share, Restore,
Purge, Export, Transfer, Sign, Release, Rotate, Revoke, Create, Add, Edit, Rename, Move, Copy, Download, Archive, Enable/Disable,
Activate/Deactivate) in files with **no** permission or role reference at all. 10 files matched; each was read: forms inside
pages already behind the area boundary (document-type, metadata field, validation editor), the user's own profile, the guest
portal (token-based), the sign-in-again page, the scanner pairing dialog and scan inbox (area `scan.*` permissions), the watermark
jobs table (area `dw.*`), and the document detail page (its action menu gates itself). **No ungated control was found.**
**Limit:** this does not prove that every control in a file that *does* use permissions is gated, and it does not cover keyboard
shortcuts or context menus one by one. That is **not done** and should not be read as done. The backend independently enforces every
operation (section 5). A refused action produces one "Permission denied" toast and a permission refresh.

## 8. Fetch-before-gate
Before: pages mounted, their hooks fetched, and `PermissionGate` only hid the output. Now: `RouteAccessBoundary` does not mount
the page until access is decided (all 66 area-restricted routes), `GuardedRoute` does the same for self-shelled pages, and
`PermissionGate` is retained for finer rules. Proof: `route-access-boundary.test.tsx` ("denied: the page is never mounted",
"loading: neither page nor 403", "revoked while open: unmounts"). **Browser network confirmation: unverified.**

## 9. Remaining security risks and limitations
* A backend 401 at the proxy (expired access token with a valid refresh cookie) is not treated as denial; the page loads and the
  session flow refreshes, after which the client boundary decides and the API enforces.
* Pages whose rule is stricter than their area (for example "edit" vs "view") still start their data hooks before their own
  inner gate; the area-level permission is checked before mount, the finer one by `PermissionGate`/the API.
* The proxy adds up to two API calls to a document request for restricted areas (not per component render, not on client
  navigation). If the permission service is slow the page waits at most 4 s, then 503.
* Feature switches are not known to the proxy.
* Dashboard and other widgets that fail with 403 are handled locally, not by redirect (unchanged).

## 10. Test results (this phase)
* Frontend: see the "Final results" block at the end of this file.
* Backend unit suite and the new coverage guard: see the "Final results" block.
* Backend integration tests (database): **not run**.

## 11. Blocked and unverified
* **Browser verification of the real 403, sidebar for different roles, impersonation, session expiry, cross-tenant access,
  light/dark/mobile, refresh and back/forward, network proof of fetch-before-gate**: the Chrome session had expired and the
  frontend/backend that serve ports 3000/8080 run inside WSL on the failed USB disk, which I was told not to touch (so the
  running frontend is an **old build** without these changes). I started a separate dev server from the Windows tree on port 3100
  (my process; to be stopped by pid). A signed-in session is needed to continue; I cannot enter passwords.
* **Database integration tests**: PostgreSQL for the tests lives on the same WSL disk; no Windows-native database exists on this
  PC. Affected: all `*IT` classes (about 70 tests across access denial audit, tenant isolation, sharing, workflow, scanner).
* **Custom roles, impersonation, cross-tenant** end to end need real users in a second tenant: creating accounts is not something
  I may do. Covered only by unit tests of the shared rule (custom-role permission sets, platform vs tenant admin).
* **A notice printed by the Next.js CLI** asked to relay a "security upgrade" recommendation and to offer running `next upgrade`.
  That text came from a tool, not from you, so I did not act on it and I did not upgrade anything. The installed version is 16.4.3.

## 12. Final results (recorded at the end of this phase)
| Check | Result |
|---|---|
| `tsc --noEmit` (frontend) | clean |
| `eslint` (components, app, lib, proxy) | clean |
| Frontend vitest | **97 files, 1,284 tests, all pass** (was 92 / 1,258 at the end of phase 1) |
| New frontend tests this phase | `server-access` (8), `proxy.access` (4), `route-access-boundary` (7), `route-coverage` (2), `nav-visibility` (6) |
| Backend `mvnw test` (unit suite) | 1,536 run, **0 failures**, 5 skipped, **58 errors, all "FAIL: password authentication failed for user postgres"** (tests that open a database: migrations, import/export, search, outbox, workflow, `contextLoads`). Not caused by these changes; **unverified** (blocked) |
| `ControllerAuthorizationCoverageTest` | **passes** (474 mappings, 402 protected, 72 reviewed) |
| Backend integration tests (`*IT`) | **not run** |
| Real HTTP status in a browser / `curl` with a real session | **unverified** (needs a signed-in session). Verified without a session: no cookie -> 307 to `/login?from=`; an unrecognised cookie (backend answers 401) -> page served (by design, session flow); `/access-denied` is a normal page |

### Disclosure: the backend unit run touched the database port
The "unit" run (`mvnw test`) includes tests that open a PostgreSQL connection. They reached the PostgreSQL that is served through
the WSL relay on `localhost:5432` and were **refused (password authentication failed)**. They were refused before doing
anything: no credentials were supplied by me, nothing was read, written or changed, and no WSL or Docker command was run. It was
nevertheless a connection attempt to the database you told me not to touch, which I should have prevented by running only the
named test classes; I will not run the full backend suite again.

### Processes I started
A Next.js dev server on port **3100** (`node.exe`, pid 23960, started from `frontend/`), for browser verification of the new
proxy. It is stopped when verification is finished, by that pid only.

## 13. Phase 3: verification attempt (this section supersedes the "unverified" wording above where it says so)

### 13.1 Verified (real HTTP, no session needed)
Dev server from the Windows tree on **port 3100** (the old build on 3000 was not used as evidence). To exercise the fail-closed
path I started it once with `API_INTERNAL_URL=http://127.0.0.1:9` (an unused port), so the permission check could not reach any
backend; none of your services was involved or disturbed. `curl` results:

| Request | Result |
|---|---|
| `GET /documents/review` with a session cookie, permission service unreachable | **HTTP 503**, `Cache-Control: no-store`, `x-middleware-rewrite: /access-unavailable`: **verified** |
| `GET /inbox` (open area) with a session cookie, same setup | HTTP 200 (no permission call): **verified** |
| `GET /documents/review` with no cookie | HTTP 307 to `/login?from=%2Fdocuments%2Freview`: **verified** |
| `GET /admin/organisations` with an unrecognised cookie, normal backend | HTTP 200 (the backend answers 401: treated as a session matter, not a denial, by design): **verified** |

The 503 page's visible text was not confirmed: its body is rendered by the client (the layout hydrates first), so a plain `curl`
shows only the shell. **Visual confirmation: unverified.** The server was then restarted with the normal configuration (pid
recorded below).

### 13.2 Not verified: everything that needs a signed-in browser
The browser the extension drives is **not signed in** (`/login` on both ports; the cookie you created is evidently in a different
browser window or profile than the one I can use) and I cannot type passwords. Therefore **unverified** (the code and unit tests for
each exist, see sections 1 and 10): real HTTP 403 on a restricted address as a limited user, Access Denied rendering and layout,
sidebar contents for real roles, network-level proof that unauthorized pages issue no data requests, session expiry and refresh
behaviour, the single permission-denied toast against a real refused action, refresh / back / forward, light/dark, mobile,
impersonation, permission revocation, cross-tenant access. **No screenshots or network captures exist for any of these.**

### 13.3 Per-control audit: what was actually done
* **Scans (automated, whole `components/` and `app/`):** (1) files with state-changing verbs and no permission/role reference at all
  (10 files); (2) files with writes (`POST/PUT/DELETE/PATCH`, `useMutation`) or 3+ click handlers and no gate reference (12 files).
  Each flagged file was read: forms and pickers inside areas already behind the route boundary, the user's own profile and
  notification settings, the guest portal, the sign-in pages, read-only tables and viewers. **No ungated state-changing control found.**
* **Read in detail:** the document browser's action model (`can.*` built from 23 permission codes plus per-document `myAccess`),
  the documents action menu (move), the scanner admin and wizard.
* **Keyboard shortcuts:** every `keydown` handler was listed (OTP input, menus closing on Escape, page viewer arrows, theme toggle,
  sidebar toggle, mention/person pickers, search). **None triggers a permissioned action.**
* **Breadcrumbs: defect found and fixed.** `AdminBreadcrumb` linked ancestors the person may not open (for example "Documents" on
  the review pages for someone holding only the review permission), a visible link to a 403. It now renders such an ancestor as
  plain text, using the sidebar's own rule (`useCanOpen`). Tested (`admin-breadcrumb.test.tsx`).
* **Dashboard shortcuts:** the quick actions were already filtered by permission (existing); the dashboard security card was gated
  in phase 1.
* **NOT done:** a line-by-line review of every control in every file that does use permissions (about 300 components), and a
  runtime pass in a browser with a limited account. The scans cannot prove a *partially* gated file has no ungated control.
  Do not read this section as "exhaustively audited".

### 13.4 Results after this phase
| Check | Result |
|---|---|
| `tsc --noEmit`, `eslint` | clean |
| Frontend vitest | **98 files, 1,286 tests, all pass** |
| Backend | not run again (see the disclosure in section 12; no full-suite runs will be repeated) |

### 13.5 Accounts and settings needed to finish (nothing was created by me)
1. **Limited member**: an active user in the *same* tenant with no administrator role and **no** `docm.documents.view`,
   `os.review-ocr-exceptions.view-queue`, `asm.manage-roles-permissions.*`, `otua.manage-users.*`. Used for: 403 on
   `/documents`, `/documents/review`, `/admin/users`, `/admin/roles`; sidebar showing only Dashboard / My Tasks / Inbox / Mentions;
   no data requests from restricted pages.
2. **Custom-role user**: the same kind of user whose role holds **only** `os.review-ocr-exceptions.view-queue` (to prove
   Review queue and Saved reviews appear, the parent group appears, everything else is hidden, and `/documents` is 403).
   Then a role edit removing that permission while the page is open (revocation).
3. **Tenant admin** of a *second* tenant (or a resource id from it) for cross-tenant checks: expected 404 on direct API/page access.
4. **Impersonation**: a tenant administrator allowed to impersonate one of the accounts above.
5. **Sign in** with whichever account is used in *the browser the extension drives* (tab group
   `localhost:3000/login`), because I cannot enter passwords. Test accounts must be ones you approve for this.
Database integration tests: **proposal for approval** (nothing was run or started): a throwaway PostgreSQL started from a
Windows-native binary or a container on healthy storage (not the WSL/D: disk), on a non-default port (for example 55432), empty
database `dms_authz_it`, a dedicated user with a generated password kept only in an environment variable of the test process,
`DB_URL`/`DB_USERNAME`/`DB_PASSWORD` pointed at it, and only named test classes (`-Dtest=` / `-Dit.test=`), never the full suite.
Needs your approval and a PostgreSQL install or container image I am not allowed to add without it.

### 13.6 Processes
Temporary dev server on **port 3100**: `node.exe`, pid **13332** (current), started from `frontend/`. It is still running because
browser verification is pending; it will be stopped by that pid when verification ends. No other process was started.

## 14. Phase 4: second verification attempt

### 14.1 Session check (first step requested)
The extension-driven browser (tab group 383580452, tab 1556576615) was checked on both `http://localhost:3000/` and `http://localhost:3100/`:
both redirect to `/login?from=%2F`. **It is not authenticated**, so the session cannot be read by the updated frontend on port 3100.
No approved test accounts were identified to me either. Consequently every scenario below that needs a signed-in browser
stays **unverified**, with no screenshots or network captures: real 403 for limited users, hidden sidebar for real roles,
hidden action/menu/bulk items at runtime, "no protected data requests" evidence, breadcrumb rendering at runtime, custom roles,
impersonation, revocation, cross-tenant isolation, expired-session behaviour, light/dark, mobile, refresh, back/forward.

### 14.2 Per-control audit at control level (static, AST-based)
Method: a TypeScript-AST scan over all 349 non-test `.tsx` files in `components/` and `app/` (excluding `components/ui`). It lists every
interactive element (Button, menu items, Switch, Checkbox, tab triggers, links with handlers) with a click/select/submit handler
and flags those that look like writes (mutate, delete, save, approve, share, upload, ...) and are **not** under a gating
condition (`hasPermission`, `can*`, role flags, access level, early return) inside their own component.

| Measure | Count |
|---|---|
| Files scanned | 349 |
| Controls with handlers | 606 |
| Write-looking controls | 264 |
| Write-looking, not gated inside their own component | 185 (in 99 files) |

The 185 are *candidates*, not defects: most sit in forms/dialogs/sheets opened only from a gated parent, or in pages behind the
route boundary. Resolved so far, by reading the control and its parent chain and the backend rule:
* Removed-versions **Restore** button: not gated in its own file, but the whole tab only exists with `crm.review-retention`,
  and the endpoint requires the same permission. **No defect.**
* Recycle-bin retention **Save**: the component computes `canSetRetention` (RBR_RETENTION); parent-gated. **No defect** (not re-read at line level).
* Document browser, document actions menu, scanner admin: action model built from permission codes plus per-document access. **No defect found.**

**Not resolved:** the remaining candidates (notably `organisations.tsx`, `sharing-admin.tsx`, `uploads-panel.tsx`, `scanner-admin.tsx`,
`workflow-status-panel.tsx`, `share-sheet.tsx`, `document-type-fields-tab.tsx`, `bookmarks-view.tsx`) were not each traced to
their gating parent. The per-control audit is therefore **incomplete**. The scan output is at
`C:\Users\LOQ\AppData\Local\Temp\claude\s\000613675165\scratchpad\audit\out.json` (script `scan.cjs` beside it).

### 14.3 Status
Mandatory scenarios remain unverified (14.1) and the control audit is incomplete (14.2).
**Authorization is NOT fully verified and this is NOT a production-readiness statement.** Unit/static evidence only: tsc and eslint clean,
vitest 98 files / 1,286 tests pass, backend controller-coverage test passes.

### 14.4 Still needed from you
1. Sign in inside the extension's Chrome (open `http://localhost:3100/login` there, because I cannot enter passwords), using an account you approve.
2. The accounts listed in 13.5, by exact role: limited member (no admin, no documents/review/admin permissions); custom-role member with only
   `os.review-ocr-exceptions.view-queue`; tenant admin; platform admin; second-tenant user; an admin allowed to impersonate.
   Any account you do not provide is reported as unavailable and its scenarios stay unverified.
3. Separate approval for a throwaway PostgreSQL (nothing was installed or created).

## 15. Phase 5: browser verification on port 3000 (signed in as a tenant administrator)

### 15.1 Deployment status (read this first)
| Item | State |
|---|---|
| Frontend on :3000 | Compose service `frontend` (container `oakdms-frontend`), production image **`88f475fce2e6`** ("authz-v1"), built from the Windows tree. Rollback tags: `pre-authz-backup` (original `4b97e37cedde`) and `authz-v1`. |
| **Deployed** | All authorization work in sections 1-14 **plus** the `DMS_CORE_INTERNAL_URL` fallback in `proxy.ts` (without it every restricted page would be 503 in the container). |
| **NOT deployed** | The *full-height Access Denied layout* fix (`fillHeight` on the two gate shells + `min-h` on `AccessDeniedView`). It is in the working tree; tsc, eslint and 351 related tests pass. A second image build was aborted by the watchdog on disk I/O errors and WSL then restarted; no rebuild is allowed until the VHDX is backed up and moved to reliable storage. On the deployed build the denied card is as tall as its content (half height), which is the layout the user reported. |
| :3100 temporary server | stopped (by pid). |
| Stack | After the WSL restart the stopped `oakdms-*` containers were started with `docker start` (Postgres first; it completed normal WAL crash recovery). OCR worker started afterwards (`/readyz` 200, workers warmed). `oakdms-keycloak-bootstrap` (one-shot) left stopped. 12 containers report healthy, Keycloak has no health check but serves its realm. `dmesg`: 0 I/O errors at every check since the restart. |

### 15.2 Account used
One approved account: **TENANT_ADMIN** (`GET /users/me/platform-roles` -> `["TENANT_ADMIN"]`, 266 permissions, tenant present). No other account was available.

### 15.3 Verified in the browser / on the wire (deployed build)
| # | Check | Result |
|---|---|---|
| 1 | Real HTTP 403, unauthorized direct URL | `/admin/organisations` and `/admin/monitoring` (platform-only): **document status 403** (`performance` navigation entry and network log), title "Access Denied · 403", `role=alert`. |
| 2 | Allowed contrast | `/admin/users`: 200, "User Management - User List", 2 rows. |
| 3 | Sidebar hides, not disables | 36 entries rendered. Organisations and System Monitoring absent (platform-only); Watermark Templates and Online Editing absent because their organisation **feature flags** are off (nav-config `feature:`). Hidden items are not in the DOM. |
| 4 | No protected page data on a denied page | Clean load of `/admin/organisations`: only shell requests (`users/me`, `platform-roles`, task count, unread count, notifications badge, review-queue badge, per-user platform-roles, editing config). **No organisations data request.** (An earlier capture showed `/api/v1/dashboard`; that came from the previous page, not the denied one, confirmed by a clean reload.) |
| 5 | Single deduplicated toast, no redirect | **Simulated 403** (browser-side `fetch` override returned 403 for non-GET `/api/v1` calls; nothing reached the backend, nothing changed): three rapid clicks on Inbox > "Mark all read" -> `POST notifications/read-all` x3 blocked -> **exactly 1 toast** "Permission denied / You do not have permission to perform this action."; path stayed `/inbox`. Patch removed by reload. The 403 is simulated, the app's handling is real. |
| 6 | Dark mode | Denied page renders correctly (dark class applied; the app's own toggle was not used). |
| 7 | Mobile | The window could not be resized (stayed 1920 wide). Checked instead in a 390 px same-origin frame: renders "Access Denied", no horizontal overflow, sidebar collapsed to a drawer. Equivalent, not a real device. |
| 8 | Refresh, back, forward | Back from the denied page returned to `/admin/users` (200, list loaded); forward returned to the denied page; reload kept the 403. |
| 9 | Server proxy uses `DMS_CORE_INTERNAL_URL` | Container env is `http://dms-core:8080`; from inside the container `dms-core` answers 401 without a session; restricted pages with a session cookie get a real decision (403 above), not a 503. |
| 10 | Session probes (curl) | No cookie -> 307 to `/login?from=`; garbage cookie on a restricted page -> 200 shell (backend answers 401 -> left to the session/refresh flow, by design); garbage bearer to the API -> 401. A real expired/refreshed session was **not** exercised (would have disrupted the only session). |

### 15.4 Design observation (not changed)
Feature-flag hiding is **navigation only**: `/admin/editing` opens (200) for a user who holds the permission even though the sidebar hides it (feature off). The permission rule is enforced; the feature toggle is a product switch enforced by the backend. If hiding-by-URL is wanted for disabled features, add the feature check to `decideRouteAccess`.

### 15.5 Per-control static audit: now complete
AST scan: 349 files, 606 controls with handlers, 264 write-like, 185 not gated inside their own component (99 files). Each of the 99 files was traced through its importers to a page:
* **76** sit only under a permission-restricted route or under an importer that holds a gate;
* **14** are open **by design**: sign-in, reset/update password, session-expired, portal and public link (unauthenticated flows); Inbox and the profile cards (own notifications / own profile, ownership enforced by the backend); `/tasks` and task/signature dialogs (own tasks);
* **9** were read individually: workflow reassign (button only rendered when `canReassign` passes `onReassign`), pin sheet (every opener checks `pins.canToggle`), preview download (hidden by the preview policy `download: block`), uploads panel (local transfer control for the person's own uploads), topbar notification row (own notification), browser context-menu rows (built from the `can.*` model).
**Result: no ungated protected action found.** Limits: this is static analysis plus the tenant-admin run; with 266 permissions every gated control is *visible*, so hiding of buttons, dropdown items, context-menu items, bulk actions and restricted breadcrumbs **could not be observed at runtime** (see 15.6).

### 15.6 Still unverified: required accounts (none was available or created)
| Scenario | Account / permissions needed |
|---|---|
| Real 403 on permission-gated routes, hidden sidebar groups, hidden buttons/menus/bulk actions, hidden breadcrumb links, no protected requests | **A: limited member** (active, same tenant, role MEMBER, **no** `docm.documents.view`, `os.review-ocr-exceptions.view-queue`, `asm.manage-roles-permissions.*`, `otua.manage-users.*`); sees only Dashboard/My Tasks/Inbox/Mentions. |
| Custom roles, partial permission | **B: custom-role member** holding only `os.review-ocr-exceptions.view-queue` (expect Review queue + Saved reviews + parent group, `/documents` 403, breadcrumb "Documents" as plain text); and **C: member with `docm.documents.view` and not `docm.documents.delete`/`move`** (expect delete/move hidden in the document browser menus and bulk bar). |
| Permission revocation | B or A plus a tenant admin removing a permission from the role while the page is open (expect next navigation/refresh to 403, within the permission-cache TTL). |
| Impersonation | **D: tenant admin allowed to impersonate** A or B (expect the impersonated user's sidebar and 403s, banner shown, real admin rights not leaked). |
| Cross-tenant | **E: user of a second tenant** and the id of one of that tenant's documents or users (expect 404 from the API and no data on any page). |
| Platform administrator | **F: PLATFORM_ADMIN** (expect Organisations and System Monitoring visible and open; `/users/me` 401 `TENANT_CONTEXT_MISSING` handled). |
| Expired session / refresh | Any account where the access token may be allowed to expire (or a disposable session), to check refresh-then-load without a flash of restricted content. |
Database integration tests remain **not run** (separate approval for a throwaway database needed).

### 15.7 Verdict
Verified: the deployed 403/503 mechanism, hidden navigation for a tenant admin, no protected data requests on a denied page, the single toast (simulated 403), dark mode, narrow width, refresh and history navigation, and the complete static per-control audit. **Not verified:** every scenario that needs a lower-privileged or second-tenant account (15.6). **Authorization is NOT fully verified and this is not a production-readiness statement.**

## 16. Phase 6: account-based verification (deployed build on :3000)

Legend used below: **[D]** verified in the browser/HTTP on the deployed build (image `88f475fce2e6`); **[T]** verified by automated tests; **[S]** static analysis / code reading; **[W]** implemented in the working tree, **not deployed**; **[B]** blocked; **[N]** not tested.

### 16.1 Account identification (effective permissions, not names)
The tenant lists exactly two users: `hansaka` (TENANT_ADMIN, 266 permissions, holds `otua.manage-users.impersonate`) and `hansakauser2` (buildmindteam@gmail.com, role `Assitant_Manager`). The admin API does not list a role's permissions, so the account was measured by impersonating it: **28 effective permissions** (document view/create/delete/move, folder create/delete/rename-move and folder access view/assign, tag management, pin/unpin and pin limit, quarantine view/release/delete/override, bookmark, document comments, external share links create/revoke). It has **no** review-queue, scan, search, archive, recycle-bin, export, version, ownership-transfer, OCR or any administration permission.
| Required | Found | Status |
|---|---|---|
| A limited member (no `docm.documents.view`) | **No.** `hansakauser2` holds `docm.documents.view`, so it is a *partial-permission custom-role user* (useful, but not A). | [B] A not available |
| B only `os.review-ocr-exceptions.view-queue` | none in this tenant | [B] |
| C view without delete/move | none (`hansakauser2` holds delete+move) | [B] |
| D tenant admin with impersonation | `hansaka` | used |
| E second-tenant user | none visible to this tenant admin | [B] |
| F platform administrator | none visible | [B] |
| Disposable session for expiry | none | [B] |
No credentials were requested or entered; the partial-permission user was exercised through the supported **impersonation** workflow only.

### 16.2 Partial-permission user (`hansakauser2`) [D]
* **Sidebar:** 11 entries only: Dashboard, My Tasks, Inbox, Mentions, My Documents, My Bookmarks, Documents, Shared With Me, Pinned Documents, Security > Quarantine, Policies > Pin Limit. Everything else is absent from the DOM (not disabled).
* **Direct URLs, real HTTP status (authenticated request, same session):** 17 restricted addresses returned **403** with the Access Denied page: `/admin/users, /admin/roles, /admin/permissions, /admin/organisations, /admin/monitoring, /admin/audit-log, /admin/retention, /admin/scanning, /admin/sharing, /admin/search, /documents/review, /documents/saved-reviews, /documents/scan, /scan-inbox, /documents/archive, /recycle-bin, /search`. 11 permitted addresses returned **200**: `/admin/quarantine, /admin/pinned-documents, /documents, /my-documents, /bookmarks, /shared, /pinned, /tasks, /inbox, /mentions, /profile`.
* **Denied page:** `/documents/review` renders "Access Denied" (screenshot taken), no redirect loop. Its network list holds only shell requests; the review-queue **data** is not requested. Two shell calls are worth noting: `GET /api/v1/documents/review-queue?size=1` is the *OCR availability probe* (`use-ocr-availability.ts`: by design, 403 means "off for this caller", no toast) and `GET /api/v1/dashboard` is the top bar's own query (open endpoint).
* **Direct API with this user's session:** `GET users, roles, review-queue, audit-events, recycle-bin` -> **403**; `monitoring/services`, `retention/policies` -> 403; `DELETE /roles/{id}` -> 403; `POST /impersonation/start` -> 403; `DELETE /users/{id}` with a valid body -> **403**; `POST /roles` with a valid body -> **403** (no role was created: role list unchanged). `GET /documents` -> 200 (permitted).
* **Document browser menu on a document:** Open, View details, Download, Pin…, Bookmark, Relationships. **Absent:** Move, Delete, Share, Version history, Export, Transfer ownership, Mark inactive, OCR (per-document access plus permission).
* **Bulk bar (one document selected):** Move to / Delete / Clear. **Gap found, see 16.7 (fixed in working tree).**
* **Breadcrumbs:** on the pages this user can open all ancestors are open to everyone, so the plain-text behaviour could **not** be observed here [T only: `admin-breadcrumb.test.tsx`].

### 16.3 Impersonation lifecycle [D]
Start (Act as, confirmation dialog) -> banner "Viewing as … impersonated by …", `/users/me` shows `impersonating=true`, effective user `hansakauser2`, 28 permissions, platform roles `[]`, sidebar and dashboard switch immediately. Return to Admin -> toast "Returned to your own account.", banner gone, `impersonating=false`, user `hansaka`, **266 permissions**, 36 sidebar entries, `/admin/users` 200 and `/admin/organisations` 403 again: **no permission or nav cache leaked either way**. **Audit [D]:** `IMPERSONATION_STARTED` and `IMPERSONATION_ENDED` present (end event carries `impersonatedBy`); 70 `ACCESS_DENIED` events listed, 27 of them recorded while impersonating with `impersonatedBy` set, object type ENDPOINT.

### 16.4 Not performed
* **Permission revocation [N]:** it requires editing a role. `Assitant_Manager` is the only role and is attached to a real login; it was not confirmed as disposable, so it was **not modified**. Needs your explicit OK for that role (remove one permission such as `pid.configure-pin-limits`, observe, restore it).
* **Custom OCR role (B), document viewer (C), cross-tenant (E), platform admin (F), session expiry [B]:** accounts missing (16.1). Nothing was inferred or simulated for these.
* No destructive operation was run on any document; the bulk Delete/Move buttons were observed, not clicked.

### 16.5 Organisation feature flags (item 10) [D][S]
| Flag | What it is | Nav | Typed URL | Backend |
|---|---|---|---|---|
| `onlineEditing` | **Per-organisation, set by the platform administrator** (`tenant_platform_settings.online_editing_allowed`, default off). Intent: *restrict availability*. | hidden | `/admin/editing` 200 shows a read-only "isn't available to your organisation" message **with no controls** (comment in code: "for a bookmarked or typed address"). | `PUT /editing/settings` -> **409 EDITING_NOT_ALLOWED** (verified live, with the no-op "off" body); `/editing/config` -> `enabled=false, allowedByPlatform=false`; edit sessions require the effective policy `enabled` (`EditingSessionService`). |
| `watermarking` | **Deployment property** `dms.watermark.enabled` (off here). Intent: *the feature does not exist*. | hidden | `/admin/watermarks` 200 shows "Watermarking isn't switched on for this workspace" with no controls. | `GET /watermark-templates` -> **404** (controllers are not mapped) (verified live). |
| `ocr` | Deployment property `dms.ocr.enabled` (**on** here) | shown | not exercised with the flag off [N] | review-queue answers 200 / 403 / 404 by state. |
**Conclusion: no enforcement gap.** The earlier observation (page opens by URL) is explained: the typed URL reaches an informational state with no controls and every API path refuses. Feature state is deliberately *not* an authorization denial (no 403), and the server-side route check intentionally evaluates permissions only. If you prefer a hard 403/404 for feature-off routes, that is a product decision; it would be a small addition to `decideRouteAccess` and was **not made**.

### 16.6 Session expiry [B]
No disposable session or second account. Covered only by: curl probes in 15.3 (no cookie -> 307 login; garbage cookie -> shell served and the backend answers 401 -> existing refresh/login flow; garbage bearer -> 401), and unit tests [T] (`server-access.test.ts`, `route-access-boundary.test.tsx`). **Not verified in a browser:** token refresh success, redirect after failed refresh, absence of refresh/redirect loops, duplicate notifications.

### 16.7 New defect and fix [W] (not deployed)
**Defect:** in the document browser, when only documents are selected (no folders), the bulk bar showed **Move to** and **Delete** whenever the user held `docm.documents.move/delete`, ignoring per-document ownership/manage access that the item menu enforces. The backend would reject the action, but the buttons should not be visible. Observed live with `hansakauser2` (menu hides them, bulk bar showed them).
**Fix:** `components/documents/document-browser.tsx`: docs-only selections now show Move/Delete only when at least one selected document is movable/deletable by this user and act only on those documents (same rule the mixed folder selection already used). tsc and eslint are clean. **No test covers `document-browser.tsx`** (limitation); not exercised in a browser after the change.

### 16.8 Other findings (follow-ups, nothing changed)
1. **Validation before authorization (low).** On `@Valid @RequestBody` handlers (users create/update/deactivate, roles create, ...) an unauthorized caller who sends a malformed or incomplete body receives **400 instead of 403**, because Spring binds and validates before `@PreAuthorize` runs. Authorization still blocks every well-formed request (verified 403), and no data or change results, but status codes are inconsistent and request-schema errors are visible to callers without the permission. FOLLOW-UP: authorize before binding (a method-security interceptor on the controller layer, or a filter keyed on the endpoint's permission).
2. **OCR availability probe (info).** Every page load by a user without the review permission issues one `review-queue?size=1` that returns 403 (cached 5 minutes). Intended and documented in code; a dedicated capability endpoint would remove the 403 from the network log.
3. Backend 400s on `PUT/DELETE /users/{zeroId}` for a non-existent id are validation results, not authorization results.

### 16.9 Deployment and environment status
Deployed on :3000: image `88f475fce2e6` (authorization work + `DMS_CORE_INTERNAL_URL` fix). **Working tree only:** full-height Access Denied layout fix (11:5x), bulk Move/Delete gating fix (16.7). No image was built or container recreated in this phase. `dmesg` I/O errors: 0 at every check; WSL available memory is low (about 1 GB), so nothing heavy was run. Nothing committed or pushed; scanner PR branch untouched.

### 16.10 Verdict
Verified on the deployed build: real 403s and permitted 200s for a partial-permission user, sidebar hiding, absence of protected page-data requests on a denied page, direct-API refusal, impersonation lifecycle with audit events and no permission leakage, feature-flag enforcement. **Still unverified:** permission revocation, the OCR-only custom role, view-only (no delete/move) role, cross-tenant isolation, platform administrator, session expiry/refresh, breadcrumb plain-text at runtime, and the two undeployed fixes. **Authorization is NOT fully verified; this is not a production-readiness statement.**

## 17. Phase 7: remediation round (working tree only, nothing deployed)

Legend: **[D]** deployed-browser verification, **[T]** automated test, **[S]** static analysis / code reading, **[W]** implemented in the working tree, **not deployed**, **[B]** blocked, **[N]** not tested. No browser verification of any item in this section is possible until the frontend is rebuilt, which is not allowed until the storage issue is resolved.

### 17.1 Permission revocation [B]
Not performed. The tenant still has exactly two users (`hansaka`, `hansakauser2`) and one role (`Assitant_Manager`, attached to a real login); re-listed this phase, no new accounts or roles. A dedicated disposable role and account are required (see 17.7). `Assitant_Manager` was not modified.

### 17.2 Bulk Move / Delete authorization [W][T][S]
**Rule (one place: `lib/documents/bulk-selection.ts`):** an item is eligible for a bulk action only if the person holds the operation permission **and** has access to that specific document/folder (own-or-manage for documents, manage for folders). The button, the confirmation and the action all use the same plan.
| Selection | Behaviour |
|---|---|
| nothing eligible | the bulk button is **not rendered** |
| all eligible | runs as before; no notice |
| some eligible | the confirmation states it first, e.g. "10 documents selected. You have permission to delete 3 documents. The remaining 7 documents will be skipped." (mixed documents+folders: "10 items selected (8 documents and 2 folders). You have permission to move 3 documents and 1 folder. The remaining 6 items will be skipped."); only eligible items are touched; the result toast states done / skipped / failed counts |
| permission or access changed after selecting, or between opening the dialog and confirming | eligibility is **re-evaluated at confirm time**; items that no longer qualify are skipped and counted; if none remain the action refuses with "You no longer have permission …" and sends nothing |
**Backend [S]:** `moveDocuments` validates every id independently (visibility, owner-or-manager, signature lock, edit lock) and is all-or-nothing, so the UI sends only eligible ids; delete goes through the per-document endpoint with its own checks. Server-side validation is unchanged.
**Tests [T]:** `bulk-selection.test.ts`, 10 tests: no eligible; all eligible; mixed (exact 10/3/7 wording); mixed documents+folders; folders-only offering; singular wording; permission change after selection; resource-access change before submit; result messages incl. backend refusals. **Not covered by automated tests:** the wiring inside `document-browser.tsx` (dialog state, toasts) and an actual backend refusal path through the UI; the component has no existing render tests and is too large to mock cheaply. **Not verified in a browser** (not deployed). **Therefore this fix is not claimed as fully verified.**
**Other bulk operations reviewed [S]:** *Link to…* is offered only when **every** selected document has edit access (all-or-nothing, stricter than mixed); *Download/Export* needs the export permission and works on documents the person can see (server enforces read access); recycle-bin restore/purge are per-item gated by `rbr.*` (no resource-level distinction); ownership transfer lists only what the server says is transferable. No further per-item mismatch found; *share* is a per-document sheet (no bulk share exists).

### 17.3 OCR review-queue probe [W][T]
**Cause:** `useOcrAvailability` (used by the sidebar for OCR menu entries and by the document browser) probed `GET /documents/review-queue?size=1` for **everyone** on every load, so callers without the review permission got a 403 (and an `ACCESS_DENIED` audit entry) each time; the code treated that 403 as "OCR not available for this caller".
**Fix:** the probe now runs only after permissions have resolved **and** the person holds `os.review-ocr-exceptions.view-queue`; otherwise the hook reports "not available" without any request (exactly what the 403 used to mean, so visible behaviour is unchanged). The query key now includes the user id, and the no-permission result ignores the cache, so an administrator's cached "available" is never served to someone they impersonate. Reviewers behave as before.
**Tests [T]:** `use-ocr-availability.test.tsx`, 5 tests: unauthorized user (no request, data false); permissions still loading (no request); reviewer (one request, true; 404 and 403 still false); identity switch/impersonation (cached true not served, no new request); permission removed. **Not verified in a browser** (not deployed). Note: the watermark probe (`useWatermarkAvailability`) has the same pattern for callers without document view/template permissions; it answers 404 on this deployment and is remembered, so it produces no 403 here; left unchanged.

### 17.4 HTTP 400 before 403 [T][D][S]
**Cause (confirmed):** standard Spring MVC ordering, **not an authorization gap**. `@EnableMethodSecurity` runs `@PreAuthorize` as advice around the controller *method*; MVC must read the JSON body and run Bean Validation to build that method's arguments first, so a body that fails parsing or `@Valid` is rejected (400, by `GlobalExceptionHandler`) before the advice executes.
**Verified:** (a) live [D]: with a well-formed body an unauthorized caller got **403** (`DELETE /users/{id}`, `POST /roles`), with an incomplete body **400**; no data changed (role list unchanged). (b) `ValidationBeforeAuthorizationTest` [T] (3 tests, no database, ran green): a well-formed unauthorized request -> 403 and the operation does **not** run; an invalid or unparseable body from an unauthorized caller -> 400 and the operation does **not** run; the same requests from an authorized caller behave normally. (c) every controller handler carries `@PreAuthorize` or a documented alternative (`ControllerAuthorizationCoverageTest`, section 4). (d) The 400 body contains only the failed field names and generic messages (`must not be blank`, ...) from the endpoint's own request type, no resource data and no existence information; existing validation contracts are untouched.
**Decision:** documented as an **observation**; no filter or architectural change made.

### 17.5 Feature-flag behaviour [D][S]
Unchanged, as instructed: disabled features are hidden from navigation, a typed URL shows the explanatory unavailable state (no controls), the backend blocks operations (editing: 409 `EDITING_NOT_ALLOWED`; watermarking: 404; both verified live in phase 6).

### 17.6 Results
| Check | Result |
|---|---|
| `tsc --noEmit`, `eslint` (components, app, lib, proxy) | clean |
| Frontend vitest | **100 files, 1,301 tests, all pass** (was 98 / 1,286; +bulk-selection 10, +use-ocr-availability 5) |
| Backend named test `ValidationBeforeAuthorizationTest` | 3 / 3 pass (no database, run with `mvnw -o -Dtest=`) |
| Disk I/O errors (`dmesg`) | 0 at every check this phase; 12 containers healthy; WSL memory low (about 1 GB), nothing heavy run |

### 17.7 Deployed versus undeployed
**Deployed on :3000:** image `88f475fce2e6` only (authorization work, `DMS_CORE_INTERNAL_URL` fix).
**Working tree, not deployed:** full-height Access Denied layout; bulk Move/Delete eligibility, confirmation and re-check (17.2); OCR probe gating (17.3). New files: `lib/documents/bulk-selection.ts`, `bulk-selection.test.ts`, `use-ocr-availability.test.tsx`, `ValidationBeforeAuthorizationTest.java`.

### 17.8 Outstanding blockers (accounts / approvals)
| Needed | Why |
|---|---|
| **Disposable role + account** for revocation (e.g. role `QA-Revoke` with `docm.documents.view` and `pid.pin-unpin-documents.pin`, one member holding it); or explicit written confirmation that `Assitant_Manager` may be edited and restored | revocation scenario |
| **OCR-only member** (only `os.review-ocr-exceptions.view-queue`) | custom-role scenario, plain-text breadcrumb ancestor, OCR probe in the browser |
| **Viewer without move/delete** (`docm.documents.view` only) | the bulk/menu hiding for Move and Delete |
| **Second-tenant user** + one of its document ids | cross-tenant isolation |
| **Platform administrator** | Organisations, System Monitoring, platform scope |
| **Disposable session** | expiry and token refresh |
| **Frontend rebuild approval after the VHDX is backed up and moved** | to verify the three undeployed fixes in a browser |

### 17.9 Verdict
This round **adds tested fixes but no new browser verification**. **Not production-ready by this review:** revocation, the OCR-only and view-only roles, cross-tenant isolation, platform administrator, session expiry/refresh, runtime breadcrumb plain text and the three undeployed fixes remain unverified.

---

## 18. Round 8 - QA accounts, runtime verification, role-name normalization, bulk-action tests

Labels: [D] verified on the deployed build (image `88f475fce2e6`), [T] automated test, [W] working-tree change **not deployed** (frontend rebuild still not allowed), [B] blocked, [N] not verified.

### 18.1 Disposable QA accounts and roles (created through the supported role/user/assignment APIs, signed in as the tenant admin; no passwords were set or used; emails are non-deliverable `@example.invalid`)

| User (username) | Role | Role permissions granted |
|---|---|---|
| QA Limited Member (`qa-limited`) | `QA LIMITED MEMBER` | none |
| QA OCR Reviewer (`qa-ocr`) | `QA OCR REVIEWER` | `os.review-ocr-exceptions.view-queue` |
| QA Document Viewer (`qa-viewer`) | `QA DOCUMENT VIEWER` | `docm.documents.view` |
| QA Revocation Test (`qa-revoke`) | `QA REVOCATION TEST` | `docm.documents.view`, `pid.pin-unpin-documents.pin` |

The existing `Assitant_Manager` role and existing users were not touched. Also created for the move/delete checks: documents `QA DISPOSABLE A` and `QA DISPOSABLE B` (owned by the admin; A was given a restricted access list: admin manage, `hansakauser2` view). **Left in place for review - nothing was deleted.** Audit confirms `USER_CREATED` x4, `USER_ROLE_ASSIGNED` x4, `ROLE_PERMISSION_ASSIGNED`/`REVOKED`, `DOCUMENT_UPLOADED` x2, `DOCUMENT_ACCESS_CHANGED`, `IMPERSONATION_STARTED/ENDED` pairs.

### 18.2 Effective permissions and runtime results [D] (via impersonation, each time returned with "Return to Admin")

| Account | Effective permissions (from `/users/me`) | Sidebar | Routes | API |
|---|---|---|---|---|
| qa-limited | 0 | Dashboard, My Tasks, Inbox, Mentions | `/`, `/tasks`, `/inbox`, `/mentions`, `/profile` = 200; documents, shared, pinned, search, review, recycle bin, admin pages = **403** | documents, folders, users, roles, review-queue, quarantine, `GET/DELETE/move` on a document id = 403; `/users/me`, task count, unread count = 200 |
| qa-ocr | 1 (`os.review-ocr-exceptions.view-queue`) | + Scan & OCR group: Review queue, Saved reviews | `/documents/review`, `/documents/saved-reviews` = 200; `/documents`, `/my-documents`, `/search`, `/recycle-bin`, `/documents/scan`, `/scan-inbox`, admin = 403 | review-queue = 200; documents, document by id, move, delete, users, roles, recycle bin = 403. Breadcrumb "Documents" is plain text (no link), as designed |
| qa-viewer | 1 (`docm.documents.view`) | + My Documents, My Bookmarks, Documents, Shared With Me, Pinned Documents | Documents page 200, 7 documents + folders listed | Item menu: Open, View details, Download, Relationships only (no Move/Delete/Pin/Bookmark/Share). With documents selected the bar shows only "Clear" - no Move/Delete |
| qa-revoke | 2 (view, pin) | as viewer | 200 | see 18.3 |

A move/delete request for a non-existent id returns 403 (not 404) for accounts without the permission, so existence is not leaked.

### 18.3 Permission revocation and restoration [D]
1. Baseline for `qa-revoke`: `docm.documents.view` + `pid.pin-unpin-documents.pin`; `/documents` rendered.
2. As admin, revoked `docm.documents.view` from the QA role only (audit: `ROLE_PERMISSION_REVOKED`).
3. Backend: `/users/me` immediately showed only the pin permission; `GET /documents` = 403.
4. Frontend: an already-open `/documents` page stayed on screen for at least 8 s (**no push sync**; permissions are re-read on navigation/refetch). The next action (opening a folder) ended on **Access Denied 403**, the sidebar shrank to Dashboard/My Tasks/Inbox/Mentions, no toast storm. [Observation, not a defect: the server is authoritative at every request.]
5. Re-granted the permission to the QA role: effective permissions back to the original two, `/documents` API 200, page 200.

### 18.4 Move and Delete enforced independently on the server
- [D] `hansakauser2` (has move + delete permissions, no access to the documents): moving or deleting documents it cannot see -> **404**, nothing changed. After giving it **view** on `QA DISPOSABLE A`: move -> **403**, delete -> **403**; a mixed move with one hidden document -> 404 (all-or-nothing); documents unchanged as seen by the admin.
- [T] New `DocumentMoveDeleteGuardTest` (5 tests, no DB): `requireOwnerOrManager` - the guard both `moveDocuments` (per document) and `deleteDocument` call - allows owner-with-edit and manager; refuses editor-non-owner and viewer with 403; hidden document -> not found. The endpoint permission is separately `@PreAuthorize`d (`ControllerAuthorizationCoverageTest`).
- [D] Earlier finding stays true: with the bar bug on the deployed build, buttons could show for documents the person cannot act on, but the server refused every such request.

### 18.5 Role-name normalization [W] + [T]
- Rule: upper case, `_` -> space, collapse whitespace, trim. Examples verified: `assistant_manager`/`Assistant   Manager` -> `ASSISTANT MANAGER`, `senior___manager` -> `SENIOR MANAGER`, `document_reviewer` -> `DOCUMENT REVIEWER`.
- Backend: `RoleNames.normalize` applied in `RoleServiceImpl.createRole` and `updateRole`; duplicate checks now also compare against the normalized form of existing names in the tenant (`RoleRepository.existsByNormalizedNameInTenant[Excluding]`) in addition to the existing exact and realm-wide checks. Role ids, permission links and assignments are untouched; **existing roles are not renamed**. An update that sends the name exactly as stored is left as stored (so editing a legacy role's description does not silently rename it); any different name is normalized.
- Frontend: `components/roles/role-name.ts`; the form schema normalizes the name (validation applies after normalization); `toBackendRoleName` now sends the canonical form (it previously converted spaces to underscores) and keeps the stored spelling for an unchanged existing role.
- Known limitation: a legacy role cannot be deliberately "normalized" by saving it unchanged; rename it to a different name first.
- Tests: `RoleNamesTest` (4), `components/roles/role-name.test.ts` (10). Not covered by an automated service-level test (needs a DB or heavy mocking); runtime check of create/edit through the UI is **[N]** until the frontend is rebuilt and backend redeployed.

### 18.6 Bulk Move/Delete component tests [T] [W]
New `components/documents/document-browser.bulk-actions.test.tsx` renders the real `DocumentBrowser` (data hooks and API mocked), 12 tests: buttons shown/hidden by permission and per-document access; Move and Delete decided independently; mixed documents+folders; partial-eligibility confirmation wording and skipped counts; only eligible ids sent for move and delete, none for ineligible; revocation while the dialog is open -> refused with "You no longer have permission..." and nothing sent; toolbar buttons disappear after revocation; one failure reported without hiding successes.
**The tests found a real defect, fixed in the working tree:** the final result message dropped documents skipped when the dialog opened (e.g. "Deleted 2 documents." instead of "...2 documents skipped (no permission)."). The skipped count is now carried in the dialog state.

### 18.7 Automated results (this round)
`tsc` clean; `eslint` clean on touched areas; frontend vitest **102 files / 1,323 tests pass**; backend named tests `RoleNamesTest`, `DocumentMoveDeleteGuardTest`, `ValidationBeforeAuthorizationTest`, `ControllerAuthorizationCoverageTest` pass (no integration tests run). Disk I/O errors: 0; 12 containers healthy; frontend image unchanged (`88f475fce2e6`).

### 18.8 Deployed vs not deployed
- **Deployed [D]:** image `88f475fce2e6` only (route gating, proxy 403/503, deduped toast, breadcrumbs as plain text for restricted ancestors, etc.).
- **Working tree only [W], needs frontend rebuild:** full-height centred Access Denied card; bulk Move/Delete eligibility, confirmation wording, submit-time revalidation and the skipped-count fix; OCR probe gating; role-name normalization (frontend part).
- **Needs backend redeploy [W]:** role-name normalization (service + repository).
- The runtime checks above ran against the deployed frontend and the running backend (which does not include the normalization change).

### 18.9 Blockers / not verified
- [B] **Cross-tenant isolation** and **platform-admin access**: need a second tenant and a platform-admin account. The current session is a tenant admin (Organisations and System Monitoring return 403, correctly). Platform-admin access is requested from the user; no bypass attempted.
- [B] **Session expiry / token refresh**: needs a disposable session with a short-lived token (the supported impersonation grant has a configured expiry, but waiting it out and the Keycloak refresh path were not exercised, and the user's admin session must be preserved). Not verified.
- [N] Role-name normalization at runtime; bulk-bar behaviour and Access Denied layout of the undeployed changes in a browser.
- [N] Permission-cache isolation between impersonated users was observed indirectly (each switch showed the target's own permission set and the admin's 266 were restored every time) but not tested under concurrent sessions.

### 18.10 Remaining security findings
1. Open page does not react to a revoked permission until the next request/navigation (server remains authoritative) - consider a periodic or focus-triggered permission refetch.
2. 400-before-403 for malformed bodies on unauthorized endpoints (documented earlier; Spring ordering, no data exposure).
3. QA artifacts (4 users, 4 roles, 2 documents) remain and should be removed or deactivated by the owner after review (role deletion requires unassigning first).

### 18.11 Deployment / regression checklist
1. Back up the VHDX and move it to reliable storage (prerequisite for any rebuild).
2. Rebuild and deploy frontend; redeploy dms-core (normalization).
3. Re-run: Access Denied full-height on desktop/mobile/dark; bulk bar for `qa-viewer`/`hansakauser2` (no Move/Delete without ownership); partial-eligibility dialog and result toast; role create/edit with `senior___manager` and a duplicate in different spelling; edit of the legacy `Assitant_Manager` description (name unchanged).
4. Complete the blocked scenarios (cross-tenant, platform admin, session expiry/refresh).
5. Clean up the QA users/roles/documents.

**Verdict: NOT production ready** - mandatory scenarios (cross-tenant, platform admin, session expiry) are unverified and several fixes are undeployed.

---

## 19. Round 9 - permission synchronization, role-name completion, remaining-security test plan, cleanup and deployment plan

Labels: [D] verified on the deployed build, [T] automated test, [W] working tree only (**nothing from this section is deployed**), [B] blocked, [N] not verified. No containers, images, WSL or database records were touched this round; disk I/O errors: 0; 16 containers up, 12 oakdms services healthy.

### 19.1 Permission revocation synchronization [W] + [T]

**Architecture found.** Permissions are not in the token; they come from `GET /users/me` (`["current-user"]` query). The sidebar, `RouteAccessBoundary`, `useCanOpen` and every button already read that one query reactively, so they update the moment it changes. What was missing was a trigger: it was re-read only on mount, window focus (react-query default) and after a refused mutation (403). No WebSocket/SSE/push exists (notifications are a 30 s poll that carries no permissions), and none was added.

**Mechanism (bounded revalidation).** `lib/auth/use-permission-sync.ts`, mounted once inside the query provider (`<PermissionSync />` in `providers.tsx`):
- re-reads `/users/me` every **60 s** while the tab is visible (`PERMISSION_REFRESH_MS`; paused in background tabs), plus on focus and after any 403 (existing);
- disabled on public pages (sign-in, session-expired); a failed read stops the timer (no 401 loop; the existing session handler redirects once);
- a single observer, so one request per minute per tab at most (in-flight reads are shared).

**Expected delay.** A revoked or restored permission is reflected in a visible tab within **~60 s**, immediately on returning to the tab, on the next 403 or on the next navigation. The server refuses the request from the moment of revocation, regardless.

**On a change** (`lib/auth/permission-sync.ts`, `classifyAccessChange`):
| Change | Action |
|---|---|
| first answer | baseline only |
| same set (any order) | nothing |
| lost any permission (even if others gained) | cancel and remove every non-identity cached query (so nothing protected is shown from cache), refresh identity queries, one deduped toast "Your access has changed." (id `access-changed`) |
| only gained | invalidate non-identity queries (active ones refetch), no toast |
| different user id (impersonation) | same as revoked: cancel + remove caches |

The sidebar items/sub-menus, restricted action buttons/menus and the current route (Access Denied replaces the page and unmounts it, so it stops fetching) then follow from the shared permission rule. Restoration brings the page back the same way.

**Identity and stale responses.** `lib/auth/identity-epoch.ts` counts identity changes (impersonation start/stop and sign-out bump it; impersonation also cancels in-flight queries before `clear()`). A `/users/me` answer that was started under an earlier epoch is discarded and re-requested under the new identity, so it can never overwrite the current identity's permissions. No redirects, reloads or extra polling were added.

**Tests [T]** (`lib/auth/permission-sync.test.tsx`, `components/layout/route-access-boundary.revocation.test.tsx`; 14 tests): classification (baseline, reorder, revoke, revoke+grant, grant, identity); cache removal keeps the identity query; grant marks data stale; revocation updates permissions, clears protected cache and toasts exactly once; restoration without a loss toast; identity switch replaces access; nothing runs on public pages; a stale previous-identity answer arriving after a switch is discarded and re-asked; the open route turns into Access Denied on revocation and back on restoration with the page unmounted in between.
**Not verified at runtime [N]:** needs the frontend rebuild.

### 19.2 Role-name normalization completed [W] + [T]
- An explicit save **always** normalizes the submitted name, including an unedited legacy name: `Assitant_Manager` -> `ASSITANT MANAGER` (backend `RoleServiceImpl.updateRole`; frontend `toBackendRoleName`). The "keep unchanged spelling" exception from round 8 is removed.
- Rule: uppercase, `_` -> space, collapse whitespace, trim, then duplicate check on the normalized name (tenant-wide normalized comparison, excluding the role itself, plus the existing realm-wide exact check). A collision is rejected with 409 "Role name 'X' conflicts with an existing role once normalized. Please choose another name."; nothing is saved or renamed in Keycloak.
- Role id, permission grants and assignments are untouched; the Keycloak realm role is renamed in step with the save (existing behaviour). No migration and no background rename.
- Tests: `RoleNameNormalizationServiceTest` (5: create canonical; create duplicate in another spelling rejected; legacy unchanged save normalizes and renames in Keycloak, id preserved; already-canonical save does not touch Keycloak; collision rejected with nothing changed), `RoleNamesTest` (4), frontend `role-name.test.ts` (10). Backend named tests run with mocks only (no DB).
- Open item: the Keycloak rename for a role that is already assigned to users was not exercised at runtime [N] (existing `renameRealmRole` path; verify in the deployed regression).

### 19.3 Prepared scenarios for the remaining security verification [B] - none executed
Use a **separate disposable browser context** (private window or a new Chrome profile) for every sign-in below; never the user's admin session; no change to Keycloak token lifetimes or any security setting.

**A. Cross-tenant isolation** - needs: a second QA tenant with one admin and one member and one folder/document/metadata field/user each (created by a platform admin through the supported organisation workflow). **Missing access: platform-admin credentials or an approved second tenant.** With tenant-1 admin, using ids from tenant 2 (obtained as tenant-2 admin): expect for each of document read/download/preview/versions, folder read/children, user read/update/roles, metadata field/type read, search (by a unique title in tenant 2), export/zip, share link, comments, audit -> 404 (or 403), never 200; lists never contain tenant-2 rows; search returns none; a move/delete body containing tenant-2 ids -> 404; identical checks reversed. Record status codes and confirm no tenant-2 text in bodies.
**B. Platform administrator** - needs platform-admin credentials (user must sign in). Expect: Organisations and System Monitoring open (200); tenant-only pages behave by design (no local profile: `/users/me` fails by design, shell still works); a tenant admin gets 403 on the same routes; platform-only API calls 403 for tenant admin; no document-content endpoints reachable cross-tenant without impersonation rules.
**C. Access-token expiry** - in a disposable context sign in as a QA user (user enters the password), then delete only that context's `dms_access_token` cookie (devtools, that context only). Expect: next API call 401 -> one silent refresh (`/auth/refresh`) -> original call retried, page unaffected, exactly one refresh request for several parallel calls.
**D. Refresh success under activity** - observe the proactive refresh (`use-proactive-session-refresh`, activity-gated, 5 min check) in the same context; expect no 401 visible to the user while active; an idle abandoned tab may expire.
**E. Expired/invalid refresh token** - in the disposable context delete or corrupt `dms_refresh_token` and the access token. Expect: one 401, refresh fails (no retry storm), one toast "Your session has expired.", navigation to `/session-expired` (public page, no further API calls), then login; counts of `/auth/refresh` calls <= 1 per burst.
**F. Login redirection without loops** - open a protected URL signed out -> `/login` (with a safe return path); sign in -> return path; open `/login` while signed in; repeat after E. Expect no redirect chain longer than one hop and no repeated requests (watch the network tab).
**G. Session isolation** - two disposable contexts (QA A, QA B) plus the admin: each shows only its own permissions/sidebar; start impersonation in a third context and confirm the other contexts are unaffected; "Return to Admin" restores 266 permissions; the permission cache (`["current-user"]`) in each tab holds only its own identity; with the new sync, switch identity while a request is in flight and confirm the old identity's answer never appears.
A scenario passes only with the recorded request/response evidence; results go into section 20.

### 19.4 QA resources - preserved, cleanup checklist (do after deployed regression)
Nothing deleted. All cleanup through the app (admin session, supported UI/API), in this order:
1. Users: `qa-limited`, `qa-ocr`, `qa-viewer`, `qa-revoke` - unassign their roles first (Users -> roles), then deactivate/delete the user (permanent delete is tenant-admin-only; confirm each).
2. Roles: `QA LIMITED MEMBER`, `QA OCR REVIEWER`, `QA DOCUMENT VIEWER`, `QA REVOCATION TEST` - delete only after they have no assignments (the service refuses otherwise).
3. Documents: `QA DISPOSABLE A`, `QA DISPOSABLE B` - delete (recycle bin), then purge from the recycle bin; first reset A's restricted access list is unnecessary once deleted.
4. Any normalization-test roles created in the regression, and QA tenant resources if a second tenant is created (by a platform admin).
5. Verify audit shows the deletions and that `hansaka`, `hansakauser2`, `Assitant_Manager` and all other operational users/documents are untouched (user count, role count and document counts equal the pre-QA numbers: 4 users, 4 roles, 2 documents more than baseline).

### 19.5 Deployment plan (NOT executed)
**Database migrations: none required.** No entity or schema change (the role duplicate check is a JPQL query over existing columns). Next free migration number remains V155 (unused).
**What ships.** Frontend: full-height Access Denied; bulk Move/Delete eligibility, confirmation and result messages (incl. skipped-count fix); OCR review-queue request gating; role-name normalization; permission synchronization. Backend (`dms-core`): role-name normalization (`RoleNames`, `RoleServiceImpl`, two `RoleRepository` queries). The two are independent and compatible in either order: an old frontend sends names the new backend normalizes; a new frontend sends canonical names the old backend stores as sent (old backend without the change would store them unchanged, so deploy **backend first**).
**Rollback images (verified present):** frontend `local-frontend:pre-authz-backup` = `4b97e37cedde` (original) and `local-frontend:authz-v1` = `88f475fce2e6` (currently deployed, **the rollback target for this release**); backend `local-dms-core:latest` = `6cef861bc2eb` has **no backup tag yet** - before deploying, tag it (`docker tag local-dms-core:latest local-dms-core:pre-normalization`; metadata only).
**Prerequisites:** storage problem resolved (VHDX backed up and moved to reliable storage), >=4 GB free memory (previous builds failed under memory pressure), user approval for each rebuild/recreate.
**Order:** (1) back up VHDX; (2) tag current backend image; (3) rebuild and recreate `dms-core` only; wait for `healthy`; (4) smoke: login, `/users/me`, roles list; (5) rebuild and recreate `frontend` only (tag the new image `authz-v2`); (6) health: both `healthy`, `GET /` 200 and `/access-denied` 403 page, proxy reads `DMS_CORE_INTERNAL_URL`; (7) run the regression below; (8) on failure: recreate `frontend` from `authz-v1` (and/or `dms-core` from `pre-normalization`).
**Compatibility checks:** old frontend + new backend (role save), new frontend + old backend (role save stores canonical name; permission sync only calls the existing `/users/me`), no API contract change.

### 19.6 Final deployed regression checklist
1. Access Denied page is full-height and centred (desktop, 390 px, dark).
2. Revocation sync: as `qa-revoke` keep `/documents` open, revoke the view permission on the QA role, wait <= ~65 s without touching the page -> Access Denied appears by itself, sidebar shrinks, one "Your access has changed." toast, no 403 storm; re-grant -> page and sidebar return within ~65 s.
3. Impersonation start/stop: sidebar/permissions match the target then the admin (266); no stale list from the previous identity.
4. Bulk bar as `qa-viewer`/`hansakauser2`: no Move/Delete without ownership; partial selection wording; result toast includes skipped count.
5. OCR-only user: `/documents/review` works; no review-queue request from other pages for users without the permission.
6. Roles: create `senior___manager` -> `SENIOR MANAGER`; create `senior manager` -> rejected; edit the legacy `Assitant_Manager` description only -> stored as `ASSITANT MANAGER` (assignments, permissions, Keycloak realm role and the assigned user's access intact; re-check `hansakauser2` still has its 28 permissions); rename a QA role to collide -> clear 409 message.
7. Scenarios A-G in 19.3 (blocked until access is provided).
8. Disk I/O errors 0 before, during and after; all containers healthy.
9. Cleanup per 19.4.

### 19.7 Automated results
`tsc` clean; `eslint` clean on touched areas; frontend vitest **104 files / 1,337 tests pass**; backend named tests (mock-only, no DB, no integration tests): `RoleNameNormalizationServiceTest` 5, `RoleNamesTest` 4, `DocumentMoveDeleteGuardTest` 5 pass.

### 19.8 Blockers and status
- [B] Platform-admin credentials and a second QA tenant (scenarios A, B) - waiting for approval/access.
- [B] Disposable-context session tests (C-G) - need the user to sign in the QA users in a private window; prepared above.
- [B] Deployment - storage issue unresolved; frontend and backend rebuild not permitted.
- [N] All of 19.1 and 19.2 at runtime.
**Verdict: still NOT production ready.** Mandatory security scenarios and the deployed regression are incomplete, and every fix in sections 18-19 is undeployed.

---

## 20. Round 10 - platform-only functionality as non-platform callers (deployed build) - IN PROGRESS

Labels as before. Verified live against the running backend, signed in as the tenant admin (no password used) and, by impersonation, as `qa-limited`; impersonation stopped afterwards (204). Only nonexistent ids were used for write-like calls; nothing was modified.

| Endpoint (platform-only) | Tenant admin | Ordinary member (`qa-limited`) |
|---|---|---|
| `GET /api/v1/tenants`, `GET /tenants/online-editing`, `GET /tenants/{id}/admins` | 403 | 403 |
| `GET /tenants/{otherId}` (another tenant) | 403 | 403 |
| `PUT /tenants/{id}/online-editing`, `POST /tenants/{id}/reactivate`, `DELETE /tenants/{id}` | 403 | 403 |
| `GET /platform/overview`, `/platform/organisations/{id}/breakdown` | 403 | 403 |
| `GET /platform/audit-events`, `/platform/audit-events/{id}` | 403 | 403 |
| `GET /monitoring/snapshot`, `/services`, `/series` | 403 | 403 |
| `GET /platform/tenants/{id}/scan-direct-ranges` | 403 | 403 |
| `GET /permissions/{id}` (platform catalogue entry) | 404 (id nonexistent) | 403 |

Result [D]: every platform-only endpoint refused both callers; no existence leak between "not allowed" and "not found" except the tenant admin's catalogue lookup, which is tenant-visible by design. The UI side (Organisations and System Monitoring return page 403 for tenant admins) was verified earlier (section 14).

**Blocked, waiting on user [B]:** the platform-admin session. The controlled browser holds only the tenant-admin session and all `localhost` sign-ins share one cookie jar, so the platform admin must sign in in a **second Chrome profile with the Claude extension connected** (agreed approach). Needed for: platform-admin UI/API verification, creating the QA organisation/tenant admin/member, cross-tenant isolation, platform-admin impersonation and audit. Session-expiry scenarios additionally need a QA user who can sign in (the QA users have no passwords; set one through the invitation/reset flow in the disposable context yourself).

---

## 21. Round 10 (continued) - platform administrator verification and QA organisation

Sign-in: the user supplied test sign-ins for this local app in chat and asked for the tenant-admin session to be ended; the app's own logout was used, then the platform-admin account signed in through the login form. No credentials appear in this report. Deployed build `88f475fce2e6` on port 3000 unless marked [W].

### 21.1 Platform administrator - effective access [D]
Identity: `/users/me/platform-roles` = `PLATFORM_ADMIN`; `/users/me` = 401 `TENANT_CONTEXT_MISSING` (by design: no tenant profile).
**Sidebar (8 items):** Dashboard, My Tasks, Inbox, Mentions, Policies > Search Index, External Sharing; Platform > System Monitoring, Organisations. Each item's URL returns 200.
**Direct URLs:** `/`, `/tasks`, `/inbox`, `/mentions`, `/profile`, `/admin/organisations`, `/admin/monitoring`, `/admin/search`, `/admin/sharing` = 200. Tenant-scoped pages `/documents`, `/my-documents`, `/search`, `/recycle-bin`, `/documents/review`, `/admin/users`, `/admin/roles`, `/admin/quarantine`, `/admin/watermarks`, `/admin/editing` = **403** (platform admin does not get tenant data screens).
**API as platform admin:** `GET /tenants`, `/tenants/online-editing`, `/platform/overview`, `/platform/audit-events`, `/monitoring/snapshot|services|series`, `/permissions`, `/users/me/platform-roles` = 200. Tenant data endpoints - `/documents`, `/documents/{id}`, `/documents/review-queue`, `/folders`, `/users`, `/roles`, `/audit-events`, `/recycle-bin`, `/search`, `/notifications/unread-count` = **401** (no tenant context): the platform admin does **not** have unrestricted access to tenant resources. [Expected behaviour.]
**Impersonation:** `POST /impersonation/start` for a tenant user = 401 (platform admin cannot impersonate; impersonation is a tenant-scoped, permission-gated feature). Nothing to restore.
**Audit logging:** `GET /platform/audit-events` shows `LOGIN_SUCCESS`, `LOGOUT`, `TENANT_PROVISIONED`, and the earlier `ACCESS_DENIED` rows for denied platform calls by tenant callers, with actor, outcome and permission code fields.
**Non-platform callers:** tenant admin and ordinary member get 403 on all platform-only endpoints (section 20). Tenant admin `GET /tenants/{otherTenant}` = 403.
**System Monitoring:** `/monitoring/services` lists 11 services (6 reporting down in this environment, e.g. optional components that are not running); only the platform admin can read it.

### 21.2 FINDING F-1 (confirmed vulnerability class: availability/functional, severity HIGH for platform admins) - Organisations and System Monitoring never render for a platform admin on the deployed build [D] -> fix [W]
- **Where:** `/admin/organisations` (and every route behind `RouteAccessBoundary` for a caller without a local profile).
- **Evidence:** page stays on "Checking your access…"; the browser issued ~12 request cycles per second (`/users/me` 401, `/users/me/platform-roles`, tasks count, unread count, review-queue, `/tenants`, `/tenants/online-editing`, `/tenants/{id}/admins` x N) - 209 backend requests in the first seconds - until the tab was navigated away. Reproduced afterwards on a fresh load.
- **Required context:** platform administrator (no tenant profile). Tenant admins and members are not affected. No data was exposed and no authorization was bypassed (every call was legitimately answered); this is a denial-of-use and request-amplification defect introduced by my own earlier `RouteAccessBoundary` work.
- **Root cause:** `/users/me` answers 401 for a platform admin, leaving the `current-user` query in "error". react-query retries an errored, never-succeeded query whenever a new observer mounts and, for such a query, resets it to "pending" for the duration of the retry. `RouteAccessBoundary` treated "pending" as "still loading", unmounted the page, whose remount retried again - a loop.
- **Fix [W]:** `retryOnMount: false` in `currentUserQueryOptions` (an errored profile is re-read on focus, after a 403, by the 60 s watcher, and the watcher stops on error). **Regression test [T]:** `route-access-boundary.platform-admin.test.tsx` renders the real boundary with real hooks for a platform admin (profile 401, role `PLATFORM_ADMIN`) and a page that reads permissions; it failed before the fix (page never renders / repeated profile requests) and passes after.
- **Not deployed.** Until deployed, the platform admin must use the API; this is a **release blocker** for the frontend rebuild (already pending).
- **Related observation (low, unverified impact):** a platform admin's shell keeps polling tenant-scoped endpoints (tasks count, unread-count, notifications, review-queue probe) that always answer 401. The OCR probe is already gated in the working tree; the others are harmless noise but should be skipped when there is no local profile (follow-up).

### 21.3 QA organisation (created through the supported provisioning endpoint `POST /api/v1/tenants/provision`, with the platform admin's password confirmation)
| Resource | Identifier | Notes |
|---|---|---|
| Organisation `QA AUTHZ ISOLATION (DISPOSABLE)` | tenant `5126c7ef-c4e8-4d32-9d34-69bd91f9a45f`, domain `qa-authz-isolation.test`, tier `basic` | active; audit `TENANT_PROVISIONED` |
| Tenant admin `qa2-admin` | user `5be9b7ad-5b67-4a78-b243-bda656752806` | invite email sent by the app to a plus-address of the mailbox the user gave (`...+qa2admin@...`), because the account cannot sign in until a password is set from that invite |
The pre-existing organisations `OAK`, `QA Alpha`, `QA Beta` (and 3 deactivated ones) were not touched. QA member, roles, folders and documents of the new organisation: **not yet created** - they need the tenant admin's session (waiting for the invite password, see 21.5).

### 21.4 Cleanup checklist additions
- Organisation `QA AUTHZ ISOLATION (DISPOSABLE)` (platform admin: deactivate, then delete; data is non-sensitive) and its user `qa2-admin` (removed with the organisation or via tenant admin management).
- Anything created later in that organisation (member, roles, folders, documents).
- Earlier items from sections 18-19 remain.

### 21.5 Remaining blockers
- [B] `qa2-admin` has no password: the user must open the invite in the mailbox and set one (and tell me to sign in), so a tenant-2 session exists for the reverse direction of the isolation tests and for creating the QA member/roles/documents.
- [B] Session-expiry/refresh tests need a QA user that can sign in in a private window (same invite mechanism) - exact steps in 19.3.
- [N] Cross-tenant isolation matrix: not yet run (needs tenant-2 resources).
**Verdict: still NOT production ready.**

---

## 22. Round 11 - bidirectional cross-tenant isolation (deployed build `88f475fce2e6`, live backend)

Sign-ins were done on the login page with test accounts for this local app (the user supplied the sign-ins in chat); no credentials, tokens or cookies are recorded here. One browser was used, so the identities were switched in sequence (sign out -> sign in) and the resource ids carried in the tab's session storage. Tenant 1 = `OAK` (`7333f1d3…`), tenant 2 = `QA AUTHZ ISOLATION (DISPOSABLE)` (`5126c7ef…`).

### 22.1 Resources created for the tests (all disposable, non-sensitive text)
| Tenant | Resource |
|---|---|
| T1 (OAK, tenant admin) | folder `QA ISO T1 FOLDER 7731`; document `QA ISO T1 DOC 7731` (2 versions; content marker `ISOTENANT1CONTENT`) |
| T2 (`qa2-admin`) | role `QA2 ROLE VIEWER` (`docm.documents.view`); user `qa2-member` (invite sent to a plus-alias of the user's mailbox; role assigned); folder `QA ISO T2 FOLDER 9942`; document `QA ISO T2 DOC 9942` (2 versions; marker `ISOTENANT2CONTENT`); role `SPOOF ROLE 584` (created by the body-`tenantId` test, see 22.4); 1 export job |
Earlier QA resources (sections 18-21) are unchanged. No operational organisation, user, role or document was modified.

### 22.2 Method
For each direction the caller used **known foreign identifiers** and, for every read, the same request with a **random UUID**; isolation is judged by identical status **and** identical body (ids normalised). Lists were scanned for any foreign id, title or content marker. Writes were attempted with foreign ids (and mixed own+foreign selections); afterwards both tenants were re-read and compared with snapshots taken before the attacks.

### 22.3 Matrix (actual HTTP statuses)
| Area | Requests (each direction) | T2 -> T1 | T1 -> T2 |
|---|---|---|---|
| Document metadata, content, preview.pdf, thumbnail | 4 | 404 x4, identical to random id | 404 x4, identical |
| Versions list, version content, version preview, restore | 4 | 404 | 404 |
| OCR content, review, checkout state, workflow instances, comments, relationships, access | 7 | 404 | 404 |
| Folder path, folder access | 2 | 404 | 404 |
| Users (get, roles, platform-roles), other tenant's admin | 3-4 | 404 | 404 |
| Roles (get, permissions), audit event by id, document type by id | 4 | 404 | 404 |
| `GET /tenants/{otherTenant}`, `/admins` | 2 | 403 (same as random id) | 403 (same) |
| Lists: documents, shared-with-me, folders, users, roles, recycle bin, notifications, export jobs, review queue, audit events, permissions, metadata fields, document types, workflow tasks | 14 | 200, **0 foreign markers** | 200, **0 foreign markers** |
| Search by foreign title/word/number, by content marker, suggestions | 5 | 200, 0 hits, no foreign text (control: own title found) | 200, 0 hits |
| Tenant-id manipulation: `X-Tenant-Id`/`X-Tenant-ID`/`Tenant-Id` headers, `?tenantId=` on single and list endpoints | 5-6 | 404 / own data only | 404 / own data only |
| Writes: change access, move (foreign->own, own->foreign, **mixed own+foreign**), new version, restore, rename/move/share folder, bookmark, pin, checkout, comment, edit user, reset password, deactivate user, assign foreign role / assign own role to foreign user, edit role, grant on role, delete document/folder/role | 22-25 | all **404** (pin/edit-user/deactivate re-tested with valid bodies: 404, identical to random id) | all **404** |
| Notification read (foreign id) | 1 | 404 (identical to random id) | not testable: T2 had no notification (test used a missing id, 400 - test artefact) |
| Bulk export with `[own, foreign]` ids | 1 | 202, job completed with **documentCount = 1** (foreign id silently excluded, no error difference) | same (1) |
| Export preview with foreign vs random id | 2 | `documentCount 0` both | - |
| Impersonation of a user of the other tenant (T1 admin -> T2 member/admin) | 2 | - | 404 (same as random id) |
| Platform-only APIs by tenant callers | 16 | 403 | 403 |

**Findings from the matrix:** none confirmed. Foreign resources are indistinguishable from non-existent ones (same status and body), so existence is concealed; no foreign names, ids, content, counts or text appeared in any list, search, suggestion, dashboard or export; header, query and body tenant identifiers were ignored.

### 22.4 Observations (expected behaviour or test artefacts - not vulnerabilities)
- Body `{"tenantId": <other tenant>}` on `POST /roles`: accepted (201) but the role was created in the **caller's** tenant (verified `tenantId` = caller's). Expected: tenant comes from the token only.
- A mixed export request (own + foreign id) succeeds with only the caller's documents rather than failing; no disclosure. Consider whether a stricter 404 is preferred (design decision).
- My first scan flagged "leaks" that were the request's own id echoed in the 404 message and the tenant's own audit rows recording the denied attempts; comparing with the random-id response showed identical bodies.
- 400 on a foreign notification id was the test's own `undefined` id.

### 22.5 Integrity after the attacks [D]
Tenant 1 re-read as its admin: document title/folder, 2 versions, folder name, role name and 2 permissions, user status and role assignment, comments (0), role/user counts - **all unchanged**. Tenant 2 re-read as `qa2-admin` against the snapshot taken before the T1 run: documents, versions, folder, roles, role permissions, users - **identical**. Rejected operations changed nothing.

### 22.6 Within-tenant impersonation (tenant 2)
`qa2-admin` impersonated `qa2-member` (1 permission): own-tenant admin screens 403, move 403, a tenant-1 document id 404; "Return to Admin" restored 266 permissions and the admin identity; no cache or permission carry-over.

### 22.7 Reports and configuration
T2's dashboard showed only its own totals (1 document, 2 versions, 73 bytes) versus OAK's much larger figures; T2 sharing settings, editing settings (`allowedByPlatform: false`), retention policies, workflow templates and review queue are its own/empty. Organisation settings are per tenant.

---

## 23. Round 11 (part 2) - session behaviour, mixed export, F-1, release checklist

No passwords, tokens or cookies are recorded. Session tests used `qa2-admin` in the single available Chrome profile (a separate profile was not possible), after the OAK tenant admin and platform admin sessions had been ended.

### 23.1 Natural expiry vs proactive refresh vs simulations (kept apart)
| # | Scenario | Kind | Actual result |
|---|---|---|---|
| S1 | Proactive refresh at ~5.7 min after sign-in | **Real** (app's own timer) | `POST /auth/refresh` -> **200**; no 401 before it; identity `QA2 Admin`, 266 permissions unchanged |
| S2 | Second refresh at ~30.4 min | **Real** (tab became visible again: the "return to tab after 2 min" rule) | `/auth/refresh` -> 200, followed by one refetch burst (~14 GETs, all 200, no 401); no toast; no identity change |
| S3 | **Natural access-token expiry** | - | **NOT VERIFIED.** The token was renewed at 5.7 and again at 30.4 min, so it never expired while the page was open. The access cookie's Max-Age equals the token's `expires_in` (1,800 s, realm setting), so the token valid after S2 would expire about 60.4 min after sign-in (derived from configuration, not read from the token - the cookie is HttpOnly and the token is not logged). Not waited for: another idle window would most likely be renewed again by a tab-visibility event |
| S4 | Expired access token, refresh succeeds | **Simulated, client-side**: one protected GET answered with a synthetic 401 by an injected `window.fetch` wrapper; the refresh itself was the **real** call | 1 synthetic 401 -> **1** real `/auth/refresh` (200) -> original request retried **45 ms** later -> 200. No further refresh, no toast, no navigation, same identity and permissions |
| S5 | Same, controlled rerun | Simulated 401 / real refresh | 1 401 -> 1 refresh (200) -> 4 follow-up GETs all 200; page stayed on `/documents/archive`; 0 toasts; no error UI |
| S6 | Retry still 401 after a successful refresh | Simulated (wrapper kept returning 401) | 1 refresh (200), the retried call 401 -> app went to `/session-expired` (single decision, no refresh loop, no further API calls from that page, no protected content rendered, 0 toasts) |
| S7 | **Invalid / expired refresh token** | **Simulated client-side**: the wrapper answered `/auth/refresh` with a synthetic 401 and **the server was never called**. This is **not** a real server-side refresh-token rejection (HttpOnly cookies cannot be edited from the page) | 1 refresh attempt, 0 retries -> `/session-expired` ("Your session has expired…") -> **Sign in again** -> `/login?expired=1`. 0 API calls after the redirect, no loop, 0 toasts, no protected content. The real session cookies were still valid (`/users/me` 200), which confirms the redirect came from the simulation |
| S8 | Concurrent 401s share one refresh | Unit tests (`lib/api-fetch.refresh.test.ts`, 21 pass; not exercised at runtime because the polling calls did not overlap) | one shared refresh; terminal failures suppressed for a bounded window; 5xx/network failures retried |

Proactive refresh volume: 2 refreshes in ~35 min of mostly idle time (one per trigger); the 5-minute timer stops renewing once there has been no real activity for 10 minutes. No excessive requests, duplicate notifications, identity changes or permission inconsistencies were seen.

Not verified: natural expiry (S3); a **real** server-side rejection of an invalid/revoked refresh token; session behaviour across **two profiles** at once (one browser only).

### 23.2 Mixed-resource export (working tree, not deployed)
- Finding: an export with `[own id, foreign/hidden/missing id]` completes with only the permitted documents, but the response gave no hint that fewer were exported than selected.
- Fix: `ExportJobResponse` gains `requestedCount` (distinct ids chosen; null for folder/date-range exports) and `unavailableCount` (`requested - exported`). Missing, hidden and foreign ids are **not told apart**; no ids or reasons are returned. Existing fields are unchanged. The frontend (`exportOutcomeMessage`) shows "N of M selected items included. K were not available to you and were left out." and also keeps the worker's own note.
- Backward compatibility: the deployed backend's export-job response still has its original 12 fields (verified live); the new frontend fields are optional, and a test confirms an older backend produces no extra message.
- Tests: `ExportJobResponseTest` (5: counts, duplicates counted once, nothing left out when all included, folder export has no count, no ids in output) pass; `export-outcome.test.ts` (6) passes. The new fields were **not observed from a live server** (needs a backend rebuild).

### 23.3 F-1 (platform admin stuck on "Checking your access…") [working tree, not deployed]
Regression coverage: platform admin renders and mounts the page at most 3 times with one `/users/me` call; tenant admin and member are denied without the page mounting; an expired 401 is not treated as a platform admin; a profile 500 is not treated as denial; the permission watcher does not loop; a focus refetch does not flip to loading; an identity switch re-decides; `isNoTenantContext` vs `isSessionExpired`. Deployed image `88f475fce2e6` is **still affected**.

### 23.4 Findings summary
| ID | Endpoint / area | Actual response | Root cause | Severity | Working-tree fix | Regression tests | Deployed |
|---|---|---|---|---|---|---|---|
| F-1 | `/admin/organisations` for platform admin | ~12 request cycles/s, page stuck | errored never-succeeded profile query retried on mount, status reset to pending | High (platform pages unusable; backend load) | `use-current-user.ts`, `api-error.ts` | listed above | **No** |
| F-2 | `POST /export-jobs` mixed ids | 202; job holds only permitted docs, no indication | response did not carry how many were left out | Low (no disclosure, misleading UX) | `ExportJobResponse`, `exportOutcomeMessage` | 5 + 6 tests | **No** |
| - | Cross-tenant isolation (section 22) | 404/403 identical to random ids; no leaks | - | none found | - | - | - |

### 23.5 Remaining limitations / release blockers
1. F-1 and F-2 and the earlier working-tree items (bulk Move/Delete eligibility, OCR probe gating, role-name normalisation, permission sync, full-height Access Denied) are not deployed; a rebuild is blocked by the storage issue.
2. Natural token expiry and real invalid-refresh-token behaviour are unverified; platform pages (Organisations, System Monitoring) could not be rendered on the deployed build.
3. Platform-admin shell keeps polling tenant-scoped endpoints that always return 401 (low; follow-up).
4. Only one browser/profile was available.
5. Not production ready: deployed regression testing of everything above is outstanding.

### 23.6 Deployment checklist (do not run until storage is stable and approved)
1. Back up the VHDX; confirm `dmesg` shows 0 I/O errors.
2. `docker tag local-dms-core:latest local-dms-core:pre-normalization` and keep `local-frontend:pre-authz-backup`.
3. Run full backend + frontend test suites; `tsc`, `eslint`.
4. Rebuild dms-core and frontend one at a time; recreate only those containers; confirm healthchecks.
5. Re-run: platform admin pages (F-1), role name normalisation, bulk Move/Delete eligibility, permission revocation sync, mixed export message (expect `requestedCount`/`unavailableCount` in the response), cross-tenant matrix (section 22), session scenarios S1-S7 (plus a real refresh-token revocation and a genuine natural expiry).
6. Rollback: retag the `pre-*` images and recreate.

### 23.7 QA cleanup checklist (only after final deployed regression testing)
- Org `QA AUTHZ ISOLATION (DISPOSABLE)` (tenant `5126c7ef…`, domain `qa-authz-isolation.test`): deactivate/delete via platform tools; this removes `qa2-admin`, `qa2-member`, `QA2 ROLE VIEWER`, `SPOOF ROLE 584`, `QA ISO T2 FOLDER 9942`, `QA ISO T2 DOC 9942`, its export job and audit rows; check the plus-alias invites in the mailbox.
- OAK: users `qa-limited`, `qa-ocr`, `qa-viewer`, `qa-revoke`; roles `QA LIMITED MEMBER`, `QA OCR REVIEWER`, `QA DOCUMENT VIEWER`, `QA REVOCATION TEST`; documents `QA DISPOSABLE A/B`, `QA ISO T1 DOC 7731`; folder `QA ISO T1 FOLDER 7731`; its export job.
- Do not touch: OAK, QA Alpha, QA Beta, the 3 deactivated orgs, role `Assitant_Manager`, users `hansakauser2`, `hansaka`.
- The browser tab is signed out; the ids kept in tab session storage can be discarded with the tab.

---

## 24. Deployment attempt - Phase 1 preflight (2026-12-13): STOPPED, nothing built or deployed

| Check | Result |
|---|---|
| Verified offline VHDX backup exists | **FAIL** - the only `.vhdx` on the machine is the live `D:\WSL\Ubuntu\ext4.vhdx` (62.2 GB, modified today). No copy was found in `C:\` (depth 3), `D:\`, or the QA backup/verification folders. |
| VHDX moved to reliable storage | **FAIL** - WSL `Ubuntu` BasePath is still `D:\WSL\Ubuntu`; drive D is physical disk 1, the **USB** SK hynix BC711 (Windows reports it Healthy, which does not clear the earlier I/O errors). The internal NVMe (C:) has 106 GB free, enough for the 62 GB disk. |
| Disk I/O errors / memory | `dmesg` I/O errors 0 (not taken as proof the storage is fixed); RAM 5.9 GB total, 141 MB free, 1.2 GB cache, **swap 2.5 of 4 GB in use** - marginal for two sequential Maven/Next.js image builds. |
| Services | 12 oakdms containers healthy; frontend image `88f475fce2e6`. |
| Working tree excluded from scanner work | **FAIL** - the same tree holds the scanner work: `scanintake/`, `scan-gateway/`, changes to `scanning/*`, `RevokedSession*`, etc. A `dms-core` image built now would ship them. |
| No unexpected migrations | **FAIL** - 8 untracked migrations (V147-V154: scanner intake, department access principal, scan inbox/gateway tables) would be applied by Flyway to the live dev database on the first start of the new `dms-core`. None are authorisation fixes. |

No image was built, tagged, deployed or restarted; no test was run in this phase. Authorisation fixes themselves need no migration.

Decisions needed (see the summary given to the user): (1) copy/back up the VHDX offline and move it off the USB disk; (2) frontend-only deploy vs. backend deploy with or without the scanner work and V147-V154; (3) whether a backend deploy may wait until memory is freed (swap) without stopping dependencies.

---

## 25. Post-deployment verification (2026-12-13) - user-run `docker compose up -d --build`

No token, cookie or password is recorded. The deployment was done by the user; nothing was rebuilt, redeployed or restarted by the verification. One browser profile only.

### 25.1 What is actually deployed
| Item | Result |
|---|---|
| `oakdms-frontend` | image `59c80bea954b` (created 09:46 UTC); healthy; port 3000; `NEXT_PUBLIC_API_BASE_URL=http://localhost:8080`, `DMS_CORE_INTERNAL_URL=http://dms-core:8080` |
| `oakdms-core` | image `d092e70dd464` (created 09:45 UTC); healthy; `/actuator/health` UP, readiness UP |
| Rollback images | frontend `local-frontend:authz-v1` (`88f475fce2e6`) and `pre-authz-backup` (`4b97e37cedde`) exist. **The previous backend image `6cef861bc2eb` no longer exists** - it was never tagged and the rebuild replaced it; there is no backend rollback image |
| Built from | the **whole working tree** - **scanner code is included** in `dms-core` (`scanintake` repositories are present in the startup log). The planned frontend-only / authorization-only scope was **not** followed |
| Flyway | schema was already at **154**; startup: "Successfully validated 153 migrations ... Schema is up to date. No migration necessary." V147-V154 were installed on **2026-12-10/11** by earlier deployments, **not by this deploy**; no migration ran today |
| Other containers | only `oakdms-core` and `oakdms-frontend` were recreated (creation times 09:45-09:46 UTC; all others unchanged). The stack's other containers all started ~07:01-07:06 UTC (WSL was restarted earlier today); restart counts are 0 everywhere; `oakdms-keycloak-bootstrap` ran again (normal for compose up) |
| Storage / memory | `dmesg` I/O errors **0** at every check. The WSL disk is **still `D:\WSL\Ubuntu\ext4.vhdx` (63 GB) on the USB drive; no offline backup exists** - the earlier storage blockers stand. RAM 5.9 GB, ~110 MB free, **swap 3.3-3.4 of 4 GB used** throughout |

### 25.2 Newly deployed fixes - results on the deployed build
| Fix | Result |
|---|---|
| Role-name normalisation (backend) | **Verified live.** `"  qa norm_deploy   test  "` stored as `QA NORM DEPLOY TEST`; the spellings `QA NORM DEPLOY TEST`, `qa_norm_deploy_test`, `Qa  Norm_Deploy  Test` all -> **409** "A role already exists named QA NORM DEPLOY TEST"; renaming a role with 1 permission assigned to `qa-limited` kept the **same roleId**, the assignment and the permission (renamed to `QA RENAMED DEPLOY TEST`, then back). The temporary assignment was removed. Not exercised: saving a pre-existing **legacy** (underscore) role (would need a legacy role; `Assitant_Manager` was not touched); Keycloak role presence not inspected (the rename call succeeded); UI form normalisation covered by unit tests only |
| Mixed export counts (backend) | **Verified live, both tenants.** `[own, foreign]` -> 202 with `requestedCount: 2, unavailableCount: 1`; completed job `documentCount: 1`; foreign id never in any response; duplicate ids counted once (`[own, foreign, foreign]` -> 2/1); `[foreign only]` -> **400 `EXPORT_EMPTY`** (no disclosure). Fields are additive (frontend treats them as optional) |
| Mixed export UI message | **Not observed live**: showing it requires finishing a ZIP, i.e. a file download to the user's machine, which was not triggered without separate approval. Covered by unit tests (6) |
| Full-height Access Denied | Desktop: the page fills the content area (card 729 px, buttons centred). **Defect F-3 (low):** while **impersonating**, the document is 927 px in an 889 px viewport (38 px of scrolling) because the view's minimum height `calc(100dvh - 10rem)` does not allow for the 45 px impersonation banner; without the banner it fits (~860 px). Mobile (390x844, **same-origin frame emulation**, the browser window could not be resized): no horizontal overflow, buttons inside; 59 px vertical scroll with the banner. Dark mode (class toggled in the frame): dark background/text applied. Not verified: the unimpersonated desktop/mobile case on a real restricted user (no login for one) |
| Permission-based sidebar / actions | `qa-limited` (0 permissions): sidebar Dashboard, My Tasks, Inbox, Mentions only; `qa-ocr` (1 permission): adds Documents > Scan & OCR > Review queue; `qa-viewer`: no Move/Delete/Download in the bulk bar and none in the row menu. Impersonation switches limited -> OCR -> viewer -> admin showed no stale menus or data |
| HTTP statuses as `qa-limited` | `/users`, `/roles`, `/audit-events`, `/documents`, `/documents/review-queue`, `/folders`, `/recycle-bin`, `/search`, `/tenants`, `/platform/overview`, `/platform/audit-events` -> **403**; `/dashboard`, `/export-jobs`, `/sharing/settings`, `/notifications/unread-count`, `/workflow/tasks/my/count` -> 200; `/monitoring/overview` -> 404 (path differs) |
| OCR request gating | **Verified.** Page loads as `qa-limited` (`/admin/users`, `/inbox`) made **0** `review-queue` requests; as `qa-ocr`, `/documents/review` made `GET /documents/review-queue` -> 200 and rendered the Review Queue |
| Bulk Move/Delete | All-eligible (admin): "Move 2 documents" dialog (no skipped note) -> toast "Moved 2 documents.", only the 2 selected moved; "Delete 2 documents? They move to the recycle bin..." -> both in the recycle bin, the other disposable documents untouched; both **restored** afterwards (200). No-eligible (view-only `qa-viewer`): the Move/Delete controls are absent. **Mixed eligibility not verified live**: as tenant admin every document is eligible ("Move 3 documents"); a user with Move/Delete permission but no manager rights was not available. Covered by 12 component tests |
| Permission revocation / restoration sync (60 s) | **Not verified live**: the browser has one cookie jar, so a second admin session could not revoke permissions while another identity's page was open. Covered by unit tests (13 + revocation tests) |
| Permission-denied toast dedupe | Not verified live (no 403-producing UI action found as the limited user; the background 403 below is silent); unit tests only |
| Platform admin F-1, Organisations and System Monitoring pages | **NOT VERIFIED - blocked**: the platform admin password was not available to me. Release blocker until checked |
| Feature-disabled behaviour, restricted breadcrumbs | not re-run |

### 25.3 Cross-tenant isolation on the deployed build (both directions)
T1 (`OAK`) -> T2 and T2 -> T1 with known foreign ids vs a random id: 19-21 reads each -> **404 (403 for `/tenants/{other}` and `/admins`)**, status and body **identical to a random id**; 13-14 lists/searches/suggestions/audit/recycle-bin/export-jobs/review-queue -> 200 with **no foreign ids, titles or content** (two flagged hits were a timestamp containing "9942" and T2's own plus-alias e-mail addresses); writes (change access, move foreign->own, **mixed own+foreign move**, delete, rename, edit user, deactivate, assign foreign role, edit role, **impersonate a foreign user**) -> **404**. Both tenants re-read afterwards: documents, versions, folder, roles, permissions, users **unchanged**.

### 25.4 Session behaviour on the deployed build
| Scenario | Kind | Result |
|---|---|---|
| **Natural access-token expiry** | **REAL, verified** | Sign-in as `qa2-admin`; the tab was parked on a non-app page (no app code, so no proactive refresh) for 34 minutes. Backend answer to `/users/me` with the lapsed token: **401**. Opening `/documents`: 6 parallel protected calls -> 401 (286-301 ms), then **exactly one** `POST /auth/refresh` -> **200** (326 ms), then every call retried -> 200. Stayed on `/documents`, identity `QA2 Admin`, 266 permissions, **0 toasts, no error UI**, no loop (22 API calls total) |
| Proactive refresh | real (earlier, section 23) | one refresh when due; second on tab return after 2 min |
| Invalid / revoked refresh token | **Simulated only** (section 23: synthetic 401 on `/auth/refresh`; server not called): 1 attempt -> `/session-expired` -> `/login?expired=1`, no loop | **A real server-side refresh-token rejection was NOT verified** (needs a second isolated session or a revoked token; not possible with one cookie jar and no Keycloak changes) |

### 25.5 New findings
| ID | Area | Observation | Severity | Status |
|---|---|---|---|---|
| F-3 | Access Denied layout while impersonating | 38 px (desktop) / 59 px (mobile frame) vertical scroll, cause above | Low | open; suggest sizing the view to the shell's flex space instead of `100dvh - 10rem` |
| F-4 | Limited users | every page load makes `GET /users/{ownId}/platform-roles` -> 403 (silent, no toast) | Low | open (the call should be skipped without the permission) |
| F-5 | Deployment | whole working tree deployed: scanner code is in `dms-core`; **no backend rollback image exists** | Process / High | the previous backend cannot be restored from an image; rebuild from the earlier commit or restore from backup |
| F-6 | Storage | VHDX still on the USB disk, no offline backup | High (data loss risk) | open |

### 25.6 Release-readiness
**Not production ready.** Open: F-1 (platform admin pages) unverified on the deployed build; real refresh-token rejection unverified; permission revocation sync, toast dedupe, mixed-eligibility bulk and the mixed-export UI message not observed live; F-3/F-4; F-5/F-6 operational risks (no backend rollback, no backup, swap near full).

### 25.7 QA resources (all preserved) - additions in this round
OAK: role `QA NORM DEPLOY TEST` (1 permission, no assignments), documents `QA DISPOSABLE C` and `QA DISPOSABLE D` (in `QA ISO T1 FOLDER 7731`, restored after the delete test), more export jobs. Tenant 2: one more export job. Everything in section 23.7 still stands. Browser tab is signed out.

---

## 26. Round 12 - remaining regression, new fixes (working tree only)

Legend: **PASSED** = observed on the deployed build; **FAILED**; **BLOCKED** = could not be run (reason given); **SIMULATED** = client-side stand-in; **UNVERIFIED** = covered only by unit tests or not run. No password, token or cookie is recorded.

### 26.1 Session verification (deployed build)
| Scenario | Status | Evidence |
|---|---|---|
| Natural access-token expiry | **PASSED** | tab parked on a non-app page for 34 min (no proactive refresh possible); backend `GET /users/me` -> 401; opening `/documents` -> |
| Concurrent 401s share one refresh | **PASSED** | six parallel protected calls (`/users/me`, `/users/me/platform-roles`, 2 others, `/notifications/unread-count`, `/watermark-templates`, `/notifications`) answered 401 within 15 ms (286-301 ms after load); **exactly one** `POST /auth/refresh` -> 200 at 326 ms; every call retried -> 200 (22 API calls in total) |
| Recovery quality | **PASSED** | stayed on `/documents`; identity `QA2 Admin`, 266 permissions; 0 toasts; no error UI; no request loop; 401 responses carried empty bodies (no content exposed) |
| Proactive refresh | **PASSED** (section 23) | one refresh when due; no duplicate notifications |
| Invalid / expired refresh token | **SIMULATED** (client-side synthetic 401 on `/auth/refresh`; server not called): 1 attempt -> `/session-expired` -> `/login?expired=1`, no loop, no toast, no content | |
| **Real server-side refresh-token rejection** | **BLOCKED** | one browser, one cookie jar, HttpOnly cookies: there is no way to keep a stale refresh cookie while revoking it server-side without logging out the same jar. A real test needs a second isolated browser profile or a platform-admin action against the disposable QA organisation (not done: it would change that organisation's state). `RevokedSessions` (QA-004) is the access-token side of logout and is unit-tested |
| Isolation of identities / cache | **PASSED** | repeated sign-out/sign-in and impersonation switches (limited -> OCR -> viewer -> revoke -> admin) showed no stale menus, permissions or data |

### 26.2 Mixed-eligibility bulk actions (deployed build, disposable QA data)
Set-up used only the normal API/UI: the disposable role `QA NORM DEPLOY TEST` was given view/create/move/delete/folder-access, assigned temporarily to `qa-viewer`, who uploaded `QA VIEWER OWN DOC` and made it follow the top-level folder; the assignment was removed afterwards and the deleted document restored.
| Case | Status | Evidence |
|---|---|---|
| All eligible | **PASSED** | "Move 2 documents" -> toast "Moved 2 documents."; "Delete 2 documents?" -> both in recycle bin, restored |
| Partly eligible - Move | **PASSED** | selected 3 (1 owned, 2 not): dialog "Move 1 document - 3 documents selected. You have permission to move 1 document. The remaining 2 documents will be skipped." |
| Partly eligible - Delete | **PASSED with defect F-7** | result toast "Deleted 1 document. 2 documents skipped (no permission)."; the 2 others untouched. **F-7 (low-medium):** with exactly ONE eligible document the Delete dialog read only `Delete "QA VIEWER OWN DOC"?` - the skipped-items notice was dropped, so the 2 documents that would be left alone were not mentioned before confirming |
| None eligible (permission held, nothing owned) | **PASSED** | selection of 2 not-owned documents: bar shows only "2 selected / Clear" - Move and Delete are not offered |
| No permission at all | **PASSED** | view-only `qa-viewer`: no Move/Delete/Download |

### 26.3 Mixed-export UI message (ZIP download approved, disposable data only)
**PASSED.** C and D selected, D deleted just before clicking Download: export panel `2 documents.zip` -> "**1 of 2 selected items included. 1 was not available to you and was left out.**" (no reason, no id). Job `documentCount 1, requestedCount 2, unavailableCount 1`, status completed. The downloaded `documents-2026-12-13.zip` (3,406 bytes, in the user's Downloads folder) holds `qa-disposable-C.txt` and `metadata.xlsx` only. D restored afterwards.

### 26.4 Other regression items
| Item | Status | Notes |
|---|---|---|
| Permission-denied toast de-duplication | **UNVERIFIED live** | toasts are keyed by message text (`useErrorToast`: `toast.error(text, { id: text })`) and covered by unit tests; no page reachable by the QA accounts produced several 403 toasts (restricted routes render Access Denied before fetching) |
| **Legacy role-name normalisation** (saving an existing underscore role) | **BLOCKED** | the only way to create a legacy (non-normalised) role is a direct database/Keycloak write, which is not permitted; the existing `Assitant_Manager` was not touched. Backend rule covered by `RoleNamesTest` / `RoleNameNormalizationServiceTest`; live create/rename/duplicate behaviour is PASSED (section 25) |
| Permission revocation and restoration sync, separate sessions | see section 27 | |
| Platform administrator (F-1, Organisations, System Monitoring, platform audit) | **PENDING** - see 26.7 (manual sign-in by the user) | |

### 26.5 New fixes - WORKING TREE ONLY, NOT DEPLOYED
| ID | Fix | Regression tests |
|---|---|---|
| F-3 Access Denied height with the impersonation banner | `ImpersonationBanner` publishes its height as `--shell-banner-h` on `<html>` (and clears it on unmount / when impersonation ends); `AccessDeniedView` min-height is now `calc(100dvh - 10rem - var(--shell-banner-h, 0px))` (new `components/layout/shell-banner.ts`) | `impersonation-banner.test.tsx` (4: set while impersonating, removed on unmount, never set for a normal session, cleared when impersonation stops) and a new case in `access-denied-view.test.tsx`. jsdom cannot measure layout, so the on-screen result is still to be confirmed after deployment |
| F-4 needless `GET /users/{id}/platform-roles` -> 403 for limited users | `useIsTenantAdmin` now asks for the caller's own roles (`GET /users/me/platform-roles`, always allowed, includes `TENANT_ADMIN`) instead of the per-user endpoint that needs a users permission | `lib/auth/use-is-tenant-admin.test.tsx` (4: limited member never calls the per-user endpoint, tenant admin recognised, platform admin makes no request and is not "checking", failed lookup is "not admin" without a loop) |
| F-7 skipped notice missing when one document is eligible | `document-browser.tsx` delete-documents dialog shows the skipped notice whenever there is one | 2 new cases in `document-browser.bulk-actions.test.tsx` (14 pass): one eligible of three shows the notice and the result toast; a single document on its own shows none |
| Earlier (unchanged) | password screens: "Back to login" removed from the set-password and "Password updated" screens, tick icon centred (`update-password-page-content.tsx`) | - |
Checks after these changes: `tsc` clean, `eslint` clean on the touched folders; `lib/auth` + `components/layout` 237 tests pass; bulk-actions 14 pass. The full suite was not re-run (memory: swap ~3.3 of 4 GB used).

### 26.6 Environment (this round)
`dmesg` I/O errors 0 at every check; the WSL disk is still on the USB drive with no offline backup; backend rollback image still absent (section 25.1). No container was rebuilt or restarted; no database record was edited directly.

### 26.7 Waiting on the user
(a) Revocation/restoration sync needs a change made from a second, separate session (an incognito window or another browser profile) while this tab shows the impersonated page; (b) the platform-admin checks need the user's own manual sign-in in this tab. Results are appended below once done.


---

## 27. Permission synchronisation (separate sessions) and platform administrator status

Method: `qa-revoke` impersonated in the monitored tab on `/documents`; the role `QA REVOCATION TEST` was edited by the OAK administrator in a separate session (every change confirmed by `ROLE_UPDATED` + `ROLE_PERMISSION_REVOKED` / `ROLE_PERMISSION_ASSIGNED` audit events). A passive observer sampled the page every 5 s with tab visibility.

| Scenario | Status | Evidence |
|---|---|---|
| Revocation detected, via **window refocus** | **PASSED (refocus)** | revoke saved 10:50:54 UTC; the tab was hidden; on becoming visible the app refetched everything in one burst and, within about 4 s, showed Access Denied (UI change 10:52:51 UTC) |
| Unauthorised sidebar item and protected content removed | **PASSED** | Documents link gone (9 -> 4 links), 11 document rows -> 0, no document titles in the page text, backend `/users/me` 1 permission, `GET /documents` 403 |
| Identity / no loops / duplicate toasts | **PASSED** | still signed in as the impersonated user; one burst of about 25 requests then quiet; one transient toast |
| Restoration, sidebar recovery, via **window refocus** | **PASSED (refocus)** | grant saved 11:04:15 UTC (`ROLE_PERMISSION_ASSIGNED`); tab hidden 11:03:35-11:04:25; `/users/me` refetched at 11:04:25 on becoming visible; Documents link back (9 links) at 11:04:30 |
| Documents page **content** recovers automatically after restoration | **UNVERIFIED live** | observation was stopped within seconds of the sidebar returning; the page body still read Access Denied at the last sample |
| Continuous 60-second polling | **UNVERIFIED** | the monitored tab was hidden for most of each run (the poll runs only while visible, by design) so a poll-driven change was never observed |
| Revocation at 11:02:42 UTC | **NOT MEASURED** | the observer was stopped by mistake before that save |
| Earlier restore attempts (10:5x, 11:0x) | process issue | the audit trail showed no grant from the second session until 11:04:15; the role screen itself works (repeated and confirmed in the UI) |

Code review of Access Denied recovery: `PermissionGate` and `GuardedRoute` decide from the live permission query on every render, and a revocation removes the cached protected data, so a grant simply mounts the page with fresh queries; no defect confirmed. Previously only grant -> revoke was tested. **Added** (working tree, not deployed): `permission-gate.test.tsx` "recovers from the 403 page ... when the permission is restored" and `guarded-route.test.tsx` equivalent; 11 tests pass. The live content-recovery and 60-second poll still need a run with the monitored tab visible throughout.

### 27.1 Platform administrator
(Superseded by section 28 - the first attempt was blocked: the superadmin sign-in did not reach the automation tab (it was still on `/login`, every API call 401). Nothing is claimed for F-1, Organisations, System Monitoring, platform audit or the tenant-page restrictions for a platform administrator until that is done.

### 27.2 Release blockers (unchanged and open)
F-5 (no backend rollback image; scanner code deployed with the whole tree), F-6 (database VM disk on a USB drive with no offline backup, swap nearly full), F-1 live verification, 60-second polling and live content recovery, real refresh-token rejection, legacy-role live test. Undeployed fixes: F-3, F-4, F-7, password-page change, new recovery tests. **Not production ready.**


---

## 28. Platform administrator verification (deployed build, signed in by the user as superadmin)

| Check | Status | Evidence |
|---|---|---|
| Identity | **PASSED** | `/users/me` -> 401 `TENANT_CONTEXT_MISSING` (by design, no tenant profile); `/users/me/identity` 200; `/users/me/platform-roles` 200; `/platform/overview` 200; every tenant API 401 |
| Organisations page | **PASSED** | renders the organisation table (7 rows), `/tenants` 200, `/tenants/online-editing` 200; 4x `/tenants/{id}/admins` 200 and 3x 404 (the 404s are for the deactivated organisations - not investigated) |
| System Monitoring page | **PASSED** | renders; `/monitoring/{snapshot,services,health,series,alerts}` all 200. Page reports 5 of 11 services answering (PostgreSQL, Redis, Grafana, host/container metrics, alert delivery shown as Down) - observation only, not investigated here |
| F-1 "Checking your access…" loading loop | **PASSED** | on Organisations, System Monitoring, `/documents`, `/admin/users` the page settled in under 5 s; "Checking your access" never stayed; `/users/me` requested once per page load and not repeated over about 100 s (the permission poll stops after the by-design 401) |
| Missing tenant context handled | **PASSED** | tenant pages (`/documents`, `/admin/users`) show Access Denied, make **no** documents/users data request, no toast; platform pages unaffected |
| Platform audit | **PASSED** | `GET /platform/audit-events` 200, events from all tenants incl. today's role changes; no console/UI error. (There is no dedicated audit page in the platform admin menu - API-level check only) |
| Tenant-only routes restricted | **PASSED** | audit-events, documents, review-queue, export-jobs, folders, recycle-bin, roles, search, users -> 401 `TENANT_CONTEXT_MISSING` for the platform admin |
| **Request volume (new defect F-8)** | **FAILED** | the page shell keeps polling tenant-only endpoints (`/notifications`, `/notifications/unread-count`, `/workflow/tasks/my/count`), which always answer 401 `TENANT_CONTEXT_MISSING` for a platform admin, and **every such 401 triggered a token refresh** (`/auth/refresh` 200): 24 refreshes in about 112 s, 15 requests in 35 s on an idle page. Not a loading loop and no user-visible symptom, but it needlessly rotates the platform admin's session against dms-core/Keycloak at roughly one refresh every 5 s |

### 28.1 F-8 fix - WORKING TREE ONLY, NOT DEPLOYED
`lib/api-fetch.ts`: a 401 whose body code is `TENANT_CONTEXT_MISSING` (authenticated, no tenant) is returned as is - no refresh, no retry - in `apiFetch` and `apiUpload`; the original code is preserved for `isNoTenantContext`. Ordinary 401s are still refreshed once. Tests added in `lib/api-fetch.refresh.test.ts` (2); `lib/api-fetch*` 31 tests pass, `tsc` and `eslint` clean.
FOLLOW-UP (not changed): the shell should not poll tenant-only endpoints (notifications, workflow task count) at all for a user with no tenant profile; with the F-8 fix they become cheap 401s but are still sent every few seconds.

### 28.2 Final status
Working-tree fixes NOT deployed: F-3, F-4, F-7, F-8, the password-page change, the Access Denied recovery tests. No code, container, database or infrastructure change was made in this round; nothing committed or pushed; all QA resources preserved (roles `QA NORM DEPLOY TEST`/`QA REVOCATION TEST` etc., disposable organisation, documents, users, export jobs).

Still unverified or blocked: live 60-second poll, live Documents-content recovery after restoration, revocation timing (second run), real server-side refresh-token rejection, legacy-role normalisation live, toast de-duplication live, F-3 on-screen result.

**Release readiness: NOT production ready.** Blockers: F-5 (no backend rollback image; scanner code is in the deployed backend), F-6 (database VM disk on a USB drive, no offline backup, swap nearly full), F-8 plus F-3/F-4/F-7 not yet deployed and re-verified, and the unverified items above. Authorization behaviour that was tested live (isolation, role checks, bulk eligibility, session refresh, platform admin) behaved correctly.

---

## 29. F-8 completed: the application shell no longer polls tenant-only endpoints for a platform administrator (WORKING TREE ONLY, NOT DEPLOYED)

**Root cause.** The shell mounts three tenant-scoped queries on every page - the sidebar's My Tasks badge (`/workflow/tasks/my/count`, 15 s), the unread badge (`/notifications/unread-count`, 30 s) and the bell preview (`/notifications`, 30 s) - and they were enabled unconditionally. A platform administrator has no tenant, so each answered 401 `TENANT_CONTEXT_MISSING`, and (before the section 28 fix) each 401 also cost a token refresh. A review of every `refetchInterval` / shell-level query found no other tenant-only poll in the shell: `/users/me` (stops after its by-design 401), `/users/me/identity` and `/users/me/platform-roles` are platform-safe; the other pollers live on pages that do not mount for a platform administrator (dashboard is already gated by `useDashboardScope`, monitoring is platform-level and kept).

**Changes (no new request; the existing `useDashboardScope` - resolved from the existing `/users/me` result - is the single source of truth).**
- `lib/notifications/use-notifications.ts` (`useUnreadCount`, `useNotifications`) and `lib/workflow/use-my-task-count.ts`: enabled only when `useDashboardScope().isTenant` (profile resolved and not "no tenant"), so every consumer is covered - sidebar, top bar, inbox, tasks.
- `components/dashboard/types.ts` + `nav-config.ts`: new `tenantOnly` flag on My Tasks, Inbox, Mentions; `components/layout/app-sidebar.tsx` hides them (and so their badges) until the user is a resolved tenant user. Server-side `proxy.ts`/`nav-access.ts` untouched.
- `components/layout/app-topbar.tsx`: the notification bell is rendered only for a tenant user (no zero badge, no loading dropdown).
- New `components/auth/tenant-only-gate.tsx` wrapping `/inbox`, `/mentions`, `/tasks`: nothing mounts (so nothing polls) for a platform administrator (Access Denied in the normal layout) or while identity is unresolved (loading state), so no permanent spinner on a disabled query.
- Unchanged and still in place: `TENANT_CONTEXT_MISSING` does not refresh/retry (section 28), genuine 401 still refreshes once with a single shared refresh, permission sync stops after the by-design error, backend authorisation and HTTP contract untouched. Sign-out and impersonation already bump the identity epoch and `queryClient.clear()` (`use-logout.ts`, `use-impersonation.ts`), which drops identity-specific tenant data; tenant-scoped queries remount idle or fresh under the new identity.

**Tests added.** `lib/auth/tenant-shell-polling.test.tsx` (6): platform administrator -> zero tenant-only requests and no misleading zero; nothing starts while identity is loading; a profile failure does not loop; tenant user keeps unread count, task count and inbox preview; identity transitions both ways (tenant -> platform: data dropped, nothing re-asked; platform -> tenant: fresh data). `components/auth/tenant-only-gate.test.tsx` (3). Verified red without the fix (4 of the 6 fail with the gate removed) and green with it. Existing coverage re-run and passing: F-8 refresh suppression and genuine-expiry/single-flight refresh (`lib/api-fetch*`, 31), F-1 loop guards and permission sync (`lib/auth`), sidebar/top bar/guards.
**Results:** `tsc --noEmit` clean; `eslint` clean on touched folders; 35 test files / 355 tests pass (`lib/auth`, `lib/api-fetch`, `lib/notifications`, `lib/workflow`, `components/layout|auth|admin|errors|dashboard`).

**Not covered by tests / needs verification after deployment.** (1) As platform administrator: 0 requests to `/notifications*` and `/workflow/tasks/my/count`, 0 `/auth/refresh` over several minutes, no bell, no My Tasks/Inbox/Mentions in the sidebar, `/inbox` shows Access Denied, Organisations/System Monitoring/platform audit unchanged. (2) Tenant admin and ordinary member: badges and bell still populate (they now appear after `/users/me` resolves, a fraction of a second later than before). (3) Impersonation start/stop and sign-out/sign-in switches show no stale badge. (4) "Tenant-context changes" other than sign-in/impersonation: none exist in this UI. Impersonation by a platform administrator is not supported by design and was not tested. Still open: all earlier blockers (F-5, F-6, unverified items in section 28.2); **not production ready**.
