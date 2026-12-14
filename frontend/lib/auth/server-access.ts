import { isNavItemAllowed, isNavItemRestricted, type AccessContext } from "@/lib/auth/nav-access"
import { navItemFor } from "@/lib/auth/route-access"

/**
 * The server-side answer to "may this signed-in person open this address?", used by proxy.ts so that a direct visit to
 * a page they may not use is answered with a real HTTP 403 (a component cannot change the status of the response that
 * already carries it).
 * <ul>
 *   <li><b>allow</b> - the area is open to every signed-in user, or the caller's permissions satisfy its rule;</li>
 *   <li><b>deny</b> - authorization was established and the answer is no (HTTP 403);</li>
 *   <li><b>unavailable</b> - it could not be established (the permission service is down or slow): fail closed with
 *       HTTP 503, never 403 (not a refusal) and never "allow";</li>
 *   <li><b>unauthenticated</b> - the backend does not accept the session cookie (expired access token). This is a
 *       session matter, not a permission one, so it is left to the existing refresh-and-sign-in flow; the page's own
 *       client guard and the API still apply.</li>
 * </ul>
 * The rule comes from the sidebar's own definition (navItemFor / isNavItemAllowed) and the answer from Spring Boot's
 * GET /users/me (permissions) and GET /users/me/platform-roles: nothing is re-implemented here, nothing is cached
 * between requests (a module-level cache would leak between users), and the caller's cookie is only forwarded to the
 * backend, never to the browser.
 */
export type AccessDecision = "allow" | "deny" | "unavailable" | "unauthenticated"

const TIMEOUT_MS = 4000

type Fetcher = (url: string, init: RequestInit) => Promise<Response>

async function read<T>(
  fetcher: Fetcher,
  base: string,
  path: string,
  cookie: string
): Promise<{ status: number; body?: T }> {
  try {
    const response = await fetcher(`${base}${path}`, {
      headers: { cookie, accept: "application/json" },
      cache: "no-store",
      signal: AbortSignal.timeout(TIMEOUT_MS),
    })
    if (!response.ok) return { status: response.status }
    return { status: response.status, body: (await response.json()) as T }
  } catch {
    return { status: 0 } // unreachable, timed out or unreadable: "could not establish"
  }
}

export async function decideRouteAccess(
  pathname: string,
  cookie: string,
  options: { base: string; fetcher?: Fetcher } 
): Promise<AccessDecision> {
  const item = navItemFor(pathname)
  if (!item || !isNavItemRestricted(item)) return "allow"

  const fetcher: Fetcher = options.fetcher ?? ((url, init) => fetch(url, init))
  const needsPermissions = Boolean(item.permission || item.platformAdminOrPermission)
  const [roles, me] = await Promise.all([
    read<string[]>(fetcher, options.base, "/api/v1/users/me/platform-roles", cookie),
    needsPermissions
      ? read<{ permissions?: string[] }>(fetcher, options.base, "/api/v1/users/me", cookie)
      : Promise.resolve({ status: 200, body: { permissions: [] } } as const),
  ])

  if (roles.status === 401) return "unauthenticated"
  if (roles.status !== 200 || !roles.body) return "unavailable"

  const isPlatformAdmin = roles.body.includes("PLATFORM_ADMIN")
  // A platform administrator has no tenant, so /users/me answers 401 for them by design: no permissions, not a failure.
  if (me.status === 401 && !isPlatformAdmin) return "unauthenticated"
  if (me.status !== 200 && !(me.status === 401 && isPlatformAdmin)) return "unavailable"

  const who: AccessContext = {
    permissions: me.status === 200 ? (me.body?.permissions ?? []) : [],
    isPlatformAdmin,
    isTenantAdmin: roles.body.includes("TENANT_ADMIN"),
  }
  return isNavItemAllowed(item, who) ? "allow" : "deny"
}
