"use client"

import { useQuery } from "@tanstack/react-query"

import { API_BASE_URL } from "@/lib/api-config"
import { isNoTenantContext } from "@/lib/api-error"
import { apiFetchJson } from "@/lib/api-fetch"
import { currentIdentityEpoch } from "@/lib/auth/identity-epoch"

/** Mirrors backend/dms-core's UserResponse DTO (only the fields the UI uses). */
export interface CurrentUser {
  userId: string
  tenantId: string
  email: string
  firstName: string
  lastName: string
  displayName: string
  mfaEnabled: boolean
  status: string
  createdAt: string
  /** ISO timestamp of this user's last password change via our own /update-password or /reset-password flow, or null if they've never changed it under this tracking. Doesn't see a change made directly through Keycloak's own hosted Account Console. */
  lastPasswordChangedAt: string | null
  /** ISO timestamp stamped by dms-core on every successful sign-in (`AuthService#recordLastLogin`) - so while signed in, this is the current session's sign-in time. Null if the user has never signed in. */
  lastLoginAt: string | null
  /** Job title (1.4) - shown on a placed signature alongside name/department/date, or null if unset. Self-set via PUT /api/v1/users/me. */
  position: string | null
  /** Resolved department name (1.4), or null if unset - `/me`-only, like `permissions`/`roles`: not resolvable any other self-service way (see backend `UserResponse#departmentName`'s own doc comment). Used by the signature-placement preview to approximate what `SignatureStampComposer` will actually stamp. */
  departmentName: string | null
  /** Role names for display only (never for gating - use `permissions`): fixed platform roles (`PLATFORM_ADMIN`/`TENANT_ADMIN`/`MEMBER`) first, then the tenant-defined roles that currently apply. `/me`-only, like `permissions`. */
  roles: string[]
  /**
   * The caller's own resolved permission codes (role assignments'
   * grants, flattened/deduplicated server-side — see
   * `AuthorizationService#myEffectivePermissionCodes`). Only ever
   * present on this "me" call, not on any other endpoint that happens to
   * return the same shape. `usePermissions()` is the intended way to
   * read this — components shouldn't reach into `useCurrentUser` for it
   * directly.
   */
  permissions: string[]
  /**
   * Whether the current session is operating under an "Act as User"
   * impersonation grant - server-computed from the trusted session context
   * (see backend UserResponse's own doc comment), never something the
   * frontend can set or infer on its own. `ImpersonationBanner` is the
   * only reader of this and `impersonatorDisplayName`.
   */
  impersonating: boolean
  /** The real admin's display name while impersonating; null otherwise. */
  impersonatorDisplayName: string | null
}

/** "Ada Lovelace" -> "AL". Exported so the account-menu fallback derives initials the same way. */
export function initialsOf(displayName: string): string {
  const parts = displayName.trim().split(/\s+/)
  const first = parts[0]?.[0] ?? ""
  const last = parts.length > 1 ? (parts[parts.length - 1]?.[0] ?? "") : ""
  return (first + last).toUpperCase() || "?"
}

async function fetchCurrentUser(): Promise<CurrentUser> {
  const epoch = currentIdentityEpoch()
  const user = await apiFetchJson<CurrentUser>(
    `${API_BASE_URL}/api/v1/users/me`,
    undefined,
    "Could not load your profile."
  )
  // The signed-in identity changed while this was in flight (impersonation started or stopped): the answer is the
  // previous identity's. Never let it stand in for the current one - ask again under the new identity.
  if (epoch !== currentIdentityEpoch()) return fetchCurrentUser()
  return user
}

/**
 * Loads the real signed-in user from dms-core (GET /api/v1/users/me),
 * which replaced the dashboard's old mock user.
 * `initials` is derived client-side since the backend doesn't return one.
 */
export const currentUserQueryOptions = {
  queryKey: ["current-user"],
  queryFn: fetchCurrentUser,
  retry: false,
  // A caller with no local profile (a platform administrator: /users/me answers 401 by design) leaves this query in
  // "error". Retrying it whenever another component mounts resets it to "pending" for a moment, which makes
  // RouteAccessBoundary swap the page for its loading state, unmount it, remount it and retry again - a request storm
  // and a page that never renders. An errored profile is re-read on focus, after a 403 and by the permission watcher.
  retryOnMount: false,
} as const

export function useCurrentUser() {
  const query = useQuery(currentUserQueryOptions)
  // A profile that has already failed (and never succeeded) is a terminal answer, not "still loading": while it is
  // re-read in the background (focus, the permission watcher) react-query reports it as pending again, and callers
  // that gate on "pending" would swap the page for a spinner each time. Keep reporting the failure until data arrives.
  const failedBefore = !query.data && query.errorUpdatedAt > 0

  return {
    ...query,
    isPending: query.isPending && !failedBefore,
    isLoading: query.isLoading && !failedBefore,
    isError: query.isError || failedBefore,
    /** Signed in, but with no tenant profile (a platform administrator): not an expired session, not a failure to retry. */
    noTenantContext: isNoTenantContext(query.error),
    initials: query.data ? initialsOf(query.data.displayName) : undefined,
  }
}
