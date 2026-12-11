"use client"

import { AdminBreadcrumb } from "@/components/admin/admin-breadcrumb"
import { RedirectWhenDenied } from "@/components/admin/redirect-when-denied"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { ScannerAdmin } from "@/components/scanning/scanner-admin"
import { LoadingState } from "@/components/ui/loading-state"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"
import { usePageTitle } from "@/lib/use-page-title"

/**
 * Scanner integration for the organisation: office gateways, the watched folders mapped to DMS folders, and the
 * scanners they report. Gateways and sources are for tenant administrators; the scanners list is also open to anyone
 * granted the manage-scanners permission - the same rules the endpoints enforce.
 */
export default function ScannerAdminPage() {
  usePageTitle("Scanners")
  const { isTenantAdmin, isPending } = useIsTenantAdmin()
  const { hasPermission, isLoading } = usePermissions()
  const allowed =
    isTenantAdmin || hasPermission(PermissionCodes.SCAN_SCANNERS_MANAGE)
  return (
    <DashboardShell initialActiveLabel="Scanners">
      <AdminBreadcrumb
        className="mb-3"
        segments={[{ label: "Dashboard", href: "/" }, { label: "Scanners" }]}
      />
      <div className="mb-5">
        <h1 className="mb-1.5 font-heading text-[26px] font-semibold tracking-[-0.01em]">
          Scanners
        </h1>
        <p className="text-[13.5px] leading-[1.6] text-muted-foreground">
          Let people scan straight into DMS, and file PDFs from scanner panels
          and vendor apps automatically.
        </p>
      </div>
      {isPending || isLoading ? (
        <LoadingState message="Checking your access…" />
      ) : allowed ? (
        <ScannerAdmin />
      ) : (
        <RedirectWhenDenied message="You need permission to manage scanners." />
      )}
    </DashboardShell>
  )
}
