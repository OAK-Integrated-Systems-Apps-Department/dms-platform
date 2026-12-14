import { act, render } from "@testing-library/react"
import { QueryClient, useMutation } from "@tanstack/react-query"
import { useEffect } from "react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { Providers } from "@/components/providers/providers"
import { ApiError } from "@/lib/api-error"

const t = vi.hoisted(() => ({ error: vi.fn(), push: vi.fn() }))
vi.mock("sonner", () => ({ toast: { error: t.error, success: vi.fn() } }))
vi.mock("next/navigation", () => ({ useRouter: () => ({ push: t.push, replace: vi.fn() }), usePathname: () => "/" }))
vi.mock("@/lib/auth/use-proactive-session-refresh", () => ({ useProactiveSessionRefresh: () => {} }))
// Providers also polls the signed-in user's permissions. With no server behind the test that poll fails with a
// "Connection lost" toast, which lands in `t.error` whenever the machine is slow (it did in CI) - not under test here.
vi.mock("@/lib/auth/use-permission-sync", () => ({ usePermissionSync: () => {} }))
vi.mock("@/components/ui/sonner", () => ({ Toaster: () => null }))
vi.mock("@/components/theme-provider", () => ({ ThemeProvider: ({ children }: { children: React.ReactNode }) => children }))
vi.mock("@/components/layout/nav-progress", () => ({ NavProgress: () => null }))

const handles: { run?: () => Promise<unknown>; runOwn?: () => Promise<unknown> } = {}
const invalidate = vi.spyOn(QueryClient.prototype, "invalidateQueries").mockResolvedValue()

function Probe({ status }: { status: number }) {
  const fail = () => Promise.reject(new ApiError(status, "Forbidden", "ACCESS_DENIED"))
  const plain = useMutation({ mutationFn: fail })
  const own = useMutation({ mutationFn: fail, onError: () => {} })
  useEffect(() => {
    handles.run = () => plain.mutateAsync().catch(() => {})
    handles.runOwn = () => own.mutateAsync().catch(() => {})
  })
  return null
}

const mount = (status = 403) =>
  render(<Providers initialSidebarOpen><Probe status={status} /></Providers>)

describe("action-level 403 handling", () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it("toasts 'Permission denied' once for a refused action, stays on the page and re-reads permissions", async () => {
    mount()
    await act(async () => {
      await handles.run!()
      await handles.run!()
      await handles.run!()
    })
    expect(t.error).toHaveBeenCalledTimes(1)
    expect(t.error).toHaveBeenCalledWith("Permission denied", expect.objectContaining({ id: "permission-denied" }))
    expect(t.push).not.toHaveBeenCalled()
    expect(invalidate).toHaveBeenCalledTimes(1)
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ["current-user"] })
  })

  it("does not add a second toast when the caller reports the error itself (still refreshes permissions)", async () => {
    mount()
    await act(async () => {
      await handles.runOwn!()
    })
    expect(t.error).not.toHaveBeenCalled()
    expect(invalidate).toHaveBeenCalledTimes(1)
  })

  it("ignores other statuses", async () => {
    mount(409)
    await act(async () => {
      await handles.run!()
    })
    expect(t.error).not.toHaveBeenCalled()
    expect(invalidate).not.toHaveBeenCalled()
  })
})
