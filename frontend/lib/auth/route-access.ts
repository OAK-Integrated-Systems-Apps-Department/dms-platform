import { navSections } from "@/components/dashboard/nav-config"
import type { NavItem } from "@/components/dashboard/types"

const ITEMS: NavItem[] = navSections.flatMap((section) => [
  ...section.items,
  ...(section.groups ?? []).flatMap((group) => group.items),
])

function covers(href: string, pathname: string): boolean {
  if (href === "/") return pathname === "/"
  return pathname === href || pathname.startsWith(`${href}/`)
}

/**
 * The sidebar entry that owns `pathname` (the longest matching href), or undefined when no entry does.
 * <p>
 * The navigation is the single place that says who may open which area, so a page that is hidden from someone in the
 * sidebar is refused to them by address too (proxy.ts, HTTP 403), with no second table to keep in step. Deeper pages
 * under an entry (a user's edit screen, say) inherit its rule here and may add a stricter one of their own in the page.
 */
export function navItemFor(pathname: string): NavItem | undefined {
  let best: NavItem | undefined
  for (const item of ITEMS) {
    if (item.href && covers(item.href, pathname) && item.href.length > (best?.href?.length ?? -1)) best = item
  }
  return best
}
