"use client"

import { useEffect } from "react"
import { useRouter } from "next/navigation"
import { toast } from "sonner"

/** Where someone goes when they open a page they may not use: the dashboard, which everyone can open. */
export const ACCESS_DENIED_REDIRECT = "/"

/**
 * Sends the person to the dashboard, with a short explanation, the moment it is rendered. Render it only once
 * access has been *decided* (permissions loaded and the answer is no) - never while they are still loading, or a
 * permitted user would be bounced.
 * <p>
 * `replace`, not `push`, so Back does not return to the page that just turned them away.
 * Hiding a link is only ever a UX nicety and the backend still enforces every call; this is what a typed or
 * bookmarked URL runs into.
 */
export function RedirectWhenDenied({ message }: { message?: string }) {
  const router = useRouter()
  useEffect(() => {
    toast.error(message ?? "You don't have access to that page.", {
      id: "access-denied-redirect",
    })
    router.replace(ACCESS_DENIED_REDIRECT)
  }, [router, message])
  return null
}
