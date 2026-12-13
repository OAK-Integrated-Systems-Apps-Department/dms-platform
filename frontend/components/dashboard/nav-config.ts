import {
  Activity,
  AtSign,
  Bell,
  BellRing,
  Bookmark,
  Building2,
  ClipboardCheck,
  ClipboardList,
  Droplet,
  FilePenLine,
  FileStack,
  FileText,
  FolderUser,
  GitBranch,
  Gauge,
  Grid3x3,
  Link2,
  KeyRound,
  Landmark,
  LayoutDashboard,
  ListChecks,
  LockKeyhole,
  Pin,
  ScanLine,
  ScanText,
  ScrollText,
  Search,
  Server,
  Settings2,
  Share2,
  Shield,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  Trash2,
  Archive,
  Hourglass,
  ScanEye,
  UserCog,
  UserRoundCog,
  Users,
  Workflow,
  Waypoints,
} from "lucide-react"

import { PermissionCodes } from "@/lib/auth/permission-codes"

import type { NavSection } from "./types"

/**
 * Sidebar navigation. Add, remove or reorder items/sections/groups here — the
 * sidebar component just renders whatever this array contains.
 *
 * Organised by what the person is doing: personal worklists (My Work),
 * document screens (Documents, with OCR as a sub-group), then every
 * configuration screen under Administration, split into collapsible groups
 * so an admin sees five headings rather than seventeen links. A section or
 * group with no visible items is dropped, so non-admins never see
 * Administration at all.
 *
 * Reports is not listed: it has no page yet, and a link that does nothing is
 * worse than no link. Add it back with an `href` when the page exists.
 */
