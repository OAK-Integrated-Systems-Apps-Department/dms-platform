import { render, screen } from "@testing-library/react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { describe, expect, it, vi } from "vitest"

import { AdminBreadcrumb } from "@/components/admin/admin-breadcrumb"

const who = vi.hoisted(() => ({ permissions: [] as string[] }))
vi.mock("@/lib/auth/use-permissions", () => ({ usePermissions: () => ({ permissions: who.permissions }) }))
vi.mock("@/lib/auth/use-is-platform-admin", () => ({ useIsPlatformAdmin: () => ({ isPlatformAdmin: false }) }))
vi.mock("@/lib/auth/use-is-tenant-admin", () => ({ useIsTenantAdmin: () => ({ isTenantAdmin: false }) }))

const trail = [
  { label: "Dashboard", href: "/" },
  { label: "Documents", href: "/documents" },
  { label: "Review Queue" },
]

describe("AdminBreadcrumb", () => {
  it("links only the ancestors the person may open; the rest are plain text, never a link to a 403", () => {
    who.permissions = []
    render(
      <QueryClientProvider client={new QueryClient()}>
        <AdminBreadcrumb segments={trail} />
      </QueryClientProvider>
    )
    expect(screen.getByRole("link", { name: "Dashboard" })).toHaveAttribute("href", "/")
    // the shared BreadcrumbPage is a disabled, non-navigating element (no href)
    const docs = screen.getByText("Documents")
    expect(docs.closest("a")).toBeNull()
    expect(docs).toHaveAttribute("aria-disabled", "true")
  })

  it("links an ancestor once the permission is held", () => {
    who.permissions = ["docm.documents.view"]
    render(
      <QueryClientProvider client={new QueryClient()}>
        <AdminBreadcrumb segments={trail} />
      </QueryClientProvider>
    )
    expect(screen.getByRole("link", { name: "Documents" })).toHaveAttribute("href", "/documents")
  })
})
