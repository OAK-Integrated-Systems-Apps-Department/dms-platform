# DMS office gateway

> **Customers do not use this page.** An office PC installs the gateway from a native installer (`.msi`, `.deb`, `.rpm` or `.pkg`)
> downloaded in Administration > Scanners > Gateways; it carries its own Java and pairs with a one-time code. What follows is for
> developers and for operators who deliberately run the plain JAR or the container on a server.

A small standalone Java 17 program that runs on an always-on machine in the office. It makes only **outbound** HTTPS calls to the DMS. It does three things:

1. **Interactive scans.** It polls the DMS for scan jobs created in the web UI, drives the scanner (eSCL network scanners directly; USB scanners through a command you configure), and uploads the finished PDF.
2. **Watched folders.** It watches export folders (scanner panels, vendor apps) and uploads each finished PDF to the DMS source whose label matches the folder.
3. **Reliable delivery.** Everything waits in a persistent spool until the DMS confirms receipt, and a restart resumes uploads with the same submission id, so a lost response never creates a second document.

It has no dependency on `dms-core`. See `docs/DMS-Scanner-Integration-Guide.md` for the design.

## Build and test

```
cd backend/scan-gateway
../dms-core/mvnw test          # 39 tests, no hardware or internet needed
../dms-core/mvnw package       # target/scan-gateway.jar (runnable fat jar)
```

`test` works offline from the Maven cache used by `dms-core`. `package` needs the shade plugin's dependencies, which may need one online run.

## Setup

1. In the DMS admin area, register a gateway (name, site). The DMS shows the gateway key (`dmsgw_...`) **once**. Copy it immediately; if lost, register again or rotate the key.
2. Create `gateway.properties` (see below). Put the key in the `DMS_GATEWAY_KEY` environment variable rather than in the file.
3. For each watched folder, create a **source** for this gateway in the DMS admin area. Its **label must match `watch.N.label` exactly**. The DMS maps each source to one folder and document type, and a disabled source stops intake without touching the gateway.
4. Scanners appear in the DMS automatically after the first heartbeat (about 30 seconds); you then enable them there.
5. Run: `java -jar scan-gateway.jar /etc/dms-gateway/gateway.properties` (or set `GATEWAY_CONFIG`).

## Configuration reference

Intervals are in seconds and may be fractional.

| Key | Default | Meaning |
|---|---|---|
| `dms.url` | required | DMS base URL, e.g. `https://dms.example.com`. Must be https unless the host is localhost/127.0.0.1 or `dms.allow.insecure=true`. |
| `dms.allow.insecure` | false | Allow plain http to a non-local host (lab use only; the key travels unencrypted). |
| `dms.gateway.key` / env `DMS_GATEWAY_KEY` | required | Gateway credential. The environment variable wins. |
| `spool.dir` | required | Persistent working folder (see Spool). |
| `max.spool.bytes` | 2147483648 | Spool size limit. When reached, no new scan is claimed and no new watched file is taken. |
| `spool.retention.hours` | 0 | 0 deletes a file once the DMS confirms receipt. Greater than 0 keeps delivered files in `done-pending/` that long. |
| `poll.interval.seconds` | 2 | Job polling. A job is only claimed when a scanner is idle and the spool has room. |
| `heartbeat.interval.seconds` | 30 | Heartbeat (scanner list, sources). |
| `lease.renew.seconds` | 20 | Lease renewal during a scan (the DMS lease is 2 minutes; keep this under 30). |
| `upload.timeout.seconds` | 300 | Per-upload timeout. A timeout is retried with the same submission id. |
| `upload.retry.base.seconds` / `upload.retry.max.seconds` | 2 / 300 | Exponential back-off for failed uploads. |
| `unauthorized.backoff.seconds` | 60 | Back-off after `401 GATEWAY_UNAUTHORIZED` (logged as an error; the gateway keeps running). |
| `scan.timeout.seconds` | 300 | Upper limit for one eSCL scan. |
| `escl.scanners` | empty | Comma-separated `Name\|http://host:port/eSCL`. Only these addresses are ever contacted. |
| `escl.prefer.pdf` | true | Ask the device for PDF. Set false to collect JPEG pages and build the PDF in the gateway (needed if a device returns one PDF per page). |
| `escl.discovery` | false | Not supported in this version; `true` is rejected at start-up. |
| `usb.adapters` | empty | Comma-separated ids of USB/command scanners (see below). |
| `watch.N.label` | | Must equal the source label in the DMS. |
| `watch.N.dir` | | Folder to watch (not recursive). |
| `watch.N.stable.seconds` | 10 | A file must be untouched this long before it is taken. |
| `watch.rescan.seconds` | 15 | Periodic rescan, so missed file events recover. |

