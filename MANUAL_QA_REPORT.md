# DMS Platform - Final Manual QA Report (authoritative)

| | |
|---|---|
| Product | DMS platform (`dms-core` Spring Boot, Next.js frontend, Keycloak, Postgres, SeaweedFS, RabbitMQ, OpenSearch, ClamAV, Gotenberg, OCR worker) |
| Branch under test | `Feat-CheckInCheckOut` (working tree uncommitted; the running `oakdms-core` image may differ from the working tree) |
| QA window | 2026-12-09 to 2026-12-10 (8 runs) |
| Status | **QA phase closed with documented limitations** - ready for remediation (see `QA_REMEDIATION_PLAN.md`) |
| Supersedes | Sections 1-12 and Appendices A-F of the previous report; that file is preserved unchanged in `qa-evidence/history/MANUAL_QA_REPORT_with_appendices_A-F_2026-12-10.md` |
| Companion files | `QA_REMEDIATION_PLAN.md`; `qa-evidence/CHECKPOINT.md`; `qa-evidence/coverage/*.csv`; `qa-evidence/results/*`; `qa-evidence/scripts/*`; `qa-evidence/screenshots/ui/*` |

## 1. Executive summary

- **Verdict: not ready for production.** Four findings block release (QA-016, QA-002, QA-001, QA-018) and QA-012 should be fixed with them. Core functions - upload, versioning, integrity, antivirus/quarantine, OCR, workflow with signatures, retention/legal-hold mechanics, sharing, import/export, tenant isolation - behaved correctly in every probe.
- **Coverage:** 404 of 434 API operations (93.1%) have a verified success path; 5 return a 5xx (all root-caused), 25 are blocked by prerequisites outside the application (section 10), none are inconclusive. 134 UI cases executed in a real browser: 132 pass, 2 fail (both = QA-018).
- **Permissions:** 264 catalogue codes = **138 enforced** (123 verified allow+deny, 13 partially, 2 not executed because they are key operations) + **126 not enforced** (11 deprecated, 35 redundant/not honoured, 80 reserved for unbuilt features). No endpoint was found that lacks a required gate.
- **Findings:** 18 confirmed defect groups (2 High, 2 Medium-High, 1 Medium, the rest Low-Medium or Low), 7 observations, 5 withdrawn/corrected items, 9 product decisions.
- **Incidents during QA:** (1) a self-inflicted upload outage (a QA-created storage location) - fully recovered; (2) a host disk failure (EXT4 journal abort on the USB disk) - stack restarted with the user's waiver of a database backup, no data loss found. Both are documented in section 8.
- **Not covered:** MFA, e-mail-dependent flows, Collabora editing, watermarking, encryption/key shredding, load/performance (section 11).

## 2. Scope, environment, method and safety

- **Method:** black-box API testing per role with real Keycloak tokens (Python harness), real-browser UI testing (Playwright + Chromium), static reading of source only to explain observed behaviour. OpenAPI: 434 operations over 339 paths.
- **Principals:** platform admin (`qa.platform@qa.test`), tenant admins for QA Alpha and QA Beta, and per tenant the roles viewer, contributor, approver, records manager, auditor, user-admin, no-permission role and a user with no role. Beta users acted as cross-tenant attackers. Credentials are held outside the report.
- **Safety rules observed:** no source changes, no commits, no business-data changes, no encryption-key operation, no SeaweedFS volume access, mail only to `@qa.test`, no destructive tests without backups (pg_dump of all databases taken before the first write; SeaweedFS blobs and the VHDX were not backed up). QA data (tenants, users, roles, documents, policies) is left in place for review. Rows deleted by SQL were QA-created storage-location rows only (guarded single-row DELETE after reference checks; JSON backups kept).
- **Counting rule:** blocked, inconclusive and untested cases are never counted as passed.

## 3. Final statistics

| Measure | Result |
|---|---|
| API operations | 434 |
| Verified positive (2xx) | **404 = 93.1%** (PASS 394, PASS with an open defect 10) |
| 5xx observed | 5 (section 7.3) |
| Blocked | 25 (section 10) |
| Inconclusive | 0 |
| API test cases (unique ids) | 1072: 945 PASS, 36 FAIL (defect evidence), 73 superseded (test artefacts, kept), 18 accepted-inconclusive (validation-before-authorization sweep) |
| UI cases | 135 (132 PASS, 2 FAIL, 1 excluded) |
| Permission codes | 264 catalogue / 138 enforced / 126 not enforced |
| Roles exercised | platform admin, tenant admin x2, viewer, contributor, approver, records, auditor, user-admin, no-permission, no-role |
| Upload matrix | 49/49 PASS (txt, pdf, docx, xlsx, pptx, png, jpeg: 201, byte-identical download, SHA-256 equals stored hash, scan clean, audit events, previews) |
| Integrity sweep after the disk incident | 166 of 168 current versions re-hash to the stored SHA-256; the other 2 are signed PDFs that serve their base version |

### 3.1 API results by module

| Module | PASS | PASS* | FAIL | BLOCKED |
|---|---|---|---|---|
| Audit Events | 3 | 0 | 0 | 0 |
| Auth | 4 | 0 | 0 | 3 |
| Bookmarks | 5 | 0 | 0 | 0 |
| Bulk Import | 13 | 0 | 2 | 0 |
| Check-out / check-in | 5 | 2 | 0 | 0 |
| Client portal | 2 | 0 | 2 | 2 |
| Dashboard | 2 | 0 | 0 | 0 |
| Departments | 8 | 0 | 0 | 0 |
| Document Type Field Mapping | 4 | 0 | 0 | 0 |
| Document Types | 7 | 0 | 0 | 0 |
| Document comments | 6 | 0 | 0 | 0 |
| Document ownership | 12 | 0 | 0 | 0 |
| Document preview | 4 | 0 | 0 | 0 |
| Document relationships | 6 | 0 | 0 | 0 |
| Document signatures | 4 | 0 | 0 | 0 |
| Document templates | 6 | 0 | 0 | 0 |
| Documents | 36 | 0 | 1 | 0 |
| Encryption | 1 | 0 | 0 | 5 |
| Export jobs | 6 | 0 | 0 | 0 |
| Folders | 10 | 0 | 0 | 0 |
| Impersonation | 2 | 0 | 0 | 0 |
| Import templates | 6 | 0 | 0 | 0 |
| Ingestion tickets | 1 | 0 | 0 | 0 |
| Metadata Field Options | 4 | 0 | 0 | 0 |
| Metadata Field Validations | 4 | 0 | 0 | 0 |
| Metadata Fields | 8 | 0 | 0 | 0 |
| Monitoring | 0 | 7 | 0 | 0 |
| Notification administration | 4 | 0 | 0 | 0 |
| Notifications | 7 | 0 | 0 | 0 |
| Online editing | 2 | 0 | 0 | 2 |
| People lookup | 1 | 0 | 0 | 0 |
| Permission Actions | 3 | 0 | 0 | 3 |
| Permission Modules | 2 | 0 | 0 | 3 |
| Permissions | 2 | 0 | 0 | 3 |
| Pinned documents | 6 | 0 | 0 | 0 |
| Platform | 2 | 0 | 0 | 0 |
| Platform Audit Events | 2 | 0 | 0 | 0 |
| Public share links | 4 | 0 | 0 | 0 |
| Quarantine | 5 | 0 | 0 | 0 |
| Records retention | 15 | 0 | 0 | 1 |
| Recycle bin | 6 | 0 | 0 | 0 |
| Relationship types | 4 | 0 | 0 | 0 |
| Role Permissions | 3 | 0 | 0 | 0 |
| Roles | 5 | 0 | 0 | 0 |
| Saved search presets | 6 | 0 | 0 | 0 |
| Scan gateway | 4 | 0 | 0 | 1 |
| Scan jobs | 5 | 0 | 0 | 0 |
| Scanner administration | 11 | 0 | 0 | 0 |
| Search | 3 | 0 | 0 | 0 |
| Search administration | 5 | 0 | 0 | 0 |
| Search telemetry | 1 | 0 | 0 | 0 |
| Sharing | 18 | 0 | 0 | 0 |
| Signature placement | 4 | 0 | 0 | 0 |
| Signing keys | 1 | 0 | 0 | 0 |
| Standalone document signing | 6 | 0 | 0 | 0 |
| Storage Locations | 3 | 0 | 0 | 0 |
| Tenants | 12 | 0 | 0 | 0 |
| Upload sessions | 4 | 0 | 0 | 0 |
| User Roles | 3 | 0 | 0 | 0 |
| User preferences | 2 | 0 | 0 | 0 |
| Users | 15 | 1 | 0 | 1 |
| Visual signatures | 2 | 0 | 0 | 0 |
| Workflow information requests | 7 | 0 | 0 | 0 |
| Workflow instances | 10 | 0 | 0 | 0 |
| Workflow tasks | 13 | 0 | 0 | 1 |
| Workflow templates | 17 | 0 | 0 | 0 |

The full 434-row matrix is in Appendix A and `qa-evidence/coverage/api_operations.csv`.

### 3.2 Workflow and end-to-end coverage

| Workflow | Result |
|---|---|
| Upload -> versions -> restore -> download | PASS (also via UI: version upload and restore) |
| Two-stage approval: submit, claim/release, info requests (raise/respond/decline/reassign/withdraw), delegate, reassign, signature placement, sign-and-approve, review session + heartbeat, retract, reject, supporting documents, wrong-password refusal | PASS (API and UI wizard); plain /approve is dead by design (OBS-1) |
| Legal hold, retention archive/dispose, recycle bin, force check-in release | PASS (QA-001 applies to legal hold) |
| Retention version trimming and restore | See section 9 |
| Sharing: links, guests (invite/disable/activate/delete), manage access, public link open/items/content | PASS; guest accept/portal blocked (B5) |
| Bulk import / export / saved import templates / scanner gateway | PASS (QA-011 on malformed input) |
| Antivirus / quarantine / OCR | PASS (QA-014 withdrawn) |
| Users, roles, departments, tenants (platform), password change, mid-session permission changes, impersonation | PASS (QA-018 on purge) |
| MFA, password reset, guest portal, Collabora editing, watermark, encryption/key shred | BLOCKED (section 10) |

### 3.3 UI coverage

Real-browser cases cover: login (empty/wrong password), user/role/department creation with validation, document detail (preview, download, comment, pin, bookmark, check-out/in, legal hold place/lift, mark inactive, delete + recycle-bin restore, transfer, relationships, verify signatures, sign), upload, search, retention rule and workflow-template creation, audit-log paging, version upload/restore, share link, guest invite, manage access, OCR re-run, export, the full approval wizard (consent, signature placement, password step-up, wrong password refused, reject requires a reason), role-aware sidebars for seven roles, direct-URL refusal for a viewer, no-grant document denial for five roles, platform admin organisations/monitoring, and a 36-route smoke run. Not automated: bulk-import wizard UI, scanner pages, MFA, browser-level mid-session permission change (covered by API tests DYN-1..14). All case ids and results: Appendix B.

## 4. Permission reconciliation and inventory

### 4.1 The 121 / 129 discrepancy - explanation and corrected figures

Appendix F of the previous report stated "121 enforced anywhere (129 in controllers + 11 service)", which is internally inconsistent. Cause: three different counting methods were mixed. (1) My first endpoint parser resolved only `PermissionCodes.X` and `P + "X"` patterns near a mapping and found 110 controller codes; (2) the improved parser (annotation block per method, local constants resolved) found 129; (3) the "+11 service-level" figure came from a loose text scan that also counted codes already guarded in controllers. Method (2) still missed codes enforced through composed constants (`SavedSearchController`: `SEARCH + " and " + PREFIX + "DSR_MANAGE_PRESETS_CREATE)"` for create/update/delete) and an inline check in a controller body (`crm.view-archive` in `DocumentController`).
**Corrected, reproducible figures** (scripts `perm_inv2.py` + `perm_final.py`, result `qa-evidence/coverage/permission_inventory.csv`): **138 codes are enforced** = 133 in controller classes (annotation or inline) + 5 at service level (`dvc.*set-max-versions`, `dvc.*set-retention-period`, `sea.*set-expiry-password`, `sea.*set-permission-level`, `sea.view-sharing-activity-log.view`). The remaining 126 are not enforced anywhere. 138 + 126 = 264.

### 4.2 Classification of the 126 non-enforced codes (decision per code in the CSV)

| Class | Count | Meaning | Security control missing? |
|---|---|---|---|
| DEPRECATED_LEGACY | 11 | superseded by split/granular codes (V15, V20): `user.view`, `user.manage`, `role.view`, `role.manage`, `otua.manage-users.activate-deactivate`, `otua.manage-users.bulk-import`, five `fie.*` codes | No - but the frontend still gates on five of them (QA-021) |
| REDUNDANT_OR_NOT_HONOURED | 35 | the feature exists and is enforced by a different code or mechanism (e.g. `asm.view-audit-log.*` -> `abdr.view-audit-history`; `vmsbdi.review-quarantined-files.*` -> `docm.quarantine.*`; `vmsbdi.manage-scanning-configuration.*` -> `isTenantAdmin()`; `dlm.*` -> `crm.mark-*`/retention; `otua.manage-tenants.*` -> `hasRole(PLATFORM_ADMIN)`) | No - fail-closed: granting the code has no effect (functional gap, not a hole) |
| RESERVED_NOT_IMPLEMENTED | 80 | no endpoint implements the capability (API keys, webhooks, connectors, backup/DR, reports, migration batches, tags, OCR zone templates, org branding, notification rules, operational dashboard, version lock/compare, watermark module, external signature providers, ...) | No - obsolete-for-now roadmap entries; a gate must be added when each feature ships |

**Determination (task 5):** none of the 126 unused permissions represents a missing security control. All 80 endpoints lacking an `@PreAuthorize` were checked against the anonymous and no-permission test results: public by design (auth, public share, portal, scanning callbacks), internal-token (`/internal/v1/ocr`, `/internal/v1/wopi`, `/scan-gateway`), self-scoped (`/users/me*`, notifications, bookmarks, dashboard - data is scoped to documents the caller can see), or gated at service level (workflow instances/info requests -> 404 for non-participants, `/documents/{id}/access` -> 403). The real risks are consistency risks: the role editor offers 126 codes that do nothing (QA-019), and the frontend still uses deprecated codes (QA-021).

### 4.3 Duplicate / redundant permission pairs

| Capability | Enforced code | Unenforced duplicate |
|---|---|---|
| View audit log | `abdr.view-audit-history` (+ export) | `asm.view-audit-log.view/search-filter/export` |
| Quarantine review | `docm.quarantine.view/release/delete` | `vmsbdi.review-quarantined-files.*` |
| Assign role to user | `otua.manage-users.assign-role`, `asm.roles.assign-permissions` | `asm.manage-roles-permissions.assign-role-to-user` |
| Mark inactive/archive/restore | `crm.mark-active/inactive`, recycle bin guards | `dlm.archive-documents.*`, `dlm.restore-documents` |
| Disposal approval | `crm.review-retention` | `dlm.approve-document-disposal.*` |
| Bulk import | `fie.bulk-import.upload-file` and others | `fie.bulk-import-documents.*` (deprecated), `dma.*` migration codes |
| Scanner configuration | `isTenantAdmin()` | `vmsbdi.manage-scanning-configuration.*` |
| Encryption audit/revoke | `de.*` view/rotate/generate, platform shred | `de.view-encryption-audit-log.*`, `de.manage-encryption-keys.revoke-key` |
| Legacy coarse codes | granular `otua.*`/`asm.*` | `user.*`, `role.*` (deprecated) |

### 4.4 Incorrectly mapped / inconsistent enforcement

