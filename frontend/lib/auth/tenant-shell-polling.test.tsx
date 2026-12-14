import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { act, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { ApiError } from "@/lib/api-error"

const t = vi.hoisted(() => ({
  me: vi.fn(),
  unread: vi.fn(),
  count: vi.fn(),
  inbox: vi.fn(),
}))

vi.mock("@/lib/api-fetch", () => ({ apiFetchJson: () => t.me() }))
vi.mock("@/lib/notifications/api", async (orig) => ({
  ...(await orig<object>()),
  fetchUnreadCount: () => t.unread(),
  fetchNotifications: () => t.inbox(),
}))
vi.mock("@/lib/workflow/api", async (orig) => ({
  ...(await orig<object>()),
  fetchMyTaskCount: () => t.count(),
}))

import { useCurrentUser } from "@/lib/auth/use-current-user"
import {
  useNotifications,
  useUnreadCount,
} from "@/lib/notifications/use-notifications"
import { useMyTaskCount } from "@/lib/workflow/use-my-task-count"

const tenantUser = { userId: "u1", permissions: [], displayName: "U One" }
const noTenant = () =>
  Promise.reject(
    new ApiError(401, "no tenant", "TENANT_CONTEXT_MISSING", undefined)
  )

/** The same three tenant-scoped queries the application shell (sidebar badge, bell, inbox preview) mounts. */
function Shell() {
  const user = useCurrentUser()
  const unread = useUnreadCount()
  const tasks = useMyTaskCount()
  const inbox = useNotifications(0, 6)
  return (
    <div>
      <p data-testid="user">{user.data?.userId ?? "-"}</p>
      <p data-testid="unread">{unread.data === undefined ? "-" : String(unread.data)}</p>
      <p data-testid="tasks">{tasks.data ? String(tasks.data.open) : "-"}</p>
      <p data-testid="inbox">{inbox.data ? "rows" : "-"}</p>
    </div>
  )
}

const tree = (client: QueryClient) => (
  <QueryClientProvider client={client}>
    <Shell />
  </QueryClientProvider>
)

function mount(client = new QueryClient()) {
  const view = render(tree(client))
  return { client, remount: () => { view.unmount(); render(tree(client)) } }
}

const tenantCalls = () =>
  t.unread.mock.calls.length + t.count.mock.calls.length + t.inbox.mock.calls.length

beforeEach(() => {
  vi.clearAllMocks()
  t.unread.mockResolvedValue(3)
  t.count.mockResolvedValue({ open: 2, overdue: 0, requestsForMe: 0 })
  t.inbox.mockResolvedValue({ content: [], totalElements: 0 })
})

describe("application shell polling", () => {
  it("a platform administrator (no tenant context) sends zero tenant-only requests", async () => {
    t.me.mockImplementation(noTenant)
    mount()
    await waitFor(() => expect(t.me).toHaveBeenCalled())
    await new Promise((r) => setTimeout(r, 150))
    expect(tenantCalls()).toBe(0)
    expect(screen.getByTestId("unread").textContent).toBe("-") // no misleading zero
  })

  it("nothing tenant-scoped starts while the identity is still loading", async () => {
    t.me.mockImplementation(() => new Promise(() => {}))
    mount()
    await new Promise((r) => setTimeout(r, 150))
    expect(tenantCalls()).toBe(0)
  })

  it("an unrelated profile failure (network/500) does not count as 'platform administrator' for loading, but never loops", async () => {
    t.me.mockRejectedValue(new ApiError(500, "boom", undefined, undefined))
    mount()
    await new Promise((r) => setTimeout(r, 150))
    expect(t.me.mock.calls.length).toBeLessThanOrEqual(2)
  })

  it("a tenant user keeps notifications and the task count", async () => {
    t.me.mockResolvedValue(tenantUser)
    mount()
    await waitFor(() => expect(screen.getByTestId("unread").textContent).toBe("3"))
    expect(screen.getByTestId("tasks").textContent).toBe("2")
    expect(screen.getByTestId("inbox").textContent).toBe("rows")
  })

  it("identity transition: tenant data is dropped with the cache and a platform administrator signing in next reuses none of it", async () => {
    t.me.mockResolvedValue(tenantUser)
    const { client, remount } = mount()
    await waitFor(() => expect(screen.getByTestId("unread").textContent).toBe("3"))
    const before = tenantCalls()

    t.me.mockImplementation(noTenant)
    act(() => {
      client.clear() // what sign-out and impersonation do, followed by the next page mounting
    })
    remount()
    await waitFor(() => expect(screen.getByTestId("user").textContent).toBe("-"))
    await new Promise((r) => setTimeout(r, 150))

    expect(screen.getByTestId("unread").textContent).toBe("-")
    expect(screen.getByTestId("tasks").textContent).toBe("-")
    expect(tenantCalls()).toBe(before) // nothing re-asked under the platform identity
  })

  it("identity transition the other way: a tenant user after a platform administrator gets fresh tenant data", async () => {
    t.me.mockImplementation(noTenant)
    const { client, remount } = mount()
    await new Promise((r) => setTimeout(r, 100))
    expect(tenantCalls()).toBe(0)

    t.me.mockResolvedValue(tenantUser)
    act(() => {
      client.clear()
    })
    remount()
    await waitFor(() => expect(screen.getByTestId("unread").textContent).toBe("3"))
  })
})
