import type { Metadata } from "next"

import { AccessDeniedPage } from "@/components/errors/access-denied-page"

export const metadata: Metadata = {
  title: "Access Denied",
  robots: { index: false },
}

/**
 * What proxy.ts serves, with a real HTTP 403, for a direct visit to an address the signed-in person may not use (it is a
 * rewrite: the address in the browser stays the one they typed). Opened directly it is only this explanation, with the
 * status 200 of any page, and shows nothing restricted.
 */
export default function AccessDenied() {
  return <AccessDeniedPage />
}
