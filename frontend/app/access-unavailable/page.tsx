import type { Metadata } from "next"

import { AccessUnavailablePage } from "@/components/errors/access-denied-page"

export const metadata: Metadata = {
  title: "Access check unavailable",
  robots: { index: false },
}

/** Served by proxy.ts with HTTP 503 when the person's permissions could not be established (the check fails closed). */
export default function AccessUnavailable() {
  return <AccessUnavailablePage />
}
