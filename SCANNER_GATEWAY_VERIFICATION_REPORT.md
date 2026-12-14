# DMS Scanner Gateway - native installer verification report

Last updated: 2026-12-11 (second pass, after WiX was authorised). Everything here is **uncommitted** in the working tree
for review. Nothing was committed, pushed, tagged or published, and no GitHub workflow was triggered.

**Bottom line.** The **Windows x64 `.msi` has now been built, installed, upgraded, uninstalled and reinstalled for real** on
one Windows 11 PC, and it works (details in section 4). The `.deb`, `.rpm` and the two macOS `.pkg` installers have **not**
been built or run anywhere, so **only Windows 11 x64 can be called verified, and only on one machine**. Nothing is
code-signed, so even the Windows installer is not release-ready. Section 10 gives the assessment.

Legend: **PASS** = performed and passed here. **NOT DONE** = not performed. **BLOCKED** = cannot be done in this environment.
**SIMULATED** = against a fake DMS and fake scanner, not real hardware.

---

## 1. Implementation summary

**Native installers only.** Customers are offered `.msi` (Windows), `.deb` (Ubuntu/Debian), `.rpm` (Rocky/RHEL/Fedora) and
`.pkg` (macOS Intel, macOS Apple silicon). No zip, tar.gz, jar, cmd or bare exe is offered, anywhere.

| Area | What changed |
|---|---|
| Download validation (`GatewayArtifactService`) | Only four kinds accepted. The file extension must equal the kind, the kind must match the system (msi=Windows, deb/rpm=Linux, pkg=macOS) and the CPU must be allowed (x64 for msi/deb/rpm; x64 or arm64 for pkg). Real SHA-256 must equal the manifest. A zip/tar.gz/jar/cmd/exe with a *valid* checksum is still refused. **The bundled-jar fallback is gone**: nothing verified means an empty list and no button. |
| Legacy removal | Removed `POST /gateways/setup-package` (the `Install-DMS-Gateway.cmd` generator), `GET /gateway-info`, `GET /api/v1/scan-gateway/program` (served the jar to anything holding a key), the `GatewayPackageService` CMD generator, its DTOs, `issueForSetup`, the "Set up gateway" button and its client code, and `GatewaySetupPackageIT`. **Kept**: the server-side built-in gateway (loads its jar through `GatewayProgram`, never offered to a client). The only gateway download routes left are `GET /gateway-downloads` and `GET /gateway-downloads/{id}`. |
| Single download location | Administration → Scanners → Gateways is the only place. A source-reading test fails if a second download list, a pairing panel, or any legacy/jar/CMD reference appears in UI code. |
| Packaging | `package-windows.ps1` (msi), `packaging/windows/main.wxs` (see 6.3), `package-native.sh` (deb/rpm/pkg via `jpackage`, bundled runtime), `release-manifest.py` (native only, same rules as the server). `package-unix.sh` (tar.gz) deleted. |
| Release workflow | One job each for Windows, Linux (deb, rpm) and macOS (Intel, Apple silicon). Runs on pull requests touching the gateway and on manual dispatch, so **all five installers can be tested without a tag or a release**; the GitHub release step runs only for a `gateway-v*` tag. Each job installs the package, runs it, uninstalls it. The Windows job now runs `windows-msi-smoke.ps1` (18 checks, including an upgrade over a running gateway). The release job fails if any of the five installers is missing; unsigned releases are `--prerelease` and marked "NOT PRODUCTION-READY". |
| Gateway app | `--remove-autostart`; Windows start-at-sign-in rewritten (6.1); pairing data kept outside the install folder (6.2); the autostart outcome is written to the gateway log. |

## 2. Supported operating systems and architectures

**Verified: Windows 11 x64 only, on one PC.** Everything else is a build target, not a supported system.

| System | Installer | CPU | Built | Installed and run |
|---|---|---|---|---|
| Windows 10/11 | `.msi` | x64 | **PASS** (here, WiX 3.14.1, JDK 17.0.12) | **PASS on Windows 11** (version 10.0.26300). **Windows 10: NOT DONE** |
| Ubuntu 22.04/24.04, Debian 12 | `.deb` | x64 | **NOT DONE** (BLOCKED: no Linux host allowed here) | **NOT DONE** |
| Rocky/RHEL 9, Fedora | `.rpm` | x64 | **NOT DONE** (BLOCKED) | **NOT DONE** |
| macOS Intel | `.pkg` | x64 | **NOT DONE** (BLOCKED: needs an Intel Mac) | **NOT DONE** |
| macOS Apple silicon | `.pkg` | arm64 | **NOT DONE** (BLOCKED: needs an Apple-silicon Mac) | **NOT DONE** |

