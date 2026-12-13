import {
  QueryClient,
  QueryClientProvider,
  focusManager,
} from "@tanstack/react-query"
import { act, render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { RouteAccessBoundary } from "@/components/layout/route-access-boundary"
import { ApiError, isNoTenantContext, isSessionExpired } from "@/lib/api-error"
import { bumpIdentityEpoch } from "@/lib/auth/identity-epoch"
import { usePermissionSync } from "@/lib/auth/use-permission-sync"
import { usePermissions } from "@/lib/auth/use-permissions"

type Who = {
  me: "platform" | "ok" | "broken" | "expired"
  roles: string[]
  userId: string
}
const w = vi.hoisted(() => ({
  who: { me: "ok", roles: [], userId: "u1" } as Who,
  meCalls: 0,
  mounts: 0,
  onRender: () => {},
}))

vi.mock("next/navigation", () => ({
  usePathname: () => "/admin/organisations", // platform-administrator-only
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), back: vi.fn() }),
}))
vi.mock("sonner", () => ({
  toast: { info: vi.fn(), error: vi.fn(), success: vi.fn() },
}))
vi.mock("@/lib/api-fetch", () => ({
  apiFetchJson: (url: string) => {
    if (url.endsWith("/users/me")) {
      w.meCalls += 1
      if (w.who.me === "platform")
        return Promise.reject(
          new ApiError(401, "No tenant", "TENANT_CONTEXT_MISSING")
        )
      if (w.who.me === "expired")
        return Promise.reject(new ApiError(401, "Expired"))
      if (w.who.me === "broken")
        return Promise.reject(new ApiError(500, "Boom"))
      return Promise.resolve({
        userId: w.who.userId,
        displayName: "A B",
        permissions: [],
      })
    }
    if (url.endsWith("/users/me/platform-roles")) {
      return w.who.me === "broken"
        ? Promise.reject(new ApiError(500, "Boom"))
        : Promise.resolve(w.who.roles)
    }
    return Promise.resolve(w.who.roles) // /users/{id}/platform-roles
  },
}))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}))

function Page() {
  usePermissions()
  w.onRender()
  return <p>organisations page</p>
}
function App({ sync = false }: { sync?: boolean }) {
  if (sync) usePermissionSync(30) // eslint-disable-line react-hooks/rules-of-hooks
  return (
    <RouteAccessBoundary>
      <Page />
    </RouteAccessBoundary>
  )
}
const client = () =>
  new QueryClient({ defaultOptions: { queries: { retry: false } } })
const wait = (ms: number) =>
  act(async () => void (await new Promise((r) => setTimeout(r, ms))))

beforeEach(() => {
  w.onRender = () => {
    w.mounts += 1
  }
  w.who = { me: "ok", roles: [], userId: "u1" }
  w.meCalls = 0
  w.mounts = 0
})

describe("error classification", () => {
  it("tells a missing tenant apart from an expired session", () => {
    const noTenant = new ApiError(401, "x", "TENANT_CONTEXT_MISSING")
    const expired = new ApiError(401, "x")
    expect(isNoTenantContext(noTenant)).toBe(true)
    expect(isSessionExpired(noTenant)).toBe(false)
    expect(isNoTenantContext(expired)).toBe(false)
    expect(isSessionExpired(expired)).toBe(true)
    expect(
      isNoTenantContext(new ApiError(403, "x", "TENANT_CONTEXT_MISSING"))
    ).toBe(false)
  })
})

describe("platform-only route, by caller", () => {
  it("platform administrator (no tenant profile): the page renders and is mounted once", async () => {
    w.who = { me: "platform", roles: ["PLATFORM_ADMIN"], userId: "" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    expect(await screen.findByText("organisations page")).toBeInTheDocument()
    await wait(300)
    expect(screen.getByText("organisations page")).toBeInTheDocument()
    expect(w.meCalls).toBe(1)
    expect(w.mounts).toBeLessThanOrEqual(3)
  })

  it("tenant administrator: denied, the page never mounts", async () => {
    w.who = { me: "ok", roles: ["TENANT_ADMIN"], userId: "u1" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    expect(
      await screen.findByRole("heading", { name: "Access Denied" })
    ).toBeInTheDocument()
    expect(w.mounts).toBe(0)
  })

  it("ordinary member: denied, the page never mounts", async () => {
    w.who = { me: "ok", roles: ["MEMBER"], userId: "u2" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    expect(
      await screen.findByRole("heading", { name: "Access Denied" })
    ).toBeInTheDocument()
    expect(w.mounts).toBe(0)
  })

  it("an expired session (401 without the tenant code) is never treated as a platform administrator", async () => {
    w.who = { me: "expired", roles: [], userId: "" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    await wait(300)
    expect(screen.queryByText("organisations page")).not.toBeInTheDocument()
    expect(w.meCalls).toBeLessThanOrEqual(2)
  })

  it("a profile failure is terminal: 'unavailable', not denied, and no retry loop", async () => {
    w.who = { me: "broken", roles: [], userId: "" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    await wait(400)
    expect(screen.queryByText("organisations page")).not.toBeInTheDocument()
    expect(
      screen.queryByRole("heading", { name: "Access Denied" })
    ).not.toBeInTheDocument()
    expect(w.meCalls).toBeLessThanOrEqual(2)
  })
})

describe("no loop for a caller without a profile", () => {
  it("the permission watcher does not keep re-requesting a terminal profile answer", async () => {
    w.who = { me: "platform", roles: ["PLATFORM_ADMIN"], userId: "" }
    render(
      <QueryClientProvider client={client()}>
        <App sync />
      </QueryClientProvider>
    )
    await screen.findByText("organisations page")
    await wait(400) // many 30 ms intervals
    expect(w.meCalls).toBeLessThanOrEqual(2)
  })

  it("a window-focus re-read does not swap the page for the loading state", async () => {
    w.who = { me: "platform", roles: ["PLATFORM_ADMIN"], userId: "" }
    render(
      <QueryClientProvider client={client()}>
        <App />
      </QueryClientProvider>
    )
    await screen.findByText("organisations page")
    const before = w.mounts
    await act(async () => {
      focusManager.setFocused(false)
      focusManager.setFocused(true)
    })
    await wait(200)
    expect(screen.getByText("organisations page")).toBeInTheDocument()
    expect(screen.queryByText("Checking your access…")).not.toBeInTheDocument()
    expect(w.mounts - before).toBeLessThanOrEqual(2) // re-render, not a remount storm
  })
})

describe("identity switches", () => {
  it("platform administrator replaced by a tenant admin after an identity change: access is re-decided, not carried over", async () => {
    w.who = { me: "platform", roles: ["PLATFORM_ADMIN"], userId: "" }
    const qc = client()
    const view = render(
      <QueryClientProvider client={qc}>
        <App />
      </QueryClientProvider>
    )
    await screen.findByText("organisations page")
    // the signed-in identity changes (sign-out/in): caches cleared, epoch bumped, next answers are the new person's
    w.who = { me: "ok", roles: ["TENANT_ADMIN"], userId: "u1" }
    await act(async () => {
      bumpIdentityEpoch()
      qc.clear()
      // the app then navigates, which remounts the screen
      view.rerender(
        <QueryClientProvider client={qc}>
          <App key="after-switch" />
        </QueryClientProvider>
      )
    })
    expect(
      await screen.findByRole("heading", { name: "Access Denied" })
    ).toBeInTheDocument()
    expect(screen.queryByText("organisations page")).not.toBeInTheDocument()
  })
})
