import { fireEvent, render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { SHELL_BANNER_HEIGHT_VAR } from "@/components/layout/shell-banner"
import {
  ACCESS_DENIED_MESSAGE,
  AccessDeniedView,
} from "@/components/errors/access-denied-view"

const nav = vi.hoisted(() => ({
  back: vi.fn(),
  replace: vi.fn(),
  push: vi.fn(),
}))
vi.mock("next/navigation", () => ({ useRouter: () => nav }))

describe("AccessDeniedView (the 403 page)", () => {
  beforeEach(() => vi.clearAllMocks())

  it("says 403, Access Denied and the agreed message, and nothing technical", () => {
    const { container } = render(<AccessDeniedView />)
    expect(
      screen.getByRole("heading", { name: "Access Denied" })
    ).toBeInTheDocument()
    expect(screen.getByText("ERROR 403")).toBeInTheDocument()
    expect(screen.getByText(ACCESS_DENIED_MESSAGE)).toBeInTheDocument()
    expect(ACCESS_DENIED_MESSAGE).toBe(
      "You don't have permission to access this page. Please contact your administrator if you believe this is an error."
    )
    // no permission codes or backend wording
    expect(container.textContent).not.toMatch(
      /[a-z]+\.[a-z-]+\.[a-z-]+|exception|stack|forbidden/i
    )
  })

  it("leaves room for the impersonation banner so it never outgrows the screen (F-3)", () => {
    render(<AccessDeniedView />)
    const cls = screen.getByRole("alert").className
    expect(cls).toContain("100dvh-10rem-var(--shell-banner-h,0px)")
    // the variable name is the one the banner publishes
    expect(cls).toContain(SHELL_BANNER_HEIGHT_VAR)
  })

  it("is announced to assistive technology", () => {
    render(<AccessDeniedView />)
    expect(screen.getByRole("alert")).toHaveAccessibleName("Access Denied")
  })

  it("Back to Dashboard is a plain link to the dashboard, which every signed-in user may open", () => {
    render(<AccessDeniedView />)
    expect(
      screen.getByRole("link", { name: /back to dashboard/i })
    ).toHaveAttribute("href", "/")
  })

  it("Go Back steps back through history when there is some, and never pushes a new page", () => {
    vi.spyOn(window.history, "length", "get").mockReturnValue(3)
    render(<AccessDeniedView />)
    fireEvent.click(screen.getByRole("button", { name: /go back/i }))
    expect(nav.back).toHaveBeenCalledTimes(1)
    expect(nav.push).not.toHaveBeenCalled()
  })

  it("Go Back goes to the dashboard (replacing, so no loop) when this tab has no history", () => {
    vi.spyOn(window.history, "length", "get").mockReturnValue(1)
    render(<AccessDeniedView />)
    fireEvent.click(screen.getByRole("button", { name: /go back/i }))
    expect(nav.replace).toHaveBeenCalledWith("/")
    expect(nav.back).not.toHaveBeenCalled()
  })
})
