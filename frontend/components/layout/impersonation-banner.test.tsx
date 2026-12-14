import { render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"

import { ImpersonationBanner } from "./impersonation-banner"
import { SHELL_BANNER_HEIGHT_VAR } from "./shell-banner"

const state = vi.hoisted(() => ({
  user: undefined as undefined | Record<string, unknown>,
}))

vi.mock("@/lib/auth/use-current-user", () => ({
  useCurrentUser: () => ({ data: state.user }),
}))
vi.mock("@/lib/auth/use-impersonation", () => ({
  useImpersonation: () => ({ stopImpersonation: vi.fn(), isStopping: false }),
}))

const read = () =>
  document.documentElement.style.getPropertyValue(SHELL_BANNER_HEIGHT_VAR)

describe("ImpersonationBanner publishes its height (F-3)", () => {
  beforeEach(() => {
    vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockReturnValue({
      height: 45,
      width: 800,
      top: 0,
      left: 0,
      right: 800,
      bottom: 45,
      x: 0,
      y: 0,
      toJSON: () => ({}),
    } as DOMRect)
  })
  afterEach(() => {
    vi.restoreAllMocks()
    document.documentElement.style.removeProperty(SHELL_BANNER_HEIGHT_VAR)
  })

  it("sets the variable while impersonating, so full-height views can subtract it", () => {
    state.user = {
      impersonating: true,
      displayName: "QA Limited Member",
      impersonatorDisplayName: "Admin",
    }
    render(<ImpersonationBanner />)
    expect(screen.getByText(/viewing as/i)).toBeInTheDocument()
    expect(read()).toBe("45px")
  })

  it("removes it when the banner unmounts (impersonation ended)", () => {
    state.user = { impersonating: true, displayName: "QA Limited Member" }
    const { unmount } = render(<ImpersonationBanner />)
    expect(read()).toBe("45px")
    unmount()
    expect(read()).toBe("")
  })

  it("never sets it for a normal session", () => {
    state.user = { impersonating: false, displayName: "Admin" }
    const { container } = render(<ImpersonationBanner />)
    expect(container).toBeEmptyDOMElement()
    expect(read()).toBe("")
  })

  it("clears it when the user stops being impersonated while mounted", () => {
    state.user = { impersonating: true, displayName: "X" }
    const { rerender } = render(<ImpersonationBanner />)
    expect(read()).toBe("45px")
    state.user = { impersonating: false, displayName: "Admin" }
    rerender(<ImpersonationBanner />)
    expect(read()).toBe("")
  })
})
