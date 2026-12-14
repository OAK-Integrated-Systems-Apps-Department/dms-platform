"use client"

import { RefreshCw } from "lucide-react"

import { AccessDeniedView } from "@/components/errors/access-denied-view"
import { DashboardShell } from "@/components/layout/dashboard-shell"
import { Button } from "@/components/ui/button"

/** The 403 in the normal application layout (sidebar and top bar), for the server-rendered denial. */
export function AccessDeniedPage() {
  return (
    <DashboardShell>
      <AccessDeniedView />
    </DashboardShell>
  )
}

/** The permission service could not be reached: not a refusal, so no "denied" - a way to try again. */
export function AccessUnavailablePage() {
  return (
    <DashboardShell>
      <section
        role="alert"
        className="flex flex-1 flex-col items-center justify-center gap-3 rounded-lg border border-border bg-card px-6 py-16 text-center shadow-[var(--ledger-shadow)]"
      >
        <p className="font-mono text-[11px] font-medium tracking-[0.2em] text-[var(--rust)]">
          ERROR 503
        </p>
        <h1 className="font-heading text-[24px] font-semibold sm:text-[30px]">
          We couldn&apos;t check your access
        </h1>
        <p className="max-w-[460px] text-[14px] leading-relaxed text-muted-foreground">
          The service that confirms what you may open isn&apos;t responding
          right now. Nothing has been refused. Please try again in a moment.
        </p>
        <Button className="mt-3" onClick={() => window.location.reload()}>
          <RefreshCw size={16} aria-hidden="true" />
          Try again
        </Button>
      </section>
    </DashboardShell>
  )
}
