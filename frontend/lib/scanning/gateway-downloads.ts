import type { GatewayPackageDto } from "@/lib/scanning/api"

export type DesktopOs = "windows" | "linux" | "macos"

/** The administrator's own computer, from the browser - only to put the likely package first. Phones and tablets: null. */
export function detectOs(userAgent: string): DesktopOs | null {
  const ua = userAgent.toLowerCase()
  if (/android|iphone|ipad|ipod/.test(ua)) return null
  if (ua.includes("windows")) return "windows"
  if (ua.includes("mac os x") || ua.includes("macintosh")) return "macos"
  if (ua.includes("linux") || ua.includes("x11")) return "linux"
  return null
}

export type LinuxFormat = "deb" | "rpm"

/** Which Linux installer fits, when the browser says which distribution it runs on (many do not): null means "do not guess". */
export function detectLinuxFormat(userAgent: string): LinuxFormat | null {
  const ua = userAgent.toLowerCase()
  if (/ubuntu|debian|linux mint|pop!_os|elementary/.test(ua)) return "deb"
  if (/fedora|red hat|rhel|centos|rocky|almalinux|alma linux/.test(ua))
    return "rpm"
  return null
}

function parts(version: string): { nums: number[]; pre: boolean } | null {
  const m = /^v?(\d+(?:\.\d+){0,3})(?:[-+](.+))?$/.exec(version.trim())
  if (!m) return null
  return { nums: m[1].split(".").map(Number), pre: m[2] !== undefined }
}

/** -1, 0 or 1; null when either is not a version (a snapshot or "unknown" is never "older"). A pre-release sorts before its release. */
export function compareVersions(a: string, b: string): number | null {
  const x = parts(a)
  const y = parts(b)
  if (!x || !y) return null
  for (let i = 0; i < Math.max(x.nums.length, y.nums.length); i++) {
    const d = (x.nums[i] ?? 0) - (y.nums[i] ?? 0)
    if (d !== 0) return d < 0 ? -1 : 1
  }
  if (x.pre !== y.pre) return x.pre ? -1 : 1
  return 0
}

/** Only a real, newer release counts: a development build (0.0.1-SNAPSHOT) or an unknown version is never flagged. */
export function updateAvailable(
  running: string | null | undefined,
  latest: string | null | undefined
): boolean {
  if (!running || !latest || /snapshot/i.test(running)) return false
  return compareVersions(running, latest) === -1
}

export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  const mb = bytes / (1024 * 1024)
  if (mb < 1) return `${(bytes / 1024).toFixed(0)} KB`
  return mb < 100 ? `${mb.toFixed(1)} MB` : `${mb.toFixed(0)} MB`
}

export const OS_LABEL: Record<string, string> = {
  windows: "Windows",
  linux: "Linux",
  macos: "macOS",
}

/** The installer kinds clients are ever offered. Anything else the server might list is not shown. */
export const NATIVE_KINDS = ["msi", "deb", "rpm", "pkg"] as const

export function isNativeInstaller(p: GatewayPackageDto): boolean {
  return (NATIVE_KINDS as readonly string[]).includes(p.kind)
}

export function packageTitle(p: GatewayPackageDto): string {
  switch (p.kind) {
    case "msi":
      return "Windows installer (.msi)"
    case "deb":
      return "Ubuntu / Debian (.deb)"
    case "rpm":
      return "Rocky Linux / RHEL / Fedora (.rpm)"
    case "pkg":
      return p.arch === "arm64"
        ? "macOS, Apple silicon (.pkg)"
        : "macOS, Intel (.pkg)"
    default:
      return `${OS_LABEL[p.os] ?? p.os} (${p.kind})`
  }
}

/**
 * The installer to suggest for this computer, or null when there is no clear one: a Mac (Apple silicon and Intel cannot be
 * told apart from a browser) and a Linux PC whose distribution the browser does not reveal are left for the person to pick.
 */
