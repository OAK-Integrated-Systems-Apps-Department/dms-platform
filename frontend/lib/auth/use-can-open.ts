"use client"

import { isNavItemAllowed, isNavItemRestricted } from "@/lib/auth/nav-access"
import { navItemFor } from "@/lib/auth/route-access"
import { useIsPlatformAdmin } from "@/lib/auth/use-is-platform-admin"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"

/**
 * Whether the signed-in person may open an address, by the same rule as the sidebar and the server-side check. For links
 * that are not in the sidebar (breadcrumbs, shortcuts): render them as plain text, not as a link to a 403, when this is false.
 * Until the permissions are known the answer is "no" for restricted areas, so a link never flashes in and then goes away.
 */
export function useCanOpen(): (href: string) => boolean {
  const { permissions } = usePermissions()
  const { isPlatformAdmin } = useIsPlatformAdmin()
  const { isTenantAdmin } = useIsTenantAdmin()
  return (href) => {
    const item = navItemFor(href)
    if (!item || !isNavItemRestricted(item)) return true
    return isNavItemAllowed(item, { permissions, isPlatformAdmin, isTenantAdmin })
  }
}
