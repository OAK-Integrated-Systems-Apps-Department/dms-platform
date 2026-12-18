# DMS scanner integration guide

Implement all four intake paths in one release. A user can scan from the DMS web UI when a compatible scanner is registered with a gateway. Staff can also send PDFs from a scanner panel or vendor application. Every path uses the existing Spring Boot document-ingestion service.

## Supported workflows

| Path | Staff workflow | Gateway integration | Destination |
|---|---|---|---|
| 1. eSCL network scanner | Open a DMS folder, select **Scan**, choose a scanner, and start | Connect to a registered eSCL/AirScan endpoint on the office network | Folder selected in DMS |
| 2. USB scanner with compatible driver | Use the same **Scan** action and select the USB scanner | Use a supported driver on the gateway host, such as WIA/TWAIN on Windows or SANE on Linux | Folder selected in DMS |
| 3. Scanner panel with scan-to-folder | Load papers and choose a preset such as **Finance Intake** | Watch the dedicated inbound folder used by the scanner preset | Folder mapped to that preset by an admin |
| 4. Vendor scanning app | Scan in the vendor app and export a PDF to a watched folder | Reuse the folder watcher with its own source registration and mapping | Folder mapped to that export folder. If the app cannot export there, select **Upload PDF** inside the destination folder |

The web workflow is independent of the user's operating system. Direct scanner control requires a compatible network protocol or driver on the gateway. Vendor software can have its own OS requirements. Verify support by scanner model and firmware before committing to direct control for a customer.

## Architecture

```mermaid
flowchart TD
    UI["DMS web UI"] --> Core["Spring Boot dms-core"]
    Gateway["Gateway"] --> Core
    Gateway --> Network["eSCL scanner"]
    Gateway --> USB["USB scanner driver"]
    Panel["Scanner panel preset"] --> Drop["Watched folders"]
    App["Vendor scanning app"] --> Drop
    Drop --> Gateway
    Core --> Intake["Existing document ingestion"]
```

- **Next.js** lists scanners available to the user, submits scan jobs, displays progress, and opens the resulting document.
- **Spring Boot dms-core** owns gateway registration, site and tenant access, folder mappings, jobs, and ingestion.
- **Gateway** runs on an always-on office machine and initiates HTTPS requests to DMS. It polls for jobs, controls the scanner locally, and watches inbound folders. Use a Java gateway for eSCL and file watching. Wrap the USB driver behind a local adapter, for example a .NET helper using NAPS2 SDK on a Windows gateway. Test native driver bitness and whether acquisition works under the service account. Use a logged-in workstation process for drivers that require a desktop session.
- **Existing ingestion** handles validation, antivirus, storage, audit, and OCR. Upload acceptance and OCR completion are separate milestones. Reuse existing metadata and classification requirements for every path.

## Data model

| Record | Suggested fields |
|---|---|
| Gateway | ID, tenant ID, site ID, enabled state, last heartbeat, credential reference |
| Scanner | ID, gateway ID, label, adapter type, local device reference, supported settings, last seen, enabled state |
| Intake source | ID, gateway ID, label, source type, destination folder ID, metadata preset, enabled state |
| Scan job | ID, tenant ID, gateway ID, scanner ID, requester ID, folder ID, settings, status, lease token and expiry, document ID, error code, timestamps |
| Intake submission | ID, gateway ID, source ID or scan job ID, submission ID, checksum, ingestion state, document ID |

Use the existing database migration convention. Enforce a unique submission key scoped to the gateway and logical source. Ensure one active scan per physical device, even if it appears through multiple drivers. The backend derives tenant and gateway scope from authenticated identities and registered records.

## Proposed API contracts

Adapt endpoint names and DTOs to the existing Spring Boot conventions.

| Caller | Endpoint | Behavior |
|---|---|---|
| Browser | GET /api/folders/{folderId}/scan-devices | List authorized devices and their supported settings for a destination folder |
| Browser | POST /api/scan-jobs | Accept folder ID, scanner ID, settings, and required document metadata. Return a job ID and queue status |
| Browser | GET /api/scan-jobs/{jobId} | Return authorized job status, document ID when available, and a user-facing error |
| Browser | POST /api/scan-jobs/{jobId}/cancel | Cancel queued jobs or request cancellation on the gateway where supported |
| Gateway | POST /api/scan-gateway/heartbeat | Update registered device availability and capabilities |
| Gateway | POST /api/scan-gateway/jobs/claim | Atomically claim a job for a registered scanner and return a time-limited lease |
| Gateway | POST /api/scan-gateway/jobs/{jobId}/status | Renew the lease or report progress and errors |
| Gateway | POST /api/scan-gateway/jobs/{jobId}/document | Stream the PDF with the lease and stable submission ID. Resolve the folder from the job |
| Gateway | POST /api/scan-gateway/sources/{sourceId}/documents | Stream a watched PDF with a stable submission ID. Resolve the folder and preset from the source mapping |

