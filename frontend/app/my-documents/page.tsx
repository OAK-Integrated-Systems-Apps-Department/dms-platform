"use client"

import { Suspense } from "react"

import { AdminBreadcrumb } from "@/components/admin/admin-breadcrumb"
import { PermissionGate } from "@/components/admin/permission-gate"
import { DocumentBrowser } from "@/components/documents/document-browser"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { usePageTitle } from "@/lib/use-page-title"

/**
 * My Documents: every document the signed-in user owns - including the ones
 * they uploaded and have not shared, which no one else can see. Documents
 * (the shared area) lists only what is open to the organisation.
 */
export default function MyDocumentsPage() {
  usePageTitle("My Documents")

  return (
    <DashboardShell initialActiveLabel="My Documents">
      <AdminBreadcrumb
        className="mb-3"
        segments={[
          { label: "Dashboard", href: "/" },
          { label: "My Documents" },
        ]}
      />
      <div className="mb-4 flex flex-wrap items-baseline gap-x-3 gap-y-0.5">
        <h1 className="font-heading text-[22px] font-semibold tracking-[-0.01em]">
          My Documents
        </h1>
        <p className="text-[13px] leading-[1.5] text-muted-foreground">
          Documents you uploaded or own. A new upload is visible only to you
          until you share it with people or open it to the whole organisation
          from its Access setting.
        </p>
      </div>
      <PermissionGate permission={PermissionCodes.DOCM_DOCUMENTS_VIEW}>
        <Suspense fallback={null}>
          <DocumentBrowser scope="mine" />
        </Suspense>
      </PermissionGate>
    </DashboardShell>
  )
}
