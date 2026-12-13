"use client"

import { useQuery } from "@tanstack/react-query"

import { useDashboardScope } from "@/lib/auth/use-dashboard-scope"

import { fetchMyTaskCount } from "./api"

/** Open/overdue counts for the sidebar's My Tasks badge - polled like the queue itself. */
export function useMyTaskCount(enabled = true) {
  // Tenant-scoped: idle until the profile has resolved to a tenant user (a platform administrator never qualifies).
  const { isTenant } = useDashboardScope()
  return useQuery({
    queryKey: ["workflow", "task-count"],
    queryFn: fetchMyTaskCount,
    refetchInterval: 15_000,
    refetchOnWindowFocus: true,
    retry: false,
    enabled: enabled && isTenant,
  })
}
