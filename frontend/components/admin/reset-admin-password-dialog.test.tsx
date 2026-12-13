import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { ApiError } from "@/lib/api-error"
import type { OrganisationDto, TenantAdminDto } from "@/lib/tenants/admin-api"

const mocks = vi.hoisted(() => ({
  sendTenantAdminPasswordResetLink: vi.fn(),
  toastSuccess: vi.fn(),
  toastWarning: vi.fn(),
}))

vi.mock("sonner", () => ({
  toast: {
    error: vi.fn(),
    success: mocks.toastSuccess,
    warning: mocks.toastWarning,
    info: vi.fn(),
  },
}))
vi.mock("@/lib/tenants/admin-api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/tenants/admin-api")>()),
  sendTenantAdminPasswordResetLink: mocks.sendTenantAdminPasswordResetLink,
}))

import { ResetAdminPasswordDialog } from "./reset-admin-password-dialog"

const org = { tenantId: "t1", tenantName: "Acme Ltd" } as OrganisationDto
const admin = {
  userId: "u1",
  displayName: "Ada Admin",
  email: "ada@acme.example.com",
} as TenantAdminDto

function open(onClose = vi.fn()) {
  render(<ResetAdminPasswordDialog org={org} admin={admin} onClose={onClose} />)
  return onClose
}
const ownPassword = () =>
  screen.getByLabelText("Your password") as HTMLInputElement
const send = () =>
  screen.getByRole("button", {
    name: "Send password reset link",
  }) as HTMLButtonElement
const type = (el: HTMLElement, value: string) =>
  fireEvent.change(el, { target: { value } })

describe("ResetAdminPasswordDialog", () => {
  beforeEach(() => {
    mocks.sendTenantAdminPasswordResetLink.mockReset()
    mocks.toastSuccess.mockReset()
    mocks.toastWarning.mockReset()
  })

  it("shows the organisation, the administrator and their registered email", () => {
    open()
    expect(screen.getByText("Acme Ltd")).toBeTruthy()
    expect(screen.getAllByText("Ada Admin").length).toBeGreaterThan(0)
    expect(screen.getByText("ada@acme.example.com")).toBeTruthy()
  })

  it("offers only the emailed link: no method choice and no password fields", () => {
    open()
    expect(screen.queryByRole("radio")).toBeNull()
    expect(screen.queryByLabelText(/temporary/i)).toBeNull()
    expect(screen.queryByLabelText(/confirm temporary/i)).toBeNull()
    expect(screen.queryByRole("button", { name: /Show passwords/ })).toBeNull()
    expect(
      screen.getAllByRole("button", { name: /Send password reset link/ })
    ).toHaveLength(1)
  })

  it("cannot be confirmed without the platform administrator's own password", () => {
    open()
    expect(send().disabled).toBe(true)
    type(ownPassword(), "my-own-password")
    expect(send().disabled).toBe(false)
  })

  it("sends the link with the confirmation and nothing else", async () => {
    mocks.sendTenantAdminPasswordResetLink.mockResolvedValue({
      resetEmailSent: true,
      warnings: [],
    })
    open()
    type(ownPassword(), "my-own-password")
    fireEvent.click(send())

    await waitFor(() =>
      expect(mocks.sendTenantAdminPasswordResetLink).toHaveBeenCalledTimes(1)
    )
    const args = mocks.sendTenantAdminPasswordResetLink.mock.calls[0]
    expect(args).toHaveLength(3)
    expect(args[0].password).toBe("my-own-password")
    expect([args[1], args[2]]).toEqual(["t1", "u1"])
    await waitFor(() =>
      expect(mocks.toastSuccess).toHaveBeenCalledWith(
        expect.stringContaining("ada@acme.example.com")
      )
    )
  })

  it("prevents a duplicate submission while a request is in flight", async () => {
    let finish: () => void = () => {}
    mocks.sendTenantAdminPasswordResetLink.mockReturnValue(
      new Promise(
        (r) => (finish = () => r({ resetEmailSent: true, warnings: [] }))
      )
    )
    open()
    type(ownPassword(), "my-own-password")
    const button = send()
    fireEvent.click(button)
    fireEvent.click(button)
    expect(mocks.sendTenantAdminPasswordResetLink).toHaveBeenCalledTimes(1)
    finish()
    await waitFor(() => expect(mocks.toastSuccess).toHaveBeenCalled())
  })

  it("says the email was sent but a follow-up did not complete, instead of reporting a failure", async () => {
    mocks.sendTenantAdminPasswordResetLink.mockResolvedValue({
      resetEmailSent: true,
      warnings: ["SESSIONS_NOT_ENDED", "AUDIT_NOT_RECORDED"],
    })
    const onClose = open()
    type(ownPassword(), "my-own-password")
    fireEvent.click(send())

    await waitFor(() => expect(mocks.toastWarning).toHaveBeenCalledTimes(1))
    const text = mocks.toastWarning.mock.calls[0][0] as string
    expect(text).toMatch(/Password reset link sent to ada@acme\.example\.com/)
    expect(text).toMatch(/sessions could not be ended/)
    expect(text).toMatch(/audit record could not be written/)
    expect(mocks.toastSuccess).not.toHaveBeenCalled()
    await waitFor(() => expect(onClose).toHaveBeenCalled())
  })

  it.each([
    [
      502,
      "The reset email could not be sent. Check the mail settings (SMTP) and try again.",
      "MAIL_DELIVERY_FAILED",
    ],
    [403, "That password isn't right.", "PASSWORD_INCORRECT"],
    [404, "Tenant administrator not found.", "NOT_FOUND"],
    [401, "Your session has expired. Sign in again.", "SESSION_EXPIRED"],
  ])(
    "shows the message for a %s failure and keeps the dialog open",
    async (status, message, code) => {
      const { toast } = await import("sonner")
      mocks.sendTenantAdminPasswordResetLink.mockRejectedValue(
        new ApiError(status, message, code)
      )
      const onClose = open()
      type(ownPassword(), "my-own-password")
      fireEvent.click(send())
      await waitFor(() =>
        expect(toast.error).toHaveBeenCalledWith(message, expect.anything())
      )
      expect(onClose).not.toHaveBeenCalled()
      expect(send()).toBeTruthy()
    }
  )
})