### Interactive jobs

1. Check that the user can upload to the selected folder and use the selected scanner. Validate requested settings against device capabilities. Offer feeder and duplex controls when supported.
2. Create the job with a snapshot of the requested settings. Transition through queued, claimed, scanning, uploading, and completed or failed. Represent cancellation and expired leases explicitly.
3. Atomically claim the job before operating the scanner. Renew the lease during acquisition. Confirm device readiness before leasing that device to another job after a timeout. An expired lease on an in-progress scan should require reconciliation or a user retry because the feeder may already have moved the pages.
4. Collect all pages and produce one PDF per job. If the scanner returns a supported PDF directly, pass it through. Keep completed PDFs in a restricted local spool until the server confirms durable receipt.
4a. **Several pages into one document (flatbed).** A scanner that can return page images (`multiPage` in its capabilities; every eSCL scanner that offers JPEG) shows a *Scan several pages into one document* option in the scan dialog. The job then runs in passes: the gateway scans one pass, reports `awaiting` with the pages it holds, and polls the status endpoint while the person puts the next page on the glass. *Scan next page* (`POST /api/v1/scan-jobs/{id}/next-page`) starts another pass; *Finish document* (`.../finish`) makes the gateway join every page into one PDF and upload it as usual. The answer travels in the reply to the gateway's next status report (`command`: `next` or `finish`). Nothing is uploaded until the person finishes, and a cancel, a failure or 15 minutes without an answer discards every page. The scanner stays reserved to the job while it waits, so nobody else's scan can start in the middle of the document. A document holds at most 200 pages. Feeder scanners do not need this: one pass already collects every sheet.
5. At upload, recheck job ownership, gateway scope, lease and the user's current folder permissions. Return the existing ingestion reference on repeat submissions. Show OCR status separately from the scan job.

### Watched folders

1. Register a separate source per preset or export folder, for example **Finance Scanner Panel** and **Finance Vendor Export**. Map each source to a single DMS folder and metadata preset.
2. Use separate write and processing directories on the same filesystem. Prefer a temporary filename followed by an atomic rename when the producer supports it. For devices writing final filenames directly, verify that writes have finished and the PDF opens before moving it to the processing spool. Rescan the directory periodically so missed filesystem notifications recover.
3. Persist a submission ID alongside each claimed file before uploading. Retry with that same ID even after a gateway restart. Allow identical PDF content in separate intentional submissions.
4. Reject disabled or unmapped sources. Record the gateway identity and source label for shared presets. Use authenticated per-user intake when the audit record must identify the individual operator.
5. Remove local copies according to the site's retention settings after durable acceptance. Keep failed files in a restricted error queue with actionable status. Route manual vendor-app uploads through the existing authenticated DMS upload screen.

### Reliability and access

- Authenticate every gateway with its own revocable credential. Scope claims, uploads and heartbeat updates to the registered tenant and site. Allow only admin-configured scanner addresses and folder mappings.
- Keep the same submission ID on a retry after an upload timeout. Reserve it atomically, bind it to the content checksum, and return the original result for an identical replay. Reject reuse with different content. Reconcile incomplete submissions against the existing ingestion record before starting another ingest.
- Use the existing ingestion service as the authority for document creation. Persist its durable reference with the submission and recover interrupted writes using that same ingestion key. Confirm success to the gateway only after the server has durably accepted responsibility for the file.
- Stream PDFs, bound gateway spool disk usage, and handle page jams, empty feeders, partial scans, and unavailable devices. A failed partial scan stays out of the destination folder. Record error codes and job IDs in logs without document content or credentials.

## Implementation and rollout

1. Find the existing upload service, permission checks, audit publisher, and OCR pipeline in the repository. Add an ingestion entry point only if needed to reuse those behaviors for scan jobs and intake sources.
2. Add Spring Boot migrations, job and intake endpoints, gateway authentication, and scanner/source administration. Verify tenant isolation before connecting a physical scanner.
3. Implement the gateway with a persistent spool, outbound job polling, eSCL adapter, USB driver adapter, and common watched-folder handler. Build and deploy it for each chosen gateway host OS. Driver packages and executables are specific to the selected hardware and gateway host.
4. Add the **Scan** dialog, device capability display, progress view, and completed document link in Next.js. Keep **Upload PDF** available for vendor applications that cannot export to a watched share.
5. Install one gateway at the pilot office. Register at least two compatible scanner brands, configure the USB driver, create a device panel preset, and configure a vendor application export. Give each watched source a dedicated folder and map it to a DMS destination. Verify that the gateway can reach DMS over outbound HTTPS and can reach its network scanners over the office LAN.
6. Run the acceptance checks below. Record the model, firmware, adapter, gateway OS, and supported scanning features for each pilot device before rolling out to other sites.

