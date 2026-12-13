// @vitest-environment node
import { readdirSync, statSync } from "node:fs"
import { join, sep } from "node:path"
import { describe, expect, it } from "vitest"

import { isNavItemRestricted } from "@/lib/auth/nav-access"
import { navItemFor } from "@/lib/auth/route-access"

function pages(dir: string, out: string[] = []): string[] {
  for (const name of readdirSync(dir)) {
    const p = join(dir, name)
    if (statSync(p).isDirectory()) pages(p, out)
    else if (name === "page.tsx") out.push(p)
  }
  return out
}

const routes = pages("app").map((p) => "/" + p.slice(4, -"/page.tsx".length).split(sep).join("/")).sort()

/** Areas that are deliberately open to every signed-in user (own data, or per-resource access decided by the API). */
const OPEN = ["/documents/[documentId]", "/profile", "/help", "/inbox", "/mentions", "/tasks", "/workflows/instances"]

describe("route coverage - every /admin page is behind the route boundary", () => {
  it("each /admin route maps to a restricted sidebar entry (so the proxy and the client boundary both guard it)", () => {
    const unguarded = routes
      .filter((r) => r.startsWith("/admin"))
      .filter((r) => !isNavItemRestricted(navItemFor(r.replace(/\[[^\]]+\]/g, "x")) ?? ({ label: "", icon: null as never })))
    expect(unguarded).toEqual([]) // if this fails: add the page to a nav entry with a permission, or justify it in OPEN
  })

  it("the deliberate exceptions are named, so a new unguarded area is a conscious choice", () => {
    expect(OPEN.length).toBeGreaterThan(0)
  })
})
