import type { QueryClient, QueryKey } from "@tanstack/react-query"

/**
 * How a change in the caller's resolved access should be handled. The backend decides every request on its own; this
 * only keeps what is already on screen and in the cache honest.
 *
 * Synchronisation: there is no push channel for permission changes, so the open page asks again - every
 * PERMISSION_REFRESH_MS while the tab is visible, when the tab regains focus, after any 403, and on every
 * navigation that mounts a permission reader. Worst case, a revoked permission is still reflected on screen for
 * about PERMISSION_REFRESH_MS (60 s) in a tab that stays in view; the server refuses the request the moment it is made.
 */
export const PERMISSION_REFRESH_MS = 60_000

export interface AccessSnapshot {
  userId: string
  permissions: readonly string[]
}

export type AccessChange =
  | "none"
  | "identity" // a different person (impersonation start/stop)
  | "revoked" // the same person lost something (possibly also gained something)
  | "granted" // the same person only gained

/** Queries that describe who the caller is: kept (and refreshed), never thrown away as "protected data". */
const AUTH_KEYS = new Set([
  "current-user",
  "current-user-my-platform-roles",
  "current-user-platform-roles",
])

export function isAuthQuery(key: QueryKey): boolean {
  return typeof key[0] === "string" && AUTH_KEYS.has(key[0])
}

export function classifyAccessChange(
  previous: AccessSnapshot | undefined,
  next: AccessSnapshot
): AccessChange {
  if (!previous) return "none" // the first answer is a baseline, not a change
  if (previous.userId !== next.userId) return "identity"
  const before = new Set(previous.permissions)
  const after = new Set(next.permissions)
  const lost = [...before].some((p) => !after.has(p))
  if (lost) return "revoked"
  const gained = [...after].some((p) => !before.has(p))
  return gained ? "granted" : "none"
}

/**
 * identity / revoked: stop and drop every cached answer that was obtained under the old access, so nothing protected
 * is shown from cache and nothing in flight can write back. granted: refetch what is on screen so newly allowed
 * areas fill in. Identity queries are refreshed in all cases.
 */
export function applyAccessChange(client: QueryClient, change: AccessChange) {
  if (change === "none") return
  const protectedData = (query: { queryKey: QueryKey }) =>
    !isAuthQuery(query.queryKey)
  if (change === "identity" || change === "revoked") {
    void client.cancelQueries({ predicate: protectedData })
    client.removeQueries({ predicate: protectedData })
  } else {
    void client.invalidateQueries({ predicate: protectedData })
  }
  void client.invalidateQueries({
    predicate: (query) =>
      isAuthQuery(query.queryKey) && query.queryKey[0] !== "current-user",
  })
}
