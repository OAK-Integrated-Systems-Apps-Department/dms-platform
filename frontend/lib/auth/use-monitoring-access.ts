"use client"

import { useIsPlatformAdmin } from "@/lib/auth/use-is-platform-admin"

/**
 * What the caller may see on System Monitoring.
 *
 * Platform administrators only: the data is installation-wide.
 *
 * `isPending` is true only while we can't yet say no: a platform admin has no
 * tenant, so /me never answers for them and must not keep this pending.
 */
export function useMonitoringAccess() {
  const { isPlatformAdmin, isPending: rolesPending } = useIsPlatformAdmin()

  // Monitoring data spans every tenant, so the backend serves it to platform administrators only (QA-002);
  // the shad.* codes no longer grant access, and the UI must not offer what the API refuses.
  const canView = isPlatformAdmin
  const canViewLogs = isPlatformAdmin

  return {
    canView,
    canViewLogs,
    isPending: !canView && rolesPending,
  }
}
