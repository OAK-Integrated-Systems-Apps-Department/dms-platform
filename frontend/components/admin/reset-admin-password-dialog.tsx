"use client"

import { toast } from "sonner"

import {
  ConfirmPasswordFields,
  usePasswordConfirmation,
} from "@/components/admin/confirm-password"
import { ConfirmActionDialog } from "@/components/ui/confirm-action-dialog"
import { friendlyMessage } from "@/lib/api-error"
import {
  sendTenantAdminPasswordResetLink,
  type AdminPasswordResetWarning,
  type OrganisationDto,
  type TenantAdminDto,
} from "@/lib/tenants/admin-api"

const WARNING_TEXT: Record<AdminPasswordResetWarning, string> = {
  SESSIONS_NOT_ENDED:
    "their existing sessions could not be ended - ask them to sign out, or send the link again",
  ACCESS_TOKENS_NOT_REVOKED:
    "their current sign-in may keep working for up to 30 minutes",
  AUDIT_NOT_RECORDED:
    "the audit record could not be written - tell your system administrator",
}

/**
 * Platform administrator sends a tenant administrator a password reset link. The administrator chooses their own new
 * password from the emailed link; their current sessions end. Always asks for the signed-in platform administrator's
 * own password (and authenticator code, when they have one); the dialog stays open on any error, and the confirm button
 * is held while a request is in flight (see ConfirmActionDialog), so a double click cannot send two emails.
 */
export function ResetAdminPasswordDialog({
  org,
  admin,
  onClose,
}: {
  org: OrganisationDto
  admin: TenantAdminDto
  onClose: () => void
}) {
  const confirm = usePasswordConfirmation()

  return (
    <ConfirmActionDialog
      open
      onOpenChange={(open) => !open && onClose()}
      title="Send password reset link"
      description={
        <>
          <strong>{admin.displayName}</strong> will get an email with a link to
          choose a new password, and is signed out of every device now. Their
          authenticator app and roles are not changed.
        </>
      }
      confirmLabel="Send password reset link"
      pendingLabel="Sending…"
      confirmDisabled={!confirm.ready}
      onConfirm={async () => {
        try {
          const result = await sendTenantAdminPasswordResetLink(
            confirm.value,
            org.tenantId,
            admin.userId
          )
          const done = `Password reset link sent to ${admin.email}.`
          if (result.warnings.length === 0) {
            toast.success(done)
          } else {
            // The email was sent; say so, then what did not complete.
            toast.warning(
              `${done} But: ${result.warnings.map((w) => WARNING_TEXT[w] ?? w).join("; ")}.`,
              { duration: 15000 }
            )
          }
          return null
        } catch (error) {
          confirm.noteError(error)
          return friendlyMessage(
            error,
            "Could not send the password reset link."
          )
        }
      }}
    >
      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-[12.5px]">
        <dt className="text-muted-foreground">Organisation</dt>
        <dd>{org.tenantName}</dd>
        <dt className="text-muted-foreground">Administrator</dt>
        <dd>{admin.displayName}</dd>
        <dt className="text-muted-foreground">Registered email</dt>
        <dd className="break-all">{admin.email}</dd>
      </dl>

      <ConfirmPasswordFields
        confirm={confirm}
        hint="Enter your own password to confirm."
      />
    </ConfirmActionDialog>
  )
}