Not offered at all: Linux ARM, Windows ARM, 32-bit. GitHub's Intel macOS runner (`macos-15-intel`) is its last Intel image and
exists only until **August 2027**.

## 3. Installer build results

### 3.1 WiX Toolset (how it was obtained)
`winget install WiXToolset.WiXToolset` (version 3.14.1.8722, as authorised) **failed: it needs administrator rights** (the
package also depends on the .NET 3.5 Windows feature) and this session is not elevated. I did not try to bypass that.
Instead, without installing anything system-wide:
- downloaded the official release asset `wix314.exe` from the `wixtoolset/wix3` GitHub release `wix3141rtm` (the URL in
  winget's own manifest). Its SHA-256 `6bf6d03d…8a29` **equals the winget manifest's**, and its Authenticode signature is
  **Valid, signed by the .NET Foundation / WiX Toolset**;
- downloaded the release's `wix314-binaries.zip` (size matches GitHub's listing, 41,297,555 bytes). Its executables carry no
  signature, and GitHub publishes no checksum for it, so I **verified the tools byte-for-byte against the signed
  installer**: `candle`, `light`, `dark`, `lit`, `torch`, `heat`, `wix.dll`, `winterop.dll`, `mspatchc.dll` are all identical
  (SHA-256) to files inside the cabinets of the signed `wix314.exe`;
- extracted it to a scratch folder and put it on `PATH` for the build process only. **WiX is not installed on this PC.**
  CI uses the runner image's own WiX 3.14.1.

### 3.2 Results
| Item | Result |
|---|---|
| Gateway jar, versions 0.0.1 and 0.0.2 | PASS |
| **Windows `.msi`, 0.0.1 and 0.0.2** (`jpackage` JDK 17.0.12 + WiX 3.14.1) | **PASS.** 27,172,864 bytes each. SHA-256 `d9320c46…9376` (0.0.1), `aabc8637…0ad962` (0.0.2). **Unsigned** (`Get-AuthenticodeSignature`: NotSigned). Test builds; not for distribution. |
| MSI contents (queried from the MSI tables) | Per-user package (no `ALLUSERS`), fixed upgrade code `{5B1F3C1E-6A3E-4A7E-9B0E-3F2F6D2A8C11}`, different product code per version, ProductVersion 0.0.1 / 0.0.2, manufacturer OAK DMS, Start-menu shortcut (`DMS\DMS-Gateway`) and desktop shortcut, bundled runtime with no `java.exe`. Two custom actions I added (6.3), verified in the `CustomAction` and `InstallExecuteSequence` tables. |
| `.deb`, `.rpm`, `.pkg` | **NOT DONE** (BLOCKED) |
| Workflow / scripts | `gateway-release.yml` parses; **has never run**. `package-windows.ps1` and `windows-msi-smoke.ps1` parse. `package-native.sh` passes `bash -n`. The deb/rpm/pkg `jpackage` paths have **not been executed**. All 14 `uses:` lines are pinned to full commit SHAs (verified against GitHub earlier). |

**Static review of `package-native.sh` and the Linux/macOS jobs this pass** found nothing to change, but these remain
**unverified assumptions** that the first CI run will confirm or break: the Linux install path under `/opt/DMS-Gateway`
(the workflow locates the launcher with `dpkg -L`/`rpm -ql` rather than assuming), the macOS app name and install folder,
that the CI JDK's `jpackage` accepts the `--linux-*`/`--mac-*` options used, and that the `.rpm` installs on Rocky 9 with its
automatic dependencies.

## 4. Installation lifecycle results

