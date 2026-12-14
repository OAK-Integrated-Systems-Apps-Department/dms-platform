import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { RouteAccessBoundary } from "@/components/layout/route-access-boundary"
import { ApiError } from "@/lib/api-error"
import { usePermissions } from "@/lib/auth/use-permissions"

const calls = vi.hoisted(() => ({ me: 0 }))

vi.mock("next/navigation", () => ({
  usePathname: () => "/admin/organisations",
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), back: vi.fn() }),
}))
vi.mock("@/lib/api-fetch", () => ({
  apiFetchJson: (url: string) => {
    if (url.endsWith("/users/me")) {
      calls.me += 1
      return Promise.reject(new ApiError(401, "No tenant", "TENANT_CONTEXT_MISSING"))
    }
    return Promise.resolve(["PLATFORM_ADMIN"])
  },
}))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
}))

/** Like the real Organisations page, its own components read the current user (permissions). */
function Page() {
  usePermissions()
  return <p>organisations page</p>
}

describe("a platform administrator (no local profile) on a platform-only route", () => {
  beforeEach(() => {
    calls.me = 0
  })

  it("is allowed in, and the profile is not re-requested in a loop", async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    render(
      <QueryClientProvider client={client}>
        <RouteAccessBoundary>
          <Page />
        </RouteAccessBoundary>
      </QueryClientProvider>
    )
    expect(await screen.findByText("organisations page", {}, { timeout: 2000 })).toBeInTheDocument()
    await new Promise((r) => setTimeout(r, 500))
    expect(screen.getByText("organisations page")).toBeInTheDocument()
    expect(calls.me).toBeLessThanOrEqual(2)
  })
})
