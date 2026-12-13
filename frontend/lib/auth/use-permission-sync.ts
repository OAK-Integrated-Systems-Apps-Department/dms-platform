"use client"

import { useEffect, useRef } from "react"
import { useQuery, useQueryClient } from "@tanstack/react-query"
import { usePathname } from "next/navigation"
import { toast } from "sonner"

import { isPublicPath } from "@/lib/auth/public-paths"
import {
  applyAccessChange,
  classifyAccessChange,
  PERMISSION_REFRESH_MS,
  type AccessSnapshot,
} from "@/lib/auth/permission-sync"
import { currentUserQueryOptions } from "@/lib/auth/use-current-user"

/**
 * Keeps the open page in step with the server's view of the caller. One observer for the whole app: it re-reads
 * `/users/me` on a bounded timer (visible tab only; also on focus, via react-query), and when the answer differs from
 * the last one it clears or refreshes the cached data and tells the person once. The sidebar, the route boundary and
 * every button already read the same query, so they update by themselves.
 * Nothing runs on public pages (sign-in, session-expired) and a failed read stops the timer instead of looping.
 */
export function usePermissionSync(intervalMs: number = PERMISSION_REFRESH_MS) {
  const client = useQueryClient()
  const pathname = usePathname()
  const { data } = useQuery({
    ...currentUserQueryOptions,
    enabled: !isPublicPath(pathname),
    refetchInterval: (query) =>
      query.state.status === "error" ? false : intervalMs,
    refetchIntervalInBackground: false,
  })
  const last = useRef<AccessSnapshot | undefined>(undefined)

  useEffect(() => {
    if (!data) return
    const next: AccessSnapshot = {
      userId: data.userId,
      permissions: data.permissions,
    }
    const change = classifyAccessChange(last.current, next)
    last.current = next
    if (change === "none") return
    applyAccessChange(client, change)
    if (change === "revoked")
      toast.info("Your access has changed.", {
        id: "access-changed",
        description: "Some pages and actions are no longer available to you.",
      })
  }, [data, client])
}
