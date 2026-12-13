import { readdirSync, readFileSync, statSync } from "node:fs"
import { join, relative } from "node:path"
import { describe, expect, it, vi } from "vitest"

/**
 * Gateway downloads and pairing live in ONE place: Administration > Scanners > Gateways. These checks read the source so a
 * second download section cannot creep back in (for example into the Add scanner wizard).
 */
const ROOT = join(__dirname, "..", "..")

function sources(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    if (name === "node_modules" || name === ".next") return []
    const path = join(dir, name)
    if (statSync(path).isDirectory()) return sources(path)
    return /\.(ts|tsx)$/.test(name) && !/\.test\./.test(name) ? [path] : []
  })
}

const all = [
  ...sources(join(ROOT, "app")),
  ...sources(join(ROOT, "components")),
  ...sources(join(ROOT, "lib")),
]
const rel = (p: string) => relative(ROOT, p).replaceAll("\\", "/")
const texts = new Map<string, string>() // each file is read once, however many checks look at it
const text = (p: string) => {
  let t = texts.get(p)
  if (t === undefined) {
    t = readFileSync(p, "utf8")
    texts.set(p, t)
  }
  return t
}
const using = (needle: string | RegExp) =>
  all
    .filter((p) => {
      const body = text(p)
      return typeof needle === "string"
        ? body.includes(needle)
        : needle.test(body)
    })
    .map(rel)
    .sort()

vi.setConfig({ testTimeout: 30_000 }) // reads the whole source tree

describe("one gateway download location", () => {
  it("renders the download list in the Gateways panel only", () => {
    const users = using(/<GatewayDownload[\s/>]/).filter(
      (f) => f !== "components/scanning/gateway-download.tsx"
    )
    expect(users).toEqual(["components/scanning/scanner-admin.tsx"])
  })

  it("saves a gateway file from the download list only", () => {
    expect(using("downloadGatewayFile(")).toEqual([
      "components/scanning/gateway-download.tsx",
      "lib/scanning/api.ts",
    ])
  })

  it("has no portable, jar or legacy script download anywhere in the UI code", () => {
    for (const file of all.map(rel).filter((f) => /scanning/.test(f))) {
      const text = readFileSync(join(ROOT, file), "utf8")
      expect(text, file).not.toMatch(
        /setup-package|Install-DMS-Gateway|downloadGatewayPackage|gateway-info|scan-gateway\.jar/
      )
    }
  })

  it("keeps downloading and pairing out of the Add scanner wizard", () => {
    const wizard = readFileSync(
      join(ROOT, "components/scanning/add-scanner-wizard.tsx"),
      "utf8"
    )
    expect(wizard).not.toMatch(
      /gateway-download|GatewayDownload|connect-office|ConnectOffice|createPairingCode|downloadGateway/
    )
    expect(wizard).toMatch(/onSetUpGateway/)
  })

  it("shows pairing in the Gateways panel only", () => {
    const users = using(/<ConnectOffice[\s/>]/).filter(
      (f) => f !== "components/scanning/connect-office.tsx"
    )
    expect(users).toEqual(["components/scanning/scanner-admin.tsx"])
  })
})
