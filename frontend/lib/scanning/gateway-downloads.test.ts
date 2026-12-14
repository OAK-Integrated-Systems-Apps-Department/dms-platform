import { describe, expect, it } from "vitest"

import type { GatewayPackageDto } from "@/lib/scanning/api"
import {
  compareVersions,
  detectLinuxFormat,
  detectOs,
  formatSize,
  instructionsFor,
  isNativeInstaller,
  packageTitle,
  recommended,
  updateAvailable,
} from "@/lib/scanning/gateway-downloads"

const pkg = (over: Partial<GatewayPackageDto>): GatewayPackageDto => ({
  id: "f",
  os: "windows",
  arch: "x64",
  kind: "msi",
  sizeBytes: 1,
  sha256: "0".repeat(64),
  bundlesJava: true,
  ...over,
})

describe("detectOs", () => {
  it("recognises the three desktop systems and ignores phones", () => {
    expect(
      detectOs("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120")
    ).toBe("windows")
    expect(
      detectOs("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605")
    ).toBe("macos")
    expect(detectOs("Mozilla/5.0 (X11; Linux x86_64) Firefox/120")).toBe(
      "linux"
    )
    expect(
      detectOs("Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile")
    ).toBeNull()
    expect(
      detectOs("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X)")
    ).toBeNull()
    expect(detectOs("")).toBeNull()
  })
})

describe("versions", () => {
  it("compares numerically, not as text", () => {
    expect(compareVersions("1.10.0", "1.9.0")).toBe(1)
    expect(compareVersions("1.2", "1.2.0")).toBe(0)
    expect(compareVersions("v2.0.0", "1.9.9")).toBe(1)
  })
  it("sorts a pre-release before its release, and gives up on non-versions", () => {
    expect(compareVersions("1.4.0-rc1", "1.4.0")).toBe(-1)
    expect(compareVersions("unknown", "1.0.0")).toBeNull()
  })
  it("flags an update only for a real older release", () => {
    expect(updateAvailable("1.2.0", "1.3.0")).toBe(true)
    expect(updateAvailable("1.3.0", "1.3.0")).toBe(false)
    expect(updateAvailable("1.4.0", "1.3.0")).toBe(false)
    expect(updateAvailable("0.0.1-SNAPSHOT", "1.3.0")).toBe(false)
    expect(updateAvailable(null, "1.3.0")).toBe(false)
    expect(updateAvailable("1.0.0", undefined)).toBe(false)
  })
})

describe("presentation", () => {
  it("formats sizes", () => {
    expect(formatSize(512)).toBe("512 B")
    expect(formatSize(26_399_247)).toBe("25.2 MB")
    expect(formatSize(300 * 1024 * 1024)).toBe("300 MB")
  })
  const ALL = [
    pkg({ id: "m", kind: "msi" }),
    pkg({ id: "d", os: "linux", kind: "deb" }),
    pkg({ id: "r", os: "linux", kind: "rpm" }),
    pkg({ id: "a", os: "macos", arch: "arm64", kind: "pkg" }),
    pkg({ id: "i", os: "macos", arch: "x64", kind: "pkg" }),
  ]
  it("recommends only what it can be sure of", () => {
    expect(recommended(ALL, "windows")?.id).toBe("m")
    expect(recommended(ALL, "linux", "deb")?.id).toBe("d")
    expect(recommended(ALL, "linux", "rpm")?.id).toBe("r")
    expect(recommended(ALL, "linux")).toBeNull() // distribution unknown: do not guess
    expect(recommended(ALL, "macos")).toBeNull() // Apple silicon or Intel: a browser cannot tell
    expect(recommended(ALL, null)).toBeNull()
    expect(recommended([], "windows")).toBeNull()
    expect(recommended([pkg({ id: "m", kind: "msi" })], "macos")).toBeNull()
  })
  it("never recommends a portable file, even if the server listed one", () => {
    expect(recommended([pkg({ id: "z", kind: "zip" })], "windows")).toBeNull()
    expect(
      recommended(
        [pkg({ id: "t", os: "linux", kind: "tar.gz" })],
        "linux",
        "deb"
      )
    ).toBeNull()
    expect(isNativeInstaller(pkg({ kind: "zip" }))).toBe(false)
    expect(isNativeInstaller(pkg({ kind: "jar" }))).toBe(false)
    expect(isNativeInstaller(pkg({ kind: "msi" }))).toBe(true)
  })
  it("reads the Linux family from the browser only when it says so", () => {
    expect(
      detectLinuxFormat(
        "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:120.0) Firefox/120"
      )
    ).toBe("deb")
    expect(
      detectLinuxFormat(
        "Mozilla/5.0 (X11; Fedora; Linux x86_64; rv:120.0) Firefox/120"
      )
    ).toBe("rpm")
    expect(
      detectLinuxFormat("Mozilla/5.0 (X11; Linux x86_64) Chrome/120")
    ).toBeNull()
  })
  it("titles each installer by what it is for", () => {
    expect(packageTitle(pkg({}))).toBe("Windows installer (.msi)")
    expect(packageTitle(pkg({ os: "linux", kind: "deb" }))).toContain(
      "Ubuntu / Debian"
    )
    expect(packageTitle(pkg({ os: "linux", kind: "rpm" }))).toMatch(
      /Rocky.*RHEL.*Fedora/
    )
    expect(
      packageTitle(pkg({ os: "macos", arch: "arm64", kind: "pkg" }))
    ).toContain("Apple silicon")
    expect(
      packageTitle(pkg({ os: "macos", arch: "x64", kind: "pkg" }))
    ).toContain("Intel")
  })
  it("instructions cover install, pairing, upgrade and removal, and never send the client to Java, GitHub or a portable file", () => {
    for (const p of ALL) {
      const text = instructionsFor(p).join(" ")
      expect(text, p.id).toMatch(/Connect an office/)
      expect(text, p.id).toMatch(/upgrade/i)
      expect(text, p.id).toMatch(/remove|Uninstall/i)
      expect(text, p.id).toMatch(/Java is included|includes Java/)
      expect(text, p.id).not.toMatch(
        /install Java|java -jar|github|\.zip|tar\.gz|\.jar|\.cmd/i
      )
    }
    expect(instructionsFor(ALL[0]).join(" ")).toMatch(
      /no administrator is needed/
    )
    expect(instructionsFor(ALL[1]).join(" ")).toMatch(/sudo apt/)
    expect(instructionsFor(ALL[2]).join(" ")).toMatch(/sudo dnf/)
    expect(instructionsFor(ALL[3]).join(" ")).toMatch(/administrator password/)
  })
})
