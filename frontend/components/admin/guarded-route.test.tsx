import { render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { GuardedRoute } from "@/components/admin/guarded-route"

const state = vi.hoisted(() => ({
  user: { data: undefined as { permissions: string[] } | undefined, isLoading: false, isError: false, refetch: vi.fn() },
  mounted: vi.fn(),
}))
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: vi.fn(), back: vi.fn(), push: vi.fn() }) }))
vi.mock("@/lib/auth/use-current-user", () => ({ useCurrentUser: () => state.user }))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => <div data-testid="shell">{children}</div>,
}))

function Page() {
  state.mounted() // stands for the page's data hooks: must not run before access is decided
  return <p>restricted page</p>
}
const as = (permissions: string[]) => {
  state.user = { data: { permissions }, isLoading: false, isError: false, refetch: vi.fn() }
}
const ui = () => (
  <GuardedRoute permission={["review.view"]} activeLabel="Review Queue">
    <Page />
  </GuardedRoute>
)

describe("GuardedRoute", () => {
  beforeEach(() => vi.clearAllMocks())

  it("mounts the page only for someone who holds the permission", () => {
    as(["review.view"])
    render(ui())
    expect(screen.getByText("restricted page")).toBeInTheDocument()
    expect(state.mounted).toHaveBeenCalled()
  })

  it("shows the 403 inside the layout, and never mounts (so never fetches for) the page, when denied", () => {
    as(["something.else"])
    render(ui())
    expect(screen.getByTestId("shell")).toContainElement(screen.getByRole("heading", { name: "Access Denied" }))
    expect(screen.queryByText("restricted page")).not.toBeInTheDocument()
    expect(state.mounted).not.toHaveBeenCalled()
  })

  it("shows a loading state, not the page and not the 403, while permissions load", () => {
    state.user = { data: undefined, isLoading: true, isError: false, refetch: vi.fn() }
    render(ui())
    expect(screen.queryByText("restricted page")).not.toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
    expect(state.mounted).not.toHaveBeenCalled()
  })

  it("does not say 'denied' when the permissions could not be read", () => {
    state.user = { data: undefined, isLoading: false, isError: true, refetch: vi.fn() }
    render(ui())
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
    expect(state.mounted).not.toHaveBeenCalled()
  })
  it("recovers from the 403 page and mounts the page, without a reload, once the permission is restored", () => {
    as(["something.else"])
    const { rerender } = render(ui())
    expect(state.mounted).not.toHaveBeenCalled()
    as(["review.view"])
    rerender(ui())
    expect(screen.getByText("restricted page")).toBeInTheDocument()
    expect(state.mounted).toHaveBeenCalled()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
  })
})
