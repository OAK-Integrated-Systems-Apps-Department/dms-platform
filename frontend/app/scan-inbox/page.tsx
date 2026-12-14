"use client"

import { DashboardShell } from "@/components/layout/dashboard-shell"
import { ScanInbox } from "@/components/scanning/scan-inbox"
import { LoadingState } from "@/components/ui/loading-state"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"
import { usePageTitle } from "@/lib/use-page-title"

/** Scans waiting for someone to choose where they go. Tenant administrators and holders of scan.inbox.file. */
export default function ScanInboxPage() {
  usePageTitle("Scan inbox")
  const { isTenantAdmin, isPending } = useIsTenantAdmin()
  const { hasPermission, isLoading } = usePermissions()
  const allowed =
    isTenantAdmin || hasPermission(PermissionCodes.SCAN_INBOX_FILE)
  return (
    <DashboardShell initialActiveLabel="Scan inbox">
      <h1 className="mb-1.5 font-heading text-[26px] font-semibold tracking-[-0.01em]">
        Scan inbox
      </h1>
      {isPending || isLoading ? (
        <LoadingState message="Checking your access…" />
      ) : allowed ? (
        <ScanInbox />
      ) : (
        <p className="text-[13.5px] text-muted-foreground">
          You do not have access to the scan inbox.
        </p>
      )}
    </DashboardShell>
  )
}