Example:

```
dms.url=https://dms.example.com
spool.dir=D:/dms-gateway/spool
max.spool.bytes=5368709120

escl.scanners=Front desk|http://192.168.1.50/eSCL, Finance MFP|http://192.168.1.51:80/eSCL

watch.1.label=Finance Vendor Export
watch.1.dir=D:/dms-gateway/exports/finance
watch.1.stable.seconds=10

usb.adapters=desk
usb.desk.type=sane
usb.desk.label=Desk scanner (USB)
usb.desk.device=epson2:libusb:001:004
usb.desk.command=/opt/dms-gateway/sane-scan.sh {device} {resolution} {colorMode} {output}
usb.desk.resolutions=200,300,600
usb.desk.colorModes=gray,color
usb.desk.sources=platen,feeder
usb.desk.duplex=false
usb.desk.timeout.seconds=300
usb.desk.output.kind=pdf
```

## eSCL (AirScan) scanners

Most current network scanners and MFPs speak eSCL. The gateway reads `/ScannerCapabilities`, posts a `ScanSettings` job, fetches `NextDocument` until the device says there are no more pages, and deletes the job. If the device returns JPEG pages the gateway assembles them into one PDF itself (the JPEG bytes are embedded unchanged). A device that returns PDF is passed through untouched. All pages of a job end up in one PDF; if a device returns several separate PDFs the scan fails with `MULTI_PDF_UNSUPPORTED` (set `escl.prefer.pdf=false`). A jam, empty feeder, open cover, lost connection or cancellation fails the job (`PAPER_JAM`, `FEEDER_EMPTY`, `COVER_OPEN`, `DEVICE_UNREACHABLE`, ...). A partial scan is never uploaded.

## USB scanners (command adapter)

USB support is **a command you configure**, one per scanner. The gateway does not contain a driver. The command template is split into arguments once at start-up and run **without a shell**. Only these placeholders exist; each is replaced inside its argument:

`{device}` (the `usb.X.device` value) `{resolution}` `{colorMode}` `{source}` `{duplex}` (`true`/`false`) `{output}` (required)

Values come from the job but are checked against `usb.X.resolutions/colorModes/sources/duplex` before anything runs, so a request outside what you declared is refused. Arguments with spaces can be wrapped in double quotes in the template. The command must exit 0 and leave a complete PDF at `{output}` (`output.kind=pdf`), or write `*.jpg` pages into the directory `{output}` (`output.kind=jpeg-dir`; the gateway builds the PDF). Exit codes 10, 11, 12, 13 map to `FEEDER_EMPTY`, `PAPER_JAM`, `DEVICE_BUSY`, `DEVICE_UNREACHABLE`; any other non-zero code is `SCAN_COMMAND_FAILED`.

- **Linux / SANE:** write a small script around `scanimage --device-name="$1" --resolution="$2" --mode=... --batch=...` that converts the pages to a PDF (for example `img2pdf`) and use `output.kind=pdf`, or let `scanimage --format=jpeg --batch="$out/p%03d.jpg"` write JPEGs and use `jpeg-dir`.
- **Windows / WIA or TWAIN:** use a NAPS2 command line, or a small helper executable (for example a .NET program using the NAPS2 SDK) that writes a PDF to `{output}`. That helper is an **external program chosen per scanner model**; it is not part of this repository. WIA and TWAIN drivers often need an interactive desktop session, so a Windows service running as `LocalSystem` frequently cannot acquire. Run the gateway under a logged-in (auto-logon) user, or in a scheduled task "run only when user is logged on", and test acquisition under that exact account and bitness before rollout.

