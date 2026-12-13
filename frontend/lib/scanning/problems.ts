import type { CheckDto, ScannerDto } from "@/lib/scanning/api"

/** What an administrator is told about a failed check: what it means, and the one thing to do next. */
export interface Problem {
  title: string
  advice: string
}

const PROBLEMS: Record<string, Problem> = {
  GATEWAY_OFFLINE: {
    title: "Gateway offline",
    advice:
      "The program that talks to this scanner is not connected. Check that its PC is on and the gateway app is running (it starts with Windows). It reconnects by itself within a minute.",
  },
  SCANNER_UNREACHABLE: {
    title: "Scanner unreachable",
    advice:
      "The gateway could not reach the scanner. Check it is switched on, on the same network as the gateway, and that the IP address is right (printers often change address - give it a fixed one).",
  },
  PROTOCOL_INCOMPATIBLE: {
    title: "Not a compatible scanner",
    advice:
      "Something answered at this address, but not as a network (eSCL/AirScan) scanner. It may be a printer or an older model. Use scan-to-folder from its panel, or upload the PDF in DMS.",
  },
  DRIVER_MISSING: {
    title: "Driver or helper missing",
    advice:
      "The scanning helper for this USB scanner is not installed on the gateway PC. Install it there, or send scans through scan-to-folder instead.",
  },
  ADAPTER_UNAVAILABLE: {
    title: "No adapter for this scanner",
    advice:
      "This gateway cannot drive that kind of scanner. Network eSCL scanners and USB helpers set up on the gateway PC are supported; any other scanner can use scan-to-folder.",
  },
  DEVICE_BUSY: {
    title: "Scanner busy",
    advice: "Someone is scanning with it right now. Try again in a moment.",
  },
  SCANNER_BUSY: {
    title: "Scanner busy",
    advice: "Someone is scanning with it right now. Try again in a moment.",
  },
  DIRECT_TARGET_NOT_APPROVED: {
    title: "Network not approved for direct scanning",
    advice:
      "The server may only scan directly from networks your platform administrator approved. Ask them to approve this network, or connect an office gateway instead.",
  },
  UNSUPPORTED_SETTING: {
    title: "Scanner refused the test settings",
    advice:
      "The scanner does not support the settings used for the test. Try a real scan with a setting it lists.",
  },
  TEST_SCAN_FAILED: {
    title: "Test scan failed",
    advice:
      "The scanner answered but did not finish scanning. Check for a paper jam or an empty feeder, then try again.",
  },
}

export function problemFor(code: string | null): Problem {
  return (
    (code && PROBLEMS[code]) || {
      title: "The check did not pass",
      advice:
        "Try again. If it keeps failing, check the scanner and the gateway, or use scan-to-folder instead.",
    }
  )
}

export type Standing =
  | { kind: "none" }
  | { kind: "running" }
  | { kind: "verified" }
  | { kind: "scanned" }
  | { kind: "problem"; problem: Problem; detail: string | null; test: boolean }

/** The scanner's most recent check, in the words the page uses - verified and test-scanned are never conflated. */
export function standingOf(scanner: Pick<ScannerDto, "lastCheck">): Standing {
  const c: CheckDto | null = scanner.lastCheck
  if (!c) return { kind: "none" }
  if (c.state === "pending" || c.state === "running") return { kind: "running" }
  if (c.state === "passed")
    return { kind: c.kind === "test_scan" ? "scanned" : "verified" }
  return {
    kind: "problem",
    problem: problemFor(c.errorCode),
    detail: c.message,
    test: c.kind === "test_scan",
  }
}
