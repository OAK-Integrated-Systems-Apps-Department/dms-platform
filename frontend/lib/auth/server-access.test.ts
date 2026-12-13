// @vitest-environment node
import { describe, expect, it, vi } from "vitest"

import { decideRouteAccess } from "@/lib/auth/server-access"
import { PermissionCodes } from "@/lib/auth/permission-codes"

type Reply = { status: number; body?: unknown } | "network"

/** A fake backend: the two identity endpoints the check reads. */
function backend(replies: { roles: Reply; me: Reply }) {
  const calls: { path: string; cookie: string }[] = []
  const fetcher = vi.fn(async (url: string, init: RequestInit) => {
    const path = new URL(url).pathname
    calls.push({ path, cookie: (init.headers as Record<string, string>).cookie })
    const r = path.endsWith("/platform-roles") ? replies.roles : replies.me
    if (r === "network") throw new TypeError("fetch failed")
    return new Response(JSON.stringify(r.body ?? {}), { status: r.status })
  })
  return { fetcher, calls }
}
const decide = (path: string, b: ReturnType<typeof backend>) =>
  decideRouteAccess(path, "dms_access_token=abc", { base: "http://api.test", fetcher: b.fetcher })
const member = { roles: { status: 200, body: ["MEMBER"] }, me: { status: 200, body: { permissions: [] as string[] } } } as const

const REVIEW = PermissionCodes.OS_REVIEW_VIEW_QUEUE

describe("decideRouteAccess - real permissions decide, in the same terms as the sidebar", () => {
  it("an area open to every signed-in user never calls the backend", async () => {
    const b = backend(member)
    expect(await decide("/inbox", b)).toBe("allow")
    expect(await decide("/tasks", b)).toBe("allow")
    expect(b.fetcher).not.toHaveBeenCalled()
  })

  it("denies a member without the permission, allows one who holds it (custom role, by permission not role name)", async () => {
    expect(await decide("/documents/review", backend(member))).toBe("deny")
    expect(
      await decide("/documents/review", backend({ ...member, me: { status: 200, body: { permissions: [REVIEW] } } }))
    ).toBe("allow")
  })

  it("applies to nested and dynamic addresses under the area", async () => {
    expect(await decide("/documents/review/anything/deeper", backend(member))).toBe("deny")
  })

  it("platform-only areas: refused to a tenant admin, allowed to a platform admin (who has no tenant and no /me)", async () => {
    const tenantAdmin = backend({ roles: { status: 200, body: ["TENANT_ADMIN"] }, me: { status: 200, body: { permissions: [REVIEW] } } })
    expect(await decide("/admin/organisations", tenantAdmin)).toBe("deny")
    const platformAdmin = backend({ roles: { status: 200, body: ["PLATFORM_ADMIN"] }, me: { status: 401 } })
    expect(await decide("/admin/organisations", platformAdmin)).toBe("allow")
  })

  it("forwards the caller's own cookie to the backend and nothing else is shared between calls", async () => {
    const b = backend(member)
    await decide("/documents/review", b)
    expect(b.calls.every((c) => c.cookie === "dms_access_token=abc")).toBe(true)
    const other = backend({ ...member, me: { status: 200, body: { permissions: [REVIEW] } } })
    expect(await decide("/documents/review", other)).toBe("allow")
    expect(await decide("/documents/review", backend(member))).toBe("deny") // no state carried over from the previous caller
  })

  it("fails closed with 'unavailable' - not deny, not allow - when the permission service cannot answer", async () => {
    expect(await decide("/documents/review", backend({ ...member, me: "network" }))).toBe("unavailable")
    expect(await decide("/documents/review", backend({ ...member, roles: { status: 500 } }))).toBe("unavailable")
    expect(await decide("/documents/review", backend({ ...member, me: { status: 503 } }))).toBe("unavailable")
  })

  it("a rejected session is left to the sign-in/refresh flow rather than called a denial", async () => {
    expect(await decide("/documents/review", backend({ ...member, roles: { status: 401 } }))).toBe("unauthenticated")
    expect(await decide("/documents/review", backend({ ...member, me: { status: 401 } }))).toBe("unauthenticated")
  })
})