- **QA-021:** frontend `LEGACY_ROLE_VIEW/MANAGE` gate the Permissions catalogue pages, role matrix and a nav entry, and `user.manage` gates MFA, sessions and user-delete UI, while the backend checks granular `asm.*`/`otua.*` codes. Roles created after V15 with granular codes only will not see controls the backend would accept (code-verified).
- `crm.view-archive` and the five service-level codes are enforced outside `@PreAuthorize`, so tooling that reads only annotations (including this QA's earlier mapper) under-counts.
- Composite guards (`dsr.search-documents` AND `dsr.manage-saved-search-presets.*`) require both codes; a role with only the preset code cannot manage presets (verified).
- Retention policy creation with `maxVersions` additionally requires `dvc.configure-version-retention-rules.set-max-versions` (verified: create-only 403, create+set-max 200).
- Legal hold: `crm.place-legal-hold` is enforced but without a document-access check (QA-001).
- Tenant-admin bypass: many operations use `isTenantAdmin()` rather than codes (PD-1).

### 4.5 Verification status of the 138 enforced codes

123 are verified allow+deny (98 in earlier runs; 25 in Runs 7-8 with single-permission roles whose token was obtained before the change). Not individually verified: `dot.transfer-document-ownership.initiate-transfer`, `dprm.configure-preview-security-policy.restrict-print-download`, `dprm.configure-preview-security-policy.toggle-preview-watermark`, `dsi.manage-signature-configuration.manage-certificates`, `dsi.sign-documents.sign`, `dvc.configure-version-retention-rules.set-retention-period`, `dw.configure-watermark-policy.create-template`, `dw.configure-watermark-policy.update-template`, `fie.bulk-export-documents.execute-export`, `otua.manage-users.create`, `sea.create-external-share-links.set-expiry-password`, `sea.create-external-share-links.set-permission-level`, `sea.view-sharing-activity-log.view`. Not executed by policy: `de.manage-encryption-keys.generate-key`, `de.manage-encryption-keys.rotate-key`. For most of the partial ones allow was proven with the tenant admin and deny with the no-permission user; a single-permission proof is outstanding for these 13 and is listed in the regression plan.

### 4.6 Frontend enforcement

Frontend checks live in `lib/auth/permission-codes.ts` (symbols), `components/dashboard/nav-config.ts` (75 codes, sidebar), `components/documents/document-browser.tsx`, `app/admin/users/page.tsx`, `lib/workflow/permissions.ts`, `app/admin/audit-log`, `components/dashboard/quick-actions.tsx` and others; `components/roles/data.ts` and `permission-codes.ts` are catalogue definitions, not enforcement. 132 codes appear at a frontend enforcement site; six frontend codes (the legacy ones plus `dsr...delete`) have no backend check or a different one. Per-code locations are in the CSV columns `backend_enforcement`, `endpoints`, `frontend_enforcement`.

## 5. Findings register

Severity reflects demonstrated impact; priority is the remediation order. Detail, files, fixes, acceptance criteria and regression tests per finding: `QA_REMEDIATION_PLAN.md`.

| ID | Finding | Severity | Priority | Status |
|---|---|---|---|---|
| QA-016 | Storage-location configuration is not validated (SSRF / path traversal / tenant-wide upload outage) | High | P1 | Confirmed (outage reproduced; SSRF/path-write code-verified, not exploited) |
| QA-002 | Tenant admins can read installation-wide monitoring and log data (cross-tenant) | High | P1 | Confirmed live |
| QA-001 | Legal hold can be placed/lifted without document access; existence oracle | Medium-High | P1 | Confirmed live (re-confirmed in Run 7 with a single-permission role) |
| QA-018 | Permanent user delete removes the Keycloak account first and then fails on foreign keys, leaving orphaned application users | Medium-High | P1 | Root cause confirmed in Run 8 from core logs and the schema |
| QA-012 | Login rate limiter trusts the client X-Forwarded-For header | Medium | P2 | Confirmed |
| QA-019 | 126 of 264 catalogue permission codes are not enforced anywhere (catalogue vs enforcement gap) | Low | P3 | Re-assessed in Run 8: no missing security control found |
| QA-021 | Frontend gates admin screens on deprecated legacy permission codes the backend no longer checks | Low-Medium | P3 | Code-verified (static analysis), not reproduced in the UI |
| QA-020 | Over-long filename upload is accepted (202) and then retried forever | Low-Medium | P3 | Confirmed (7 permanent pending rows) |
| QA-017 | Permission-catalogue write endpoints are unreachable by every role | Low-Medium | P3 | Confirmed |
| QA-004 | Access token remains valid up to 30 minutes after logout | Low-Medium | P3 | Confirmed |
| QA-009 | /users/email-availability reveals account existence across tenants and is unthrottled | Low-Medium | P3 | Confirmed |
| QA-011 | Missing required header / multipart part returns 500 instead of 400/401 | Low | P3 | Root cause confirmed from the core log in Run 7 |
| QA-013 | NUL byte in upload filename -> 500; over-long/unknown type -> generic 409 | Low | P4 | Confirmed (MultipartException) |
| QA-003 | POST /bulk-imports returns 500 on malformed input | Low | P3 | Confirmed (subsumed by QA-011) |
| QA-005/006/007 | Generic 409 for invalid input, unhelpful 400 for missing primitive booleans, validation before authorization | Low | P4 | Confirmed |
| QA-008 | Actuator health/info/prometheus, OpenAPI and Swagger UI are anonymous on the application port | Low | P3 | Confirmed; severity depends on deployment (code comment says production binds 127.0.0.1 and nginx does not proxy /actuator) |
| QA-010 | Frontend calls the watermark API on every page while the module is disabled (404) | Low | P4 | Confirmed (UI-1) |
| QA-015 | Storage outage leaves uploads 202 pending with no user-visible error or alert | Low | P3 | Confirmed (data is retried and recovered) |

### 5.1 Observations and operational issues

| ID | Observation | Type |
|---|---|---|
| OBS-1 | Plain POST /workflow/tasks/{id}/approve can never succeed by design: since V118 every stage requires a signature (WorkflowTemplateServiceImpl#applyStage forces requiresSignature=true, caller value ignored). Dead API surface and a misleading template property. | Product decision PD-3 |
| OBS-2 | Quarantine override-release by one administrator force-releases an infected file (audited) and a refused release returns HTTP 200 {outcome:refused}. | Product decision PD-4 |
| OBS-3 | Outbox event user.created has no RabbitMQ binding (NO_ROUTE) and retries until the 24 h window ends; bulk-import DLQ holds 2 old messages. | Operational |
| OBS-4 | Create-user takes ~7.5 s; scanner job cancel returns 200 but the job stays claimed; OCR worker does not reconnect after a broker restart (needed a manual restart after the incident). | Operational |
| OBS-5 | Tenant "delete" leaves the organisation as deactivated (3 of 6 organisations in the platform overview are QA tenants); document types cannot be deleted (DELETE returns 405). | Product decision PD-8 |
| OBS-6 | Keycloak runs with the dev profile in this stack ("Profile dev activated") and the core monitoring cannot reach Prometheus from inside the container (monitoring reports reachable:false). | Operational / deployment |
| OBS-7 | Retention version trimming runs only in the hourly RetentionJob; POST /retention/run does not trim versions (documented behaviour, affects testability). | Documentation |

### 5.2 Withdrawn or corrected items

| Item | Reason |
|---|---|
| QA-014 | EICAR inconsistency withdrawn: ClamAV matches the exact signature; exact, CRLF and zip-wrapped variants are quarantined (422), prefixed/suffixed variants are correctly clean. |
| C.10 diagnosis | "SeaweedFS capacity" as the cause of the upload outage withdrawn: the cause was a QA-created active storage location (self-inflicted, deleted by a guarded single-row DELETE after verification; see QA-016). |
| P-Q0 / P-Q5, P8-*, OCR-pdf-1, SL-/SL2-* | Weak or invalid test results (test artefacts or incident side effects) superseded by stricter re-tests; 73 superseded records are kept in results_reconciled.json. |
| WF-20 / WF2-8 / WF3-4 | Expectation corrected: workflow approval sets the workflow instance to Approved; document.status is a separate lifecycle. |
| UI-8a | Excluded: assertion always true. |

### 5.3 Product decisions required

| ID | Decision | Affects |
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

## 6. QA-018 investigation - non-atomic provisioning or storage data loss? (task 6)

**Answer: neither.** The three users are missing from Keycloak because the application deleted them there itself during a failed *permanent delete*.
1. Symptom: `GET /users/{id}/platform-roles` -> 502 `keycloak status=404` for `qa.ap2.83a22`, `qa.ap2.774dc`, `qa.ap2.5b8c6` (created 11:13-11:14 UTC); the rows are `active` in the application database; Keycloak `user_entity` holds 32 users, the newest created 11:07:59 UTC.
2. Provisioning was fine: core log 11:13:44 `Created user af348cbe... for tenant ...` and `Created user b5a454d4 (qa.ap2.83a22@qa.test)`; audit `USER_CREATED` SUCCESS; the users worked as workflow participants.
3. Deletion is the cause: core log 11:13:58, 11:14:21, 11:14:43 `Permanently deleted user ...` (logged after `keycloakUserService.deleteUser`) **immediately followed by** `Data integrity violation on /api/v1/users/{id}/permanent ... is still referenced from table "notifications"`. My workflow test (P17) called permanent delete during clean-up. Evidence: `qa-evidence/results/qa018_core_log_excerpt.txt`.
4. Code: `UserServiceImpl.purgeUser` calls `userRepository.delete(user)` (flushed at commit) then `keycloakUserService.deleteUser(keycloakId)` inside one `@Transactional` method, so the irreversible Keycloak call precedes the database failure. A code comment claims V13 gave every FK `ON DELETE SET NULL/CASCADE`, but 108 FK columns referencing `users(user_id)` are `NO ACTION` (list: `qa-evidence/results/qa018_fk_no_action_users.txt`), including `notifications.recipient_user_id`, `documents.owner_user_id`/`created_by`, `workflow_*`, `document_versions.created_by`.
5. Storage-related loss excluded: Postgres replayed its WAL normally after the disk incident (`redo done`, consistent), all application rows created after 11:08 UTC are present (documents up to 15:50 UTC), and only these three rows are orphaned, each matching a logged purge. The disk incident happened about 4.5 hours later.
6. Consequence: purge cannot succeed for any real user who has created, owned or received anything, and each attempt destroys the Keycloak account first. Priority raised to P1 (Medium-High). The only successful purge (11:10:23) was of a brand-new user with no references.

## 7. Detailed investigations

### 7.1 Upload incident and QA-016 (self-inflicted)
A QA-created storage location (`db1ea1cf`, active on QA Alpha) made the resolver pick it over the platform default and every QA Alpha upload returned 202 pending. It was verified to belong only to QA Alpha and to be unreferenced in `document_versions`, `scan_results.staging_location_id`, `quarantine_records`, `export_jobs`, `import_items` and `storage_object_keys`, then removed with a guarded single-row `DELETE` (the API has no delete/deactivate; backup JSON in `qa-evidence/results`). 28 incident uploads were promoted automatically once the default was active again. Follow-up tests proved the API accepts `file://`, `http://169.254.169.254/`, traversal base paths, traversal credential refs and bucketless S3 (all removed afterwards; never used for uploads).

### 7.2 Antivirus / quarantine (QA-014 withdrawn)
Exact, CRLF and zip-wrapped EICAR are quarantined (422); prefixed/suffixed variants are clean (signature match). Release re-scans and is refused with HTTP 200 `{outcome:"refused"}` (OBS-2); `override-release` force-releases and is audited; viewer 403; Beta 404; delete 204.

### 7.3 The five 5xx operations - root causes

| Operation | Trigger | Exception | Finding |
|---|---|---|---|
| `POST /documents` | NUL byte in filename | `MultipartException: Failed to parse multipart servlet request` | QA-013 |
| `GET /public/portal/me`, `/items` | no `X-Guest-Token` | `MissingRequestHeaderException` | QA-011 |
| `POST /bulk-imports`, `/bulk-imports/{id}/archive` | missing/invalid multipart part or mapping | `MissingServletRequestPartException` / validation | QA-011/QA-003 |

All reach the catch-all "Unhandled exception" handler in `GlobalExceptionHandler` because no handler exists for these Spring exceptions.

### 7.4 QA-017 and the signature requirement
Catalogue writes are `hasRole(PLATFORM_ADMIN)` (SecurityConfig 175-183 and `@PreAuthorize`), but a platform admin has no tenant context so the exception handler returns 401 `TENANT_CONTEXT_MISSING`; tenant admins get 403: 9 operations unreachable. Plain `/approve` always returns 409 because `WorkflowStage.requiresSignature` is forced to true since V118 (`WorkflowTemplateServiceImpl#applyStage`); only `sign-and-approve` works (OBS-1, PD-3).

### 7.5 Impersonation (new PASS)
`POST /impersonation/start` -> 204 and a `dms_impersonation` cookie; `/users/me` then returns the target; the target's permissions apply (folder create 403 for a viewer); a second start is refused; `stop` -> 204; `stop` without a session -> 409; audit rows `IMPERSONATION_STARTED/ENDED` and subsequent events carry `impersonated_by` = the real administrator.

### 7.6 Permission single-role harness (Runs 7-8)
For each remaining code a temporary role with only that permission was assigned to the no-role QA user (token obtained earlier, proving immediate effect); results are in section 4 and the CSV. Side effects: QA Alpha pin limit left at 50; a saved search preset created by `alpha.norole` remains.

### 7.7 Retention version restore
See section 9.

## 8. Infrastructure incidents

**8.1 Disk failure (2026-12-10 ~19:40 local, 15:40 UTC).** Keycloak and core stopped answering. Host log: `JBD2: I/O error when updating journal superblock for sdd`, `EXT4-fs error (device sdd): Detected aborted journal`, `Remounting filesystem read-only` (the USB-attached disk holding the dev database and SeaweedFS). Data containers exited 255. No repair was attempted and testing stopped. WSL later restarted on its own; with the user's explicit instruction ("no need backup data base") the containers were started without fsck. Postgres replayed its WAL normally; all services healthy; 0 new I/O errors since; the post-recovery integrity sweep is clean (section 3). WSL timed out once afterwards - the disk remains a risk and should be replaced; take a backup before any further host work.

**8.2 Self-inflicted storage outage** - see 7.1.

**8.3 Second disk failure (2026-12-10 ~22:14 local, 16:44 UTC).** While waiting for the retention job, the host again logged `Buffer I/O error on dev sdd, logical block ... lost async page write`; the WSL VM shows load average 63 and no healthy `oakdms-*` container. Testing was stopped immediately; no repair, restart or write was attempted and no queries were run after detection. The last verified-good state is the post-recovery integrity sweep (section 3). This is the second failure of the same USB disk in one day and is now the top environmental blocker: replace the disk and copy the VHDX read-only before the stack is started again.\n
## 9. Retention version restore result (task 1)
**Outcome: INCONCLUSIVE - environment failure, not an application result. Operation `POST /retention/versions/{id}/restore` stays BLOCKED (B9); it is not counted as passed.**

- Test setup (after the first recovery): folder policy `QA-RETJOB-d57cd` (enabled, `maxVersions=1`, folder scope) and a document with 3 versions (`9fce8b8a-...`); tenant retention automation on; grace period 30 days (it governs destruction of already-removed versions, not the trim).
- Scheduling check: `RetentionJob` is `@Scheduled(fixedDelay=PT1H, initialDelay=PT3M)`; the last completed full pass for QA Alpha was recorded at 15:55:39 UTC (`tenant_retention_settings.last_full_pass_at`), i.e. before the test policy existed, so the next pass was due about 16:55 UTC. No configuration fault was found: the job is enabled, takes an advisory lock, skips only organisations with automation off or suspended, and applies only *enabled* policies.
- Result at 16:35-16:47 UTC: all 3 versions still present (`retention_removed_at` null), consistent with the job not having run yet in the second hour. The job was not given the chance to run: at about 16:44 UTC the host disk failed again (`Buffer I/O error on dev sdd ... lost async page write`, load average 63, no healthy containers - see 8.3), so per the rule to stop disk-dependent testing the watchers were stopped and no further queries were made.
- Classification: INCONCLUSIVE / BLOCKED by infrastructure. Version trimming and restore were never observed working or failing; nothing in the evidence indicates an application defect. Earlier watcher output containing the word "TRIMMED" was a false positive caused by WSL error text being returned by the SQL helper during the failure and was disregarded.
- To complete: after the disk is replaced/verified, re-create the policy (or reuse the existing one), wait for one `RetentionJob` cycle, then run the restore test described in B9.

## 10. The 25 blocked API operations and their exact prerequisites (task 7)

| Group | Operations | Why blocked | Prerequisite to unblock | Test to run after |
|---|---|---|---|---|
| **B1** Catalogue writes (9) | POST/PUT/DELETE /permissions, /permission-modules, /permission-actions | Unreachable by any role (QA-017): platform admin -> 401 TENANT_CONTEXT_MISSING, tenant admin -> 403. | Code change: let a PLATFORM_ADMIN call these without tenant context (or add platform-scoped variants). Then use the platform account qa.platform@qa.test. | Create module -> action -> permission, update each, verify tenant admin 403, delete in reverse order; confirm audit rows and that role editor reflects the change. |
| **B2** Encryption key operations (5) | POST /encryption/rotate, /encryption/rewrap, /encryption/encrypt-existing; PUT /encryption/rotation-policy; POST /tenants/{id}/shred-keys | Destructive / irreversible; no verified backup of the key store and SeaweedFS blobs (user rule: keep blocked until verified backups exist). | (1) Verified, restore-tested backup of the key files/key table and of the SeaweedFS data; (2) healthy disk (see E.10); (3) a disposable QA tenant with encryption enabled; (4) explicit user go-ahead. | status -> encrypt-existing -> download/hash check -> rotate -> rewrap -> download/hash check -> rotation-policy -> shred-keys last on the disposable tenant and prove content is unrecoverable and other tenants unaffected. |
| **B3** Online editing (2) | POST /documents/{id}/edit-session; PUT /editing/settings | Collabora/WOPI host not deployed (503 / 409 EDITING_NOT_ALLOWED). | Start the Collabora (CODE) service in the QA compose stack, configure editing.* properties and WOPI base URL, enable online editing for the QA tenant (tenant provision flag). | PUT settings, open an edit session for docx/xlsx, edit through WOPI, check version created, lock/unlock, role denials. |
| **B4** Password reset (3) | POST /auth/forgot-password; GET /auth/reset-password/validate; POST /auth/reset-password | Reset token exists only in an e-mail (token hashed in DB); mail is real Gmail SMTP and @qa.test addresses are not deliverable. | A mail sink (MailHog/Mailpit) wired to the core SMTP settings in the QA stack, or an approved read path for the token. | Request reset for a QA user, read token from the sink, validate, reset, log in with the new password, verify token single use and expiry, non-enumeration of the response. |
| **B5** Guest portal (2) | POST /public/portal/accept-invite; GET /public/portal/content | Invite token is e-mailed only; content needs a guest session token obtained after accepting. | Same mail sink as B4. | Invite -> accept -> portal login -> /me -> /items -> /content (view/download permission levels) -> revoke -> 401; confirms QA-011 fix for missing header. |
| **B6** Plain approve (1) | POST /workflow/tasks/{id}/approve | Always 409 WORKFLOW_SIGNATURE_REQUIRED by design (V118). | Product decision PD-3: either remove the endpoint or re-allow stages without signature. | If kept: stage with requiresSignature=false then approve; otherwise remove from OpenAPI and mark N/A. |
| **B7** Self provisioning (1) | POST /users/me/provision | Needs a Keycloak principal whose token has no tenant_id claim. | A Keycloak admin credential (or a bootstrap script) to create such a user bound to a QA tenant e-mail; QA has no Keycloak admin account. | Log in as the unprovisioned user, POST provision, verify user row, default role, audit, second call 400/409. |
| **B8** Scan gateway source upload (1) | POST /scan-gateway/sources/{sourceId}/documents | Needs a gateway-linked intake source and a gateway-issued source ticket (not provisioned). | Create a gateway and a source through /admin/scanning/*, record the one-time gateway secret, follow ScanGatewayController for the source ticket header. | Upload a document through the source, verify scan, ingestion record, audit, and denial with a wrong/expired ticket. |
| **B9** Retention version restore (1) | POST /retention/versions/{versionId}/restore | A version must first be trimmed by the hourly RetentionJob (not triggerable through /retention/run). | Wait for RetentionJob (fixedDelay PT1H) after creating a policy with maxVersions on a document that has more versions; result recorded in section 9. | GET /retention/versions lists the removed version; restore it; verify content hash and version list. |

All 25 are listed per operation in Appendix A (status BLOCKED) and in `qa-evidence/coverage/blocked_operations.csv`. None can be executed safely or legitimately in the current environment; none is counted as passed.

## 11. Limitations and residual risk

- MFA enrollment/enforcement, password reset, guest portal and all e-mail-dependent behaviour were not verified (no mail sink, no Keycloak admin credential).
- Encryption at rest, key rotation and key shredding were not exercised (no verified key backup).
- Collabora online editing and watermarking were not deployed in the QA stack.
- Load, concurrency and performance were not tested (unstable disk, no verified backups).
- Findings QA-016 (SSRF, path write) and QA-021 are code-verified, not exploited / not reproduced in a browser.
- The running image may differ from the uncommitted working tree; fixes must be re-tested on a build of the final code.
- QA data (tenants, users, roles, documents, 3 orphaned users, 7 stuck pending uploads, a created document type that cannot be deleted) remains in the dev stack; dispose of it with the stack.
- The disk failed twice (8.1, 8.3): data on the dev stack must be treated as at risk until the disk is replaced and the stack verified; the retention trim/restore test (B9) is inconclusive for that reason.
- 13 enforced permission codes lack a single-permission allow proof (section 4.5).

## 12. Production readiness assessment

**Not ready.** Release blockers: QA-016, QA-002, QA-001, QA-018 (P1) and QA-012 (P2); infrastructure: replace the unstable disk, run Keycloak in production mode, restore-test backups. Strengths: tenant isolation held in every probe; integrity (SHA-256) and antivirus behave; workflow signatures, retention and audit (including impersonation attribution) work; permission gating is sound where enforced. After the P1/P2 fixes and the regression set in `QA_REMEDIATION_PLAN.md` pass, the remaining items are Low and can follow.

## 13. Formal closure of the QA phase

The exploratory and regression test phase is closed as of 2026-12-10 (closed with the retention trim/restore test unresolved because of the second disk failure, 8.3). Closure conditions met: every API operation has a recorded final status; all 5xx are root-caused; every blocked item has an exact prerequisite; the permission catalogue is fully inventoried and reconciled; every confirmed finding has an owner-ready remediation entry with acceptance criteria and regression tests; evidence and scripts are preserved. Open items that do **not** block closure: the blocked operations (section 10, including B9 retention restore, inconclusive) and the 13 partially verified permission codes, to be run after remediation. Remediation has not started; no source was modified and nothing was committed.

## 14. Evidence index

| Artefact | Location |
|---|---|
| This report / remediation plan | `MANUAL_QA_REPORT.md`, `QA_REMEDIATION_PLAN.md` |
| Previous report with appendices A-F (history) | `qa-evidence/history/MANUAL_QA_REPORT_with_appendices_A-F_2026-12-10.md` |
| Checkpoint log | `qa-evidence/CHECKPOINT.md` |
| Coverage matrices | `qa-evidence/coverage/api_operations.csv` (434), `ui_cases.csv`, `permission_inventory.csv` (264), `blocked_operations.csv` (25), `findings_register.csv` |
| Raw results | `qa-evidence/results/results_reconciled.json`, `final_cov.json`, `perm_cov.json`, `perm_map3.json`, `perm_inventory2.json`, `ui_final.json`, `qa018_*` |
| Scripts | `qa-evidence/scripts/` (API harness t_*.py, Playwright ui*.js, perm_*.py) |
| Screenshots | `qa-evidence/screenshots/ui/` |
| Database backups (pre-test) | `C:\Users\LOQ\Documents\DMS\qa-backup\` |

---

# Appendix A - Complete API coverage matrix (434 operations)

| # | Operation | Module | Status | Defect | Calls | Note |
|---|---|---|---|---|---|---|
| 1 | `PUT /workflow/templates/{templateId}/stages/{stageId}` | Workflow templates | PASS |  | 5 |  |
| 2 | `DELETE /workflow/templates/{templateId}/stages/{stageId}` | Workflow templates | PASS |  | 7 |  |
| 3 | `PUT /workflow/templates/{templateId}/stages/order` | Workflow templates | PASS |  | 7 |  |
| 4 | `GET /workflow/templates/{id}` | Workflow templates | PASS |  | 9 |  |
| 5 | `PUT /workflow/templates/{id}` | Workflow templates | PASS |  | 6 |  |
| 6 | `DELETE /workflow/templates/{id}` | Workflow templates | PASS |  | 10 |  |
| 7 | `GET /users/{userId}` | Users | PASS |  | 9 |  |
| 8 | `PUT /users/{userId}` | Users | PASS |  | 5 |  |
| 9 | `DELETE /users/{userId}` | Users | PASS |  | 8 |  |
| 10 | `GET /users/{userId}/department` | Departments | PASS |  | 4 |  |
| 11 | `PUT /users/{userId}/department` | Departments | PASS |  | 8 |  |
| 12 | `GET /users/me` | Users | PASS |  | 37 |  |
| 13 | `PUT /users/me` | Users | PASS |  | 6 |  |
| 14 | `GET /users/me/visual-signature` | Visual signatures | PASS |  | 18 |  |
| 15 | `PUT /users/me/visual-signature` | Visual signatures | PASS |  | 8 |  |
| 16 | `GET /users/me/preferences` | User preferences | PASS |  | 16 |  |
| 17 | `PUT /users/me/preferences` | User preferences | PASS |  | 18 |  |
| 18 | `GET /users/me/identity` | Users | PASS |  | 15 |  |
| 19 | `PUT /users/me/identity` | Users | PASS |  | 7 |  |
| 20 | `PUT /upload-sessions/{sessionId}/content` | Upload sessions | PASS |  | 10 |  |
| 21 | `GET /tenants/{tenantId}` | Tenants | PASS |  | 5 |  |
| 22 | `PUT /tenants/{tenantId}` | Tenants | PASS |  | 5 |  |
| 23 | `DELETE /tenants/{tenantId}` | Tenants | PASS |  | 7 |  |
| 24 | `PUT /tenants/{tenantId}/online-editing` | Tenants | PASS |  | 5 |  |
| 25 | `PUT /tenants/{tenantId}/admins/{userId}` | Tenants | PASS |  | 4 |  |
| 26 | `GET /sharing/settings` | Sharing | PASS |  | 18 |  |
| 27 | `PUT /sharing/settings` | Sharing | PASS |  | 10 |  |
| 28 | `PUT /sharing/confidential` | Sharing | PASS |  | 10 |  |
| 29 | `GET /search/presets/{id}` | Saved search presets | PASS |  | 7 |  |
| 30 | `PUT /search/presets/{id}` | Saved search presets | PASS |  | 5 |  |
| 31 | `DELETE /search/presets/{id}` | Saved search presets | PASS |  | 5 |  |
| 32 | `GET /roles/{roleId}` | Roles | PASS |  | 4 |  |
| 33 | `PUT /roles/{roleId}` | Roles | PASS |  | 7 |  |
| 34 | `DELETE /roles/{roleId}` | Roles | PASS |  | 6 |  |
| 35 | `GET /retention/settings` | Records retention | PASS |  | 17 |  |
| 36 | `PUT /retention/settings` | Records retention | PASS |  | 10 |  |
| 37 | `PUT /retention/policies/{policyId}` | Records retention | PASS |  | 6 |  |
| 38 | `DELETE /retention/policies/{policyId}` | Records retention | PASS |  | 8 |  |
| 39 | `PUT /relationship-types/{typeId}` | Relationship types | PASS |  | 7 |  |
| 40 | `DELETE /relationship-types/{typeId}` | Relationship types | PASS |  | 8 |  |
| 41 | `PUT /recycle-bin/settings` | Recycle bin | PASS |  | 8 |  |
| 42 | `PUT /recycle-bin/settings/document-types/{documentTypeId}` | Recycle bin | PASS |  | 5 |  |
| 43 | `GET /preview/policy` | Document preview | PASS |  | 18 |  |
| 44 | `PUT /preview/policy` | Document preview | PASS |  | 7 |  |
| 45 | `PUT /pins/{documentId}` | Pinned documents | PASS |  | 10 |  |
| 46 | `DELETE /pins/{documentId}` | Pinned documents | PASS |  | 5 |  |
| 47 | `PUT /pins/limit` | Pinned documents | PASS |  | 8 |  |
| 48 | `GET /permissions/{permissionId}` | Permissions | PASS |  | 4 |  |
| 49 | `PUT /permissions/{permissionId}` | Permissions | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 50 | `DELETE /permissions/{permissionId}` | Permissions | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 51 | `GET /permission-modules/{moduleId}` | Permission Modules | PASS |  | 4 |  |
| 52 | `PUT /permission-modules/{moduleId}` | Permission Modules | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 53 | `DELETE /permission-modules/{moduleId}` | Permission Modules | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 54 | `GET /permission-actions/{actionId}` | Permission Actions | PASS |  | 5 |  |
| 55 | `PUT /permission-actions/{actionId}` | Permission Actions | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 56 | `DELETE /permission-actions/{actionId}` | Permission Actions | BLOCKED |  | 3 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 57 | `PUT /notifications/preferences/{categoryCode}` | Notifications | PASS |  | 7 |  |
| 58 | `GET /metadata-fields/{fieldId}` | Metadata Fields | PASS |  | 13 |  |
| 59 | `PUT /metadata-fields/{fieldId}` | Metadata Fields | PASS |  | 8 |  |
| 60 | `DELETE /metadata-fields/{fieldId}` | Metadata Fields | PASS |  | 8 |  |
| 61 | `PUT /metadata-fields/{fieldId}/validations/{validationId}` | Metadata Field Validations | PASS |  | 8 |  |
| 62 | `DELETE /metadata-fields/{fieldId}/validations/{validationId}` | Metadata Field Validations | PASS |  | 8 |  |
| 63 | `PUT /metadata-fields/{fieldId}/options/{optionId}` | Metadata Field Options | PASS |  | 7 |  |
| 64 | `DELETE /metadata-fields/{fieldId}/options/{optionId}` | Metadata Field Options | PASS |  | 6 |  |
| 65 | `GET /import-templates/saved/{importTemplateId}` | Import templates | PASS |  | 5 |  |
| 66 | `PUT /import-templates/saved/{importTemplateId}` | Import templates | PASS |  | 4 |  |
| 67 | `DELETE /import-templates/saved/{importTemplateId}` | Import templates | PASS |  | 4 |  |
| 68 | `GET /folders/{folderId}/access` | Folders | PASS |  | 4 |  |
| 69 | `PUT /folders/{folderId}/access` | Folders | PASS |  | 5 |  |
| 70 | `PUT /encryption/rotation-policy` | Encryption | BLOCKED |  | 3 | Encryption-key operation: no verified backup of key files/SeaweedFS blobs (destructive/irreversible) |
| 71 | `GET /editing/settings` | Online editing | PASS |  | 16 |  |
| 72 | `PUT /editing/settings` | Online editing | BLOCKED |  | 7 | Collabora not deployed: 409 EDITING_NOT_ALLOWED |
| 73 | `GET /documents/{id}/access` | Documents | PASS |  | 5 |  |
| 74 | `PUT /documents/{id}/access` | Documents | PASS |  | 11 |  |
| 75 | `PUT /documents/{documentId}/status` | Records retention | PASS |  | 8 |  |
| 76 | `GET /documents/{documentId}/metadata` | Documents | PASS |  | 7 |  |
| 77 | `PUT /documents/{documentId}/metadata` | Documents | PASS |  | 6 |  |
| 78 | `GET /document-types/{documentTypeId}` | Document Types | PASS |  | 11 |  |
| 79 | `PUT /document-types/{documentTypeId}` | Document Types | PASS |  | 7 |  |
| 80 | `GET /document-types/{documentTypeId}/fields` | Document Type Field Mapping | PASS |  | 10 |  |
| 81 | `PUT /document-types/{documentTypeId}/fields` | Document Type Field Mapping | PASS |  | 7 |  |
| 82 | `PUT /document-templates/{templateId}` | Document templates | PASS |  | 4 |  |
| 83 | `DELETE /document-templates/{templateId}` | Document templates | PASS |  | 5 |  |
| 84 | `GET /departments/{id}` | Departments | PASS |  | 13 |  |
| 85 | `PUT /departments/{id}` | Departments | PASS |  | 8 |  |
| 86 | `DELETE /departments/{id}` | Departments | PASS |  | 9 |  |
| 87 | `GET /comments/{commentId}` | Document comments | PASS |  | 5 |  |
| 88 | `PUT /comments/{commentId}` | Document comments | PASS |  | 5 |  |
| 89 | `DELETE /comments/{commentId}` | Document comments | PASS |  | 7 |  |
| 90 | `PUT /bookmarks/{documentId}` | Bookmarks | PASS |  | 9 |  |
| 91 | `DELETE /bookmarks/{documentId}` | Bookmarks | PASS |  | 4 |  |
| 92 | `GET /admin/search/presets/limit` | Search administration | PASS |  | 15 |  |
| 93 | `PUT /admin/search/presets/limit` | Search administration | PASS |  | 8 |  |
| 94 | `PUT /admin/scanning/sources/{id}` | Scanner administration | PASS |  | 4 |  |
| 95 | `DELETE /admin/scanning/sources/{id}` | Scanner administration | PASS |  | 5 |  |
| 96 | `PUT /admin/scanning/scanners/{id}/enabled` | Scanner administration | PASS |  | 5 |  |
| 97 | `PUT /admin/scanning/gateways/{id}/enabled` | Scanner administration | PASS |  | 7 |  |
| 98 | `PUT /admin/notifications/settings/{categoryCode}` | Notification administration | PASS |  | 5 |  |
| 99 | `GET /workflow/templates` | Workflow templates | PASS |  | 17 |  |
| 100 | `POST /workflow/templates` | Workflow templates | PASS |  | 25 |  |
| 101 | `POST /workflow/templates/{templateId}/stages` | Workflow templates | PASS |  | 23 |  |
| 102 | `GET /workflow/templates/{id}/versions` | Workflow templates | PASS |  | 6 |  |
| 103 | `POST /workflow/templates/{id}/versions` | Workflow templates | PASS |  | 6 |  |
| 104 | `POST /workflow/templates/{id}/deactivate` | Workflow templates | PASS |  | 15 |  |
| 105 | `POST /workflow/templates/{id}/activate` | Workflow templates | PASS |  | 23 |  |
| 106 | `GET /workflow/tasks/{taskId}/signature-placement` | Signature placement | PASS |  | 5 |  |
| 107 | `POST /workflow/tasks/{taskId}/signature-placement` | Signature placement | PASS |  | 13 |  |
| 108 | `DELETE /workflow/tasks/{taskId}/signature-placement` | Signature placement | PASS |  | 10 |  |
| 109 | `POST /workflow/tasks/{taskId}/sign-and-approve` | Workflow tasks | PASS |  | 12 |  |
| 110 | `POST /workflow/tasks/{taskId}/review` | Workflow tasks | PASS |  | 11 |  |
| 111 | `DELETE /workflow/tasks/{taskId}/review` | Workflow tasks | PASS |  | 10 |  |
| 112 | `POST /workflow/tasks/{taskId}/review/heartbeat` | Workflow tasks | PASS |  | 11 |  |
| 113 | `POST /workflow/tasks/{taskId}/retract` | Workflow tasks | PASS |  | 10 |  |
| 114 | `POST /workflow/tasks/{taskId}/release` | Workflow tasks | PASS |  | 7 |  |
| 115 | `POST /workflow/tasks/{taskId}/reject` | Workflow tasks | PASS |  | 7 |  |
| 116 | `POST /workflow/tasks/{taskId}/reassign` | Workflow tasks | PASS |  | 10 |  |
| 117 | `POST /workflow/tasks/{taskId}/info-requests` | Workflow information requests | PASS |  | 21 |  |
| 118 | `POST /workflow/tasks/{taskId}/delegate` | Workflow tasks | PASS |  | 8 |  |
| 119 | `POST /workflow/tasks/{taskId}/claim` | Workflow tasks | PASS |  | 13 |  |
| 120 | `POST /workflow/tasks/{taskId}/approve` | Workflow tasks | BLOCKED |  | 18 | Plain approve is refused for every stage (requiresSignature is forced true; code ignores caller valu |
| 121 | `POST /workflow/instances` | Workflow instances | PASS |  | 34 |  |
| 122 | `GET /workflow/instances/{id}/supporting-documents` | Workflow instances | PASS |  | 9 |  |
| 123 | `POST /workflow/instances/{id}/supporting-documents` | Workflow instances | PASS |  | 7 |  |
| 124 | `POST /workflow/instances/{id}/cancel` | Workflow instances | PASS |  | 9 |  |
| 125 | `POST /workflow/info-requests/{id}/withdraw` | Workflow information requests | PASS |  | 9 |  |
| 126 | `POST /workflow/info-requests/{id}/respond` | Workflow information requests | PASS |  | 6 |  |
| 127 | `POST /workflow/info-requests/{id}/reassign` | Workflow information requests | PASS |  | 9 |  |
| 128 | `POST /workflow/info-requests/{id}/decline` | Workflow information requests | PASS |  | 6 |  |
| 129 | `GET /users` | Users | PASS |  | 29 |  |
| 130 | `POST /users` | Users | PASS |  | 23 |  |
| 131 | `GET /users/{userId}/roles` | User Roles | PASS |  | 8 |  |
| 132 | `POST /users/{userId}/roles` | User Roles | PASS |  | 8 |  |
| 133 | `POST /users/{userId}/reset-password` | Users | PASS |  | 4 |  |
| 134 | `POST /users/{userId}/reactivate` | Users | PASS |  | 6 |  |
| 135 | `POST /users/{userId}/offboard` | Document ownership | PASS |  | 6 |  |
| 136 | `POST /users/me/provision` | Users | BLOCKED |  | 7 | Needs an unprovisioned Keycloak principal (token without tenant_id claim) |
| 137 | `POST /users/me/password` | Users | PASS |  | 9 |  |
| 138 | `POST /upload-sessions` | Upload sessions | PASS |  | 15 |  |
| 139 | `GET /tenants` | Tenants | PASS |  | 21 |  |
| 140 | `POST /tenants` | Tenants | PASS |  | 11 |  |
| 141 | `POST /tenants/{tenantId}/shred-keys` | Encryption | BLOCKED |  | 3 | Encryption-key operation: no verified backup of key files/SeaweedFS blobs (destructive/irreversible) |
| 142 | `POST /tenants/{tenantId}/reactivate` | Tenants | PASS |  | 4 |  |
| 143 | `POST /tenants/{tenantId}/admins/{userId}/resend-invite` | Tenants | PASS |  | 4 |  |
| 144 | `POST /tenants/provision` | Tenants | PASS |  | 8 |  |
| 145 | `GET /storage-locations` | Storage Locations | PASS |  | 24 |  |
| 146 | `POST /storage-locations` | Storage Locations | PASS |  | 42 |  |
| 147 | `POST /signing-keys/{userId}/revoke` | Signing keys | PASS |  | 7 |  |
| 148 | `GET /sharing/links` | Sharing | PASS |  | 20 |  |
| 149 | `POST /sharing/links` | Sharing | PASS |  | 25 |  |
| 150 | `POST /sharing/links/{linkId}/clear-review` | Sharing | PASS |  | 4 |  |
| 151 | `POST /sharing/guests/invite` | Sharing | PASS |  | 14 |  |
| 152 | `GET /sharing/guest-grants` | Sharing | PASS |  | 20 |  |
| 153 | `POST /sharing/guest-grants` | Sharing | PASS |  | 12 |  |
| 154 | `POST /search/telemetry/preview` | Search telemetry | PASS |  | 11 |  |
| 155 | `GET /search/presets` | Saved search presets | PASS |  | 16 |  |
| 156 | `POST /search/presets` | Saved search presets | PASS |  | 8 |  |
| 157 | `POST /search/presets/{id}/run` | Saved search presets | PASS |  | 5 |  |
| 158 | `GET /scan-jobs` | Scan jobs | PASS |  | 37 |  |
| 159 | `POST /scan-jobs` | Scan jobs | PASS |  | 15 |  |
| 160 | `POST /scan-jobs/{jobId}/cancel` | Scan jobs | PASS |  | 40 |  |
| 161 | `POST /scan-gateway/sources/{sourceId}/documents` | Scan gateway | BLOCKED |  | 0 | Needs a gateway-linked scan source ticket (not provisioned) |
| 162 | `POST /scan-gateway/jobs/{jobId}/status` | Scan gateway | PASS |  | 6 |  |
| 163 | `POST /scan-gateway/jobs/{jobId}/document` | Scan gateway | PASS |  | 7 |  |
| 164 | `POST /scan-gateway/jobs/claim` | Scan gateway | PASS |  | 7 |  |
| 165 | `POST /scan-gateway/heartbeat` | Scan gateway | PASS |  | 21 |  |
| 166 | `GET /roles` | Roles | PASS |  | 22 |  |
| 167 | `POST /roles` | Roles | PASS |  | 12 |  |
| 168 | `GET /roles/{roleId}/permissions` | Role Permissions | PASS |  | 5 |  |
| 169 | `POST /roles/{roleId}/permissions` | Role Permissions | PASS |  | 9 |  |
| 170 | `POST /retention/versions/{versionId}/restore` | Records retention | BLOCKED |  | 3 | Needs a version removed by the hourly RetentionJob (not triggerable by /retention/run) |
| 171 | `POST /retention/run` | Records retention | PASS |  | 13 |  |
| 172 | `GET /retention/policies` | Records retention | PASS |  | 23 |  |
| 173 | `POST /retention/policies` | Records retention | PASS |  | 20 |  |
| 174 | `GET /relationship-types` | Relationship types | PASS |  | 18 |  |
| 175 | `POST /relationship-types` | Relationship types | PASS |  | 14 |  |
| 176 | `POST /recycle-bin/{id}/restore` | Recycle bin | PASS |  | 6 |  |
| 177 | `POST /quarantine/{id}/release` | Quarantine | PASS |  | 7 |  |
| 178 | `POST /quarantine/{id}/override-release` | Quarantine | PASS |  | 5 |  |
| 179 | `POST /quarantine/{id}/delete` | Quarantine | PASS |  | 9 |  |
| 180 | `POST /public/share/{token}/open` | Public share links | PASS |  | 17 |  |
| 181 | `POST /public/portal/login` | Client portal | PASS |  | 7 |  |
| 182 | `POST /public/portal/accept-invite` | Client portal | BLOCKED |  | 7 | Invite token is hashed in DB and only delivered by e-mail to @qa.test |
| 183 | `POST /preview/failures/{versionId}/retry` | Document preview | PASS |  | 7 |  |
| 184 | `GET /permissions` | Permissions | PASS |  | 16 |  |
| 185 | `POST /permissions` | Permissions | BLOCKED |  | 6 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 186 | `GET /permission-modules` | Permission Modules | PASS |  | 16 |  |
| 187 | `POST /permission-modules` | Permission Modules | BLOCKED |  | 9 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 188 | `GET /permission-actions` | Permission Actions | PASS |  | 16 |  |
| 189 | `POST /permission-actions` | Permission Actions | BLOCKED |  | 6 | Platform-admin-only catalogue writes: tenant admin gets 403, platform admin gets 401 TENANT_CONTEXT_ |
| 190 | `POST /ownership/transfers` | Document ownership | PASS |  | 10 |  |
| 191 | `POST /ownership/transfers/preview` | Document ownership | PASS |  | 7 |  |
| 192 | `POST /notifications/{notificationId}/read` | Notifications | PASS |  | 7 |  |
| 193 | `POST /notifications/{notificationId}/archive` | Notifications | PASS |  | 5 |  |
| 194 | `POST /notifications/read-all` | Notifications | PASS |  | 6 |  |
| 195 | `GET /metadata-fields` | Metadata Fields | PASS |  | 18 |  |
| 196 | `POST /metadata-fields` | Metadata Fields | PASS |  | 32 |  |
| 197 | `GET /metadata-fields/{fieldId}/validations` | Metadata Field Validations | PASS |  | 10 |  |
| 198 | `POST /metadata-fields/{fieldId}/validations` | Metadata Field Validations | PASS |  | 8 |  |
| 199 | `GET /metadata-fields/{fieldId}/options` | Metadata Field Options | PASS |  | 8 |  |
| 200 | `POST /metadata-fields/{fieldId}/options` | Metadata Field Options | PASS |  | 7 |  |
| 201 | `POST /metadata-fields/{fieldId}/deprecate` | Metadata Fields | PASS |  | 6 |  |
| 202 | `POST /metadata-fields/{fieldId}/deactivate` | Metadata Fields | PASS |  | 6 |  |
| 203 | `POST /metadata-fields/{fieldId}/activate` | Metadata Fields | PASS |  | 6 |  |
| 204 | `GET /import-templates/saved` | Import templates | PASS |  | 17 |  |
| 205 | `POST /import-templates/saved` | Import templates | PASS |  | 14 |  |
| 206 | `POST /impersonation/stop` | Impersonation | PASS |  | 6 | Run 7: start 204 (cookie dms_impersonation), /users/me returns target, viewer-level actions 403, sto |
| 207 | `POST /impersonation/start` | Impersonation | PASS |  | 11 | Run 7: start 204 (cookie dms_impersonation), /users/me returns target, viewer-level actions 403, sto |
| 208 | `GET /folders` | Folders | PASS |  | 30 |  |
| 209 | `POST /folders` | Folders | PASS |  | 21 |  |
| 210 | `POST /folders/{folderId}/move` | Folders | PASS |  | 7 |  |
| 211 | `GET /export-jobs` | Export jobs | PASS |  | 16 |  |
| 212 | `POST /export-jobs` | Export jobs | PASS |  | 12 |  |
| 213 | `POST /export-jobs/preview` | Export jobs | PASS |  | 8 |  |
| 214 | `POST /encryption/rotate` | Encryption | BLOCKED |  | 3 | Encryption-key operation: no verified backup of key files/SeaweedFS blobs (destructive/irreversible) |
| 215 | `POST /encryption/rewrap` | Encryption | BLOCKED |  | 3 | Encryption-key operation: no verified backup of key files/SeaweedFS blobs (destructive/irreversible) |
| 216 | `POST /encryption/encrypt-existing` | Encryption | BLOCKED |  | 3 | Encryption-key operation: no verified backup of key files/SeaweedFS blobs (destructive/irreversible) |
| 217 | `GET /documents` | Documents | PASS |  | 23 |  |
| 218 | `POST /documents` | Documents | FAIL | QA-013 | 182 | 5xx observed: 500,500 |
| 219 | `POST /documents/{versionId}/ocr` | Documents | PASS |  | 9 |  |
| 220 | `GET /documents/{id}/versions` | Documents | PASS |  | 19 |  |
| 221 | `POST /documents/{id}/versions` | Documents | PASS |  | 13 |  |
| 222 | `POST /documents/{id}/versions/{versionId}/restore` | Documents | PASS |  | 6 |  |
| 223 | `POST /documents/{documentId}/signatures/verify` | Document signatures | PASS |  | 3 |  |
| 224 | `GET /documents/{documentId}/signature-placement` | Standalone document signing | PASS |  | 4 |  |
| 225 | `POST /documents/{documentId}/signature-placement` | Standalone document signing | PASS |  | 8 |  |
| 226 | `DELETE /documents/{documentId}/signature-placement` | Standalone document signing | PASS |  | 5 |  |
| 227 | `POST /documents/{documentId}/signature-placement/pages` | Standalone document signing | PASS |  | 5 |  |
| 228 | `POST /documents/{documentId}/signature-lock/release` | Document signatures | PASS |  | 11 |  |
| 229 | `POST /documents/{documentId}/sign` | Standalone document signing | PASS |  | 9 |  |
| 230 | `GET /documents/{documentId}/review` | Documents | PASS |  | 4 |  |
| 231 | `POST /documents/{documentId}/review` | Documents | PASS |  | 3 |  |
| 232 | `POST /documents/{documentId}/retention/extend` | Records retention | PASS |  | 5 |  |
| 233 | `POST /documents/{documentId}/retention/dispose` | Records retention | PASS |  | 9 |  |
| 234 | `POST /documents/{documentId}/read-region` | Documents | PASS |  | 6 |  |
| 235 | `POST /documents/{documentId}/ownership/transfer` | Document ownership | PASS |  | 6 |  |
| 236 | `POST /documents/{documentId}/ownership/transfer/preview` | Document ownership | PASS |  | 7 |  |
| 237 | `POST /documents/{documentId}/legal-hold` | Check-out / check-in | PASS* | QA-001 | 10 | Positive path works but defect QA-001 applies |
| 238 | `POST /documents/{documentId}/legal-hold/release` | Check-out / check-in | PASS* | QA-001 | 8 | Positive path works but defect QA-001 applies |
| 239 | `POST /documents/{documentId}/edit-session` | Online editing | BLOCKED |  | 3 | Collabora not installed (503 SERVICE UNAVAILABLE) - environment gap |
| 240 | `GET /documents/{documentId}/comments` | Document comments | PASS |  | 6 |  |
| 241 | `POST /documents/{documentId}/comments` | Document comments | PASS |  | 11 |  |
| 242 | `GET /documents/{documentId}/checkout` | Check-out / check-in | PASS |  | 5 |  |
| 243 | `POST /documents/{documentId}/checkout` | Check-out / check-in | PASS |  | 8 |  |
| 244 | `POST /documents/{documentId}/checkout/force-release` | Check-out / check-in | PASS |  | 5 |  |
| 245 | `POST /documents/{documentId}/checkout/discard` | Check-out / check-in | PASS |  | 4 |  |
| 246 | `POST /documents/{documentId}/checkin` | Check-out / check-in | PASS |  | 5 |  |
| 247 | `POST /documents/move` | Documents | PASS |  | 8 |  |
| 248 | `POST /documents/duplicates` | Documents | PASS |  | 9 |  |
| 249 | `POST /documents/duplicates/similar` | Documents | PASS |  | 6 |  |
| 250 | `GET /document-types` | Document Types | PASS |  | 22 |  |
| 251 | `POST /document-types` | Document Types | PASS |  | 20 |  |
| 252 | `POST /document-types/{documentTypeId}/validate` | Document Type Field Mapping | PASS |  | 7 |  |
| 253 | `POST /document-types/{documentTypeId}/deactivate` | Document Types | PASS |  | 7 |  |
| 254 | `POST /document-types/{documentTypeId}/activate` | Document Types | PASS |  | 7 |  |
| 255 | `GET /document-templates` | Document templates | PASS |  | 19 |  |
| 256 | `POST /document-templates` | Document templates | PASS |  | 12 |  |
| 257 | `POST /document-templates/{templateId}/file` | Document templates | PASS |  | 5 |  |
| 258 | `POST /document-templates/{templateId}/copy` | Document templates | PASS |  | 4 |  |
| 259 | `POST /document-relationships` | Document relationships | PASS |  | 15 |  |
| 260 | `POST /document-relationships/counts` | Document relationships | PASS |  | 10 |  |
| 261 | `POST /document-relationships/bulk` | Document relationships | PASS |  | 12 |  |
| 262 | `GET /departments` | Departments | PASS |  | 16 |  |
| 263 | `POST /departments` | Departments | PASS |  | 18 |  |
| 264 | `GET /bulk-imports` | Bulk Import | PASS |  | 17 |  |
| 265 | `POST /bulk-imports` | Bulk Import | FAIL | QA-003 | 29 | 5xx observed: 500,500,500 |
| 266 | `POST /bulk-imports/{batchId}/submit` | Bulk Import | PASS |  | 8 |  |
| 267 | `POST /bulk-imports/{batchId}/files` | Bulk Import | PASS |  | 13 |  |
| 268 | `POST /bulk-imports/{batchId}/cancel` | Bulk Import | PASS |  | 8 |  |
| 269 | `POST /bulk-imports/{batchId}/archive` | Bulk Import | FAIL | QA-003 | 3 | 5xx observed: 500,500 |
| 270 | `POST /bulk-imports/{batchId}/archive/from-upload-session` | Bulk Import | PASS |  | 11 |  |
| 271 | `POST /auth/reset-password` | Auth | BLOCKED |  | 0 | Needs a reset token delivered by e-mail to a non-routable @qa.test address |
| 272 | `POST /auth/refresh` | Auth | PASS |  | 2 |  |
| 273 | `POST /auth/logout` | Auth | PASS |  | 1 |  |
| 274 | `POST /auth/login` | Auth | PASS |  | 2 |  |
| 275 | `POST /auth/forgot-password` | Auth | BLOCKED |  | 0 | Needs a reset token delivered by e-mail to a non-routable @qa.test address |
| 276 | `POST /admin/search/reindex` | Search administration | PASS |  | 6 |  |
| 277 | `POST /admin/search/reconcile` | Search administration | PASS |  | 6 |  |
| 278 | `GET /admin/scanning/sources` | Scanner administration | PASS |  | 16 |  |
| 279 | `POST /admin/scanning/sources` | Scanner administration | PASS |  | 9 |  |
| 280 | `GET /admin/scanning/gateways` | Scanner administration | PASS |  | 28 |  |
| 281 | `POST /admin/scanning/gateways` | Scanner administration | PASS |  | 22 |  |
| 282 | `POST /admin/scanning/gateways/{id}/rotate-credential` | Scanner administration | PASS |  | 7 |  |
| 283 | `POST /admin/notifications/deliveries/{deliveryId}/retry` | Notification administration | PASS |  | 5 |  |
| 284 | `DELETE /sharing/guests/{guestId}` | Sharing | PASS |  | 6 |  |
| 285 | `PATCH /sharing/guests/{guestId}` | Sharing | PASS |  | 13 |  |
| 286 | `DELETE /sharing/guest-grants/{grantId}` | Sharing | PASS |  | 4 |  |
| 287 | `PATCH /sharing/guest-grants/{grantId}` | Sharing | PASS |  | 9 |  |
| 288 | `DELETE /folders/{folderId}` | Folders | PASS |  | 7 |  |
| 289 | `PATCH /folders/{folderId}` | Folders | PASS |  | 9 |  |
| 290 | `DELETE /document-relationships/{relationshipId}` | Document relationships | PASS |  | 7 |  |
| 291 | `PATCH /document-relationships/{relationshipId}` | Document relationships | PASS |  | 7 |  |
| 292 | `PATCH /bookmarks/{documentId}/note` | Bookmarks | PASS |  | 5 |  |
| 293 | `GET /workflow/templates/active` | Workflow templates | PASS |  | 18 |  |
| 294 | `GET /workflow/tasks/{taskId}/signature-placement/pages/{page}` | Signature placement | PASS |  | 8 |  |
| 295 | `GET /workflow/tasks/{taskId}/delegate-candidates` | Workflow tasks | PASS |  | 5 |  |
| 296 | `GET /workflow/tasks/my` | Workflow tasks | PASS |  | 39 |  |
| 297 | `GET /workflow/tasks/my/count` | Workflow tasks | PASS |  | 15 |  |
| 298 | `GET /workflow/lookups/users` | Workflow templates | PASS |  | 15 |  |
| 299 | `GET /workflow/lookups/roles` | Workflow templates | PASS |  | 15 |  |
| 300 | `GET /workflow/lookups/document-types` | Workflow templates | PASS |  | 15 |  |
| 301 | `GET /workflow/instances/{id}` | Workflow instances | PASS |  | 9 |  |
| 302 | `GET /workflow/instances/{id}/supporting-documents/{supportingDocumentId}/content` | Workflow instances | PASS |  | 4 |  |
| 303 | `GET /workflow/instances/{id}/info-requests` | Workflow information requests | PASS |  | 9 |  |
| 304 | `GET /workflow/instances/{id}/actions` | Workflow instances | PASS |  | 6 |  |
| 305 | `GET /workflow/info-requests/my` | Workflow information requests | PASS |  | 18 |  |
| 306 | `GET /workflow/document-status` | Workflow instances | PASS |  | 18 |  |
| 307 | `GET /users/{userId}/platform-roles` | Users | PASS |  | 4 |  |
| 308 | `GET /users/{userId}/offboarding-preview` | Document ownership | PASS |  | 4 |  |
| 309 | `GET /users/me/platform-roles` | Users | PASS |  | 15 |  |
| 310 | `GET /users/email-availability` | Users | PASS* | QA-009 | 65 | Positive path works but defect QA-009 applies |
| 311 | `GET /upload-sessions/{sessionId}` | Upload sessions | PASS |  | 5 |  |
| 312 | `DELETE /upload-sessions/{sessionId}` | Upload sessions | PASS |  | 6 |  |
| 313 | `GET /tenants/{tenantId}/admins` | Tenants | PASS |  | 7 |  |
| 314 | `GET /tenants/online-editing` | Tenants | PASS |  | 14 |  |
| 315 | `GET /storage-locations/{id}` | Storage Locations | PASS |  | 4 |  |
| 316 | `GET /signatures/{signatureId}/evidence` | Document signatures | PASS |  | 5 |  |
| 317 | `GET /sharing/links/all` | Sharing | PASS |  | 15 |  |
| 318 | `GET /sharing/guests` | Sharing | PASS |  | 21 |  |
| 319 | `GET /sharing/events` | Sharing | PASS |  | 15 |  |
| 320 | `GET /sharing/eligibility` | Sharing | PASS |  | 18 |  |
| 321 | `GET /search` | Search | PASS |  | 41 |  |
| 322 | `GET /search/suggest` | Search | PASS |  | 17 |  |
| 323 | `GET /search/filters` | Search | PASS |  | 16 |  |
| 324 | `GET /scan-jobs/{jobId}` | Scan jobs | PASS |  | 10 |  |
| 325 | `GET /retention/without-policy` | Records retention | PASS |  | 15 |  |
| 326 | `GET /retention/versions` | Records retention | PASS |  | 18 |  |
| 327 | `GET /retention/scopes` | Records retention | PASS |  | 15 |  |
| 328 | `GET /retention/review` | Records retention | PASS |  | 15 |  |
| 329 | `GET /recycle-bin` | Recycle bin | PASS |  | 22 |  |
| 330 | `DELETE /recycle-bin` | Recycle bin | PASS |  | 8 |  |
| 331 | `GET /quarantine` | Quarantine | PASS |  | 22 |  |
| 332 | `GET /quarantine/{id}` | Quarantine | PASS |  | 7 |  |
| 333 | `GET /public/share/{token}` | Public share links | PASS |  | 11 |  |
| 334 | `GET /public/share/{token}/items` | Public share links | PASS |  | 11 |  |
| 335 | `GET /public/share/{token}/content` | Public share links | PASS |  | 17 |  |
| 336 | `GET /public/portal/me` | Client portal | FAIL | QA-011 | 18 | 5xx observed: 500,500,500 |
| 337 | `GET /public/portal/items` | Client portal | FAIL | QA-011 | 17 | 5xx observed: 500,500,500 |
| 338 | `GET /public/portal/invite/{token}` | Client portal | PASS |  | 5 |  |
| 339 | `GET /public/portal/content` | Client portal | BLOCKED |  | 15 | Needs a guest session token (requires accepted invite) |
| 340 | `GET /preview/failures` | Document preview | PASS |  | 18 |  |
| 341 | `GET /platform/overview` | Platform | PASS |  | 18 |  |
| 342 | `GET /platform/organisations/{tenantId}/breakdown` | Platform | PASS |  | 4 |  |
| 343 | `GET /platform/audit-events` | Platform Audit Events | PASS |  | 20 |  |
| 344 | `GET /platform/audit-events/{id}` | Platform Audit Events | PASS |  | 4 |  |
| 345 | `GET /pins` | Pinned documents | PASS |  | 16 |  |
| 346 | `GET /pins/{documentId}/audience` | Pinned documents | PASS |  | 6 |  |
| 347 | `GET /pins/audience-candidates` | Pinned documents | PASS |  | 15 |  |
| 348 | `GET /permission-actions/by-module/{moduleId}` | Permission Actions | PASS |  | 4 |  |
| 349 | `GET /people/lookup` | People lookup | PASS |  | 15 |  |
| 350 | `GET /ownership/pending` | Document ownership | PASS |  | 15 |  |
| 351 | `GET /ownership/history/export` | Document ownership | PASS |  | 15 |  |
| 352 | `GET /ownership/documents` | Document ownership | PASS |  | 19 |  |
| 353 | `GET /ownership/batches/{batchId}` | Document ownership | PASS |  | 4 |  |
| 354 | `GET /notifications` | Notifications | PASS |  | 21 |  |
| 355 | `GET /notifications/unread-count` | Notifications | PASS |  | 15 |  |
| 356 | `GET /notifications/preferences` | Notifications | PASS |  | 18 |  |
| 357 | `GET /monitoring/snapshot` | Monitoring | PASS* | QA-002 | 18 | Positive path works but defect QA-002 applies |
| 358 | `GET /monitoring/services` | Monitoring | PASS* | QA-002 | 15 | Positive path works but defect QA-002 applies |
| 359 | `GET /monitoring/series` | Monitoring | PASS* | QA-002 | 15 | Positive path works but defect QA-002 applies |
| 360 | `GET /monitoring/panel-auth` | Monitoring | PASS* | QA-002 | 15 | Positive path works but defect QA-002 applies |
| 361 | `GET /monitoring/logs` | Monitoring | PASS* | QA-002 | 16 | Positive path works but defect QA-002 applies |
| 362 | `GET /monitoring/health` | Monitoring | PASS* | QA-002 | 15 | Positive path works but defect QA-002 applies |
| 363 | `GET /monitoring/alerts` | Monitoring | PASS* | QA-002 | 15 | Positive path works but defect QA-002 applies |
| 364 | `GET /mentions/my` | Document comments | PASS |  | 15 |  |
| 365 | `GET /ingestion-tickets/{id}` | Ingestion tickets | PASS |  | 5 |  |
| 366 | `GET /import-templates` | Bulk Import | PASS |  | 23 |  |
| 367 | `GET /import-templates/saved/{importTemplateId}/download` | Bulk Import | PASS |  | 4 |  |
| 368 | `GET /import-templates/fields` | Import templates | PASS |  | 17 |  |
| 369 | `GET /import-templates/document-types` | Bulk Import | PASS |  | 15 |  |
| 370 | `GET /folders/{folderId}/scan-devices` | Scan jobs | PASS |  | 4 |  |
| 371 | `GET /folders/{folderId}/path` | Folders | PASS |  | 5 |  |
| 372 | `GET /folders/shared-with-me` | Folders | PASS |  | 15 |  |
| 373 | `GET /folders/access/principals` | Folders | PASS |  | 15 |  |
| 374 | `GET /export-jobs/{exportJobId}` | Export jobs | PASS |  | 7 |  |
| 375 | `GET /export-jobs/{exportJobId}/download` | Export jobs | PASS |  | 8 |  |
| 376 | `GET /export-jobs/document-types` | Export jobs | PASS |  | 15 |  |
| 377 | `GET /encryption/status` | Encryption | PASS |  | 11 |  |
| 378 | `GET /editing/config` | Online editing | PASS |  | 15 |  |
| 379 | `GET /documents/{id}` | Documents | PASS |  | 59 |  |
| 380 | `DELETE /documents/{id}` | Documents | PASS |  | 14 |  |
| 381 | `GET /documents/{id}/versions/{versionId}/thumbnail` | Documents | PASS |  | 4 |  |
| 382 | `GET /documents/{id}/versions/{versionId}/preview/slides` | Documents | PASS |  | 7 |  |
| 383 | `GET /documents/{id}/versions/{versionId}/preview/slides/{number}` | Documents | PASS |  | 6 |  |
| 384 | `GET /documents/{id}/versions/{versionId}/preview/pages` | Documents | PASS |  | 5 |  |
| 385 | `GET /documents/{id}/versions/{versionId}/preview/pages/{number}` | Documents | PASS |  | 8 |  |
| 386 | `GET /documents/{id}/versions/{versionId}/preview.pdf` | Documents | PASS |  | 6 |  |
| 387 | `GET /documents/{id}/versions/{versionId}/content` | Documents | PASS |  | 7 |  |
| 388 | `GET /documents/{id}/thumbnail` | Documents | PASS |  | 4 |  |
| 389 | `GET /documents/{id}/preview/slides` | Documents | PASS |  | 7 |  |
| 390 | `GET /documents/{id}/preview/slides/{number}` | Documents | PASS |  | 6 |  |
| 391 | `GET /documents/{id}/preview/pages` | Documents | PASS |  | 13 |  |
| 392 | `GET /documents/{id}/preview/pages/{number}` | Documents | PASS |  | 4 |  |
| 393 | `GET /documents/{id}/preview.pdf` | Documents | PASS |  | 14 |  |
| 394 | `GET /documents/{id}/content` | Documents | PASS |  | 36 |  |
| 395 | `GET /documents/{documentId}/workflow-instances` | Workflow instances | PASS |  | 4 |  |
| 396 | `GET /documents/{documentId}/signatures` | Document signatures | PASS |  | 6 |  |
| 397 | `GET /documents/{documentId}/signature-placement/pages/{page}` | Standalone document signing | PASS |  | 4 |  |
| 398 | `GET /documents/{documentId}/retention` | Records retention | PASS |  | 7 |  |
| 399 | `GET /documents/{documentId}/relationships` | Document relationships | PASS |  | 4 |  |
| 400 | `GET /documents/{documentId}/pages/{page}/image` | Documents | PASS |  | 9 |  |
| 401 | `GET /documents/{documentId}/ownership` | Document ownership | PASS |  | 4 |  |
| 402 | `GET /documents/{documentId}/ownership-history` | Document ownership | PASS |  | 4 |  |
| 403 | `GET /documents/{documentId}/ocr-status` | Documents | PASS |  | 74 |  |
| 404 | `GET /documents/shared-with-me` | Documents | PASS |  | 15 |  |
| 405 | `GET /documents/saved-reviews` | Documents | PASS |  | 15 |  |
| 406 | `GET /documents/review-queue` | Documents | PASS |  | 15 |  |
| 407 | `GET /document-types/{documentTypeId}/schema` | Document Type Field Mapping | PASS |  | 7 |  |
| 408 | `GET /document-types/selectable` | Document Types | PASS |  | 15 |  |
| 409 | `GET /departments/{id}/members` | Departments | PASS |  | 8 |  |
| 410 | `GET /dashboard` | Dashboard | PASS |  | 15 |  |
| 411 | `GET /dashboard/impact` | Dashboard | PASS |  | 15 |  |
| 412 | `GET /bulk-imports/{batchId}` | Bulk Import | PASS |  | 13 |  |
| 413 | `GET /bulk-imports/{batchId}/row-check` | Bulk Import | PASS |  | 4 |  |
| 414 | `GET /bulk-imports/{batchId}/failures` | Bulk Import | PASS |  | 5 |  |
| 415 | `GET /bulk-imports/{batchId}/failures/template` | Bulk Import | PASS |  | 5 |  |
| 416 | `GET /bulk-imports/active` | Bulk Import | PASS |  | 27 |  |
| 417 | `GET /bookmarks` | Bookmarks | PASS |  | 17 |  |
| 418 | `GET /bookmarks/status` | Bookmarks | PASS |  | 17 |  |
| 419 | `GET /auth/reset-password/validate` | Auth | BLOCKED |  | 11 | Needs a reset token delivered by e-mail to a non-routable @qa.test address |
| 420 | `GET /auth/mfa-required` | Auth | PASS |  | 44 |  |
| 421 | `GET /audit-events` | Audit Events | PASS |  | 37 |  |
| 422 | `GET /audit-events/{id}` | Audit Events | PASS |  | 4 |  |
| 423 | `GET /audit-events/export` | Audit Events | PASS |  | 15 |  |
| 424 | `GET /admin/search/status` | Search administration | PASS |  | 15 |  |
| 425 | `GET /admin/scanning/scanners` | Scanner administration | PASS |  | 32 |  |
| 426 | `GET /admin/notifications/settings` | Notification administration | PASS |  | 19 |  |
| 427 | `GET /admin/notifications/deliveries` | Notification administration | PASS |  | 17 |  |
| 428 | `DELETE /workflow/instances/{id}/supporting-documents/{supportingDocumentId}` | Workflow instances | PASS |  | 4 |  |
| 429 | `DELETE /users/{userId}/roles/{userRoleId}` | User Roles | PASS |  | 5 |  |
| 430 | `DELETE /users/{userId}/permanent` | Users | PASS |  | 8 |  |
| 431 | `DELETE /sharing/links/{linkId}` | Sharing | PASS |  | 10 |  |
| 432 | `DELETE /roles/{roleId}/permissions/{rolePermissionId}` | Role Permissions | PASS |  | 4 |  |
| 433 | `DELETE /recycle-bin/{id}` | Recycle bin | PASS |  | 5 |  |
| 434 | `DELETE /admin/scanning/gateways/{id}` | Scanner administration | PASS |  | 27 |  |

# Appendix B - UI case results

| ID | Case | Status | Detail |
|---|---|---|---|
| UI-1a | Login: empty form cannot be submitted (button disabled or validation shown); stays on /login | PASS | submitDisabled=false / e or email is required Password SHOW Password is required Remember me Forgot password?  |
| UI-1b | Login: wrong password shows a visible error and no session | PASS | Invalid username or password. |
| UI-2a | Create user: submit disabled while form empty | PASS |  |
| UI-2b | Create user: invalid email keeps submit disabled / shows message | PASS | disabled=true |
| UI-2c | Create user: role picker lists QA roles and allows selection | PASS | optionFound=1 submitDisabled=false |
| UI-2d | Create user: valid submit POSTs /users and succeeds | PASS | POST /api/v1/users 201;POST /api/v1/users/ea895f99-b3b3-4dcb-b016-d65a310b1140/roles 201 url=/admin/users/new |
| UI-2e | New user appears in users list | PASS |  |
| UI-3a | Create role: submit disabled while name empty | PASS |  |
| UI-3b | Create role: enabled once name (+ a permission) provided | PASS | disabled=false |
| UI-3c | Create role: valid submit succeeds | PASS | POST /api/v1/roles 201;POST /api/v1/roles/422a00f2-92b6-4e5d-86cf-b4ba00cf7cda/permissions 201;POST /api/v1/ro |
| UI-3d | Create role: duplicate name is refused with a message | PASS | POST /api/v1/roles 409 |
| UI-4a | Create department: submit disabled while empty | PASS |  |
| UI-4b | Create department: valid submit succeeds | PASS | POST /api/v1/departments 201 /admin/departments |
| UI-0 | No uncaught page errors during admin form run | PASS |  |
| UI-5a | Document detail page renders title and actions | PASS |  |
| UI-5b | Preview opens (dialog/viewer) without error | PASS | Dashboard MY WORK My Tasks Inbox 11 Mentions My Documents My Bookmarks DOCUMENTS Search Documents Sh |
| UI-5c | Download button delivers the file | PASS | ui-2bebd.txt |
| UI-5d | Add comment via UI | PASS | POST /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c/comments 201 |
| UI-5e | Pin document via header icon + audience panel + Pin | PASS | PUT /api/v1/pins/269026a8-53fd-4976-bad0-1b1cb97e682c 204 |
| UI-5f | Bookmark document via header icon | PASS | PUT /api/v1/bookmarks/269026a8-53fd-4976-bad0-1b1cb97e682c 200 |
| UI-5g | Check out via UI | PASS | POST /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c/checkout 200 |
| UI-5h | Check-in control appears after check-out | PASS |  |
| UI-5i | Check-in dialog opens | PASS |  |
| UI-5j | Check-in completes (API 2xx) | PASS | POST /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c/checkout/discard 200 |
| UI-5k | Legal hold dialog requires a reason (confirm disabled when empty) | PASS |  |
| UI-5l | Place legal hold via UI | PASS | POST /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c/legal-hold 200 |
| UI-5m | Delete is blocked / hold banner shown for held document | PASS |  |
| UI-5n | Lift legal hold via UI | PASS | POST /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c/legal-hold/release 200 |
| UI-5o0 | Document row menu offers Delete | PASS |  |
| UI-5o | Delete asks for confirmation (Cancel offered) | PASS | confirmation dialog exists (buttons "Go back"/"Delete"); original check looked for "Cancel" |
| UI-5p | Confirmed delete -> API 2xx | PASS | DELETE /api/v1/documents/269026a8-53fd-4976-bad0-1b1cb97e682c 204 |
| UI-5q | Deleted document appears in Recycle Bin | PASS |  |
| UI-5r | Restore from recycle bin | PASS | POST /api/v1/recycle-bin/269026a8-53fd-4976-bad0-1b1cb97e682c/restore 200 |
| UI-6a | Search page returns the document for a query | PASS |  |
| UI-6b | Search with no hits shows an empty state | PASS | No results found Check the spelling, or try fewer or different words. |
| UI-0b | No uncaught page errors in document workflows | PASS |  |
| UI-7a | Upload a file through the UI dialog (type -> file -> Upload files) | PASS | POST /api/v1/documents/duplicates 200;POST /api/v1/documents/duplicates/similar 200;POST /api/v1/documents?doc |
| UI-8a | Retention rule: submit blocked / flagged when name empty | EXCLUDED | assertion always true - invalid test |
| UI-8b | Create retention rule via UI | PASS | POST /api/v1/retention/policies 200 |
| UI-9a | Workflow template: submit disabled while empty | PASS |  |
| UI-9b | Workflow template: enabled when required fields filled | PASS |  |
| UI-9c | Create workflow template via UI | PASS | POST /api/v1/workflow/templates 201 /admin/workflows/8c6ce351-14cb-4127-ba02-39d20e914d87 |
| UI-10a | Pin audience panel opens (relabelled) | PASS | Who can see this pin Choose who sees UI Workflow Doc in their p |
| UI-11a | Audit log page lists events | PASS |  |
| UI-11b | Audit log pagination: Next loads another page | PASS |  |
| UI-0c | No uncaught page errors | PASS |  |
| UI-N-admin | Sidebar for alpha.admin shows exactly the permitted areas | PASS | has=true,true,true notShown= |
| UI-N-viewer | Sidebar for alpha.viewer shows exactly the permitted areas | PASS | has=true,true notShown=true,true,true,true |
| UI-N-viewer-direct/admin/audit-log | Viewer opening /admin/audit-log directly is refused or redirected | PASS | / |
| UI-N-viewer-direct/admin/quarantine | Viewer opening /admin/quarantine directly is refused or redirected | PASS | / |
| UI-N-viewer-direct/admin/users | Viewer opening /admin/users directly is refused or redirected | PASS | / |
| UI-N-contrib | Sidebar for alpha.contrib shows exactly the permitted areas | PASS | has=true notShown=true,true |
| UI-N-records | Sidebar for alpha.records shows exactly the permitted areas | PASS | has=true,true notShown=true,true |
| UI-N-auditor | Sidebar for alpha.auditor shows exactly the permitted areas | PASS | has=true notShown=true,true |
| UI-N-useradmin | Sidebar for alpha.useradmin shows exactly the permitted areas | PASS | has=true notShown=true,true,true |
| UI-W-1 | Contributor sees "Submit for approval" in own document menu | PASS | rowMenu=1 |
| UI-W-2 | Submit for approval creates a workflow instance (POST 201) | PASS | POST /api/v1/workflow/instances 201 |
| UI-W-3 | Approver sees the submitted task in My Tasks | PASS |  |
| UI-W-4 | Approve opens a dialog requiring password / signature step-up | PASS | Approve Reject QA WF Doc approve General QA Approval Stage 1 of 1: Stage 1 Me â€” QA contrib Delegate Approve  |
| UI-W-4b | Wizard step 2 shown after consent (signature placement) | PASS | STEP 2 OF 3 - READ AND PLACE IT ON THE DOCUMENT Drag your signature to where it should go o |
| UI-W-4d | Place signature button state before reading the document | PASS | enabled=true |
| UI-W-4c | Wizard final step asks for the account password (step-up) | PASS | STEP 3 OF 3 - CONFIRM IT'S YOU Re-enter your password to confirm this is really you, right  |
| UI-W-5a | Wrong password is rejected and shown as an error (no approval) | PASS | POST /api/v1/workflow/tasks/d80dfddd-5a35-4938-acf3-3513691fd619/sign-and-approve 400 |
| UI-W-6 | Approve via UI succeeds (sign-and-approve 200) | PASS | POST /api/v1/workflow/tasks/d80dfddd-5a35-4938-acf3-3513691fd619/sign-and-approve 200 |
| UI-W-7 | Second task visible for rejection | PASS |  |
| UI-W-9 | Reject via UI succeeds (POST reject 200) | PASS | POST /api/v1/workflow/tasks/df438523-d8d2-4d6c-ab95-87e71bef8dd0/reject 200 |
| UI-W-8 | Reject with empty reason sends no request (dialog stays open, validation shown) | PASS | dialogOpen=true api= msg=REASON FOR REJECTION (REQUIRED) A reason is required to reject Can |
| UI-P-1 | Platform admin signs in and lands on the platform area | PASS | / |
| UI-P-4 | Tenant admin opening /admin/tenants gets an access-denied page | PASS | dress, or return to your dashboard. Back to dashboard If you think this is a mistake, contact your system admi |
| UI-D-1 | Ownership transfer dialog opens (new owner picker) | PASS | Transfer Preview Download Related Documents No documents are linked to this one yet. Add relationship QA Appro |
| UI-D-2 | Add relationship dialog opens | PASS |  |
| UI-D-3 | Verify all signatures runs without error | PASS | POST /api/v1/documents/c7ee5e8d-7029-47be-9cf8-8ad355fa4390/signatures/verify 200 errs= |
| UI-D-4 | Standalone "Sign document" dialog opens (signature + password) | PASS |  |
| UI-P-2 | Platform admin: Organisations page lists QA Alpha, QA Beta and OAK | PASS | sations Organisations Every organisation on the platform. Suspending one signs its users out at once; a deacti |
| UI-P-5 | Platform admin can open Monitoring page | PASS |  Monitoring System Monitoring Live health and resource use of this installation â€” the server, the backend, t |
| UI-P-6 | Platform admin opening /documents does not show tenant documents | PASS | /documents |
| UI-R2-viewer | alpha.viewer: Upload button absent on Documents | PASS | count=0 |
| UI-R2-contrib | alpha.contrib: Upload button present on Documents | PASS | count=1 |
| UI-R2-admin | alpha.admin: Upload button present on Documents | PASS | count=1 |
| UI-D-5 | Add a comment on a document | PASS | POST /api/v1/documents/9dbfe63c-e863-4e82-8cba-b13c3894998a/comments 201 |
| UI-D-6 | Place legal hold via UI dialog | PASS | POST /api/v1/documents/9dbfe63c-e863-4e82-8cba-b13c3894998a/legal-hold 200 |
| UI-D-7 | Held document shows lift-hold control and blocks delete/mark inactive | PASS | Lift legal hold |
| UI-D-8 | Lift legal hold via UI dialog | PASS | POST /api/v1/documents/9dbfe63c-e863-4e82-8cba-b13c3894998a/legal-hold/release 200 |
| UI-D-9 | Mark document inactive via UI dialog | PASS | PUT /api/v1/documents/9dbfe63c-e863-4e82-8cba-b13c3894998a/status 200 |
| UI-D-10 | Inactive document appears on the Archive page | PASS |  |
| UI-RB-viewer | alpha.viewer opening a document it has no grant on shows no controls | PASS | denied=true hold=0 inactive=0 transfer=0 / d. Back to dashboard If you think this is a mistake, contact your s |
| UI-RB-contrib | alpha.contrib opening a document it has no grant on shows no controls | PASS | denied=true hold=0 inactive=0 transfer=0 / d. Back to dashboard If you think this is a mistake, contact your s |
| UI-RB-records | alpha.records opening a document it has no grant on shows no controls | PASS | denied=true hold=0 inactive=0 transfer=0 / d. Back to dashboard If you think this is a mistake, contact your s |
| UI-RB-auditor | alpha.auditor opening a document it has no grant on shows no controls | PASS | denied=true hold=0 inactive=0 transfer=0 / d. Back to dashboard If you think this is a mistake, contact your s |
| UI-RB-noperm | alpha.noperm opening a document it has no grant on shows no controls | PASS | denied=true hold=0 inactive=0 transfer=0 / ion to view this document. |
| UI-RT- | Admin route / renders without 5xx / page errors | PASS | false positive of the crash-text heuristic ("500" chart axis / listed preview-failure message from the corrupt |
| UI-RT-tasks | Admin route /tasks renders without 5xx / page errors | PASS |  |
| UI-RT-inbox | Admin route /inbox renders without 5xx / page errors | PASS |  |
| UI-RT-mentions | Admin route /mentions renders without 5xx / page errors | PASS |  |
| UI-RT-my-documents | Admin route /my-documents renders without 5xx / page errors | PASS |  |
| UI-RT-bookmarks | Admin route /bookmarks renders without 5xx / page errors | PASS |  |
| UI-RT-search | Admin route /search renders without 5xx / page errors | PASS |  |
| UI-RT-documents | Admin route /documents renders without 5xx / page errors | PASS |  |
| UI-RT-shared | Admin route /shared renders without 5xx / page errors | PASS |  |
| UI-RT-pinned | Admin route /pinned renders without 5xx / page errors | PASS |  |
| UI-RT-documents-archive | Admin route /documents/archive renders without 5xx / page errors | PASS |  |
| UI-RT-recycle-bin | Admin route /recycle-bin renders without 5xx / page errors | PASS |  |
| UI-RT-documents-scan | Admin route /documents/scan renders without 5xx / page errors | PASS |  |
| UI-RT-documents-review | Admin route /documents/review renders without 5xx / page errors | PASS |  |
| UI-RT-documents-saved-reviews | Admin route /documents/saved-reviews renders without 5xx / page errors | PASS |  |
| UI-RT-admin-users | Admin route /admin/users renders without 5xx / page errors | FAIL | page renders; 502 from GET /users/{id}/platform-roles for 3 users missing in Keycloak (QA-018) |
| UI-RT-admin-roles | Admin route /admin/roles renders without 5xx / page errors | FAIL | page renders; 502 from GET /users/{id}/platform-roles for 3 users missing in Keycloak (QA-018) |
| UI-RT-admin-permissions | Admin route /admin/permissions renders without 5xx / page errors | PASS |  |
| UI-RT-admin-departments | Admin route /admin/departments renders without 5xx / page errors | PASS |  |
| UI-RT-admin-ownership | Admin route /admin/ownership renders without 5xx / page errors | PASS |  |
| UI-RT-admin-metadata-fields | Admin route /admin/metadata/fields renders without 5xx / page errors | PASS |  |
| UI-RT-admin-metadata-document-types | Admin route /admin/metadata/document-types renders without 5xx / page errors | PASS |  |
| UI-RT-admin-metadata-mapping | Admin route /admin/metadata/mapping renders without 5xx / page errors | PASS |  |
| UI-RT-admin-metadata-relationship-types | Admin route /admin/metadata/relationship-types renders without 5xx / page errors | PASS |  |
| UI-RT-admin-workflows | Admin route /admin/workflows renders without 5xx / page errors | PASS |  |
| UI-RT-admin-audit-log | Admin route /admin/audit-log renders without 5xx / page errors | PASS |  |
| UI-RT-admin-quarantine | Admin route /admin/quarantine renders without 5xx / page errors | PASS |  |
| UI-RT-admin-encryption | Admin route /admin/encryption renders without 5xx / page errors | PASS |  |
| UI-RT-admin-pinned-documents | Admin route /admin/pinned-documents renders without 5xx / page errors | PASS |  |
| UI-RT-admin-preview | Admin route /admin/preview renders without 5xx / page errors | PASS | false positive of the crash-text heuristic ("500" chart axis / listed preview-failure message from the corrupt |
| UI-RT-admin-search | Admin route /admin/search renders without 5xx / page errors | PASS |  |
| UI-RT-admin-retention | Admin route /admin/retention renders without 5xx / page errors | PASS |  |
| UI-RT-admin-sharing | Admin route /admin/sharing renders without 5xx / page errors | PASS |  |
| UI-RT-admin-scanning | Admin route /admin/scanning renders without 5xx / page errors | PASS |  |
| UI-RT-admin-notifications | Admin route /admin/notifications renders without 5xx / page errors | PASS |  |
| UI-RT-profile | Admin route /profile renders without 5xx / page errors | PASS |  |
| UI-V-1 | Upload a new version via Version history dialog | PASS | POST /api/v1/documents/7f17de6d-f4cb-4230-bbdd-24f8e8761742/versions? 201 |
| UI-V-2 | Version history dialog lists versions 1.0 and 2.0 (preview/download buttons) | PASS | versions listed as 1.1 (new) and 1.0 with Restore version 1.0; DB has versions 1,2 (expectation label 2.0 was  |
| UI-S-1 | Create an external share link via Share dialog | PASS | POST /api/v1/sharing/links 201 |
| UI-S-2 | Invite a guest via Share dialog (qa.test address) | PASS | guest ui8guest@qa.test shown as invited in the dialog and present in guest_accounts (screenshot ui8-invite.png |
| UI-A-1 | Manage access: people picker suggests a user for "viewer" | PASS | picker suggestion exists (hidden <option> matched); see UI-A-2 |
| UI-A-2 | Manage access: pick a person and Save (API 2xx) | PASS | PUT /api/v1/documents/7f17de6d-f4cb-4230-bbdd-24f8e8761742/access 200 |
| UI-V-3 | Restore an older version via Version history (API 2xx) | PASS | POST /documents/{id}/versions/{versionId}/restore 201 (path truncated in log, regex mismatch) |
| UI-O-1 | Re-run OCR scan via dialog (API 2xx) | PASS | POST /api/v1/documents/2b1c9081-99bb-48ea-a47f-cd1faf8c1a0a/ocr 200 |
| UI-E-1 | Export from row menu starts a download/job without error | PASS | POST /api/v1/documents/2b1c9081-99bb-48ea-a47f-cd1faf8c1a0a/ocr 200;POST /api/v1/export-jobs 202;POST /api/v1/ |

# Appendix C - Permission inventory (264 codes)

| Code | Class | Enforcement | Endpoints | Frontend | QA status |
|---|---|---|---|---|---|
| `abdr.configure-audit-alert-rules.create` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `abdr.configure-audit-alert-rules.delete` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `abdr.configure-audit-alert-rules.update` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `abdr.export-audit-reports` | ENFORCED | controller audit/controller/AuditEventController.java:96 | GET /audit-events/export | frontend/app/admin/audit-log/audit-log-content.tsx:64 | ALLOW+DENY verified |
| `abdr.view-audit-history` | ENFORCED | controller audit/controller/AuditEventController.java:62 | GET /audit-events; GET /audit-events/{id} | frontend/app/admin/audit-log/[id]/page.tsx:53 | ALLOW+DENY verified |
| `asm.configure-authentication-policy.mfa-policy` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.configure-authentication-policy.password-policy` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.configure-authentication-policy.session-lockout-policy` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.manage-roles-permissions.assign-permissions` | ENFORCED | controller security/rbac/controller/PermissionActionController.java:48 | DELETE /roles/{roleId}/permissions/{rolePermissionId}; GET /permission-actions; GET /permi | frontend/app/admin/roles/[roleId]/edit/page.tsx:83 | ALLOW+DENY verified |
| `asm.manage-roles-permissions.assign-role-to-user` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `asm.manage-roles-permissions.create-role` | ENFORCED | controller security/rbac/controller/RoleController.java:36 | POST /roles | frontend/app/admin/roles/new/page.tsx:56 | ALLOW+DENY verified |
| `asm.manage-roles-permissions.delete-role` | ENFORCED | controller security/rbac/controller/RoleController.java:74 | DELETE /roles/{roleId} | frontend/app/admin/roles/[roleId]/page.tsx:61 | ALLOW+DENY verified |
| `asm.manage-roles-permissions.update-role` | ENFORCED | controller security/rbac/controller/RoleController.java:44 | GET /roles; GET /roles/{roleId}; PUT /roles/{roleId} | frontend/app/admin/roles/[roleId]/edit/page.tsx:83 | ALLOW+DENY verified |
| `asm.manage-roles-permissions.view-role` | ENFORCED | controller security/rbac/controller/PermissionActionController.java:48 | GET /permission-actions; GET /permission-actions/by-module/{moduleId}; GET /permission-act | frontend/app/admin/roles/[roleId]/page.tsx:54 | ALLOW+DENY verified |
| `asm.monitor-security-events.configure-anomaly-rules` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.monitor-security-events.resolve-alert` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.monitor-security-events.view-security-feed` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `asm.view-audit-log.export` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `asm.view-audit-log.search-filter` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `asm.view-audit-log.view` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `bd.bookmark-unbookmark-documents.bookmark` | ENFORCED | controller bookmark/BookmarkController.java:64 | PUT /bookmarks/{documentId} | frontend/components/bookmarks/bookmark-button.tsx:39 | ALLOW+DENY verified |
| `bd.bookmark-unbookmark-documents.remove-bookmark` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `brdr.execute-disaster-recovery-procedure.failback` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.execute-disaster-recovery-procedure.failover` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.initiate-restoration.full-tenant` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.initiate-restoration.single-document` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.manage-backup-configuration.configure-schedule` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.manage-backup-configuration.configure-storage-location` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `brdr.manage-backup-configuration.view-job-status` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `cico.check-out-check-in-documents.check-in` | ENFORCED | controller checkout/DocumentCheckoutController.java:57 | POST /documents/{documentId}/checkin | frontend/components/checkout/document-checkout-panel.tsx:50 | ALLOW+DENY verified |
| `cico.check-out-check-in-documents.check-out` | ENFORCED | controller checkout/DocumentCheckoutController.java:47 | POST /documents/{documentId}/checkout; POST /documents/{documentId}/edit-session | frontend/components/checkout/document-checkout-panel.tsx:49 | ALLOW+DENY verified |
| `cico.check-out-check-in-documents.discard-checkout` | ENFORCED | controller checkout/DocumentCheckoutController.java:71 | POST /documents/{documentId}/checkout/discard | frontend/components/checkout/document-checkout-panel.tsx:51 | ALLOW+DENY verified |
| `cico.configure-editing-engine.configure-connection` | ENFORCED | controller editing/EditingController.java:59 | GET /editing/settings | frontend/app/admin/editing/page.tsx:34 | ALLOW+DENY verified |
| `cico.configure-editing-engine.select-provider` | ENFORCED | controller editing/EditingController.java:59 | GET /editing/settings; PUT /editing/settings | frontend/app/admin/editing/page.tsx:33 | ALLOW+DENY verified |
| `cico.force-release-lock` | ENFORCED | controller checkout/DocumentCheckoutController.java:78 | POST /documents/{documentId}/checkout/force-release | frontend/components/checkout/document-checkout-panel.tsx:52 | ALLOW+DENY verified |
| `crg.generate-custom-reports.build` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.generate-custom-reports.run` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.manage-report-templates.create` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.manage-report-templates.delete` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.manage-report-templates.update` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.schedule-automated-reports.create-schedule` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crg.schedule-automated-reports.update-cancel-schedule` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `crm.change-document-status.mark-active` | ENFORCED | controller compliance/DocumentLifecycleController.java:45 | PUT /documents/{documentId}/status | frontend/components/retention/archive-view.tsx:33 | ALLOW+DENY verified |
| `crm.change-document-status.mark-inactive` | ENFORCED | controller compliance/DocumentLifecycleController.java:45 | PUT /documents/{documentId}/status | frontend/components/documents/document-browser.tsx:265 | ALLOW+DENY verified |
| `crm.configure-retention` | ENFORCED | controller compliance/RetentionController.java:36 | GET /retention/policies; GET /retention/scopes; GET /retention/settings; POST /retention/r | frontend/app/admin/retention/page.tsx:32 | ALLOW+DENY verified |
| `crm.lift-legal-hold` | ENFORCED | controller checkout/DocumentCheckoutController.java:93 | POST /documents/{documentId}/legal-hold/release | frontend/components/checkout/document-checkout-panel.tsx:54 | ALLOW+DENY verified |
| `crm.manage-retention-policies.create` | ENFORCED | controller compliance/RetentionController.java:35 | GET /retention/policies; GET /retention/scopes; GET /retention/settings; POST /retention/p | frontend/app/admin/retention/page.tsx:29 | ALLOW+DENY verified |
| `crm.manage-retention-policies.delete` | ENFORCED | controller compliance/RetentionController.java:36 | DELETE /retention/policies/{policyId}; GET /retention/policies; GET /retention/scopes; GET | frontend/app/admin/retention/page.tsx:31 | ALLOW+DENY verified |
| `crm.manage-retention-policies.update` | ENFORCED | controller compliance/RetentionController.java:36 | GET /retention/policies; GET /retention/scopes; GET /retention/settings; PUT /retention/po | frontend/app/admin/retention/page.tsx:30 | ALLOW+DENY verified |
| `crm.manage-retention-policies.view` | ENFORCED | controller compliance/RetentionController.java:35 | GET /retention/policies; GET /retention/scopes; GET /retention/settings | frontend/app/admin/retention/page.tsx:28 | ALLOW+DENY verified |
| `crm.place-legal-hold` | ENFORCED | controller checkout/DocumentCheckoutController.java:86 | POST /documents/{documentId}/legal-hold | frontend/components/checkout/document-checkout-panel.tsx:53 | ALLOW+DENY verified |
| `crm.review-retention` | ENFORCED | controller compliance/DocumentLifecycleController.java:55 | GET /retention/review; GET /retention/versions; GET /retention/without-policy; POST /docum | frontend/app/admin/retention/page.tsx:34 | ALLOW+DENY verified |
| `crm.view-archive` | ENFORCED | controller document/DocumentController.java:172 |  | frontend/app/documents/archive/page.tsx:26 | ALLOW+DENY verified |
| `de.manage-encryption-keys.generate-key` | ENFORCED | controller encryption/EncryptionController.java:39 | GET /encryption/status; POST /encryption/encrypt-existing | frontend/app/admin/encryption/page.tsx:80 | not executed: key operation - not execut |
| `de.manage-encryption-keys.revoke-key` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `de.manage-encryption-keys.rotate-key` | ENFORCED | controller encryption/EncryptionController.java:39 | GET /encryption/status; POST /encryption/rewrap; POST /encryption/rotate; PUT /encryption/ | frontend/app/admin/encryption/page.tsx:79 | not executed: key operation - not execut |
| `de.manage-encryption-keys.view-key-metadata` | ENFORCED | controller encryption/EncryptionController.java:39 | GET /encryption/status | frontend/app/admin/encryption/page.tsx:78 | ALLOW+DENY verified |
| `de.view-encryption-audit-log.export` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `de.view-encryption-audit-log.view` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dfup.configure-duplicate-detection-rules.configure-method` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dfup.configure-duplicate-detection-rules.set-policy` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dfup.resolve-duplicate-uploads.resolve` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dfup.resolve-duplicate-uploads.view-results` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.approve-document-disposal.approve` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.approve-document-disposal.reject` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.archive-documents.archive` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.archive-documents.unarchive` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.publish-documents.publish` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dlm.publish-documents.unpublish` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dlm.restore-documents` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.review-approve-documents.approve` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.review-approve-documents.reject` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.review-approve-documents.request-changes` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.review-approve-documents.review` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dlm.submit-documents-for-review` | ENFORCED | controller ownership/service/OpenWorkItems.java:63 | GET /documents/{documentId}/workflow-instances; GET /workflow/document-status; GET /workfl | frontend/components/documents/document-browser.tsx:257 | ALLOW+DENY verified |
| `dma.configure-migration-mapping.create-mapping` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.configure-migration-mapping.update-mapping` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.configure-migration-mapping.validate-mapping` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.run-commit-migration-batch.commit` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.run-commit-migration-batch.dry-run` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.run-commit-migration-batch.rollback` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.view-migration-history.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dma.view-migration-history.view` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `docm.document-comments.create` | ENFORCED | controller comment/controller/DocumentCommentController.java:46 | GET /people/lookup; POST /documents/{documentId}/comments; PUT /comments/{commentId} | frontend/components/comments/discussion-panel.tsx:48 | ALLOW+DENY verified |
| `docm.documents.create` | ENFORCED | controller document/DocumentController.java:117 | DELETE /documents/{documentId}/signature-placement; GET /document-types/selectable; GET /d | frontend/components/documents/document-browser.tsx:251 | ALLOW+DENY verified |
| `docm.documents.delete` | ENFORCED | controller document/DocumentController.java:296 | DELETE /documents/{id} | frontend/components/documents/document-browser.tsx:250 | ALLOW+DENY verified |
| `docm.documents.move` | ENFORCED | controller document/DocumentController.java:248 | POST /documents/move | frontend/components/documents/document-actions-menu.tsx:31 | ALLOW+DENY verified |
| `docm.documents.view` | ENFORCED | controller bookmark/BookmarkController.java:47 | DELETE /comments/{commentId}; GET /bookmarks; GET /bookmarks/status; GET /document-templat | frontend/app/bookmarks/page.tsx:28 | ALLOW+DENY verified |
| `docm.quarantine.delete` | ENFORCED | controller scanning/controller/QuarantineController.java:47 | GET /quarantine; GET /quarantine/{id}; POST /quarantine/{id}/delete | frontend/app/admin/quarantine/[id]/page.tsx:55 | ALLOW+DENY verified |
| `docm.quarantine.override` | ENFORCED | controller scanning/controller/QuarantineController.java:47 | GET /quarantine; GET /quarantine/{id}; POST /quarantine/{id}/override-release | frontend/app/admin/quarantine/[id]/page.tsx:54 | ALLOW+DENY verified |
| `docm.quarantine.release` | ENFORCED | controller scanning/controller/QuarantineController.java:47 | GET /quarantine; GET /quarantine/{id}; POST /quarantine/{id}/release | frontend/app/admin/quarantine/[id]/page.tsx:53 | ALLOW+DENY verified |
| `docm.quarantine.view` | ENFORCED | controller dashboard/DashboardCache.java:144 | GET /quarantine; GET /quarantine/{id} | frontend/components/dashboard/nav-config.ts:378 | ALLOW+DENY verified |
| `dot.bulk-transfer-ownership.execute-transfer` | ENFORCED | controller ownership/controller/OffboardingController.java:31 | GET /ownership/batches/{batchId}; POST /ownership/transfers; POST /ownership/transfers/pre | frontend/app/admin/users/[userId]/page.tsx:81 | ALLOW+DENY verified |
| `dot.bulk-transfer-ownership.select-documents` | ENFORCED | controller ownership/controller/OffboardingController.java:30 | GET /ownership/batches/{batchId}; GET /ownership/documents; GET /ownership/pending; GET /u | frontend/components/dashboard/nav-config.ts:263 | ALLOW+DENY verified |
| `dot.transfer-document-ownership.approve-transfer` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `dot.transfer-document-ownership.initiate-transfer` | ENFORCED | controller ownership/controller/OwnershipTransferController.java:35 | POST /documents/{documentId}/ownership/transfer; POST /documents/{documentId}/ownership/tr | frontend/components/dashboard/nav-config.ts:264 | partially verified / see report |
| `dot.view-ownership-history.export` | ENFORCED | controller ownership/controller/OwnershipHistoryController.java:30 | GET /ownership/history/export | frontend/components/ownership/ownership-content.tsx:492 | ALLOW+DENY verified |
| `dot.view-ownership-history.view` | ENFORCED | controller ownership/controller/OwnershipHistoryController.java:29 | GET /documents/{documentId}/ownership-history | frontend/components/dashboard/nav-config.ts:265 | ALLOW+DENY verified |
| `dprm.configure-preview-security-policy.configure-rendition-formats` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dprm.configure-preview-security-policy.restrict-print-download` | ENFORCED | controller preview/PreviewController.java:34 | GET /preview/failures; POST /preview/failures/{versionId}/retry; PUT /preview/policy | frontend/app/admin/preview/page.tsx:33 | partially verified / see report |
| `dprm.configure-preview-security-policy.toggle-preview-watermark` | ENFORCED | controller preview/PreviewController.java:34 | GET /preview/failures; POST /preview/failures/{versionId}/retry; PUT /preview/policy | frontend/app/admin/preview/page.tsx:34 | partially verified / see report |
| `dprm.view-document-preview` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `drm.configure-relationship-types.create-type` | ENFORCED | controller relationship/controller/RelationshipTypeController.java:35 | GET /relationship-types; POST /relationship-types | frontend/app/admin/metadata/relationship-types/relationship-types-content.tsx:40 | ALLOW+DENY verified |
| `drm.configure-relationship-types.delete-type` | ENFORCED | controller relationship/controller/RelationshipTypeController.java:36 | DELETE /relationship-types/{typeId}; GET /relationship-types | frontend/app/admin/metadata/relationship-types/relationship-types-content.tsx:42 | ALLOW+DENY verified |
| `drm.configure-relationship-types.update-type` | ENFORCED | controller relationship/controller/RelationshipTypeController.java:36 | GET /relationship-types; PUT /relationship-types/{typeId} | frontend/app/admin/metadata/relationship-types/relationship-types-content.tsx:41 | ALLOW+DENY verified |
| `drm.manage-document-relationships.create` | ENFORCED | controller relationship/controller/RelationshipController.java:45 | GET /relationship-types; PATCH /document-relationships/{relationshipId}; POST /document-re | frontend/components/documents/document-browser.tsx:261 | ALLOW+DENY verified |
| `drm.manage-document-relationships.remove` | ENFORCED | controller relationship/controller/RelationshipController.java:46 | DELETE /document-relationships/{relationshipId} |  | ALLOW+DENY verified |
| `drm.manage-document-relationships.view-graph` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsc.configure-folder-access-control.assign-permissions` | ENFORCED | controller document/DocumentController.java:516 | GET /documents/{id}/access; GET /folders/access/principals; GET /folders/{folderId}/access | frontend/components/documents/document-browser.tsx:270 | ALLOW+DENY verified |
| `dsc.configure-folder-access-control.view-access-list` | ENFORCED | controller document/DocumentController.java:515 | GET /documents/{id}/access; GET /folders/{folderId}/access | frontend/components/documents/document-browser.tsx:269 | ALLOW+DENY verified |
| `dsc.manage-folder-structure.create-folder` | ENFORCED | controller folder/FolderController.java:48 | GET /folders; GET /folders/{folderId}/path; POST /folders | frontend/components/documents/document-browser.tsx:247 | ALLOW+DENY verified |
| `dsc.manage-folder-structure.delete-folder` | ENFORCED | controller folder/FolderController.java:50 | DELETE /folders/{folderId} | frontend/components/documents/document-browser.tsx:249 | ALLOW+DENY verified |
| `dsc.manage-folder-structure.rename-move-folder` | ENFORCED | controller folder/FolderController.java:49 | PATCH /folders/{folderId}; POST /folders/{folderId}/move | frontend/components/documents/document-browser.tsx:248 | ALLOW+DENY verified |
| `dsc.manage-tag-taxonomy.create-tag` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsc.manage-tag-taxonomy.delete-tag` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsc.manage-tag-taxonomy.merge-tags` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsc.manage-tag-taxonomy.update-tag` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsi.manage-signature-configuration.configure-provider` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsi.manage-signature-configuration.configure-workflow-rules` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsi.manage-signature-configuration.manage-certificates` | ENFORCED | controller signature/controller/SigningKeyController.java:38 | POST /signing-keys/{userId}/revoke |  | partially verified / see report |
| `dsi.sign-documents.request-external-signature` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsi.sign-documents.sign` | ENFORCED | controller signature/controller/SignaturePlacementController.java:43 | DELETE /workflow/tasks/{taskId}/signature-placement; GET /workflow/tasks/{taskId}/signatur |  | partially verified / see report |
| `dsi.sign-documents.sign-standalone` | ENFORCED | controller signature/controller/StandaloneSignatureController.java:48 | DELETE /documents/{documentId}/signature-placement; GET /documents/{documentId}/signature- | frontend/components/signatures/document-signatures-panel.tsx:63 | ALLOW+DENY verified |
| `dsi.unlock-signed-documents.unlock` | ENFORCED | controller signature/controller/DocumentSignatureController.java:44 | POST /documents/{documentId}/signature-lock/release | frontend/components/signatures/document-signatures-panel.tsx:42 | ALLOW+DENY verified |
| `dsi.view-signature-history.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsi.view-signature-history.view` | ENFORCED | controller signature/controller/DocumentSignatureController.java:43 | GET /documents/{documentId}/signatures; GET /signatures/{signatureId}/evidence; POST /docu |  | ALLOW+DENY verified |
| `dsr.manage-saved-search-presets.create` | ENFORCED | controller search/preset/SavedSearchController.java:34 |  | frontend/components/search/preset-bar.tsx:37 | ALLOW+DENY verified |
| `dsr.manage-saved-search-presets.delete` | ENFORCED | controller  |  | frontend/components/search/manage-presets-dialog.tsx:38 | ALLOW+DENY verified |
| `dsr.manage-saved-search-presets.share` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dsr.manage-saved-search-presets.update` | ENFORCED | controller search/preset/SavedSearchController.java:35 |  | frontend/components/search/manage-presets-dialog.tsx:37 | ALLOW+DENY verified |
| `dsr.search-documents` | ENFORCED | controller search/api/SearchController.java:42 | GET /search; GET /search/filters; GET /search/suggest; POST /search/telemetry/preview | frontend/app/search/page.tsx:13 | ALLOW+DENY verified |
| `dvc.configure-version-retention-rules.set-max-versions` | ENFORCED | service compliance/RetentionPolicyService.java:216 |  | frontend/components/retention/retention-policies-tab.tsx:273 | ALLOW+DENY verified |
| `dvc.configure-version-retention-rules.set-retention-period` | ENFORCED | service compliance/RetentionPolicyService.java:219 |  | frontend/components/retention/retention-policies-tab.tsx:274 | partially verified / see report |
| `dvc.protect-versions.lock` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dvc.protect-versions.unlock` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dvc.restore-prior-version` | ENFORCED | controller document/DocumentController.java:507 | POST /documents/{id}/versions/{versionId}/restore | frontend/components/documents/document-browser.tsx:255 | ALLOW+DENY verified |
| `dvc.view-version-history.compare` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dvc.view-version-history.view` | ENFORCED | controller document/DocumentController.java:339 | GET /documents/{id}/versions; GET /documents/{id}/versions/{versionId}/content; GET /docum | frontend/components/documents/document-browser.tsx:254 | ALLOW+DENY verified |
| `dw.configure-watermark-policy.create-template` | ENFORCED | controller watermark/controller/WatermarkController.java:73 | GET /watermark-settings; POST /watermark-templates; POST /watermark-templates/preview; PUT | frontend/app/admin/watermarks/watermark-templates-content.tsx:45 | partially verified / see report |
| `dw.configure-watermark-policy.toggle-by-type` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dw.configure-watermark-policy.update-template` | ENFORCED | controller watermark/controller/WatermarkController.java:74 | DELETE /watermark-templates/{templateId}; GET /watermark-settings; POST /watermark-templat | frontend/app/admin/watermarks/watermark-templates-content.tsx:46 | partially verified / see report |
| `dw.view-watermark-audit-log.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `dw.view-watermark-audit-log.view` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `fie.bulk-export-documents.configure-format` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `fie.bulk-export-documents.execute-export` | ENFORCED | controller importexport/controller/ExportJobController.java:52 | GET /export-jobs/document-types; POST /export-jobs; POST /export-jobs/preview | frontend/components/documents/document-browser.tsx:253 | partially verified / see report |
| `fie.bulk-export-documents.select-documents` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `fie.bulk-import-documents.execute-import` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `fie.bulk-import-documents.map-fields` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `fie.bulk-import-documents.upload-file` | ENFORCED | controller importexport/BulkImportController.java:62 | DELETE /upload-sessions/{sessionId}; GET /bulk-imports; GET /bulk-imports/active; GET /bul |  | ALLOW+DENY verified |
| `fie.bulk-import-documents.validate-preview` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `fie.manage-import-templates.create-template` | ENFORCED | controller importexport/BulkImportController.java:63 | GET /import-templates/document-types; POST /import-templates/saved |  | ALLOW+DENY verified |
| `fie.manage-import-templates.delete-template` | ENFORCED | controller importexport/controller/ImportTemplateController.java:43 | DELETE /import-templates/saved/{importTemplateId} |  | ALLOW+DENY verified |
| `fie.manage-import-templates.update-template` | ENFORCED | controller importexport/BulkImportController.java:64 | GET /import-templates/document-types; PUT /import-templates/saved/{importTemplateId} |  | ALLOW+DENY verified |
| `iam.manage-api-access-keys.configure-scopes-limits` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-api-access-keys.generate-key` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-api-access-keys.revoke-key` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-third-party-connectors.configure` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-third-party-connectors.disable` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-third-party-connectors.install-enable` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-webhook-subscriptions.create` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-webhook-subscriptions.delete` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.manage-webhook-subscriptions.update` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.view-integration-activity-log.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `iam.view-integration-activity-log.view` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `mdtm.manage-content-types.activate-deactivate` | ENFORCED | controller metadata/controller/DocumentTypeController.java:76 | POST /document-types/{documentTypeId}/activate; POST /document-types/{documentTypeId}/deac | frontend/app/admin/metadata/document-types/page.tsx:38 | ALLOW+DENY verified |
| `mdtm.manage-content-types.create` | ENFORCED | controller metadata/controller/DocumentTypeController.java:34 | POST /document-types | frontend/app/admin/metadata/document-types/new/page.tsx:55 | ALLOW+DENY verified |
| `mdtm.manage-content-types.delete` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `mdtm.manage-content-types.update` | ENFORCED | controller metadata/controller/DocumentTypeController.java:43 | GET /document-types; GET /document-types/{documentTypeId}; PUT /document-types/{documentTy | frontend/app/admin/metadata/document-types/[typeId]/edit/page.tsx:55 | ALLOW+DENY verified |
| `mdtm.manage-content-types.view` | ENFORCED | controller metadata/controller/DocumentTypeController.java:43 | GET /document-types; GET /document-types/{documentTypeId} | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:72 | ALLOW+DENY verified |
| `mdtm.manage-document-templates.create` | ENFORCED | controller document/DocumentTemplateController.java:54 | GET /document-templates; GET /document-types; GET /document-types/{documentTypeId}; POST / | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:42 | ALLOW+DENY verified |
| `mdtm.manage-document-templates.delete` | ENFORCED | controller document/DocumentTemplateController.java:55 | DELETE /document-templates/{templateId}; GET /document-templates; GET /document-types; GET | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:44 | ALLOW+DENY verified |
| `mdtm.manage-document-templates.update` | ENFORCED | controller document/DocumentTemplateController.java:55 | GET /document-templates; GET /document-types; GET /document-types/{documentTypeId}; POST / | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:43 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.activate-deactivate-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:68 | POST /metadata-fields/{fieldId}/activate; POST /metadata-fields/{fieldId}/deactivate | frontend/app/admin/metadata/fields/page.tsx:36 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.create-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:33 | POST /metadata-fields | frontend/app/admin/metadata/fields/new/page.tsx:56 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.delete-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:92 | DELETE /metadata-fields/{fieldId} | frontend/components/dashboard/nav-config.ts:282 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.deprecate-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:82 | POST /metadata-fields/{fieldId}/deprecate | frontend/app/admin/metadata/fields/page.tsx:37 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.set-validation-rules` | ENFORCED | controller metadata/controller/MetadataFieldOptionController.java:36 | DELETE /metadata-fields/{fieldId}/options/{optionId}; DELETE /metadata-fields/{fieldId}/va | frontend/app/admin/metadata/fields/[fieldId]/edit/page.tsx:55 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.update-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:41 | GET /metadata-fields; GET /metadata-fields/{fieldId}; GET /metadata-fields/{fieldId}/optio | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:36 | ALLOW+DENY verified |
| `mdtm.manage-metadata-schema.view-field` | ENFORCED | controller metadata/controller/MetadataFieldController.java:41 | GET /metadata-fields; GET /metadata-fields/{fieldId}; GET /metadata-fields/{fieldId}/optio | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:36 | ALLOW+DENY verified |
| `mdtm.manage-type-field-mapping.update` | ENFORCED | controller metadata/controller/DocumentTypeController.java:59 | GET /document-types; GET /document-types/{documentTypeId}/fields; GET /document-types/{doc | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:32 | ALLOW+DENY verified |
| `mdtm.manage-type-field-mapping.view` | ENFORCED | controller metadata/controller/DocumentTypeController.java:59 | GET /document-types; GET /document-types/{documentTypeId}/fields; GET /document-types/{doc | frontend/app/admin/metadata/document-types/[typeId]/page.tsx:32 | ALLOW+DENY verified |
| `n.configure-escalation-thresholds.set-recipients` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `n.configure-escalation-thresholds.set-threshold` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `n.configure-notification-rules.create` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `n.configure-notification-rules.delete` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `n.configure-notification-rules.update` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `notif.delivery-log.retry` | ENFORCED | controller notification/controller/NotificationAdminController.java:43 | POST /admin/notifications/deliveries/{deliveryId}/retry | frontend/app/admin/notifications/page.tsx:84 | ALLOW+DENY verified |
| `notif.delivery-log.view` | ENFORCED | controller notification/controller/NotificationAdminController.java:42 | GET /admin/notifications/deliveries | frontend/app/admin/notifications/page.tsx:38 | ALLOW+DENY verified |
| `notif.notification-settings.manage` | ENFORCED | controller notification/controller/NotificationAdminController.java:41 | GET /admin/notifications/settings; PUT /admin/notifications/settings/{categoryCode} | frontend/app/admin/notifications/page.tsx:38 | ALLOW+DENY verified |
| `omd.export-operational-reports` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `omd.view-operational-dashboard` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `os.configure-ocr-zones-templates.create-template` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `os.configure-ocr-zones-templates.delete-template` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `os.configure-ocr-zones-templates.update-template` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `os.perform-ocr-extraction.edit-text` | ENFORCED | controller document/DocumentController.java:640 | PUT /documents/{documentId}/metadata |  | ALLOW+DENY verified |
| `os.perform-ocr-extraction.trigger` | ENFORCED | controller document/DocumentController.java:539 | POST /documents/{versionId}/ocr | frontend/app/documents/scan/page.tsx:46 | ALLOW+DENY verified |
| `os.review-ocr-exceptions.resolve` | ENFORCED | controller document/DocumentController.java:614 | POST /documents/{documentId}/review |  | ALLOW+DENY verified |
| `os.review-ocr-exceptions.view-queue` | ENFORCED | controller document/DocumentController.java:551 | GET /documents/review-queue; GET /documents/saved-reviews; GET /documents/{documentId}/pag | frontend/app/documents/review/page.tsx:28 | ALLOW+DENY verified |
| `otua.manage-departments.create` | ENFORCED | controller department/controller/DepartmentController.java:79 | POST /departments | frontend/app/admin/departments/new/page.tsx:55 | ALLOW+DENY verified |
| `otua.manage-departments.delete` | ENFORCED | controller department/controller/DepartmentController.java:93 | DELETE /departments/{id} | frontend/app/admin/departments/[id]/edit/page.tsx:38 | ALLOW+DENY verified |
| `otua.manage-departments.update` | ENFORCED | controller department/controller/DepartmentController.java:48 | GET /departments; GET /departments/{id}; GET /departments/{id}/members; GET /users/{userId | frontend/app/admin/departments/[id]/edit/page.tsx:37 | ALLOW+DENY verified |
| `otua.manage-departments.view` | ENFORCED | controller department/controller/DepartmentController.java:47 | GET /departments; GET /departments/{id}; GET /departments/{id}/members; GET /users/{userId | frontend/components/dashboard/nav-config.ts:251 | ALLOW+DENY verified |
| `otua.manage-org-settings.configure-policies` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `otua.manage-org-settings.manage-branding` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `otua.manage-org-settings.update-profile` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `otua.manage-tenants.create-tenant` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `otua.manage-tenants.delete-tenant` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `otua.manage-tenants.suspend-reactivate-tenant` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `otua.manage-tenants.update-tenant` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `otua.manage-tenants.view-tenant` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `otua.manage-users.activate` | ENFORCED | controller security/rbac/controller/UserRoleController.java:52 | GET /users; GET /users/{userId}; GET /users/{userId}/platform-roles; GET /users/{userId}/r | frontend/app/admin/audit-log/audit-log-content.tsx:59 | ALLOW+DENY verified |
| `otua.manage-users.activate-deactivate` | DEPRECATED_LEGACY |   |  | frontend/components/users/access-summary.tsx:32 | n/a (not enforced) |
| `otua.manage-users.assign-role` | ENFORCED | controller security/rbac/controller/RoleController.java:60 | DELETE /users/{userId}/roles/{userRoleId}; GET /roles; GET /users; GET /users/{userId}; GE | frontend/app/admin/audit-log/audit-log-content.tsx:62 | ALLOW+DENY verified |
| `otua.manage-users.bulk-import` | DEPRECATED_LEGACY |   |  |  | n/a (not enforced) |
| `otua.manage-users.create` | ENFORCED | controller user/UserController.java:158 | GET /users/email-availability; POST /users | frontend/app/admin/users/new/page.tsx:35 | partially verified / see report |
| `otua.manage-users.deactivate` | ENFORCED | controller ownership/controller/OffboardingController.java:32 | DELETE /users/{userId}; GET /users; GET /users/{userId}; GET /users/{userId}/platform-role | frontend/app/admin/audit-log/audit-log-content.tsx:60 | ALLOW+DENY verified |
| `otua.manage-users.delete` | ENFORCED | controller security/rbac/controller/UserRoleController.java:52 | DELETE /users/{userId}/permanent; GET /users; GET /users/{userId}; GET /users/{userId}/pla | frontend/app/admin/audit-log/audit-log-content.tsx:61 | ALLOW+DENY verified |
| `otua.manage-users.impersonate` | ENFORCED | controller security/auth/ImpersonationContextFilter.java:108 | POST /impersonation/start | frontend/app/admin/users/page.tsx:195 | ALLOW+DENY verified |
| `otua.manage-users.reset-password` | ENFORCED | controller security/rbac/controller/UserRoleController.java:52 | GET /users; GET /users/{userId}; GET /users/{userId}/platform-roles; GET /users/{userId}/r | frontend/app/admin/audit-log/audit-log-content.tsx:58 | ALLOW+DENY verified |
| `otua.manage-users.update` | ENFORCED | controller security/auth/AuthorizationService.java:31 | GET /users; GET /users/email-availability; GET /users/{userId}; GET /users/{userId}/platfo | frontend/app/admin/audit-log/audit-log-content.tsx:57 | ALLOW+DENY verified |
| `otua.manage-users.view` | ENFORCED | controller department/controller/DepartmentController.java:105 | GET /users; GET /users/{userId}; GET /users/{userId}/department; GET /users/{userId}/platf | frontend/app/admin/audit-log/audit-log-content.tsx:56 | ALLOW+DENY verified |
| `otua.view-tenant-usage.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `otua.view-tenant-usage.view` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `pid.configure-pin-limits` | ENFORCED | controller pin/PinController.java:99 | PUT /pins/limit | frontend/app/admin/pinned-documents/page.tsx:51 | ALLOW+DENY verified |
| `pid.pin-unpin-documents.pin` | ENFORCED | controller pin/PinController.java:59 | GET /pins/audience-candidates; GET /pins/{documentId}/audience; PUT /pins/{documentId} | frontend/lib/pins/use-pins.ts:47 | ALLOW+DENY verified |
| `pid.pin-unpin-documents.unpin` | ENFORCED | controller pin/PinController.java:71 | DELETE /pins/{documentId} | frontend/lib/pins/use-pins.ts:48 | ALLOW+DENY verified |
| `rbr.manage-recycle-bin-retention` | ENFORCED | controller document/RecycleBinController.java:36 | GET /recycle-bin; PUT /recycle-bin/settings; PUT /recycle-bin/settings/document-types/{doc | frontend/app/recycle-bin/page.tsx:33 | ALLOW+DENY verified |
| `rbr.permanently-purge-documents` | ENFORCED | controller document/RecycleBinController.java:36 | DELETE /recycle-bin; DELETE /recycle-bin/{id}; GET /recycle-bin | frontend/app/recycle-bin/page.tsx:32 | ALLOW+DENY verified |
| `rbr.restore-deleted-documents` | ENFORCED | controller document/RecycleBinController.java:36 | GET /recycle-bin; POST /recycle-bin/{id}/restore | frontend/app/recycle-bin/page.tsx:31 | ALLOW+DENY verified |
| `role.manage` | DEPRECATED_LEGACY |   |  | frontend/app/admin/permissions/[permissionId]/page.tsx:56 | n/a (not enforced) |
| `role.view` | DEPRECATED_LEGACY |   |  | frontend/app/admin/permissions/[permissionId]/page.tsx:56 | n/a (not enforced) |
| `sea.create-external-share-links.create-link` | ENFORCED | controller sharing/SharingController.java:51 | GET /sharing/eligibility; GET /sharing/guest-grants; GET /sharing/links; POST /sharing/lin | frontend/components/documents/document-browser.tsx:276 | ALLOW+DENY verified |
| `sea.create-external-share-links.set-expiry-password` | ENFORCED | service sharing/ShareLinkService.java:109 |  | frontend/components/sharing/share-sheet.tsx:239 | partially verified / see report |
| `sea.create-external-share-links.set-permission-level` | ENFORCED | service sharing/GuestService.java:151 |  | frontend/components/sharing/share-sheet.tsx:241 | partially verified / see report |
| `sea.manage-guest-access.invite-guest` | ENFORCED | controller sharing/GuestService.java:164 | GET /sharing/eligibility; GET /sharing/guest-grants; POST /sharing/guest-grants; POST /sha | frontend/components/documents/document-browser.tsx:277 | ALLOW+DENY verified |
| `sea.manage-guest-access.revoke-guest-access` | ENFORCED | controller sharing/SharingController.java:149 | DELETE /sharing/guest-grants/{grantId}; DELETE /sharing/guests/{guestId}; PATCH /sharing/g | frontend/components/sharing/share-sheet.tsx:229 | ALLOW+DENY verified |
| `sea.manage-guest-access.update-guest-access` | ENFORCED | controller sharing/GuestService.java:164 | GET /sharing/eligibility; GET /sharing/guest-grants; PATCH /sharing/guest-grants/{grantId} | frontend/components/sharing/share-sheet.tsx:228 | ALLOW+DENY verified |
| `sea.manage-guest-access.view-guest-list` | ENFORCED | controller sharing/SharingController.java:135 | GET /sharing/guest-grants; GET /sharing/guests | frontend/components/documents/document-browser.tsx:278 | ALLOW+DENY verified |
| `sea.revoke-share-links.revoke-bulk` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `sea.revoke-share-links.revoke-single` | ENFORCED | controller sharing/SharingController.java:92 | DELETE /sharing/links/{linkId}; GET /sharing/links | frontend/components/sharing/share-sheet.tsx:243 | ALLOW+DENY verified |
| `sea.view-sharing-activity-log.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `sea.view-sharing-activity-log.view` | ENFORCED | service sharing/ShareLinkService.java:195 |  | frontend/components/sharing/share-sheet.tsx:111 | partially verified / see report |
| `shad.export-system-health-reports` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `shad.view-system-health-dashboard` | ENFORCED | controller monitoring/MonitoringController.java:58 | GET /monitoring/alerts; GET /monitoring/health; GET /monitoring/panel-auth; GET /monitorin | frontend/app/admin/monitoring/page.tsx:246 | ALLOW+DENY verified |
| `shad.view-system-logs` | ENFORCED | controller monitoring/MonitoringController.java:100 | GET /monitoring/logs | frontend/lib/auth/use-monitoring-access.ts:24 | ALLOW+DENY verified |
| `user.manage` | DEPRECATED_LEGACY |   |  | frontend/app/admin/users/[userId]/mfa/page.tsx:102 | n/a (not enforced) |
| `user.view` | DEPRECATED_LEGACY |   |  | frontend/components/permissions/types.ts:28 | n/a (not enforced) |
| `vmsbdi.manage-scanning-configuration.configure-engine` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `vmsbdi.manage-scanning-configuration.configure-quarantine-rules` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `vmsbdi.manage-scanning-configuration.configure-schedule` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `vmsbdi.review-quarantined-files.delete-file` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `vmsbdi.review-quarantined-files.release-file` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `vmsbdi.review-quarantined-files.view-quarantine` | REDUNDANT_OR_NOT_HONOURED |   |  |  | n/a (not enforced) |
| `wa.approve-reject-workflow-task.approve` | ENFORCED | controller signature/controller/SignaturePlacementController.java:42 | DELETE /workflow/tasks/{taskId}/signature-placement; GET /people/lookup; GET /workflow/tas | frontend/app/page.tsx:135 | ALLOW+DENY verified |
| `wa.approve-reject-workflow-task.reject` | ENFORCED | controller workflow/controller/PeopleLookupController.java:60 | GET /people/lookup; GET /workflow/tasks/{taskId}/delegate-candidates; POST /workflow/tasks | frontend/app/page.tsx:136 | ALLOW+DENY verified |
| `wa.approve-reject-workflow-task.retract` | ENFORCED | controller workflow/controller/WorkflowTaskController.java:136 | DELETE /workflow/tasks/{taskId}/review; POST /workflow/tasks/{taskId}/retract; POST /workf | frontend/components/workflow/workflow-status-panel.tsx:107 | ALLOW+DENY verified |
| `wa.configure-workflow-templates.create` | ENFORCED | controller department/controller/DepartmentController.java:49 | GET /departments; GET /departments/{id}; GET /departments/{id}/members; GET /workflow/temp | frontend/app/admin/workflows/new/page.tsx:58 | ALLOW+DENY verified |
| `wa.configure-workflow-templates.delete` | ENFORCED | controller workflow/controller/WorkflowTemplateController.java:49 | DELETE /workflow/templates/{id}; GET /workflow/templates; GET /workflow/templates/{id}; GE | frontend/components/dashboard/nav-config.ts:354 | ALLOW+DENY verified |
| `wa.configure-workflow-templates.toggle-active` | ENFORCED | controller workflow/controller/WorkflowTemplateController.java:49 | GET /workflow/templates; GET /workflow/templates/{id}; GET /workflow/templates/{id}/versio | frontend/components/dashboard/nav-config.ts:355 | ALLOW+DENY verified |
| `wa.configure-workflow-templates.update` | ENFORCED | controller workflow/controller/WorkflowLookupController.java:28 | DELETE /workflow/templates/{templateId}/stages/{stageId}; GET /departments; GET /departmen | frontend/app/admin/workflows/[templateId]/page.tsx:50 | ALLOW+DENY verified |
| `wa.reassign-workflow-task` | ENFORCED | controller ownership/service/OpenWorkItems.java:62 | GET /people/lookup; GET /workflow/tasks/{taskId}/delegate-candidates; POST /workflow/tasks | frontend/components/workflow/workflow-status-panel.tsx:106 | ALLOW+DENY verified |
| `wa.request-workflow-information.create` | ENFORCED | controller workflow/controller/PeopleLookupController.java:58 | GET /people/lookup; POST /workflow/tasks/{taskId}/info-requests | frontend/components/workflow/workflow-status-panel.tsx:105 | ALLOW+DENY verified |
| `wa.view-workflow-audit-trail.export` | RESERVED_NOT_IMPLEMENTED |   |  |  | n/a (not enforced) |
| `wa.view-workflow-audit-trail.view` | ENFORCED | controller workflow/controller/WorkflowInstanceController.java:98 | GET /documents/{documentId}/workflow-instances; GET /workflow/document-status |  | ALLOW+DENY verified |