## Acceptance checks

| Scenario | Pass condition |
|---|---|
| Network scanner from the web UI | A scan from different user operating systems reaches the selected DMS folder and the same UI displays its document link |
| USB scanner from the web UI | A scan through the gateway driver reaches the selected folder and records the requesting DMS user |
| Scanner panel preset | The uploaded PDF appears in the mapped folder and audit identifies the gateway and preset |
| Vendor scanning app | Export to the watched folder uploads automatically. Manual upload handles an app that cannot export to the share |
| Permissions and tenant isolation | A user without folder upload access and a gateway from another tenant cannot submit to the destination |
| Concurrent jobs | Two requests for the same scanner run in sequence |
| Gateway restart or response lost | A completed PDF uploads on retry and produces exactly one document |
| Partial file or paper jam | An incomplete scan does not enter the destination folder and the failure is visible |
| Antivirus, OCR and audit | A valid test PDF follows normal ingestion. Rejections show the correct status and OCR progress is visible separately |
| Timing | Measure click-to-upload on representative paper files. Record scan time, upload time, and OCR time separately |

## Self-service setup (as implemented)

Client administrators set scanners up on **DMS → Scanners → Add scanner**; nobody on our side edits server files or visits staff PCs. The wizard asks how the scanner connects and shows only the steps that apply.

| The scanner is... | Wizard route | What runs where |
|---|---|---|
| A network (eSCL/AirScan) scanner the DMS server can reach | *The DMS server can reach it* | The server's **built-in gateway** (a child process of dms-core) talks to the scanner. Nothing is installed. Needs an approved range (below). |
| A network scanner on a private office network | *It is on a private office network* | One **gateway** on an always-on office PC, connected **outbound** to DMS with a one-time **pairing code**. Further scanners on that network are added to the same gateway with no re-pairing. |
| USB / legacy | USB or older scanner | An office gateway on the PC the scanner is plugged into, with a helper configured there (`usb.<id>.*` in its settings). The Scanners page reports `DRIVER_MISSING` when the helper is not installed. |
| A scanner panel with scan-to-folder | The scanner's own Scan button | Gateway watches the folder; the admin maps it to a DMS folder and document type under *Scan-to-folder*. The source shows its **last upload result**. |
| A vendor app | The scanner maker's app | Same watcher. If the app cannot export to a folder, staff use **Upload PDF** in the DMS folder. |

Staff only ever use the browser: **Scan** in a folder → pick a scanner → settings the device declared → progress → link to the document (OCR shown separately). No software is installed on staff PCs, on Windows, macOS or Linux.

### Checks: "connection verified" is not "test scan succeeded"

Each scanner row has **Test connection** (the scanner's gateway reads the device's capabilities - it proves the gateway reaches and understands the device) and **Test scan** (one page is scanned and discarded - it proves the device scans; nothing is saved or uploaded). Both are run by the scanner's own gateway, so the answer is what that gateway really sees. States shown with advice:

| Code | Shown as | Meaning |
|---|---|---|
| `GATEWAY_OFFLINE` | Gateway offline | No heartbeat in 2 minutes (answered immediately, or the check timed out) |
| `SCANNER_UNREACHABLE` | Scanner unreachable | Nothing answered at the address |
| `PROTOCOL_INCOMPATIBLE` | Not a compatible scanner | Something answered, but not as an eSCL scanner (printer, older model) |
| `DRIVER_MISSING` | Driver or helper missing | USB helper not installed on the gateway PC |
| `ADAPTER_UNAVAILABLE` | No adapter for this scanner | The gateway cannot drive that kind of device |
| `TEST_SCAN_FAILED` / `UNSUPPORTED_SETTING` / `DEVICE_BUSY` | Test scan failed / busy | The device answered but did not finish scanning |

### Direct scanning is gated by approved network ranges

The DMS server may only talk to scanners inside networks that **both** the deployment and a platform administrator approved:

1. **Deployment ceiling** - environment variable `SCAN_DIRECT_APPROVED_RANGES` (property `dms.scanintake.direct-approved-ranges`), comma-separated private CIDRs, each `/16` or narrower. Empty (default) = direct scanning is off for this installation.
2. **Per organisation and site** - a platform administrator sets `PUT /api/v1/platform/tenants/{tenantId}/scan-direct-ranges` with `{"ranges":[{"cidr":"192.168.1.0/24","siteLabel":"Colombo"}]}`. Tenant administrators cannot change this.

A target must be inside both. It is re-checked when a scanner is added or moved, when a check is requested and when a scan starts, so revoking a range takes effect at once. Scanners reached through a gateway are not subject to this (the gateway, not the server, makes the connection; it still accepts only private IPv4 eSCL addresses).

### Onboarding a client

