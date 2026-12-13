"use client"

import { toast } from "sonner"

import {
  ConfirmPasswordFields,
  usePasswordConfirmation,
} from "@/components/admin/confirm-password"
import { ConfirmActionDialog } from "@/components/ui/confirm-action-dialog"
import { friendlyMessage } from "@/lib/api-error"
import {
  removeTenantAdmin,
  type OrganisationDto,
  type TenantAdminDto,
} from "@/lib/tenants/admin-api"

const WARNING_TEXT: Record<string, string> = {
  SESSIONS_NOT_ENDED:
    "their existing sessions could not be ended - they stay signed in until they sign out",
  ACCESS_TOKENS_NOT_REVOKED:
    "their current sign-in may keep its administrator access for up to 30 minutes",
  AUDIT_NOT_RECORDED:
    "the audit record could not be written - tell your system administrator",
}

/**
 * Platform administrator takes administrator access away from one of an organisation's administrators. The account and
 * its documents stay; the person is signed out. Always asks for the platform administrator's own password; the dialog
 * stays open on any error (including the server's refusal to remove an organisation's only administrator).
 */
export function RemoveAdminDialog({
  org,
  admin,
  onClose,
  onRemoved,
}: {
  org: OrganisationDto
  admin: TenantAdminDto
  onClose: () => void
  onRemoved: () => void
}) {
  const confirm = usePasswordConfirmation()

  return (
    <ConfirmActionDialog
      open
      onOpenChange={(open) => !open && onClose()}
      title="Remove administrator access"
      description={
        <>
          <strong>{admin.displayName}</strong> will no longer administer{" "}
          {org.tenantName} and is signed out of every device now. Their account
          and documents are kept.
        </>
      }
      confirmLabel="Remove administrator access"
      pendingLabel="Removing…"
      confirmDisabled={!confirm.ready}
      onConfirm={async () => {
        try {
          const result = await removeTenantAdmin(
            confirm.value,
            org.tenantId,
            admin.userId
          )
          const done = `${admin.displayName} is no longer an administrator of ${org.tenantName}.`
          if (result.warnings.length === 0) {
            toast.success(done)
          } else {
            toast.warning(
              `${done} But: ${result.warnings.map((w) => WARNING_TEXT[w] ?? w).join("; ")}.`,
              { duration: 15000 }
            )
          }
          onRemoved()
          return null
        } catch (error) {
          confirm.noteError(error)
          return friendlyMessage(error, "Could not remove the administrator.")
        }
      }}
    >
      <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-[12.5px]">
        <dt className="text-muted-foreground">Organisation</dt>
        <dd>{org.tenantName}</dd>
        <dt className="text-muted-foreground">Administrator</dt>
        <dd>{admin.displayName}</dd>
        <dt className="text-muted-foreground">Email</dt>
        <dd className="break-all">{admin.email}</dd>
      </dl>

      <ConfirmPasswordFields
        confirm={confirm}
        hint="Enter your own password to confirm."
      />
    </ConfirmActionDialog>
  )
}
