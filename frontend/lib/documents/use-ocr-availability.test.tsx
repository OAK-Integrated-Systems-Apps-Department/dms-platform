import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { renderHook, waitFor } from "@testing-library/react"
import type { ReactNode } from "react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { ApiError } from "@/lib/api-error"
import { useOcrAvailability } from "@/lib/documents/use-ocr-availability"

const who = vi.hoisted(() => ({
  permissions: [] as string[],
  loading: false,
  userId: "u1",
}))
const apiFetch = vi.hoisted(() => vi.fn())

vi.mock("@/lib/api-fetch", () => ({ apiFetch }))
vi.mock("@/lib/auth/use-current-user", () => ({
  useCurrentUser: () => ({
    data: who.loading ? undefined : { userId: who.userId },
  }),
}))
vi.mock("@/lib/auth/use-permissions", () => ({
  usePermissions: () => ({
    permissions: who.permissions,
    isLoading: who.loading,
    hasPermission: (c: string) => who.permissions.includes(c),
  }),
}))

const REVIEW = "os.review-ocr-exceptions.view-queue"

function providerFor(client: QueryClient) {
  function Provider({ children }: { children: ReactNode }) {
    return <QueryClientProvider client={client}>{children}</QueryClientProvider>
  }
  return Provider
}

function wrapper() {
  return providerFor(
    new QueryClient({ defaultOptions: { queries: { retry: false } } })
  )
}

beforeEach(() => {
  apiFetch.mockReset()
  who.permissions = []
  who.loading = false
  who.userId = "u1"
})

describe("useOcrAvailability", () => {
  it("never asks the review queue of someone who may not use it, and says 'not available'", async () => {
    who.permissions = ["docm.documents.view"]
    const { result } = renderHook(() => useOcrAvailability(), {
      wrapper: wrapper(),
    })
    expect(result.current.data).toBe(false)
    await new Promise((r) => setTimeout(r, 30))
    expect(apiFetch).not.toHaveBeenCalled()
  })

  it("waits for the permissions to resolve before asking anything", async () => {
    who.loading = true
    who.permissions = []
    const { result } = renderHook(() => useOcrAvailability(), {
      wrapper: wrapper(),
    })
    await new Promise((r) => setTimeout(r, 30))
    expect(apiFetch).not.toHaveBeenCalled()
    expect(result.current.data).toBe(false)
  })

  it("still asks for a reviewer, and reports OCR available on 200", async () => {
    who.permissions = [REVIEW]
    apiFetch.mockResolvedValue({})
    const { result } = renderHook(() => useOcrAvailability(), {
      wrapper: wrapper(),
    })
    await waitFor(() => expect(result.current.data).toBe(true))
    expect(apiFetch).toHaveBeenCalledTimes(1)
    expect(String(apiFetch.mock.calls[0][0])).toContain(
      "/api/v1/documents/review-queue?page=0&size=1"
    )
  })

  it("keeps the old answers for a reviewer: 404 (OCR off) and 403 (not for this caller) mean not available", async () => {
    who.permissions = [REVIEW]
    apiFetch.mockRejectedValue(new ApiError(404, "Not Found"))
    const a = renderHook(() => useOcrAvailability(), { wrapper: wrapper() })
    await waitFor(() => expect(a.result.current.data).toBe(false))
    apiFetch.mockRejectedValue(new ApiError(403, "Forbidden"))
    who.userId = "u2"
    const b = renderHook(() => useOcrAvailability(), { wrapper: wrapper() })
    await waitFor(() => expect(b.result.current.data).toBe(false))
  })

  it("does not serve one identity's answer to another (impersonation) and stops asking when the permission goes", async () => {
    const shared = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })
    const w = ({ children }: { children: ReactNode }) => (
      <QueryClientProvider client={shared}>{children}</QueryClientProvider>
    )
    who.permissions = [REVIEW]
    apiFetch.mockResolvedValue({})
    const first = renderHook(() => useOcrAvailability(), { wrapper: w })
    await waitFor(() => expect(first.result.current.data).toBe(true))
    expect(apiFetch).toHaveBeenCalledTimes(1)

    // someone is now acting as a person without the permission: cached 'true' must not apply, nothing is asked
    who.userId = "u2"
    who.permissions = ["docm.documents.view"]
    const second = renderHook(() => useOcrAvailability(), { wrapper: w })
    expect(second.result.current.data).toBe(false)
    await new Promise((r) => setTimeout(r, 30))
    expect(apiFetch).toHaveBeenCalledTimes(1)
  })
})
