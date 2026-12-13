import { render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { RouteAccessBoundary } from "@/components/layout/route-access-boundary"
import { PermissionCodes } from "@/lib/auth/permission-codes"

const s = vi.hoisted(() => ({
  path: "/documents/review",
  perms: [] as string[],
  loading: false,
  pending: false,
  platform: false,
  tenant: false,
  mounted: vi.fn(),
}))
vi.mock("next/navigation", () => ({ usePathname: () => s.path, useRouter: () => ({ replace: vi.fn(), back: vi.fn(), push: vi.fn() }) }))
vi.mock("@/lib/auth/use-permissions", () => ({ usePermissions: () => ({ permissions: s.perms, isLoading: s.loading }) }))
vi.mock("@/lib/auth/use-current-user", () => ({
  useCurrentUser: () => ({ isPending: s.pending, isError: false, refetch: vi.fn() }),
}))
vi.mock("@/lib/auth/use-is-platform-admin", () => ({
  useIsPlatformAdmin: () => ({ isPending: s.pending, isError: false, isPlatformAdmin: s.platform }),
}))
vi.mock("@/lib/auth/use-is-tenant-admin", () => ({
  useIsTenantAdmin: () => ({ isPending: s.pending, isTenantAdmin: s.tenant }),
}))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => <div data-testid="shell">{children}</div>,
}))

function Page() {
  s.mounted() // stands for the page's data hooks
  return <p>the page</p>
}
const ui = () => (
  <RouteAccessBoundary>
    <Page />
  </RouteAccessBoundary>
)

describe("RouteAccessBoundary - unauthorized pages never mount", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    Object.assign(s, { path: "/documents/review", perms: [], loading: false, pending: false, platform: false, tenant: false })
  })

  it("denied: the 403 shows inside the layout and the page is never mounted (so it never fetches)", () => {
    render(ui())
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
    expect(s.mounted).not.toHaveBeenCalled()
  })

  it("loading: neither the page nor the 403 - no flash of restricted content", () => {
    s.loading = true
    s.pending = true
    render(ui())
    expect(screen.queryByText("the page")).not.toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
    expect(s.mounted).not.toHaveBeenCalled()
  })

  it("allowed by a custom role's permission: the page mounts", () => {
    s.perms = [PermissionCodes.OS_REVIEW_VIEW_QUEUE]
    render(ui())
    expect(screen.getByText("the page")).toBeInTheDocument()
  })

  it("covers nested addresses under the area", () => {
    s.path = "/documents/review/deep/er"
    render(ui())
    expect(s.mounted).not.toHaveBeenCalled()
  })

  it("platform-only areas: a tenant admin is refused, a platform admin is let in", () => {
    s.path = "/admin/organisations"
    s.tenant = true
    const first = render(ui())
    expect(s.mounted).not.toHaveBeenCalled()
    first.unmount()
    s.tenant = false
    s.platform = true
    render(ui())
    expect(screen.getByText("the page")).toBeInTheDocument()
  })

  it("areas open to every signed-in user, and public pages, are never held back", () => {
    s.path = "/inbox"
    render(ui())
    expect(screen.getByText("the page")).toBeInTheDocument()
  })

  it("revoking the permission while the page is open replaces it with the 403 (and unmounts it)", () => {
    s.perms = [PermissionCodes.OS_REVIEW_VIEW_QUEUE]
    const { rerender } = render(ui())
    expect(screen.getByText("the page")).toBeInTheDocument()
    s.perms = []
    rerender(ui())
    expect(screen.queryByText("the page")).not.toBeInTheDocument()
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
  })
})