**Client whose server can reach their scanners (on-prem, or cloud with a VPN/peering to the office)**

1. *Us, once per installation:* set `SCAN_DIRECT_APPROVED_RANGES` to the office networks and restart dms-core.
2. *Us, per client:* `PUT .../scan-direct-ranges` for that organisation and site.
3. *Client admin:* Scanners → Add scanner → network scanner → *The DMS server can reach it* → turn on server scanning → enter name and IP → the wizard checks the connection → run a test scan.

**Client with a private LAN (cloud-hosted DMS)**

1. *Client admin:* Administration → Scanners → **Gateways**: download the package for the always-on office PC (it includes its own Java), start it, then click **Connect a gateway** and type the address and code it shows into the gateway window.
2. Scanners → **Add scanner** → network scanner → *private office network* → pick that gateway → name + IP → run the checks. Each further scanner repeats only this step.
3. Staff PCs need nothing.

**Gateway releases:** tag `gateway-vX.Y.Z` → `.github/workflows/gateway-release.yml` tests the gateway on Java 17, then builds the **native installers only** (Windows `.msi`; Ubuntu/Debian `.deb`; Rocky/RHEL/Fedora `.rpm`; macOS Intel and Apple-silicon `.pkg`), each on its own OS with its own Java runtime, installs and removes each one as a smoke test, writes `gateway-manifest.json` and `SHA256SUMS`, and publishes them as a release. No zip, tar.gz or bare jar is published or offered. (The jar still exists inside the dms-core image for the server's built-in direct-scanning gateway; clients never download it.) The Gateways panel shows the published version (`GET /api/v1/admin/scanning/gateway-downloads`). Already-paired gateways keep working.

### Moving a scanner to another gateway

Edit the scanner and pick another gateway (tenant administrators and anyone with `scan.scanners.manage`). It is the same record: name, settings, job history and audit trail are kept, and the audit entry records both gateways. It is refused while a scan or check is waiting or running on it, for a gateway of another organisation (404), and onto the server's built-in gateway unless the address is inside an approved range. It shows offline until the new gateway reports in; the old gateway can no longer claim it. Finished jobs keep the gateway that ran them.

## The gateway: platforms, install, upgrade, troubleshooting, removal

### What runs where

| | Windows 10/11 | Linux | macOS |
|---|---|---|---|
| Gateway installers (`.msi`, `.deb`, `.rpm`, `.pkg`, each with its own Java runtime) | **Verified** (`.msi`, Windows 11 x64, built here with WiX 3.14.1): install, pairing window, upgrade, uninstall, reinstall. Not yet tried on Windows 10 or on a second PC | Supported target (`.deb`, `.rpm`) - not yet built or run | Supported target (`.pkg`, Intel and Apple silicon) - not yet built or run |
| Pairing window (asks for DMS address and code) | Yes (needs a desktop session) | Yes with a desktop; otherwise `--pair CODE --url URL` | Yes with a desktop; otherwise `--pair` |
| Starts by itself | Yes: the app or the installer registers a sign-in task | **No.** Add a systemd unit (below) | **No.** Add a launchd agent (below) |
| eSCL network scanners | Yes | Yes | Yes |
| Scan-to-folder watching | Yes | Yes | Yes |
| USB scanner | `wia`/`twain` through a helper command you provide (e.g. NAPS2 console) | `sane` through `scanimage` | `sane` through a SANE install; vendor support varies |
| Credentials | `%LOCALAPPDATA%\DMS-Gateway-Data` (separate from the install folder), owner-only ACL | `~/.dms-gateway`, mode 600 | `~/.dms-gateway`, mode 600 |

Staff PCs run only a browser, on any OS. The gateway is needed once per office, on an always-on PC with a route to both the scanners and DMS (outbound HTTPS only; no inbound firewall rule).

Limitations to tell clients: the gateway PC must be on and signed in for the Windows sign-in task to run (a Windows service is not provided: drivers often need a desktop session); eSCL needs AirScan/eSCL support on the device (most models of the last ~10 years; check with the maker); USB scanning depends entirely on a working driver or helper on that PC; the Windows package is not code-signed until you sign it, so SmartScreen warns on first run; a container-based DMS cannot reach a client's private network, which is what the gateway is for.

### Getting the gateway: everything inside DMS

An administrator never goes to GitHub and never installs Java. In DMS:

1. **Administration → Scanners** (`/admin/scanning`) → **Gateways** panel → **1. Download the gateway**. This is the **only** place gateways are downloaded or paired; the Add scanner wizard just sends you here (see below). It shows the version, one row per operating system with its size, a SHA-256 checksum (with the command to check it), a *Recommended for this computer* badge for the browser's own system, and step-by-step instructions for each file. Who: tenant administrators only - the panel, the download API, pairing, key rotation and removal all use the same rule. Holding `scan.scanners.manage` alone does not show the panel or allow the download (such a person can still add scanners to an existing gateway and is told to ask an administrator to set one up). **Check for updates** re-reads the published version.
2. **2. Connect a gateway** creates the 10-minute, single-use pairing code. Enter the DMS address and the code in the gateway window. The Gateways list shows the new gateway, its status (online within about a minute), the version and system it reports, and **Update available** when a newer release is on this DMS.
3. **3. Your gateways** lists each gateway of your organisation only: online/offline (or *Revoked*), operating system, version, last contact, the scanners that use it and *Update available*. Per gateway: **Allowed / Revoked** switch (asks for confirmation; the key stops working at once and nothing is deleted), **New key** (confirms; the old key stops at once), **Remove** (confirms; refused for a gateway that has scanned documents - revoke it instead). *Other ways to connect (advanced)* holds the one-file Windows installer and registering by key.
4. Add scanners by IP under that gateway (no further pairing).

**From the Add scanner wizard.** Choosing *A network scanner → It is on a private office network* lists this organisation's existing gateways; pick one and enter the scanner's name and IP - an already-connected gateway is reused, never paired again. With no gateway the wizard says so and offers **Set up gateway**: it hides itself (keeping what you typed), scrolls to the Gateways panel and shows *Resume adding a scanner* until you come back. People who may manage scanners but are not tenant administrators are told to ask one.

What each system gets (from `gateway-release.yml`): Windows an `.msi`; Ubuntu/Debian a `.deb`; Rocky/RHEL/Fedora an `.rpm` (x64); macOS a `.pkg` for Intel and another for Apple silicon. Every one carries its own Java runtime; nothing else is offered. If this DMS has no verified installer published, the page says so and shows **no download button** - there is no jar or script fallback. See *Install* below for privileges, startup, upgrade, uninstall and signing.

**Why this is safe.** Files are served by DMS from its own artifact folder (`SCAN_GATEWAY_ARTIFACTS_DIR`); the browser downloads through the signed-in session (no shareable link), the DMS holds any repository credential, clients hold none. A file is offered only if it is named in `gateway-manifest.json`, has a plain file name inside that folder (no path, no symlink) and its real SHA-256 equals the manifest's; a tampered file is silently left out of the list and logged. The packages contain no key and no tenant data: the credential only appears at pairing. Every download is audited (`SCAN_GATEWAY_DOWNLOADED`, who/which file/which version).

**Publishing a release (for whoever runs DMS):**

1. `git tag gateway-vX.Y.Z && git push origin gateway-vX.Y.Z` → `gateway-release.yml` tests on Java 17, builds the five native installers (Windows, Linux and each Mac CPU on their own runners), smoke-tests each, then writes `gateway-manifest.json` and `SHA256SUMS` (the release job fails if any of the five is missing) and publishes everything as a GitHub release.
2. On the DMS server (using *your* `gh` login): `backend/scan-gateway/fetch-release.sh gateway-vX.Y.Z /srv/dms/gateway-artifacts` (it verifies the checksums, and copies the manifest last so a half-copied release is never offered). Point dms-core at the folder with `SCAN_GATEWAY_ARTIFACTS_DIR` (the local compose file mounts `infra/local/gateway-artifacts` read-only and sets it).
3. Administrators see the new version at once. Gateways report their version on every heartbeat and show *Update available*.

**Upgrades.** Download the new installer from the Gateways panel (it shows *Update available* next to a gateway that is behind) and install it over the old one; see *Install → Upgrade*. Settings and key live in the user's own folder, so it stays paired and keeps its scanners. Nothing updates itself yet (a deliberate choice: an unattended update on a PC nobody watches is a risk of its own).

### Install

Clients install the gateway from the native installer for their system, downloaded from **Administration → Scanners → Gateways → 1. Download the gateway**. There is no zip, archive, bare jar or script to download, and no Java to install: every installer carries its own runtime.

| System | File | Install | Privileges | Startup |
|---|---|---|---|---|
| Windows 10/11 x64 | `.msi` | double-click, or `msiexec /i DMS-Gateway-<v>-windows.msi /qn` | **none** (installs for the signed-in user) | per-user sign-in entry (`HKCU\...\Run`, needs no administrator), set when you pair |
| Ubuntu / Debian x64 | `.deb` | `sudo apt install ./DMS-Gateway-<v>-linux-x64.deb` | administrator (`sudo`) | systemd user unit (autostart-file fallback) at sign-in, set when you pair |
| Rocky / RHEL / Fedora x64 | `.rpm` | `sudo dnf install ./DMS-Gateway-<v>-linux-x64.rpm` | administrator (`sudo`) | as above |
| macOS, Intel | `.pkg` (`-macos-x64`) | open it, or `sudo installer -pkg <file> -target /` | administrator password | LaunchAgent at sign-in, set when you pair |
| macOS, Apple silicon | `.pkg` (`-macos-arm64`) | as above | administrator password | as above |

**Pairing.** Start *iDocs Gateway* from the Start menu / applications menu / Applications; its window asks for the DMS address and the 8-character code from **Connect a gateway**, and has *Start automatically when I sign in* ticked. The installers cannot open that window themselves: they are built with `jpackage`, which has no run-after-install step, and a Linux package installs as root with no desktop to show it on. The first launch opens it. Opening *DMS Gateway* again on a PC that is already connected shows a window saying which DMS it is connected to, with **Connect to this DMS** (new address + code) and **Keep current connection**; connecting to a different DMS stops the running copy and starts the new connection, so a PC never gets stuck on an old pairing. Sign-in start-up runs quietly (`--background`) and shows no window. With no screen (a server): `DMS-Gateway --pair CODE --url https://dms.example.com --autostart` (pairs, registers the sign-in entry, then keeps running as the gateway), using the launcher the package installed (`dpkg -L dms-gateway` / `rpm -ql dms-gateway`; expected under `/opt/DMS-Gateway/bin/` - **unconfirmed** until CI has run).

**Installer wizard (Windows).** The `.msi` is the usual wizard: Welcome, Licence agreement, Install folder, Install, Finish, each with Back / Next / Cancel. The licence page (text in `backend/scan-gateway/packaging/windows/license.rtf`; replace it with your legal text): tick "I accept the terms in the License Agreement" and click Next, or Cancel to stop. A silent install (`/qn`) accepts it automatically.

**Upgrade.** Install the newer package over the old one (`.msi` upgrades in place through a fixed upgrade code, stops a running gateway first and keeps the start-at-sign-in entry; after an upgrade start the gateway from the Start menu or sign in again; `apt`/`dnf` replace the package; a newer `.pkg` replaces the app). The pairing key and settings live in the user's own folder (`%LOCALAPPDATA%\DMS-Gateway-Data` on Windows, `~/.dms-gateway` elsewhere; owner-only), never inside the installation, so an upgrade or a reinstall stays paired. The Windows `.msi` is the one exception on uninstall: it asks OK / Cancel and then deletes `gateway.properties` (the saved connection) so a reinstall asks for a new code; logs and the spool folder stay. An upgrade keeps the pairing.

**Settings file precedence.** The installed program uses only its own data folder (`%LOCALAPPDATA%\DMS-Gateway-Data`, `~/.dms-gateway`); it never reads a `gateway.properties` from whatever folder it was launched in. A plain `java -jar` run (developers) uses a file named on the command line or in `GATEWAY_CONFIG`, then a saved pairing, and only if neither exists a `gateway.properties` in the current folder, as before.

**Uninstall.** First run `DMS-Gateway --remove-autostart` as the user who paired it (removes the sign-in entry and nothing else), then remove the package: Windows *Settings → Apps → iDocs Gateway*; `sudo apt remove dms-gateway`; `sudo dnf remove dms-gateway`; macOS: drag *DMS-Gateway* from Applications to the Bin (a `.pkg` has no uninstaller). To forget the pairing too, delete that data folder and remove the gateway in DMS (Gateways → Remove, or Revoke to keep its history). **Linux and macOS start-up entries:** a package cannot safely edit every user's home folder, so the entries (systemd user unit, desktop autostart file, LaunchAgent) all run a small script, `~/.dms-gateway/start-gateway.sh`. While the program is installed it starts it; once the package has been removed it deletes only that user's own entries and the script (never the pairing in the same folder) and exits quietly, at that user's next sign-in. `--remove-autostart` does the same at once. Until that sign-in the leftover entries are inert. A running gateway is not stopped by `apt`/`dnf`/macOS and keeps running until the user signs out. **This behaviour is unit-tested (the script is executed against a missing and a present program) but has not yet been exercised on a real Linux or macOS machine.**

**Code signing - owner action needed.** None of the installers is signed today.

- Windows: sign the `.msi` with an organisation code-signing certificate (EV avoids the SmartScreen warning at once; a standard one builds reputation). Without it Windows warns *Unknown publisher*.
- macOS: the `.pkg` needs a *Developer ID Installer* certificate (`MAC_SIGNING_KEY_NAME` makes `package-native.sh` sign it) **and notarisation** (`xcrun notarytool`, then `xcrun stapler staple`), which this repository does not do yet. Without both, Gatekeeper blocks the package until the user opens it from *System Settings → Privacy & Security*.
- Linux: `.deb` and `.rpm` are unsigned; clients verify them with the SHA-256 shown in DMS. Repository or GPG signing is not set up.

**Supported systems.** Build targets, **none confirmed on real machines yet**: Windows 10/11 x64; Ubuntu 22.04 and 24.04, Debian 12 (x64); Rocky Linux 9, RHEL 9, Fedora (x64); macOS 12 or newer on Intel and on Apple silicon. Linux on ARM and Windows on ARM are **not offered** (nothing is built for them). A system is only to be called supported once its installer has been built and run (see the verification table).

Verify: the Gateways panel lists the gateway as online within about a minute; add a scanner and run *Test connection*.

### Upgrade

Releases are tagged `gateway-vX.Y.Z` (workflow `gateway-release.yml`); the version is shown on the Gateways panel. The protocol has not changed incompatibly: **already-paired gateways keep working with a newer DMS**, and a newer gateway works against the same key. To upgrade, install the new native installer over the old one (see *Install → Upgrade*); settings and key live in the user's own folder and are kept. A job in flight when it stops expires rather than being scanned twice; completed scans waiting in the spool are uploaded after the restart without duplicates.

### Troubleshooting

| Symptom | Likely cause | Do |
|---|---|---|
| Gateway offline | PC off/asleep, gateway not running, no outbound HTTPS to DMS, key rotated or gateway switched off | Check the PC and `gateway.log` in the install folder; `curl -I https://<dms>`; on the page check the gateway is switched on; re-run setup if the key was rotated |
| Pairing says the code is invalid | Expired (10 min), already used, mistyped, or too many wrong tries from this address (wait 10 min) | Make a new code |
| Scanner unreachable | Wrong or changed IP, scanner asleep, different VLAN | Give the scanner a fixed IP; open `http://<ip>/eSCL/ScannerCapabilities` from the gateway PC |
| Not a compatible scanner | Printer, or no eSCL | Use scan-to-folder or Upload PDF |
| Driver or helper missing | USB helper command not found on the gateway PC | Install it, fix `usb.<id>.command`, restart the gateway |
| Direct scanning unavailable / DIRECT_TARGET_NOT_APPROVED | No approved range for this organisation or the IP is outside it | Platform admin approves the range; or use a gateway |
| Scan-to-folder files never arrive | Wrong folder or label, source switched off, file still being written | Check the source's *last file* line on the page and `watch.N.*` in the gateway settings; the gateway waits until a file stops growing |
| Windows warns when starting | Package not code-signed | Sign it, or click *More info → Run anyway* |

### Removal

1. In DMS, **switch the gateway off** (its key stops working on the next request; this is what to do for any gateway that has ever scanned) - or delete it, which is only allowed for a gateway with no scan history and also removes its scanners and watched folders. Move scanners you want to keep to another gateway first.
2. **Windows:** uninstall **DMS-Gateway** in Settings > Apps (or `msiexec /x DMS-Gateway-<v>-windows.msi`). The uninstall stops a running gateway, removes the program, shortcuts and the start-at-sign-in entry, asks OK / Cancel first (Cancel keeps everything), and **deletes the saved pairing** (`gateway.properties`), so a reinstall shows the pairing window and needs a new code. To also remove logs and the spool, delete `%LOCALAPPDATA%\DMS-Gateway-Data`; remove the gateway in Administration > Scanners > Gateways. **Linux/macOS:** stop and disable the unit/agent and delete `~/.dms-gateway`.

## Verification status

Each result below is exactly one of: **automated** (runs in CI/locally, no devices), **simulated** (a fake scanner or DMS stands in), **real hardware** (a physical scanner and a real gateway PC), **blocked** (could not be done here). Nothing in the *real hardware* column has been done yet.

| Area | Automated | Simulated | Real hardware |
|---|---|---|---|
| Tenant isolation (scanners, gateways, pairing codes, sources, checks, jobs) | yes | n/a | n/a |
| Roles: staff / scanner manager / tenant admin / platform admin | yes | n/a | n/a |
| Address rules and SSRF (IP tricks, ranges, direct approval) | yes | n/a | n/a |
| Pairing expiry, single use, throttling, hashed storage; revoke, rotate, reconnect | yes | n/a | n/a |
| Gateway reassignment, gateway-version endpoint | yes | n/a | n/a |
| Duplicate upload prevention, partial scans, offline/lease recovery, one job per scanner | yes | gateway tests use a fake DMS and fake scanner | **not done** |
| eSCL scanning (network scanner) | no | fake eSCL server in gateway tests | **not done** |
| USB scanning (SANE/WIA/TWAIN helper) | no | fake helper command | **not done** |
| Scan-to-folder from a real panel / vendor app | folder watcher unit tests | files copied in by tests | **not done** |
| Download list and download (verified files only, byte-exact, audited, staff refused, no path tricks) | yes | n/a | n/a |
| Version/system reporting and "update available" | yes (backend + comparison logic) | n/a | n/a |
| Autostart entries: file contents for systemd / launchd / desktop (unit tests); Windows `Run` entry created, verified and removed on a real PC | yes | Windows: yes (packaged exe, see below) | Linux/macOS **not done**; an actual sign-out/sign-in cycle **not done** on any OS |
| Native-installer-only download rule (msi/deb/rpm/pkg; zip, tar.gz, jar, cmd refused even with a valid checksum; kind/OS/CPU rules) | yes (unit + integration, written; integration run pending) | n/a | n/a |
| `release-manifest.py` lists only native installers | yes (Python tests) | n/a | n/a |
| Autostart removal (`--remove-autostart`) file list | yes | n/a | **not done** on any OS |
| `.msi` (Windows 11 x64) | yes (`windows-msi-smoke.ps1`: 18 checks) | **yes** - built with WiX 3.14.1, installed per user without administrator rights, 32 lifecycle checks pass (`backend/scan-gateway/verification/windows-msi-lifecycle-result.txt`); simulated DMS and scanner | not done: Windows 10, a real sign-out/sign-in, a real scanner, SmartScreen behaviour (unsigned) |
| `.deb` / `.rpm` (Linux) | no | no | **not built or run** (CI builds on Ubuntu; the `.rpm` is smoke-tested in a Rocky Linux container; never run yet) |
| `.pkg` (macOS Intel and Apple silicon) | no | no | **not built or run**, **blocked** here (needs a Mac of each CPU; unsigned unless the owner supplies a signing certificate) |

### Hardware validation checklist

Fill one row per device. Record model, firmware, gateway OS and gateway version.

**Network scanner (eSCL)**
- [ ] Add by IP; *Test connection* → "Connection verified". Result: ____
- [ ] *Test scan* → "Test scan succeeded"; nothing appears in any folder. Result: ____
- [ ] From Windows and macOS (or Linux) browsers: folder → Scan → choose it → PDF lands in that folder; link opens; OCR progress shown separately; audit names the user. Result: ____
- [ ] Duplex/feeder/resolution options listed match the device; an unsupported option is refused. Result: ____
- [ ] Open the feeder cover / empty it mid-scan → failure is visible; no partial document filed. Result: ____
- [ ] Two users scan on it at once → second waits or is told it is busy. Result: ____
- [ ] Switch the scanner off → *Scanner unreachable*; on again → *Test connection* passes. Result: ____
- [ ] Stop the gateway → *Gateway offline*; start it → recovers without re-pairing. Result: ____
- [ ] Direct mode only: scanner inside the approved range works; moved outside it is refused. Result: ____

**USB scanner**
- [ ] Helper installed and configured (`usb.<id>.*`); scanner appears by itself. Result: ____
- [ ] *Test connection* verifies the helper; *Test scan* scans one page. Result: ____
- [ ] Rename/remove the helper → *Driver or helper missing* with advice. Result: ____
- [ ] Scan from the browser; the PDF lands in the folder once. Result: ____
- [ ] Gateway runs under the account that has desktop access for the driver (WIA/TWAIN). Result: ____

**Scan-to-folder (scanner panel)**
- [ ] Preset saves PDF to the watched share; file is filed into the mapped folder and type. Result: ____
- [ ] Source shows *Last file filed*; a corrupt or non-PDF file shows *refused* with the reason. Result: ____
- [ ] A multi-page job arriving slowly is filed once, when complete. Result: ____
- [ ] Remove the user's folder permission, scan again → refused and visible. Result: ____
- [ ] Same file dropped twice → one document. Result: ____

**Vendor application**
- [ ] App exports PDF to the watched folder → filed automatically. Result: ____
- [ ] App that cannot export to a folder: *Upload PDF* in the DMS folder works. Result: ____

**Gateway package**
- [ ] `.msi` on a clean Windows 10 PC and a second Windows 11 PC, per-user install, no Java present: installs, pairing window opens from the Start menu, pairing works, autostart works after sign-out/sign-in. Result: Windows 11 PC (development machine): install, pairing window, upgrade, uninstall, reinstall verified 2026-12-11; sign-out/sign-in and Windows 10 still to do
- [ ] `.deb` on Ubuntu 22.04/24.04 and Debian 12; `.rpm` on Rocky/RHEL 9 and Fedora: installs, menu entry opens the pairing window, headless `--pair --autostart` works, survives a reboot. Result: ____
- [ ] `.pkg` on an Intel Mac and on an Apple-silicon Mac (each its own package): installs, pairing window opens, LaunchAgent starts it at sign-in. Result: ____
- [ ] Linux and macOS systemd/launchd units survive a reboot. Result: ____
- [ ] Upgrade over an older gateway keeps it paired. Result: ____
- [ ] Removal steps leave no key or task behind. Result: ____

**Timing:** record scan, upload and OCR time separately for representative documents.

## References

- [NAPS2 SDK driver support](https://www.naps2.com/sdk/doc/api/)
- [Microsoft Windows Image Acquisition](https://learn.microsoft.com/en-us/windows/win32/wia/-wia-startpage)
