import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { ApiError } from "@/lib/api-error"
import type { OrganisationDto, TenantAdminDto } from "@/lib/tenants/admin-api"

const mocks = vi.hoisted(() => ({
  removeTenantAdmin: vi.fn(),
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
  removeTenantAdmin: mocks.removeTenantAdmin,
}))

import { RemoveAdminDialog } from "./remove-admin-dialog"

const org = { tenantId: "t1", tenantName: "Acme Ltd" } as OrganisationDto
const admin = {
  userId: "u1",
  displayName: "Ada Admin",
  email: "ada@acme.example.com",
} as TenantAdminDto

function open() {
  const onClose = vi.fn()
  const onRemoved = vi.fn()
  render(
    <RemoveAdminDialog
      org={org}
      admin={admin}
      onClose={onClose}
      onRemoved={onRemoved}
    />
  )
  return { onClose, onRemoved }
}
const type = (el: HTMLElement, value: string) =>
  fireEvent.change(el, { target: { value } })
const ownPassword = () => screen.getByLabelText("Your password")
const confirmButton = () =>
  screen.getByRole("button", {
    name: "Remove administrator access",
  }) as HTMLButtonElement

describe("RemoveAdminDialog", () => {
  beforeEach(() => {
    mocks.removeTenantAdmin.mockReset()
    mocks.toastSuccess.mockReset()
    mocks.toastWarning.mockReset()
  })

  it("needs the platform administrator's own password", () => {
    open()
    expect(confirmButton().disabled).toBe(true)
    type(ownPassword(), "my-own-password")
    expect(confirmButton().disabled).toBe(false)
  })

  it("removes access, tells the list to refresh and reports success", async () => {
    mocks.removeTenantAdmin.mockResolvedValue({
      adminAccessRemoved: true,
      warnings: [],
    })
    const { onRemoved } = open()
    type(ownPassword(), "my-own-password")
    fireEvent.click(confirmButton())

    await waitFor(() => expect(onRemoved).toHaveBeenCalledTimes(1))
    const args = mocks.removeTenantAdmin.mock.calls[0]
    expect(args[0].password).toBe("my-own-password")
    expect([args[1], args[2]]).toEqual(["t1", "u1"])
    expect(mocks.toastSuccess).toHaveBeenCalledWith(
      expect.stringContaining("no longer an administrator of Acme Ltd")
    )
  })

  it("warns, rather than failing, when signing them out did not complete", async () => {
    mocks.removeTenantAdmin.mockResolvedValue({
      adminAccessRemoved: true,
      warnings: ["SESSIONS_NOT_ENDED"],
    })
    const { onRemoved } = open()
    type(ownPassword(), "my-own-password")
    fireEvent.click(confirmButton())

    await waitFor(() => expect(mocks.toastWarning).toHaveBeenCalledTimes(1))
    expect(mocks.toastWarning.mock.calls[0][0]).toMatch(
      /sessions could not be ended/
    )
    expect(mocks.toastSuccess).not.toHaveBeenCalled()
    expect(onRemoved).toHaveBeenCalled()
  })

  it("stays open and shows the server's refusal for the only administrator", async () => {
    const { toast } = await import("sonner")
    const message =
      "This is the organisation's only administrator. Add another one before removing this one."
    mocks.removeTenantAdmin.mockRejectedValue(
      new ApiError(409, message, "INVALID_STATE")
    )
    const { onClose, onRemoved } = open()
    type(ownPassword(), "my-own-password")
    fireEvent.click(confirmButton())

    await waitFor(() =>
      expect(toast.error).toHaveBeenCalledWith(message, expect.anything())
    )
    expect(onClose).not.toHaveBeenCalled()
    expect(onRemoved).not.toHaveBeenCalled()
  })
})
