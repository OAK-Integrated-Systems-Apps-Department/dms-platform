"use client"

import Link from "next/link"
import { useRouter } from "next/navigation"
import { ArrowLeft, LayoutDashboard, ShieldAlert } from "lucide-react"

import { buttonVariants } from "@/components/ui/button"
import { cn } from "@/lib/utils"

/** The one wording for "you may not open this page". Shown as is: it names no permission, resource or backend detail. */
export const ACCESS_DENIED_TITLE = "Access Denied"
export const ACCESS_DENIED_MESSAGE =
  "You don't have permission to access this page. Please contact your administrator if you believe this is an error."

/**
 * The application-wide 403, for a signed-in person who opens a page their permissions do not cover.
 * <p>
 * It renders inside whatever layout the page already has (the sidebar stays, so nothing restricted is shown and the
 * person can still navigate), and replaces the page's content. It is a view, not a redirect: the address stays, so a
 * refresh gives the same answer and Back behaves normally.
 * <p>
 * Both buttons go only where nobody can be refused: the dashboard is open to every signed-in user, and "Go back" never
 * pushes anything (it steps through history, or goes to the dashboard when there is no history), so neither can start a
 * redirect loop. Show it only once access has been decided (permissions loaded, answer is no), see PermissionGate.
 */
export function AccessDeniedView({ className }: { className?: string }) {
  const router = useRouter()
  const goBack = () => {
    if (typeof window !== "undefined" && window.history.length > 1)
      router.back()
    else router.replace("/")
  }
  return (
    <section
      role="alert"
      aria-labelledby="access-denied-title"
      className={cn(
        "flex min-h-[calc(100dvh-10rem-var(--shell-banner-h,0px))] flex-1 flex-col items-center justify-center gap-3 rounded-lg border border-border bg-card px-6 py-16 text-center shadow-[var(--ledger-shadow)]",
        className
      )}
    >
      <title>{`${ACCESS_DENIED_TITLE} · 403`}</title>
      <div
        aria-hidden="true"
        className="flex size-16 items-center justify-center rounded-full border border-[color-mix(in_srgb,var(--rust)_40%,transparent)] bg-[var(--rust-tint)]"
      >
        <ShieldAlert size={30} className="text-[var(--rust)]" />
      </div>
      <p className="font-mono text-[11px] font-medium tracking-[0.2em] text-[var(--rust)]">
        ERROR 403
      </p>
      <h1
        id="access-denied-title"
        className="font-heading text-[24px] leading-tight font-semibold tracking-[-0.01em] sm:text-[30px]"
      >
        {ACCESS_DENIED_TITLE}
      </h1>
      <p className="max-w-[460px] text-[14px] leading-relaxed text-muted-foreground">
        {ACCESS_DENIED_MESSAGE}
      </p>
      <div className="mt-4 flex flex-wrap items-center justify-center gap-3">
        <Link href="/" className={buttonVariants({ variant: "default" })}>
          <LayoutDashboard size={16} aria-hidden="true" />
          Back to Dashboard
        </Link>
        <button
          type="button"
          onClick={goBack}
          className={buttonVariants({ variant: "outline" })}
        >
          <ArrowLeft size={16} aria-hidden="true" />
          Go Back
        </button>
      </div>
    </section>
  )
}
