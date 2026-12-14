import { render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { TenantOnlyGate } from "@/components/auth/tenant-only-gate"

const scope = vi.hoisted(() => ({
  value: { isPending: false, isPlatform: false, isTenant: true },
  mounted: vi.fn(),
}))
vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn(), back: vi.fn(), push: vi.fn() }),
  usePathname: () => "/inbox",
}))
vi.mock("@/lib/auth/use-dashboard-scope", () => ({ useDashboardScope: () => scope.value }))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => <div data-testid="shell">{children}</div>,
}))

function Page() {
  scope.mounted() // stands for the page's data hooks
  return <p>my inbox</p>
}
const ui = () => (
  <TenantOnlyGate>
    <Page />
  </TenantOnlyGate>
)

describe("TenantOnlyGate", () => {
  beforeEach(() => vi.clearAllMocks())

  it("mounts the page for a tenant user", () => {
    scope.value = { isPending: false, isPlatform: false, isTenant: true }
    render(ui())
    expect(screen.getByText("my inbox")).toBeInTheDocument()
  })

  it("never mounts (so never polls from) the page for a platform administrator: shows Access Denied", () => {
    scope.value = { isPending: false, isPlatform: true, isTenant: false }
    render(ui())
    expect(scope.mounted).not.toHaveBeenCalled()
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
  })

  it("never mounts the page, and shows a loading state, while the identity is unresolved", () => {
    scope.value = { isPending: true, isPlatform: false, isTenant: false }
    render(ui())
    expect(scope.mounted).not.toHaveBeenCalled()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
  })
})
