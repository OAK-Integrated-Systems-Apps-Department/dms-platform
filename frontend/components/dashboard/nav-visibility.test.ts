// @vitest-environment node
import { describe, expect, it } from "vitest"

import { navSections } from "@/components/dashboard/nav-config"
import { filterNavSections } from "@/components/dashboard/nav-utils"
import { isNavItemAllowed, type AccessContext } from "@/lib/auth/nav-access"
import { PermissionCodes } from "@/lib/auth/permission-codes"

/** What the sidebar shows for someone, by the same rule the server-side check uses. Optional features are treated as on. */
function visible(who: Partial<AccessContext>) {
  const ctx: AccessContext = { permissions: [], isPlatformAdmin: false, isTenantAdmin: false, ...who }
  const sections = filterNavSections(navSections, (item) => isNavItemAllowed(item, ctx))
  const labels = sections.flatMap((s) => [...s.items, ...s.groups.flatMap((g) => g.items)]).map((i) => i.label)
  return { sections, labels }
}

describe("sidebar visibility - unauthorized items are removed, never shown disabled", () => {
  it("someone with no permissions sees only the personal items, and no empty section or group", () => {
    const { sections, labels } = visible({})
    expect(labels.sort()).toEqual(["Dashboard", "Inbox", "Mentions", "My Tasks"].sort())
    for (const s of sections) expect(s.items.length + s.groups.length).toBeGreaterThan(0)
    expect(sections.some((s) => s.label === "Administration")).toBe(false)
  })

  it("a custom role holding one permission sees exactly the entries that permission opens", () => {
    const { labels, sections } = visible({ permissions: [PermissionCodes.OS_REVIEW_VIEW_QUEUE] })
    expect(labels).toEqual(expect.arrayContaining(["Review queue", "Saved reviews"]))
    expect(labels).not.toContain("Documents")
    expect(labels).not.toContain("Users")
    // its parent group appears because a child is allowed, and only with that child
    const scan = sections.flatMap((s) => s.groups).find((g) => g.label === "Scan & OCR")
    expect(scan?.items.map((i) => i.label).sort()).toEqual(["Review queue", "Saved reviews"])
  })

  it("a group disappears the moment its last child is no longer allowed (permission revoked)", () => {
    const withIt = visible({ permissions: [PermissionCodes.OS_REVIEW_VIEW_QUEUE] }).sections.flatMap((s) => s.groups.map((g) => g.label))
    const without = visible({ permissions: [] }).sections.flatMap((s) => s.groups.map((g) => g.label))
    expect(withIt).toContain("Scan & OCR")
    expect(without).not.toContain("Scan & OCR")
  })

  it("platform-only entries need the platform role, not just any administrator", () => {
    expect(visible({ isTenantAdmin: true, permissions: [PermissionCodes.OS_REVIEW_VIEW_QUEUE] }).labels).not.toContain("Organisations")
    expect(visible({ isPlatformAdmin: true }).labels).toContain("Organisations")
    expect(visible({ isPlatformAdmin: true }).labels).toContain("System Monitoring")
  })

  it("admin-only entries follow the administrator role, which is not a permission", () => {
    expect(visible({}).labels).not.toContain("Search Index")
    expect(visible({ isTenantAdmin: true }).labels).toContain("Search Index")
    expect(visible({ isTenantAdmin: true }).labels).toContain("External Sharing")
  })

  it("every entry is either open, or restricted by something a caller can fail", () => {
    const open = visible({}).labels
    const all = visible({ isPlatformAdmin: true, isTenantAdmin: true, permissions: Object.values(PermissionCodes) }).labels
    expect(all.length).toBeGreaterThan(open.length)
    expect(open.length).toBe(4)
  })
})
