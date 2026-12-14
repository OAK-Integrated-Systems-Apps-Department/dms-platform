// @vitest-environment node
import { NextRequest } from "next/server"
import { afterEach, describe, expect, it, vi } from "vitest"

import { proxy } from "./proxy"

const ORIGIN = "http://dms.test"
const COOKIE = "dms_access_token=a.b.c"

function backendReturns(roles: string[], permissions: string[] | "down") {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => {
      if (permissions === "down") throw new TypeError("fetch failed")
      const body = String(url).endsWith("/platform-roles") ? roles : { permissions }
      return new Response(JSON.stringify(body), { status: 200 })
    })
  )
}
const get = (path: string, cookie = COOKIE) =>
  proxy(new NextRequest(`${ORIGIN}${path}`, { headers: cookie ? { cookie } : {} }))

afterEach(() => vi.unstubAllGlobals())

describe("proxy - real HTTP status for a direct visit", () => {
  it("answers 403 (a rewrite to the Access Denied page, address unchanged) when the permission is missing", async () => {
    backendReturns(["MEMBER"], [])
    const r = await get("/documents/review")
    expect(r.status).toBe(403)
    expect(r.headers.get("x-middleware-rewrite")).toBe(`${ORIGIN}/access-denied`)
    expect(r.headers.get("cache-control")).toBe("no-store")
  })

  it("lets an authorized visit through with the normal status", async () => {
    backendReturns(["MEMBER"], ["os.review-ocr-exceptions.view-queue"])
    const r = await get("/documents/review")
    expect(r.status).toBe(200)
    expect(r.headers.get("x-middleware-next")).toBe("1")
  })

  it("answers 503, not 403 and not 200, when permissions cannot be established", async () => {
    backendReturns(["MEMBER"], "down")
    const r = await get("/documents/review")
    expect(r.status).toBe(503)
    expect(r.headers.get("x-middleware-rewrite")).toBe(`${ORIGIN}/access-unavailable`)
  })

  it("does not call the backend for open areas, client-side navigation (_rsc) or signed-out visits", async () => {
    backendReturns(["MEMBER"], [])
    await get("/inbox")
    await get("/documents/review?_rsc=abc")
    const signedOut = await get("/documents/review", "")
    expect(fetch).not.toHaveBeenCalled()
    expect(signedOut.status).toBe(307) // the existing redirect to /login
  })
})