export const navSections: NavSection[] = [
  {
    items: [{ label: "Dashboard", icon: LayoutDashboard, href: "/" }],
  },
  {
    label: "My Work",
    items: [
      // The caller's workflow approval queue - visible to everyone (anyone
      // can be named as an approver); the badge is their live open-task count.
      {
        label: "My Tasks",
        icon: Workflow,
        href: "/tasks",
        liveBadge: "myOpenTasks",
        tenantOnly: true,
      },
      // The notification inbox (3.2); the badge is the live unread count.
      {
        label: "Inbox",
        icon: Bell,
        href: "/inbox",
        liveBadge: "myUnreadNotifications",
        tenantOnly: true,
      },
      // Comments that mention me - readable even without document access (Phase 2).
      { label: "Mentions", icon: AtSign, href: "/mentions", tenantOnly: true },
      // Every document the caller uploaded or owns, including private ones nobody else can see yet.
      {
        label: "My Documents",
        icon: FolderUser,
        href: "/my-documents",
        permission: PermissionCodes.DOCM_DOCUMENTS_VIEW,
      },
      // The caller's own private bookmarks (4.4) - never shown to anyone else.
      {
        label: "My Bookmarks",
        icon: Bookmark,
        href: "/bookmarks",
        permission: PermissionCodes.DOCM_DOCUMENTS_VIEW,
      },
    ],
  },
  {
    label: "Documents",
    items: [
      // Document Search & Retrieval (4.1): keywords, phrases, details and text inside documents, with filters.
      {
        label: "Search",
        icon: Search,
        href: "/search",
        permission: PermissionCodes.DSR_SEARCH_DOCUMENTS,
      },
      // Bulk Import (with Import Templates under it) is a tab inside My
      // Documents (DocumentsHub), on its own /documents/... path.
      {
        label: "Documents",
        icon: FileText,
        href: "/documents",
        permission: PermissionCodes.DOCM_DOCUMENTS_VIEW,
      },
      {
        label: "Shared With Me",
        icon: Share2,
        href: "/shared",
        permission: PermissionCodes.DOCM_DOCUMENTS_VIEW,
      },
      // The person's own pinned documents (PID-FR-002), on a page of their own.
      {
        label: "Pinned Documents",
        icon: Pin,
        href: "/pinned",
        permission: PermissionCodes.DOCM_DOCUMENTS_VIEW,
      },
      // 6.1: documents switched off by hand or archived by a retention rule (CRM-FR-005).
      {
        label: "Inactive & Archive",
        icon: Archive,
        href: "/documents/archive",
        permission: PermissionCodes.CRM_VIEW_ARCHIVE,
      },
      {
        label: "Recycle Bin",
        icon: Trash2,
        href: "/recycle-bin",
        permission: [
          PermissionCodes.RBR_RESTORE,
          PermissionCodes.RBR_PURGE,
          PermissionCodes.RBR_RETENTION,
        ],
      },
    ],
    groups: [
      {
        // Scanning, reviewing and the record of what was reviewed are one
        // job, done by one person, so they stay together as a sub-group
        // rather than sitting among the document screens - burying the review
        // queue there made it look like a view of the browser rather than a
        // worklist.
        //
        // Every item is gated on an os.* capability (seeded by V10) AND
        // feature: "ocr", because dms.ocr.enabled can be off, and holding the
        // permission is no reason to show a link to a page with no worker
        // behind it.
        label: "Scan & OCR",
        icon: ScanText,
        items: [
          {
            label: "Scan documents",
            icon: ScanLine,
            href: "/documents/scan",
            feature: "ocr",
            permission: PermissionCodes.OS_OCR_TRIGGER,
          },
          {
            label: "Scan inbox",
            icon: ScanLine,
            href: "/scan-inbox",
            permission: PermissionCodes.SCAN_INBOX_FILE,
          },
          {
            label: "Review queue",
            icon: ClipboardCheck,
            href: "/documents/review",
            feature: "ocr",
            permission: PermissionCodes.OS_REVIEW_VIEW_QUEUE,
          },
          {
            label: "Saved reviews",
            icon: ClipboardList,
            href: "/documents/saved-reviews",
            feature: "ocr",
            permission: PermissionCodes.OS_REVIEW_VIEW_QUEUE,
          },
        ],
      },
    ],
  },
  {
    label: "Administration",
    items: [],
    groups: [
      {
        label: "Access",
        icon: UserCog,
        items: [
          // Any single otua.manage-users.* capability gets you into the Users
          // section — not just view/update. Someone who can only create users,
          // or only reset passwords, or only activate/deactivate, still needs
          // a way in; the User List page itself (app/admin/users/page.tsx)
          // decides what to actually show once they're there (the full table
          // needs view or update — see that page's own canBrowseList).
          {
            label: "Users",
            icon: Users,
            href: "/admin/users",
            permission: [
              PermissionCodes.OTUA_USERS_VIEW,
              PermissionCodes.OTUA_USERS_UPDATE,
              PermissionCodes.OTUA_USERS_CREATE,
              PermissionCodes.OTUA_USERS_RESET_PASSWORD,
              PermissionCodes.OTUA_USERS_ACTIVATE,
              PermissionCodes.OTUA_USERS_DEACTIVATE,
              PermissionCodes.OTUA_USERS_DELETE,
              PermissionCodes.OTUA_USERS_ASSIGN_ROLE,
            ],
          },
          {
            label: "Roles",
            icon: Shield,
            href: "/admin/roles",
            permission: [
              PermissionCodes.ASM_ROLES_VIEW_ROLE,
              PermissionCodes.ASM_ROLES_UPDATE_ROLE,
            ],
          },
          // Permissions catalog (PermissionController): gated on the asm.* codes the backend checks
          // (QA-021: it used to gate on the deprecated role.view/role.manage).
          {
            label: "Permissions",
            icon: KeyRound,
            href: "/admin/permissions",
            permission: [
              PermissionCodes.ASM_ROLES_VIEW_ROLE,
              PermissionCodes.ASM_ROLES_ASSIGN_PERMISSIONS,
            ],
          },
          // Departments double as workflow approver pools.
          {
            label: "Departments",
            icon: Building2,
            href: "/admin/departments",
            permission: [
              PermissionCodes.OTUA_DEPARTMENTS_VIEW,
              PermissionCodes.OTUA_DEPARTMENTS_CREATE,
              PermissionCodes.OTUA_DEPARTMENTS_UPDATE,
              PermissionCodes.OTUA_DEPARTMENTS_DELETE,
            ],
          },
          // Who owns which documents, transfers, and the documents waiting for a new owner.
          {
            label: "Document Ownership",
            icon: UserRoundCog,
            href: "/admin/ownership",
            permission: [
              PermissionCodes.DOT_BULK_SELECT,
              PermissionCodes.DOT_TRANSFER_INITIATE,
              PermissionCodes.DOT_HISTORY_VIEW,
            ],
          },
        ],
      },
      {
        label: "Content setup",
        icon: SlidersHorizontal,
        items: [
          {
            label: "Metadata Fields",
            icon: ListChecks,
            href: "/admin/metadata/fields",
            permission: [
              PermissionCodes.MDTM_METADATA_SCHEMA_VIEW_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_CREATE_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_UPDATE_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_DELETE_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_ACTIVATE_DEACTIVATE_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_DEPRECATE_FIELD,
              PermissionCodes.MDTM_METADATA_SCHEMA_SET_VALIDATION_RULES,
            ],
          },
          {
            label: "Document Types",
            icon: FileStack,
            href: "/admin/metadata/document-types",
            permission: [
              PermissionCodes.MDTM_CONTENT_TYPES_VIEW,
              PermissionCodes.MDTM_CONTENT_TYPES_CREATE,
              PermissionCodes.MDTM_CONTENT_TYPES_UPDATE,
              PermissionCodes.MDTM_CONTENT_TYPES_ACTIVATE_DEACTIVATE,
              // Template managers reach a type's Templates tab from here.
              PermissionCodes.MDTM_DOCUMENT_TEMPLATES_CREATE,
              PermissionCodes.MDTM_DOCUMENT_TEMPLATES_UPDATE,
              PermissionCodes.MDTM_DOCUMENT_TEMPLATES_DELETE,
            ],
          },
          {
            label: "Type Field Mapping",
            icon: Grid3x3,
            href: "/admin/metadata/mapping",
            permission: [
              PermissionCodes.MDTM_TYPE_FIELD_MAPPING_VIEW,
              PermissionCodes.MDTM_TYPE_FIELD_MAPPING_UPDATE,
            ],
          },
          // The named watermark texts users can pick when asking for a
          // watermarked copy (Module DW). Either template capability gets you in;
          // the list itself hides what you can't do, and built-in templates are
          // read-only for everyone. `feature` as well as `permission` because
          // dms.watermark.enabled can be off server-side, and holding the
          // permission is then still not a reason to show a link to a page with
          // nothing behind it.
          {
            label: "Watermark Templates",
            icon: Droplet,
            href: "/admin/watermarks",
            feature: "watermarking",
            permission: [
              PermissionCodes.DW_WATERMARK_TEMPLATE_CREATE,
              PermissionCodes.DW_WATERMARK_TEMPLATE_UPDATE,
            ],
          },
          {
            label: "Relationship Types",
            icon: Link2,
            href: "/admin/metadata/relationship-types",
            permission: [
              PermissionCodes.DRM_TYPES_CREATE,
              PermissionCodes.DRM_TYPES_UPDATE,
              PermissionCodes.DRM_TYPES_DELETE,
            ],
          },
        ],
      },
      {
        label: "Workflow",
        icon: GitBranch,
        items: [
          // Approval chain design (WA). Any single template capability gets you
          // in - the template page shows only the actions you hold.
          {
            label: "Workflow Templates",
            icon: Waypoints,
            href: "/admin/workflows",
            permission: [
              PermissionCodes.WA_TEMPLATES_CREATE,
              PermissionCodes.WA_TEMPLATES_UPDATE,
              PermissionCodes.WA_TEMPLATES_DELETE,
              PermissionCodes.WA_TEMPLATES_TOGGLE_ACTIVE,
            ],
          },
        ],
      },
      {
        label: "Security",
        icon: ShieldCheck,
        items: [
          {
            label: "Audit Log",
            icon: ScrollText,
            href: "/admin/audit-log",
            permission: PermissionCodes.ABDR_VIEW_AUDIT_HISTORY,
          },
          // Malware-scan quarantine review (VMSBDI FR-005). Any single
          // quarantine capability gets you in - the detail page shows only the
          // actions you hold.
          {
            label: "Quarantine",
            icon: ShieldAlert,
            href: "/admin/quarantine",
            permission: [
              PermissionCodes.DOCM_QUARANTINE_VIEW,
              PermissionCodes.DOCM_QUARANTINE_RELEASE,
              PermissionCodes.DOCM_QUARANTINE_DELETE,
              PermissionCodes.DOCM_QUARANTINE_OVERRIDE,
            ],
          },
          // Encryption at rest (Module DE): the master key, rotation, re-wrapping.
          {
            label: "Encryption Keys",
            icon: LockKeyhole,
            href: "/admin/encryption",
            permission: [
              PermissionCodes.DE_KEYS_VIEW,
              PermissionCodes.DE_KEYS_ROTATE,
              PermissionCodes.DE_KEYS_GENERATE,
            ],
          },
        ],
      },
      {
        // Tenant-wide settings and limits: screens that tune how the product
        // behaves for everyone, rather than defining content or approval
        // chains. Future ones (retention, upload limits) belong here too.
        label: "Policies",
        icon: Settings2,
        items: [
          // How many documents one person may pin (PID-FR-007).
          {
            label: "Pin Limit",
            icon: Gauge,
            href: "/admin/pinned-documents",
            permission: PermissionCodes.PID_CONFIGURE_LIMITS,
          },
          // Document preview (DPRM): what people may print, download or copy from a preview, and the previews that failed.
          {
            label: "Document Preview",
            icon: ScanEye,
            href: "/admin/preview",
            permission: [
              PermissionCodes.DPRM_RESTRICT_PRINT_DOWNLOAD,
              PermissionCodes.DPRM_TOGGLE_PREVIEW_WATERMARK,
            ],
          },
          // Search index (4.1): engine and index health, reindex, the reconcile check and the preset limit. Tenant administrators.
          {
            label: "Search Index",
            icon: Search,
            href: "/admin/search",
            adminOnly: true,
          },
          // Records retention (6.1): the rules, the settings, and the documents waiting for a decision.
          {
            label: "Records Retention",
            icon: Hourglass,
            href: "/admin/retention",
            permission: [
              PermissionCodes.CRM_POLICY_VIEW,
              PermissionCodes.CRM_POLICY_CREATE,
              PermissionCodes.CRM_POLICY_UPDATE,
              PermissionCodes.CRM_POLICY_DELETE,
              PermissionCodes.CRM_CONFIGURE_RETENTION,
              PermissionCodes.CRM_REVIEW_RETENTION,
            ],
          },
          // Online editing (2.10): turn it on for the organisation and choose exclusive or simultaneous (CICO-FR-010).
          {
            label: "Online Editing",
            icon: FilePenLine,
            href: "/admin/editing",
            // Only once the platform administrator has allowed it for this organisation (nothing to switch before).
            feature: "onlineEditing",
            permission: [
              PermissionCodes.CICO_EDITING_SELECT_PROVIDER,
              PermissionCodes.CICO_EDITING_CONFIGURE_CONNECTION,
            ],
          },
          // External sharing (1.5): the organisation's policy, every external link, and guest accounts.
          {
            label: "External Sharing",
            icon: Share2,
            href: "/admin/sharing",
            adminOnly: true,
          },
          // Scanner integration: office gateways, watched-folder sources and scanners. Tenant administrators.
          {
            label: "Scanners",
            icon: ScanLine,
            href: "/admin/scanning",
            // Administrators hold the permission implicitly; a tenant admin can grant it to other roles.
            permission: PermissionCodes.SCAN_SCANNERS_MANAGE,
          },
          // Notification settings + delivery log (3.2). Any NOTIF capability gets in.
          {
            label: "Notification Settings",
            icon: BellRing,
            href: "/admin/notifications",
            permission: [
              PermissionCodes.NOTIF_SETTINGS_MANAGE,
              PermissionCodes.NOTIF_DELIVERY_LOG_VIEW,
              PermissionCodes.NOTIF_DELIVERY_LOG_RETRY,
            ],
          },
        ],
      },
      {
        // Infrastructure and cross-tenant screens: about the server and the
        // organisations on it rather than one organisation's documents.
        // Future operations screens - background jobs, server info, scan
        // engine status - belong here too.
        label: "Platform",
        icon: Server,
        items: [
          // Live stack health (Prometheus + Grafana, see infra/monitoring).
          // Platform administrators only: the data spans every tenant (QA-002).
          {
            label: "System Monitoring",
            icon: Activity,
            href: "/admin/monitoring",
            platformAdminOnly: true,
          },
          // Every organisation on the platform - suspend, deactivate, destroy keys.
          {
            label: "Organisations",
            icon: Landmark,
            href: "/admin/organisations",
            platformAdminOnly: true,
          },
        ],
      },
    ],
  },
]