### 4.1 Real Windows `.msi` (Windows 11, ordinary user, **not elevated**)
Evidence: `backend/scan-gateway/verification/windows-msi-lifecycle-result.txt` (driver: `LifecycleDriver.java`, same folder)
and the output of `windows-msi-smoke.ps1`. DMS and scanner are the repository's own fakes (`FakeDms`, `FakeEscl`); the
gateway runs from the **installed** `%LOCALAPPDATA%\DMS-Gateway\DMS-Gateway.exe` with `JAVA_HOME` removed and no `java.exe`
on `PATH`. Gateway data is redirected to a scratch folder for the run, so the real `DMS-Gateway-Data` was never touched.

**Lifecycle driver: 32 of 32 checks PASS**
| Requirement | Result |
|---|---|
| Install without administrator rights (`msiexec /i … /qn`, exit 0) | PASS |
| Install directory | `%LOCALAPPDATA%\DMS-Gateway` (exe, `app\scan-gateway.jar`, `runtime\`), about 67 MB. PASS |
| Start-menu shortcut | `Start Menu\Programs\DMS\DMS-Gateway.lnk`, target is the installed exe. PASS. Desktop shortcut also created. PASS |
| Apps entry | exactly one "DMS-Gateway", publisher OAK DMS (Windows Installer records it under `HKLM\…\Uninstall\{product code}`, readable without admin). PASS. *Not looked at visually in Settings.* |
| Java not required | no Java on the machine for the whole run; bundled runtime used. PASS |
| **Pairing window opens on first launch** | launched the installed exe with no pairing: a **visible top-level window titled "DMS Scan Gateway"** appeared (found by window enumeration; it belongs to the JVM child process the launcher starts). PASS. *The window's form was not driven by hand; pairing itself was tested headless.* |
| Pairing (wrong code refused with exit 2 and nothing saved; good code saves the key) | PASS |
| Connection check through the DMS | PASS (SIMULATED scanner) |
| Scanner discovery (announced in the heartbeat) | PASS (SIMULATED) |
| Scanning: job → PDF uploaded back, job completed | PASS (SIMULATED) |
| Reconnection after restart without a new code | PASS |
| Credentials: stored only in `gateway.properties`; never in the install folder, logs, or anywhere in the MSI install tree; file is owner-only (no Users/Everyone ACE) | PASS |
| Start at sign-in for an ordinary user (HKCU `Run`, no administrator) | registered and points at the installed exe. PASS. **Real sign-out/sign-in or reboot: NOT DONE** |
| **Upgrade** 0.0.1 → 0.0.2 (`msiexec /i` newer over older, gateway still running) | exit 0; installer stopped the running gateway; still one Apps entry and both shortcuts; the sign-in entry is kept; the new version is reported; **pairing file byte-identical and no new code needed.** PASS |
| **Uninstall** (gateway running) | exit 0; gateway stopped; program folder removed; shortcuts and Apps entry removed; **sign-in entry removed by the uninstall itself**; **pairing data kept**. PASS |
| **Reinstall** | exit 0; reconnects with the preserved pairing, no code. PASS |
| Forget the pairing, pair again with a new code | PASS |
| Cleanup | no install, entry, shortcut or process left on this PC afterwards (checked). PASS |

**CI smoke script `windows-msi-smoke.ps1`: 18 of 18 PASS** run here against the two MSIs (install, shortcuts, Apps entry,
bundled Java, bad code → exit 2, gateway running, upgrade over the running gateway, sign-in entry survives, pairing folder
untouched, uninstall stops the gateway and removes program, shortcuts, Apps entry and the sign-in entry, pairing preserved).
CI will run the same script with a throw-away `255.0.0` build (an MSI major version cannot exceed 255) as the "newer" package.

### 4.2 The earlier app-image run
The 22-check run on the plain app-image (previous report) is superseded by 4.1 and kept in
`verification/windows-lifecycle-result.txt`.

### 4.3 Not tested
Windows 10; a second Windows PC; a real sign-out/sign-in or reboot; an install run elevated or "for all users"
(the package is per-user only); Windows Defender and SmartScreen behaviour with an unsigned package; a pairing typed into the
window by hand; any real scanner; Linux and macOS (everything).

## 5. Pairing and scanner test results

- Pairing and the gateway side of connection/scanning: exercised end to end with the **installed** exe (4.1), against fakes.
  Server side (single use, 10-minute expiry, throttling, hashed storage, tenant ownership): `GatewayPairingIT` and
  `ScannerSecurityIT`, last green **before** this work's backend edits; **re-run required** (section 8).
- **No real scanner was tested.** USB, scan-to-folder panels and vendor applications: not tested. The hardware checklist in the
  guide is still unfilled except for the Windows 11 line.

### 5.1 Live pairing check on Windows 11 (2026-12-11), installed MSI against a local DMS

Unsigned test builds 0.0.2 and 0.0.3, installed per user; DMS at `http://localhost:8080`; paired by an administrator from the
gateway window (the pairing code was entered by the user; no credentials were handled by the assistant).

| Check | Result |
|---|---|
| Installed exe launches, pairing window opens, no startup error | Pass |
| `gateway.properties` created in `%LOCALAPPDATA%\DMS-Gateway-Data`, owner-only access | Pass |
| Start-at-sign-in `HKCU\...\Run` entry points at the installed exe | Pass |
| DMS lists the real Windows gateway Online with version, OS and last contact | Pass |
| Gateway stopped: DMS showed it Offline (and its scanner) within the 2-minute window (stopped 16:02:49; Offline when checked at about 16:05; still Online 10 s after the stop) | Pass |
| Gateway restarted: Online again in about 20 s, no new pairing code | Pass |
| Upgrade 0.0.2 to 0.0.3 over the running gateway: exit 0, pairing and Run entry kept, DMS shows 0.0.3 | Pass |
| Test connection on a Canon MF440 (192.168.1.130): DMS reported "Connection verified"; test scan succeeded earlier (15:55) | Reported by DMS; scanner response not independently inspected |
| Printer-only device (Canon LBP6230dn) reports "not a compatible scanner (HTTP 404)" | Expected |

An office gateway that has never connected shows Offline with "last contact never", independently of the paired one. Online is
computed per gateway from that gateway's own heartbeat (`GatewayOnlineStatusTest`, 5 tests); the built-in "Scan from this server"
gateway is a separate row and is off. No case was found where it makes an office gateway look connected.

## 6. Defects found and fixed

1. **Windows start-at-sign-in never worked for ordinary users** (first pass): `schtasks /SC ONLOGON` needs administrator
   rights. Replaced by a per-user `HKCU\…\Run` entry; outcome logged. Verified.
2. **Pairing data shared a folder with the program on Windows** (first pass): moved to `%LOCALAPPDATA%\DMS-Gateway-Data`.
3. **The MSI left the start-at-sign-in entry behind after uninstall** (found by the real MSI run: "entry still present").
   An uninstalled gateway would have kept a dangling entry pointing at a deleted exe.
4. **Upgrade or uninstall failed while the gateway was running** (found by the same run): the old package returned
   **1603 (fatal error)** because the running gateway locks its own files, and left a half-removed install. Since the
   gateway is meant to run all day, this would have hit every real upgrade.
5. Packaging/CI assumptions corrected in the first pass (Windows data path, `HOME`, action pins, runner labels, WiX `PATH`).
6. A permission inconsistency (downloads open to scanner managers) removed in the first pass: downloads are tenant-admin only.
7. **Every gateway log line was written twice** (found in the live check): the file appender was attached to the root logger
   and to a child logger. Fixed; regression test `eachLogLineIsWrittenToTheLogFileOnce`.
8. Scanners page: removed the "Check for updates" button, the SHA-256 checksum, the "Includes Java" badge and two explanatory
   paragraphs (the server still verifies each installer checksum before offering it).

### 6.3 How 3 and 4 were fixed
`backend/scan-gateway/packaging/windows/main.wxs` is jpackage's own JDK 17 WiX template plus two deferred actions, passed with
`jpackage --resource-dir`:
- `JpStopGateway`: `taskkill /F /T /IM DMS-Gateway.exe` (this user's processes only) whenever the product is being removed,
  including the removal of the old version during an upgrade;
- `JpRemoveStartupEntry`: deletes the `Run` value, **but not during an upgrade** (`NOT UPGRADINGPRODUCTCODE`), so an upgrade keeps
  start-at-sign-in.
The pairing in `%LOCALAPPDATA%\DMS-Gateway-Data` is deliberately never touched. After an upgrade the gateway is not restarted
(jpackage has no run-after-install step); it starts at the next sign-in or from the Start menu. This is documented.

## 7. Security and signing status

| Item | Status |
|---|---|
| Download API | tenant administrator only; audited (`SCAN_GATEWAY_DOWNLOADED`); tenant-scoped; no tokens or repository credentials reach a client |
| Manifest validation / tampering / wrong OS or CPU / portable kinds | unit tests PASS (7). Integration tests are updated and compile but **were not run after the cleanup** (need the database) |
| SHA-256 | verified server-side on every list/download; shown to the admin with a copy button |
| **No legacy formats or endpoints** | source search of backend, frontend, docs, workflows, scripts and infra: **no remaining reference** to `setup-package`, `Install-DMS-Gateway`, `gateway-info`, the jar `program` endpoint, `package-unix`, or a zip/tar.gz gateway download outside tests that assert they are refused. Controller mappings: only `/gateway-downloads` and `/gateway-downloads/{id}` serve files. A frontend test enforces it in UI code. **Runtime check against a running server: NOT DONE** (needs the database; `GatewayDownloadsIT` includes `theLegacyDownloadsAreGone_…`). |
| Pairing credentials | no log statement prints a key or code; none in the built jar, the app-image, the MSI install tree, or `gateway.log` (checked at runtime, 4.1) |
| Windows signing | **NOT signed.** The workflow signs with `signtool` only if `WINDOWS_CODESIGN_PFX_BASE64`/`_PASSWORD` exist. Configured, **never exercised**. Windows will show *Unknown publisher*; SmartScreen behaviour untested |
| macOS signing and notarisation | **NOT signed or notarised.** Workflow imports certificates, signs through `jpackage`, then `notarytool` + `stapler`, only if the owner supplies the secrets (`MAC_DEVELOPER_ID_P12_BASE64`, `MAC_DEVELOPER_ID_P12_PASSWORD`, `MAC_SIGNING_KEY_NAME`, `APPLE_NOTARY_ID`, `APPLE_NOTARY_TEAM_ID`, `APPLE_NOTARY_APP_PASSWORD`). Never exercised |
| Linux | `.deb`/`.rpm` unsigned; clients rely on the SHA-256 shown in DMS. No GPG/repository signing |
| Release limitation | a tag release without all signing secrets is published as a **pre-release** noting "NOT PRODUCTION-READY" |
| WiX supply chain | verified as described in 3.1; used only to build, not shipped |
| Dependency advisory | `npm audit`: nothing for Next.js 16.4.3. A build-output notice that pushed an upgrade command was not followed |

## 8. Automated test results

| Suite | Result |
|---|---|
| Gateway module | **PASS** - 60 tests, 0 failures |
| `GatewayArtifactServiceTest` | **PASS** - 7 (re-run after the controller method rename) |
| `release-manifest-test.py` | **PASS** - 4 |
| Backend `test-compile` | PASS |
| Frontend `tsc`, `eslint` (changed areas) | **PASS** clean |
| **Frontend vitest, full run** | **PASS - 88 files, 1,241 of 1,241 tests** (default 5 s timeout, `maxWorkers` capped, see below) |
| `phase2-catalogs.test.ts` path-separator failure | **FIXED**: the test collected `path.slice(…)` with Windows `\` and compared with `/`; one line now normalises the test's own paths. No application code changed. 9/9 pass |
| Intermittent timeouts (organisations, signing dialogs, retention policies, my guard test) | **Investigated.** Each passes alone in under 2 s; the failures appeared only in full runs, where vitest started one jsdom worker per logical processor (20) with about 2.5 GB free memory. Capping workers at 6 (`maxWorkers` in `vitest.config.ts`) gave 1,241/1,241 at the default timeout, twice. One earlier default-worker run also passed, so the problem is load-dependent rather than deterministic and **cannot be proven gone from two runs**. My own `single-download-location` test also read the whole source tree repeatedly; it now caches file reads and has a longer limit |
| Backend integration tests (`GatewayDownloadsIT`, `GatewayDownloadsFallbackIT`, `ScannerSecurityIT`, `BuiltInGatewayIT`, …) | **NOT RUN after the cleanup.** They need the database, which is on the unsafe disk. They were green earlier (88 tests across 10 scanner classes) **before** the legacy removal and installer-only rules |
| `next build`, Playwright download-page check, end-to-end in a browser | **NOT DONE**: needs the signed-in stack (blocked: database, no test credentials); you asked to hold builds that touch it |

## 9. Known limitations and remaining blockers

**Blockers to calling any other OS supported**
1. Build and run `.deb`, `.rpm` and both `.pkg` (the simplest route is one run of `gateway-release.yml` on a pull request or manual dispatch; it builds, installs, runs and uninstalls all five on real runners and needs no tag or release).
2. A Windows sign-out/sign-in or reboot test, and Windows 10.
3. Backend integration tests, `next build` and Playwright once healthy storage and sign-in credentials exist.
4. Real scanner testing (network eSCL, USB, scan-to-folder, vendor application).
5. Owner actions: Windows code-signing certificate; Apple Developer ID certificates and notarisation credentials; decision on Linux package signing.

**Limitations of the design**
- Installers cannot open the pairing window themselves after install (`jpackage` has no run-after-install step): the first launch from the Start/applications menu does. Headless `--pair CODE --url … --autostart` works (pairs, registers startup, then keeps running as the gateway).
- No self-update; an upgrade is installing a newer package. After a Windows upgrade the gateway restarts at the next sign-in or from the menu.
- **Linux/macOS uninstall does not remove per-user startup entries** (systemd user unit, `.desktop` autostart, LaunchAgent): a system package cannot safely edit every user's home. Run `DMS-Gateway --remove-autostart` before removing the package (documented). **Unverified**; the Windows fix (6.3) does not apply there.
- `.pkg` has no uninstaller (documented manual steps).
- **FOLLOW-UP (not fixed, outside this scope):** at start-up the gateway reads a `gateway.properties` in the *current folder* before looking at its own data folder. A Start-menu launch uses the install folder, so it is not hit today, but a stray file in a launching folder would override the pairing (seen when I launched from a source folder). Consider reading the current folder only when asked.
- Linux ARM, Windows ARM and 32-bit are not offered; GitHub's Intel Mac image ends August 2027.

**Environment**
- Per your instruction, **no WSL, Docker, database or container was started**; all work ran on `C:`. Two `wsl.exe` processes were already running before this pass; I did not start or stop them. A throw-away database `dms_scanmgmt_it` still exists in the stack's Postgres; there is no backup of `ext4.vhdx` (the 61 GB copy was deleted at your request); leftover `/tmp/gwtest-*` folders may exist in WSL.
- Scratch files from this pass (WiX tools, MSIs, work folders) are in the session scratchpad, not in the repository.

## 10. Production readiness assessment

| Installer | Assessment |
|---|---|
| Windows x64 `.msi` | **Functionally verified on one Windows 11 PC** (install, first-launch window, pairing, startup entry, reconnection, upgrade, uninstall, reinstall, credential handling), against simulated DMS and scanner. **Not release-ready**: unsigned (SmartScreen/Unknown publisher), not tried on Windows 10 or a second PC, no real sign-out/sign-in or real scanner |
| `.deb`, `.rpm`, macOS Intel and Apple silicon `.pkg` | **Unverified.** Scripted and wired into CI; never built or run. Not supported until CI or real machines prove them |

Recommended order: (1) run `gateway-release.yml` from a pull request or manual dispatch (no tag, no release) to build and
smoke-test all five; (2) fix whatever it finds; (3) re-run the backend integration tests, `next build` and the browser checks on
healthy storage; (4) obtain signing credentials; (5) test on real Windows 10/11 PCs, Macs, Linux machines and scanners.

## 11. Files

New: `GatewayProgram.java`, `backend/scan-gateway/package-native.sh`, `release-manifest-test.py`,
`windows-msi-smoke.ps1`, `packaging/windows/main.wxs`, `verification/*` (driver, app-image and MSI lifecycle results),
this report.
Deleted: `GatewayPackageService.java`, `GatewaySetupPackageIT.java`, `package-unix.sh`.
Changed since the last report: `package-windows.ps1` (resource dir), `gateway-release.yml` (Windows smoke test and upload
order), `ScanAdminController` (download handler renamed `downloadGatewayInstaller`), `frontend/vitest.config.ts`
(worker cap), `lib/search/phase2-catalogs.test.ts` (one line), `lib/scanning/single-download-location.test.ts` (cached reads),
`docs/DMS-Scanner-Integration-Guide.md`. Earlier changes are listed in the previous version of this section's source files
(download service, controllers, DTOs, tests, gateway app, frontend components). `docs/image.png` was not touched.