This adapter was exercised only with a fake command; it has not been tested against real USB hardware.

## Watched folders and vendor-app export setup

1. Create a dedicated empty folder per source (for example `exports/finance`) on the **same volume as `spool.dir`** where possible. Files are then moved atomically; across volumes the gateway copies, fsyncs, then deletes.
2. Point the vendor application or scanner panel's "scan to folder / export" at that folder, format **PDF** (multi-page PDF; one file per document).
3. If the producer can write to a temporary name and rename when done, do it: names ending `.tmp` or starting with `~` or `.` are ignored.
4. The gateway takes a file only when it is `*.pdf`, untouched for `watch.N.stable.seconds`, the same size on two consecutive looks, and a complete PDF (`%PDF-` header and `%%EOF` trailer). It then writes the spool record with a fresh submission id, moves the file into the spool, and uploads it.
5. Identical content in two separate files is two submissions (each file has its own id). A file the DMS refuses (`422`, or a bad/incomplete upload) goes to `spool/error/` with a `.reason` file. A disabled or unregistered source leaves the file where it is (or in `spool/processing/` if it was already claimed) and logs a warning.
6. The DMS records the gateway and source label, not the individual operator. Use the authenticated upload screen where the audit record must name a person.

## Spool

```
spool/incoming/       scratch for scans in progress (wiped at start-up)
spool/processing/     NAME.pdf + NAME.json (submission id, sha256, attempts, state) - owed to the DMS
spool/done-pending/   delivered files kept for spool.retention.hours (if > 0)
spool/error/          NAME.pdf + NAME.json + NAME.reason - needs an administrator
```

After `201`, `200` or `202` the file is deleted (or moved to `done-pending/`). `202` means the antivirus verdict is still pending; the DMS finishes the file itself. Files in `error/` are never retried automatically; fix the cause and move the PDF back into the watched folder, or re-scan. The sidecar of an interactive job holds its lease token, so protect the spool folder: owner-only permissions are applied on Linux; on Windows grant access to the service account only.

## Running as a service

**Linux (systemd)**, `/etc/systemd/system/dms-gateway.service`:

```
[Unit]
Description=DMS office gateway
After=network-online.target

[Service]
User=dmsgateway
Environment=DMS_GATEWAY_KEY=dmsgw_...
ExecStart=/usr/bin/java -jar /opt/dms-gateway/scan-gateway.jar /etc/dms-gateway/gateway.properties
Restart=always
RestartSec=10
UMask=0077

[Install]
WantedBy=multi-user.target
```

Prefer `EnvironmentFile=/etc/dms-gateway/env` (mode 600) over putting the key in the unit file.

**Windows:** use a service wrapper such as WinSW or NSSM that runs `java -jar scan-gateway.jar C:\dms-gateway\gateway.properties`, set `DMS_GATEWAY_KEY` as a service environment variable, and set "restart on failure". For WIA/TWAIN scanners see the desktop-session note above; a scheduled task at logon is often the simplest reliable choice.

**Docker:** see the `Dockerfile` header (network scanners and folders only).

Stop the service normally (SIGTERM / service stop): unsent files stay in the spool and resume on the next start.

## Security notes

- Every request carries `X-Gateway-Key`. The key is scoped by the DMS to this gateway's organisation and site and can be revoked in the admin area. On `401` the gateway logs an error, waits 60 seconds and keeps running; after a key change, update the environment variable and restart the service.
- Only the PDF bytes are sent. Logs contain job ids, source labels and error codes only: never the key, lease tokens or document content.
- https is required for the DMS unless the host is local or `dms.allow.insecure=true`; certificates are verified with the JVM trust store (import your private CA there if needed).
- Only scanner addresses listed in `escl.scanners` are contacted, and a `Location` header from a device is used for its path only, never to reach another host. There is no network discovery in this version.
- USB commands are run without a shell, from a fixed template, with validated values.
- Run the gateway as a dedicated low-privilege account. Keep `gateway.properties`, the spool and the key readable by that account only.
