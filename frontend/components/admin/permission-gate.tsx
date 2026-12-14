"use client"

import type { ReactNode } from "react"

import { AccessDeniedView } from "@/components/errors/access-denied-view"
import { BackendUnavailable } from "@/components/ui/backend-unavailable"
import { LoadingState } from "@/components/ui/loading-state"
import { useCurrentUser } from "@/lib/auth/use-current-user"
import { usePermissions } from "@/lib/auth/use-permissions"

interface PermissionGateProps {
  /**
   * The permission code(s) required to see this page's content. An array
   * is "any of" — matches how the backend's own `@PreAuthorize` checks
   * are written (e.g. `role.view` OR `role.manage`).
   */
  permission: string | string[]
  children: ReactNode
  /** @deprecated Ignored: every denied page shows the same 403 wording. Kept so existing callers still compile. */
  message?: string
}

/**
 * Route-level guard for admin pages that are purely action-based (Add
 * User, Edit Role, and similar) — the entry-point link into these is
 * already hidden from anyone without the permission (see each page's own
 * list/detail screen), but a direct URL visit needs its own check too,
 * since hiding a link is only ever a UX nicety, not enforcement.
 * <p>
 * This is a frontend-only convenience: the real enforcement is still the
 * backend's own `@PreAuthorize` on the endpoint this page's form submits
 * to, unchanged by anything here. This exists purely so someone without
 * the permission sees an explicit "you can't do this" instead of a form
 * that renders fine and then 403s on submit.
 * <p>
 * While `usePermissions()` is still loading, renders a spinner rather
 * than either the content or the denied state, so a permitted user
 * doesn't see a flash of "access denied" before their real permission
 * set arrives.
 */
export function PermissionGate({ permission, children }: PermissionGateProps) {
  const { hasAnyPermission, isLoading } = usePermissions()
  const currentUser = useCurrentUser()
  const codes = Array.isArray(permission) ? permission : [permission]
  const allowed = hasAnyPermission(...codes)

  if (isLoading) {
    return <LoadingState />
  }

  // The permissions could not be loaded (connection lost): that says nothing about what the user may do, so do not
  // tell them they are denied. The toast explains the failure; this offers the way out.
  if (!allowed && currentUser.isError) {
    return <BackendUnavailable onRetry={() => void currentUser.refetch()} />
  }

  // Decided, and the answer is no: the 403 view in this page's own layout (never a redirect, never the content).
  if (!allowed) return <AccessDeniedView />

  return <>{children}</>
}
