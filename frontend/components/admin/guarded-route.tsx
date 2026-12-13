"use client"

import type { ReactNode } from "react"

import { AccessDeniedView } from "@/components/errors/access-denied-view"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { BackendUnavailable } from "@/components/ui/backend-unavailable"
import { LoadingState } from "@/components/ui/loading-state"
import { useCurrentUser } from "@/lib/auth/use-current-user"
import { usePermissions } from "@/lib/auth/use-permissions"

/**
 * Route-level guard for a page that draws its own DashboardShell (so PermissionGate, which sits inside the shell, cannot
 * wrap it) and that fetches data as soon as it mounts.
 * <p>
 * Nothing is mounted - so nothing is fetched and no restricted content can flash - until the permissions are known:
 * <ul>
 *   <li>loading: the layout with a loading state;</li>
 *   <li>none of the permissions held (ANY of them is enough): the layout with the 403 page;</li>
 *   <li>otherwise: the page, which brings its own layout.</li>
 * </ul>
 * Front-end only: the API behind the page still enforces the same rule.
 */
export function GuardedRoute({
  permission,
  activeLabel,
  children,
}: {
  permission: string | string[]
  /** Which sidebar entry is highlighted while the guard (not the page) is on screen. */
  activeLabel?: string
  children: ReactNode
}) {
  const { hasAnyPermission, isLoading } = usePermissions()
  const currentUser = useCurrentUser()
  const codes = Array.isArray(permission) ? permission : [permission]

  if (hasAnyPermission(...codes)) return <>{children}</>

  return (
    <DashboardShell initialActiveLabel={activeLabel} fillHeight>
      {isLoading ? (
        <LoadingState message="Checking your access…" />
      ) : currentUser.isError ? (
        // Permissions could not be read: that says nothing about what they may do, so do not say "denied".
        <BackendUnavailable onRetry={() => void currentUser.refetch()} />
      ) : (
        <AccessDeniedView />
      )}
    </DashboardShell>
  )
}
