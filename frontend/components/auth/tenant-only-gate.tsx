"use client"

import type { ReactNode } from "react"

import { AccessDeniedView } from "@/components/errors/access-denied-view"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { LoadingState } from "@/components/ui/loading-state"
import { useDashboardScope } from "@/lib/auth/use-dashboard-scope"

/**
 * Guard for a page that belongs to the caller's own organisation (My Tasks, Inbox, Mentions). A platform administrator
 * has no tenant, so every request such a page makes would be refused: the page is not mounted at all for them (no data
 * hook runs, nothing polls), and nothing mounts before the profile has resolved either. Front-end only - the API still
 * answers 401 TENANT_CONTEXT_MISSING on its own.
 */
export function TenantOnlyGate({ children }: { children: ReactNode }) {
  const { isPending, isPlatform } = useDashboardScope()
  if (!isPending && !isPlatform) return <>{children}</>
  return (
    <DashboardShell fillHeight>
      {isPending ? (
        <LoadingState message="Checking your access…" />
      ) : (
        <AccessDeniedView />
      )}
    </DashboardShell>
  )
}
