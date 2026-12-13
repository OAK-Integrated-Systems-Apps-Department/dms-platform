import type { NavItem } from "@/components/dashboard/types"

/**
 * Who is asking, as far as an access rule is concerned. Built from the same two backend answers wherever it is needed
 * (GET /users/me for `permissions`, GET /users/me/platform-roles for the roles), so the sidebar in the browser and the
 * server-side check in proxy.ts cannot disagree.
 */
export interface AccessContext {
  /** Effective, database-driven permission codes (for an impersonated session: the impersonated user's). */
  permissions: readonly string[]
  isPlatformAdmin: boolean
  isTenantAdmin: boolean
}

/** What a nav item asks of the caller, ignoring optional features (those are a deployment switch, not a permission). */
export function isNavItemAllowed(item: NavItem, who: AccessContext): boolean {
  const has = (code: string) => who.permissions.includes(code)
  if (item.platformAdminOnly && !who.isPlatformAdmin) return false
  if (item.adminOnly && !who.isPlatformAdmin && !who.isTenantAdmin) return false
  if (item.platformAdminOrPermission && !who.isPlatformAdmin && !has(item.platformAdminOrPermission)) return false
  if (item.permission) {
    const codes = Array.isArray(item.permission) ? item.permission : [item.permission]
    if (!codes.some(has)) return false
  }
  return true
}

/** True when the item restricts anyone at all - an unrestricted item (Dashboard, Search...) is open to every signed-in user. */
export function isNavItemRestricted(item: NavItem): boolean {
  return Boolean(item.permission || item.platformAdminOnly || item.adminOnly || item.platformAdminOrPermission)
}