export function recommended(
  packages: GatewayPackageDto[],
  os: DesktopOs | null,
  linux: LinuxFormat | null = null
): GatewayPackageDto | null {
  if (!os) return null
  const mine = packages.filter((p) => p.os === os && isNativeInstaller(p))
  if (os === "windows") return mine.find((p) => p.kind === "msi") ?? null
  if (os === "linux")
    return linux ? (mine.find((p) => p.kind === linux) ?? null) : null
  return mine.length === 1 ? mine[0] : null
}

const PAIR =
  "In iDocs (Administration > Scanners > Gateways) click Connect a gateway to get a pairing code, then enter the iDocs address and the code in the iDocs Gateway window. The gateway shows as Online on that page within a minute."

/** What to do with a downloaded installer, in the order to do it: install, pair, and later remove. */
export function instructionsFor(p: GatewayPackageDto): string[] {
  switch (p.kind) {
    case "msi":
      return [
        "Run the downloaded .msi on the always-on PC. It installs for the signed-in user, so no administrator is needed, and it includes Java.",
        "Open iDocs Gateway from the Start menu (or the desktop shortcut). The pairing window opens.",
        PAIR,
        'Leave "Start automatically when I sign in" ticked: that is what makes it start by itself after a restart.',
        "The gateway updates itself: when this iDocs has a newer version, the PC installs it by itself within a few hours (never during a scan) and stays paired. To upgrade by hand, run a newer .msi. To remove it, use Settings > Apps > iDocs Gateway > Uninstall; it asks you to confirm and also removes the pairing.",
        "Windows may warn that the publisher is unknown until the installer is signed; choose More info > Run anyway only for a file you downloaded from your own iDocs.",
      ]
    case "deb":
      return [
        "Install it with administrator rights: sudo apt install ./<downloaded file>.deb . Java is included.",
        "Open iDocs Gateway from the applications menu. The pairing window opens. On a PC with no screen run: /opt/DMS-Gateway/bin/DMS-Gateway --pair CODE --url https://your-dms --autostart (dpkg -L dms-gateway shows the exact path).",
        PAIR,
        'Leave "Start automatically when I sign in" ticked so it starts after a restart.',
        "To upgrade, install a newer .deb the same way: the gateway stays paired. To remove it, first run DMS-Gateway --remove-autostart as the user who paired it, then sudo apt remove dms-gateway.",
      ]
    case "rpm":
      return [
        "Install it with administrator rights: sudo dnf install ./<downloaded file>.rpm . Java is included.",
        "Open iDocs Gateway from the applications menu. The pairing window opens. On a PC with no screen run: /opt/DMS-Gateway/bin/DMS-Gateway --pair CODE --url https://your-dms --autostart (rpm -ql dms-gateway shows the exact path).",
        PAIR,
        'Leave "Start automatically when I sign in" ticked so it starts after a restart.',
        "To upgrade, install a newer .rpm the same way: the gateway stays paired. To remove it, first run DMS-Gateway --remove-autostart as the user who paired it, then sudo dnf remove dms-gateway.",
      ]
    case "pkg":
      return [
        `Open the downloaded .pkg and follow the installer (it asks for an administrator password). This is the ${p.arch === "arm64" ? "Apple silicon (M1 and newer)" : "Intel"} build; check Apple menu > About This Mac if unsure. Java is included.`,
        "Open iDocs Gateway from Applications. The pairing window opens.",
        PAIR,
        'Leave "Start automatically when I sign in" ticked so it starts after a restart.',
        "To upgrade, open a newer .pkg: the gateway stays paired. To remove it, first run DMS-Gateway --remove-autostart (inside the app's Contents/MacOS folder), then drag the app from Applications to the Bin.",
        "macOS may say the developer cannot be verified until the package is signed and notarised; use System Settings > Privacy & Security > Open Anyway only for a file you downloaded from your own iDocs.",
      ]
    default:
      return [
        "Use the installer for your operating system from the list.",
        PAIR,
      ]
  }
}
