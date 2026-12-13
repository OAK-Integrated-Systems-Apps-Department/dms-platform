"use client"

import { QueryClientContext } from "@tanstack/react-query"
import Link from "next/link"
import { Fragment, useContext } from "react"

import {
  Breadcrumb,
  BreadcrumbItem,
  BreadcrumbLink,
  BreadcrumbList,
  BreadcrumbPage,
  BreadcrumbSeparator,
} from "@/components/ui/breadcrumb"
import { useCanOpen } from "@/lib/auth/use-can-open"

export interface AdminBreadcrumbSegment {
  /** Text shown for this crumb. */
  label: string
  /**
   * Route for this crumb. Omit for the current page (rendered as
   * `BreadcrumbPage`) or for a non-navigable ancestor like the
   * "Governance" section label.
   */
  href?: string
}

/**
 * Breadcrumb trail for the User Management / Role Management pages under
 * `app/admin/users` and `app/admin/roles`, e.g.
 *
 *   <AdminBreadcrumb
 *     segments={[
 *       { label: "Governance" },
 *       { label: "Users", href: "/admin/users" },
 *       { label: user?.name ?? "View User" },
 *     ]}
 *   />
 *
 * The last segment is always rendered as the current page (no link,
 * `aria-current="page"`) regardless of whether it has an `href`. An ancestor whose address the person may not
 * open is plain text rather than a link to a 403.
 */
export function AdminBreadcrumb({
  segments,
  className,
}: {
  segments: AdminBreadcrumbSegment[]
  className?: string
}) {
  // Always present in the app; absent only in isolated renders, which keep the plain behaviour.
  const hasClient = useContext(QueryClientContext) !== undefined
  return (
    <Breadcrumb className={className}>
      <BreadcrumbList>
        {segments.map((segment, index) => {
          const isLast = index === segments.length - 1
          return (
            <Fragment key={`${segment.label}-${index}`}>
              <BreadcrumbItem>
                {isLast || !segment.href ? (
                  <BreadcrumbPage>{segment.label}</BreadcrumbPage>
                ) : hasClient ? (
                  <GuardedCrumb label={segment.label} href={segment.href} />
                ) : (
                  <BreadcrumbLink asChild>
                    <Link href={segment.href}>{segment.label}</Link>
                  </BreadcrumbLink>
                )}
              </BreadcrumbItem>
              {!isLast && <BreadcrumbSeparator />}
            </Fragment>
          )
        })}
      </BreadcrumbList>
    </Breadcrumb>
  )
}

/** An ancestor crumb: a link only when the person may open that address, otherwise plain text (never a link to a 403). */
function GuardedCrumb({ label, href }: { label: string; href: string }) {
  const canOpen = useCanOpen()
  if (!canOpen(href)) return <BreadcrumbPage>{label}</BreadcrumbPage>
  return (
    <BreadcrumbLink asChild>
      <Link href={href}>{label}</Link>
    </BreadcrumbLink>
  )
}
