"use client"

import type { ReactNode } from "react"
import { usePathname } from "next/navigation"

import { AccessDeniedView } from "@/components/errors/access-denied-view"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { BackendUnavailable } from "@/components/ui/backend-unavailable"
import { LoadingState } from "@/components/ui/loading-state"
import { isPublicPath } from "@/lib/auth/public-paths"
import { isNavItemAllowed, isNavItemRestricted } from "@/lib/auth/nav-access"
import { navItemFor } from "@/lib/auth/route-access"
import { useCurrentUser } from "@/lib/auth/use-current-user"
import { useIsPlatformAdmin } from "@/lib/auth/use-is-platform-admin"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"
import type { NavItem } from "@/components/dashboard/types"

/**
 * The one authorization boundary for every area the sidebar restricts (all of /admin, and the permission-gated modules).
 * <p>
 * It decides from the same rule the sidebar uses and the server-side check in proxy.ts uses (navItemFor +
 * isNavItemAllowed), BEFORE the page component is mounted. So an unauthorized page never mounts: its data hooks never run,
 * no protected request is made and nothing restricted can flash. While the permissions are loading the layout shows a
 * loading state; a failed read shows "unavailable" (not "denied"); a decided "no" shows the 403 view in the layout.
 * Pages may still add a stricter rule of their own (PermissionGate / GuardedRoute); this is the floor for the whole area.
 * Client-side only: the API and the proxy still enforce independently.
 */
export function RouteAccessBoundary({ children }: { children: ReactNode }) {
  const pathname = usePathname()
  const item = isPublicPath(pathname) ? undefined : navItemFor(pathname)
  if (!item || !isNavItemRestricted(item)) return <>{children}</>
  return <Restricted item={item}>{children}</Restricted>
}

function Restricted({
  item,
  children,
}: {
  item: NavItem
  children: ReactNode
}) {
  const { permissions, isLoading } = usePermissions()
  const currentUser = useCurrentUser()
  const platform = useIsPlatformAdmin()
  const tenant = useIsTenantAdmin()
  const needsRoles = Boolean(
    item.platformAdminOnly || item.adminOnly || item.platformAdminOrPermission
  )

  const rolesSettled = !needsRoles || (!platform.isPending && !tenant.isPending)
  const settled = !isLoading && !currentUser.isPending && rolesSettled
  const allowed =
    settled &&
    isNavItemAllowed(item, {
      permissions,
      isPlatformAdmin: platform.isPlatformAdmin,
      isTenantAdmin: tenant.isTenantAdmin,
    })

  if (allowed) return <>{children}</>
  return (
    <DashboardShell fillHeight>
      {!settled ? (
        <LoadingState message="Checking your access…" />
      ) : // A platform administrator has no local profile, so /users/me fails by design: that is not "could not load".
      currentUser.isError && !platform.isPlatformAdmin && platform.isError ? (
        <BackendUnavailable onRetry={() => void currentUser.refetch()} />
      ) : (
        <AccessDeniedView />
      )}
    </DashboardShell>
  )
}
