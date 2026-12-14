import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { renderHook, waitFor } from "@testing-library/react"
import type { ReactNode } from "react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { useIsTenantAdmin } from "./use-is-tenant-admin"

const m = vi.hoisted(() => ({
  user: { data: undefined as undefined | { userId: string }, isError: false },
  mine: vi.fn(),
  other: vi.fn(),
}))

vi.mock("@/lib/auth/use-current-user", () => ({ useCurrentUser: () => m.user }))
vi.mock("@/lib/users/api", () => ({
  fetchMyPlatformRoles: m.mine,
  fetchUserPlatformRoles: m.other,
}))

const wrapper = ({ children }: { children: ReactNode }) => {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return <QueryClientProvider client={qc}>{children}</QueryClientProvider>
}

describe("useIsTenantAdmin asks only about the caller's own roles (F-4)", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    m.user = { data: { userId: "u1" }, isError: false }
  })

  it("a limited member: never calls the per-user endpoint (which would only answer 403), and is not an admin", async () => {
    m.mine.mockResolvedValue(["MEMBER"])
    const { result } = renderHook(() => useIsTenantAdmin(), { wrapper })
    await waitFor(() => expect(result.current.isPending).toBe(false))
    expect(result.current.isTenantAdmin).toBe(false)
    expect(m.mine).toHaveBeenCalledTimes(1)
    expect(m.other).not.toHaveBeenCalled()
  })

  it("a tenant admin is recognised from the same call", async () => {
    m.mine.mockResolvedValue(["TENANT_ADMIN", "MEMBER"])
    const { result } = renderHook(() => useIsTenantAdmin(), { wrapper })
    await waitFor(() => expect(result.current.isTenantAdmin).toBe(true))
    expect(m.other).not.toHaveBeenCalled()
  })

  it("a caller with no local profile (platform administrator) makes no request and is settled, not 'checking'", () => {
    m.user = { data: undefined, isError: true }
    const { result } = renderHook(() => useIsTenantAdmin(), { wrapper })
    expect(result.current.isPending).toBe(false)
    expect(result.current.isTenantAdmin).toBe(false)
    expect(m.mine).not.toHaveBeenCalled()
    expect(m.other).not.toHaveBeenCalled()
  })

  it("a failed lookup is 'not an admin', never a loop", async () => {
    m.mine.mockRejectedValue(new Error("boom"))
    const { result } = renderHook(() => useIsTenantAdmin(), { wrapper })
    await waitFor(() => expect(result.current.isPending).toBe(false))
    expect(result.current.isTenantAdmin).toBe(false)
    expect(m.mine).toHaveBeenCalledTimes(1)
  })
})
