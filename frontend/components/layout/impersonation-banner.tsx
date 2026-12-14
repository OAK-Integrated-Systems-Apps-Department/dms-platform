"use client"

import { useEffect, useRef } from "react"
import { UserCog } from "lucide-react"

import { useCurrentUser } from "@/lib/auth/use-current-user"
import { useImpersonation } from "@/lib/auth/use-impersonation"

import { SHELL_BANNER_HEIGHT_VAR } from "./shell-banner"

/**
 * Persistent, sticky strip shown on every admin page for the duration of an
 * "Act as User" session — the "clearly indicate this is an impersonated
 * session" requirement. Reads `impersonating`/`impersonatorDisplayName`
 * straight off `useCurrentUser()` (`GET /api/v1/users/me`), which is itself
 * derived server-side from the trusted session context (see backend
 * UserResponse's own doc comment) — there is nothing here for the frontend
 * to forge or misrepresent, it's purely a display of what the backend has
 * already decided.
 *
 * Same warning-toned palette as the "Pending" user badge (`--gold`/
 * `--gold-tint`/`--gold-foreground`) rather than an error color — being
 * impersonated is an expected, intentional admin action, not a fault
 * condition.
 */
export function ImpersonationBanner() {
  const { data: user } = useCurrentUser()

  if (!user?.impersonating) {
    return null
  }

  return (
    <BannerStrip
      displayName={user.displayName}
      impersonatorDisplayName={user.impersonatorDisplayName}
    />
  )
}

function BannerStrip({
  displayName,
  impersonatorDisplayName,
}: {
  displayName: string
  impersonatorDisplayName?: string | null
}) {
  const { stopImpersonation, isStopping } = useImpersonation()
  const ref = useRef<HTMLDivElement>(null)

  // Publish the strip's height so full-height views (the Access Denied page) can leave room for it instead of
  // assuming a fixed header - otherwise the page is taller than the screen while someone is being impersonated.
  useEffect(() => {
    const el = ref.current
    if (!el) return
    const root = document.documentElement
    const publish = () =>
      root.style.setProperty(
        SHELL_BANNER_HEIGHT_VAR,
        `${Math.round(el.getBoundingClientRect().height)}px`
      )
    publish()
    const observer =
      typeof ResizeObserver === "undefined" ? null : new ResizeObserver(publish)
    observer?.observe(el)
    return () => {
      observer?.disconnect()
      root.style.removeProperty(SHELL_BANNER_HEIGHT_VAR)
    }
  }, [])

  return (
    <div
      ref={ref}
      className="flex items-center justify-center gap-2.5 border-b border-[var(--gold)] bg-[var(--gold-tint)] px-4 py-2 text-[13px] text-[var(--gold-foreground)]"
    >
      <UserCog size={15} className="shrink-0" />
      <span>
        Viewing as <strong className="font-semibold">{displayName}</strong>
        {impersonatorDisplayName && (
          <> - impersonated by {impersonatorDisplayName}</>
        )}
      </span>
      <button
        type="button"
        onClick={() => stopImpersonation()}
        disabled={isStopping}
        className="ml-1 inline-flex h-[38px] shrink-0 items-center justify-center rounded-btn border border-[var(--gold-foreground)] px-4 text-[13px] font-semibold text-[var(--gold-foreground)] transition-colors hover:bg-[var(--gold)]/20 disabled:cursor-not-allowed disabled:opacity-60"
      >
        {isStopping ? "Returning…" : "Return to Admin"}
      </button>
    </div>
  )
}
