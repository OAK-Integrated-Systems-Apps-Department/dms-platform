import {
  QueryClient,
  QueryClientProvider,
  useQuery,
} from "@tanstack/react-query"
import { act, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { bumpIdentityEpoch } from "@/lib/auth/identity-epoch"
import {
  applyAccessChange,
  classifyAccessChange,
} from "@/lib/auth/permission-sync"

const t = vi.hoisted(() => ({
  path: "/documents",
  toastInfo: vi.fn(),
  me: [] as Array<() => Promise<unknown>>,
}))
vi.mock("next/navigation", () => ({ usePathname: () => t.path }))
vi.mock("sonner", () => ({
  toast: { info: t.toastInfo, error: vi.fn(), success: vi.fn() },
}))
vi.mock("@/lib/api-fetch", () => ({
  apiFetchJson: () =>
    (t.me.shift() ?? (() => Promise.reject(new Error("no answer queued"))))(),
}))

import { useCurrentUser } from "@/lib/auth/use-current-user"
import { usePermissionSync } from "@/lib/auth/use-permission-sync"

const user = (userId: string, permissions: string[]) => ({
  userId,
  permissions,
  displayName: userId,
})
const answer = (u: ReturnType<typeof user>) => () => Promise.resolve(u)

function Probe() {
  usePermissionSync(50)
  const { data } = useCurrentUser()
  const protectedQuery = useQuery({
    queryKey: ["documents", "browse"],
    queryFn: () => Promise.resolve("secret"),
  })
  return (
    <div>
      <p data-testid="who">
        {data ? `${data.userId}:${data.permissions.join(",")}` : "-"}
      </p>
      <p data-testid="data">{protectedQuery.data ?? "none"}</p>
    </div>
  )
}

function setup() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  render(
    <QueryClientProvider client={client}>
      <Probe />
    </QueryClientProvider>
  )
  return client
}

beforeEach(() => {
  vi.clearAllMocks()
  t.me = []
  t.path = "/documents"
})

describe("classifyAccessChange", () => {
  const a = { userId: "u1", permissions: ["x", "y"] }
  it("first answer is a baseline", () =>
    expect(classifyAccessChange(undefined, a)).toBe("none"))
  it("same set in another order is no change", () =>
    expect(
      classifyAccessChange(a, { userId: "u1", permissions: ["y", "x"] })
    ).toBe("none"))
  it("lost permission is a revocation", () =>
    expect(classifyAccessChange(a, { userId: "u1", permissions: ["x"] })).toBe(
      "revoked"
    ))
  it("lost and gained is still a revocation", () =>
    expect(
      classifyAccessChange(a, { userId: "u1", permissions: ["x", "z"] })
    ).toBe("revoked"))
  it("only gained is a grant", () =>
    expect(
      classifyAccessChange(a, { userId: "u1", permissions: ["x", "y", "z"] })
    ).toBe("granted"))
  it("another user is an identity change, whatever the permissions", () =>
    expect(
      classifyAccessChange(a, { userId: "u2", permissions: ["x", "y"] })
    ).toBe("identity"))
})

describe("applyAccessChange", () => {
  it("revoked/identity drop protected cache entries but keep the identity query", () => {
    const client = new QueryClient()
    client.setQueryData(["documents", "browse"], "secret")
    client.setQueryData(["current-user"], { userId: "u1" })
    applyAccessChange(client, "revoked")
    expect(client.getQueryData(["documents", "browse"])).toBeUndefined()
    expect(client.getQueryData(["current-user"])).toEqual({ userId: "u1" })
  })

  it("granted keeps data but marks it stale so what is on screen refetches", () => {
    const client = new QueryClient()
    client.setQueryData(["documents", "browse"], "secret")
    applyAccessChange(client, "granted")
    expect(client.getQueryData(["documents", "browse"])).toBe("secret")
    expect(client.getQueryState(["documents", "browse"])?.isInvalidated).toBe(
      true
    )
  })
})

describe("usePermissionSync (bounded revalidation)", () => {
  it("revocation: next revalidation updates permissions, clears protected cache and toasts once", async () => {
    t.me = [answer(user("u1", ["docm.documents.view"])), answer(user("u1", []))]
    setup()
    await waitFor(() =>
      expect(screen.getByTestId("who").textContent).toBe(
        "u1:docm.documents.view"
      )
    )
    await waitFor(() =>
      expect(screen.getByTestId("data").textContent).toBe("secret")
    )
    t.me = [answer(user("u1", []))]
    await waitFor(
      () => expect(screen.getByTestId("who").textContent).toBe("u1:"),
      { timeout: 2000 }
    )
    expect(t.toastInfo).toHaveBeenCalledTimes(1)
    expect(t.toastInfo.mock.calls[0][1]).toMatchObject({ id: "access-changed" })
  })

  it("restoration: permissions come back without a toast about loss", async () => {
    t.me = [answer(user("u1", [])), answer(user("u1", ["docm.documents.view"]))]
    setup()
    await waitFor(
      () =>
        expect(screen.getByTestId("who").textContent).toBe(
          "u1:docm.documents.view"
        ),
      { timeout: 2000 }
    )
    expect(t.toastInfo).not.toHaveBeenCalled()
  })

  it("identity switch: the new person's access replaces the old, with no stale cache", async () => {
    t.me = [answer(user("admin", ["a", "b"])), answer(user("qa", ["a"]))]
    setup()
    await waitFor(
      () => expect(screen.getByTestId("who").textContent).toBe("qa:a"),
      { timeout: 2000 }
    )
  })

  it("does nothing on public pages", async () => {
    t.path = "/login"
    t.me = [answer(user("u1", ["a"]))]
    const client = new QueryClient()
    const spy = vi.spyOn(client, "getQueryCache")
    render(
      <QueryClientProvider client={client}>
        <PublicProbe />
      </QueryClientProvider>
    )
    await new Promise((r) => setTimeout(r, 150))
    expect(t.me).toHaveLength(1) // never asked
    spy.mockRestore()
  })
})

function PublicProbe() {
  usePermissionSync(50)
  return null
}

describe("stale responses", () => {
  it("an answer for the previous identity that arrives after a switch is discarded and re-asked", async () => {
    let releaseOld!: (u: ReturnType<typeof user>) => void
    t.me = [
      () =>
        new Promise((resolve) => (releaseOld = resolve as typeof releaseOld)),
      answer(user("qa", ["a"])),
    ]
    setup()
    await waitFor(() => expect(releaseOld).toBeTypeOf("function"))
    act(() => bumpIdentityEpoch()) // impersonation started while the admin's request was in flight
    await act(async () => releaseOld(user("admin", ["a", "b", "c"])))
    await waitFor(
      () => expect(screen.getByTestId("who").textContent).toBe("qa:a"),
      { timeout: 2000 }
    )
    expect(screen.getByTestId("who").textContent).not.toContain("admin")
  })
})
