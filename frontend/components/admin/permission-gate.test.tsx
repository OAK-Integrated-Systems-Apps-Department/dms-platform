import { render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { PermissionGate } from "@/components/admin/permission-gate"

const state = vi.hoisted(() => ({
  user: { data: undefined as { permissions: string[] } | undefined, isLoading: false, isError: false, refetch: vi.fn() },
  replace: vi.fn(),
}))
vi.mock("next/navigation", () => ({ useRouter: () => ({ replace: state.replace, back: vi.fn(), push: vi.fn() }) }))
vi.mock("@/lib/auth/use-current-user", () => ({ useCurrentUser: () => state.user }))

const as = (permissions: string[]) => {
  state.user = { data: { permissions }, isLoading: false, isError: false, refetch: vi.fn() }
}

describe("PermissionGate", () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it("shows the content when ANY of the listed permissions is held (OR)", () => {
    as(["b.view"])
    render(<PermissionGate permission={["a.view", "b.view"]}><p>secret page</p></PermissionGate>)
    expect(screen.getByText("secret page")).toBeInTheDocument()
  })

  it("shows the 403 page - not the content, and no redirect - when none is held", () => {
    as(["other.view"])
    render(<PermissionGate permission={["a.view", "b.view"]}><p>secret page</p></PermissionGate>)
    expect(screen.queryByText("secret page")).not.toBeInTheDocument()
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
    expect(state.replace).not.toHaveBeenCalled()
  })

  it("shows neither the content nor the 403 while permissions are loading (no flash)", () => {
    state.user = { data: undefined, isLoading: true, isError: false, refetch: vi.fn() }
    render(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.queryByText("secret page")).not.toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
  })

  it("does not claim 'denied' when permissions could not be loaded at all", () => {
    state.user = { data: undefined, isLoading: false, isError: true, refetch: vi.fn() }
    render(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
    expect(screen.queryByText("secret page")).not.toBeInTheDocument()
  })

  it("flips to the 403 page when the permission is revoked while the page is open", () => {
    as(["a.view"])
    const { rerender } = render(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.getByText("secret page")).toBeInTheDocument()
    as([])
    rerender(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.queryByText("secret page")).not.toBeInTheDocument()
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
  })
  it("recovers from the 403 page, without a reload, when the permission is restored while the page is open", () => {
    as([])
    const { rerender } = render(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.getByRole("heading", { name: "Access Denied" })).toBeInTheDocument()
    as(["a.view"])
    rerender(<PermissionGate permission="a.view"><p>secret page</p></PermissionGate>)
    expect(screen.getByText("secret page")).toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Access Denied" })).not.toBeInTheDocument()
  })
})
