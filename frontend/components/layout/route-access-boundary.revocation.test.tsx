import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { RouteAccessBoundary } from "@/components/layout/route-access-boundary"
import { PermissionCodes } from "@/lib/auth/permission-codes"

const t = vi.hoisted(() => ({
  answers: [] as Array<{
    userId: string
    permissions: string[]
    displayName: string
  }>,
  mounted: vi.fn(),
}))
vi.mock("next/navigation", () => ({
  usePathname: () => "/documents/review",
  useRouter: () => ({ push: vi.fn(), replace: vi.fn(), back: vi.fn() }),
}))
vi.mock("sonner", () => ({
  toast: { info: vi.fn(), error: vi.fn(), success: vi.fn() },
}))
vi.mock("@/lib/api-fetch", () => ({
  apiFetchJson: () =>
    Promise.resolve(t.answers.length > 1 ? t.answers.shift() : t.answers[0]),
}))
vi.mock("@/lib/auth/use-is-platform-admin", () => ({
  useIsPlatformAdmin: () => ({
    isPending: false,
    isError: false,
    isPlatformAdmin: false,
  }),
}))
vi.mock("@/lib/auth/use-is-tenant-admin", () => ({
  useIsTenantAdmin: () => ({ isPending: false, isTenantAdmin: false }),
}))
vi.mock("@/components/layout/dashboard-shell", () => ({
  DashboardShell: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}))

import { usePermissionSync } from "@/lib/auth/use-permission-sync"

function Page() {
  t.mounted()
  return <p>review queue page</p>
}
function App() {
  usePermissionSync(40)
  return (
    <RouteAccessBoundary>
      <Page />
    </RouteAccessBoundary>
  )
}

const VIEW = PermissionCodes.OS_REVIEW_VIEW_QUEUE

describe("the open route follows permission changes", () => {
  beforeEach(() => vi.clearAllMocks())

  it("revocation turns the open page into Access Denied; restoration brings it back", async () => {
    t.answers = [{ userId: "u", displayName: "U", permissions: [VIEW] }]
    const client = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })
    render(
      <QueryClientProvider client={client}>
        <App />
      </QueryClientProvider>
    )
    await screen.findByText("review queue page")

    t.answers = [{ userId: "u", displayName: "U", permissions: [] }]
    await screen.findByRole(
      "heading",
      { name: "Access Denied" },
      { timeout: 2000 }
    )
    expect(screen.queryByText("review queue page")).not.toBeInTheDocument()

    t.answers = [{ userId: "u", displayName: "U", permissions: [VIEW] }]
    await waitFor(
      () => expect(screen.getByText("review queue page")).toBeInTheDocument(),
      { timeout: 2000 }
    )
  })
})
