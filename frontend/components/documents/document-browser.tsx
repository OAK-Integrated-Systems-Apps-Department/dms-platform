"use client"

import { LoadFailed } from "@/components/ui/load-failed"
import { useRef, useState } from "react"
import { useMarqueeSelect } from "@/components/documents/use-marquee-select"
import { usePathname, useRouter, useSearchParams } from "next/navigation"
import { useQuery, useQueryClient } from "@tanstack/react-query"
import {
  Download,
  FileSearch,
  Droplet,
  CirclePause,
  FileDown,
  FolderInput,
  FolderOpen,
  FolderPlus,
  FolderUp,
  History,
  Link2,
  Pin,
  PinOff,
  Bookmark,
  Camera,
  BookmarkMinus,
  LayoutGrid,
  List,
  Pencil,
  Send,
  ScanLine,
  ShieldCheck,
  Share2,
  Trash2,
  UserRoundCog,
  Eye,
  Upload,
  FilePlus2,
} from "lucide-react"
import { toast } from "sonner"

import { ConfirmActionDialog } from "@/components/ui/confirm-action-dialog"
import {
  BrowserList,
  DocumentTile,
  FolderTile,
  type ItemAction,
  ItemMenu,
} from "@/components/documents/browser-items"
import {
  bulkResult,
  offersBulkAction,
  planBulk,
  skippedNotice,
} from "@/lib/documents/bulk-selection"
import {
  countLabel,
  DropHint,
  useBrowserDragDrop,
  type DragItems,
} from "@/components/documents/browser-dnd"
import { BulkUploadSheet } from "@/components/documents/bulk-upload-sheet"
import { CenteredLoader } from "@/components/ui/centered-loader"
import { TemplatePickerSheet } from "@/components/documents/template-picker-sheet"
import { ReasonDialog } from "@/components/checkout/reason-dialog"
import { useChangeStatus } from "@/lib/retention/use-retention"
import { DocumentPreview } from "@/components/documents/document-preview"
import { VersionHistorySheet } from "@/components/documents/version-history-sheet"
import { WatermarkDialog } from "@/components/watermarks/watermark-dialog"
import { OcrScanDialog } from "@/components/ocr/ocr-scan-dialog"
import { FolderPath } from "@/components/documents/folder-path"
import {
  ActionDialog,
  FolderNameDialog,
} from "@/components/folders/folder-dialogs"
import {
  AccessSheet,
  type AccessTarget,
} from "@/components/folders/access-sheet"
import { ShareSheet, type ShareTarget } from "@/components/sharing/share-sheet"
import { FolderSelect } from "@/components/folders/folder-select"
import { SubmitToWorkflowDialog } from "@/components/workflow/submit-to-workflow-button"
import { Button } from "@/components/ui/button"
import { LoadingState } from "@/components/ui/loading-state"
import { SearchInput } from "@/components/ui/search-input"
import { TablePagination } from "@/components/ui/table-pagination"
import { friendlyMessage } from "@/lib/api-error"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { ScanDialog } from "@/components/scanning/scan-dialog"
import { CameraCaptureSheet } from "@/components/documents/camera-capture-sheet"
import { useCurrentUser } from "@/lib/auth/use-current-user"
import { usePermissions } from "@/lib/auth/use-permissions"
import { saveDownloadedFile } from "@/lib/download-file"
import { usePins } from "@/lib/pins/use-pins"
import {
  useBookmarkStatus,
  useBookmarkToggle,
} from "@/lib/bookmarks/use-bookmarks"
import {
  deleteDocument,
  downloadDocumentFile,
  fetchDocuments,
  moveDocuments,
  type DocumentListItemDto,
} from "@/lib/documents/api"
import { watermarkSupport } from "@/lib/watermarks/supported"
import { useWatermarkAvailability } from "@/lib/watermarks/use-watermark-availability"
import { useOcrAvailability } from "@/lib/documents/use-ocr-availability"
import {
  fromFolderPicker,
  type DroppedFile,
} from "@/lib/documents/dropped-files"
import { startZipDownload } from "@/lib/documents/upload-manager"
import {
  createFolder,
  deleteFolder,
  hasAccess,
  moveFolder,
  renameFolder,
  subtreeIds,
  type FolderNode,
} from "@/lib/folders/api"
import {
  setBrowserView,
  useBrowserView,
  tileGridProps,
  useTileSize,
} from "@/lib/documents/use-browser-view"
import { TileSizeControl } from "@/components/documents/tile-size-control"
import { FOLDERS_KEY, useFolders } from "@/lib/folders/use-folders"
import { useDocumentWorkflowStatuses } from "@/lib/workflow/use-document-workflow-statuses"
import { LinkToDialog } from "@/components/relationships/link-to-dialog"
import { TransferDialog } from "@/components/ownership/transfer-dialog"
import { useDocument } from "@/lib/documents/use-document"
import { cn } from "@/lib/utils"

const PAGE_SIZE = 25

/** Keys the upload panel opened by a drop, so each drop starts it fresh. */
// Gives each bulk-action dialog a fresh key, so it opens with a fresh state.
let selectionDialogs = 0
let droppedUploads = 0

type Dialog =
  | { kind: "new-folder"; key: number }
  | { kind: "rename"; folder: FolderNode; key: number }
  | { kind: "move-folder"; folder: FolderNode; key: number }
  | { kind: "delete-folder"; folder: FolderNode }
  | {
      kind: "move-documents"
      ids: string[]
      key: number
      notice?: string | null
      /** Selected but left out when the dialog opened (no permission/access) - kept for the result message. */
      skipped?: number
    }
  | { kind: "access"; target: AccessTarget; key: number }
  | { kind: "share"; target: ShareTarget; key: number }
  | {
      kind: "delete-documents"
      rows: DocumentListItemDto[]
      notice?: string | null
      skipped?: number
    }
  | {
      kind: "move-selection"
      documents: DocumentListItemDto[]
      folders: FolderNode[]
      key: number
      notice?: string | null
    }
  | {
      kind: "delete-selection"
      rows: DocumentListItemDto[]
      folders: FolderNode[]
      notice?: string | null
      skipped?: number
    }
  | { kind: "versions"; row: DocumentListItemDto; key: number }
  | { kind: "submit-for-approval"; row: DocumentListItemDto; key: number }
  | { kind: "watermark"; row: DocumentListItemDto; key: number }
  | { kind: "ocr"; row: DocumentListItemDto; key: number }
  | { kind: "link-to"; rows: DocumentListItemDto[]; key: number }
  | { kind: "transfer-ownership"; row: DocumentListItemDto; key: number }
  | { kind: "mark-inactive"; row: DocumentListItemDto; key: number }
  | null

/**
 * Documents, browsed folder by folder like a SharePoint library: the top
 * level shows the tenant's shared folders plus documents not filed in any
 * folder; opening a folder shows its subfolders and the documents in it, as
 * tiles (grid) or rows (list). Documents can be uploaded at the top level or
 * straight into a folder. Folders can be created,
 * renamed, moved and deleted (when empty); documents uploaded straight into
 * a folder, moved between folders, and downloaded - a folder, or several
 * documents, as one ZIP of their files. Every action is
 * shown only with its permission and checked again by the server.
 *
 * Drag and drop works as in Google Drive: files and folders dragged in from
 * the computer upload into the open folder (or the folder they're dropped
 * on, keeping their folder structure), and documents and folders dragged
 * onto a folder - or onto a folder in the path - move there, with Undo.
 */
export function DocumentBrowser({
  scope = "open",
}: {
  /**
   * "open" (Documents): documents open to everyone who can reach their folder - a fresh upload is private to its
   * uploader until shared, so it is not listed here. "mine" (My Documents): every document the caller owns, private
   * or not, across all folders.
   */
  scope?: "open" | "mine"
} = {}) {
  // The open folder lives in the URL (?folder=…), so Back, refresh and
  // shared links work. Each folder gets a fresh view (search, page, selection).
  const params = useSearchParams()
  const folderId = params.get("folder")
  // "Documents that supersede this": ?relatedTo=<id>&relationshipType=<code>&direction=source|target|any
  // searches every folder for documents linked to that one.
  const relatedTo = params.get("relatedTo")
  const relationshipType = params.get("relationshipType")
  const rawDirection = params.get("direction")
  const direction =
    rawDirection === "source" ||
    rawDirection === "target" ||
    rawDirection === "any"
      ? rawDirection
      : undefined
  return (
    <FolderView
      scope={scope}
      key={`${scope}|${folderId ?? "root"}|${relatedTo ?? ""}|${relationshipType ?? ""}|${direction ?? ""}`}
      folderId={folderId}
      related={
        relatedTo
          ? {
              relatedTo,
              relationshipType: relationshipType ?? undefined,
              direction,
            }
          : null
      }
    />
  )
}

interface RelatedFilter {
  relatedTo: string
  relationshipType?: string
  direction?: "source" | "target" | "any"
}

function FolderView({
  folderId,
  related,
  scope,
}: {
  folderId: string | null
  related: RelatedFilter | null
  scope: "open" | "mine"
}) {
  const mine = scope === "mine"
  const me = useCurrentUser().data?.userId
  const router = useRouter()
  const pathname = usePathname()
  const queryClient = useQueryClient()
  const { hasPermission, hasAnyPermission } = usePermissions()
  const pins = usePins()
  const bookmarks = useBookmarkToggle()
  const markInactive = useChangeStatus()
  const can = {
    createFolder: hasPermission(PermissionCodes.DSC_FOLDERS_CREATE),
    renameMove: hasPermission(PermissionCodes.DSC_FOLDERS_RENAME_MOVE),
    deleteFolder: hasPermission(PermissionCodes.DSC_FOLDERS_DELETE),
    deleteDocuments: hasPermission(PermissionCodes.DOCM_DOCUMENTS_DELETE),
    upload: hasPermission(PermissionCodes.DOCM_DOCUMENTS_CREATE),
    moveDocuments: hasPermission(PermissionCodes.DOCM_DOCUMENTS_MOVE),
    export: hasPermission(PermissionCodes.FIE_BULK_EXPORT_EXECUTE),
    versions: hasPermission(PermissionCodes.DVC_VERSIONS_VIEW),
    restoreVersion: hasPermission(PermissionCodes.DVC_VERSIONS_RESTORE),
    submitForApproval: hasPermission(
      PermissionCodes.DLM_SUBMIT_DOCUMENTS_FOR_REVIEW
    ),
    viewDocuments: hasPermission(PermissionCodes.DOCM_DOCUMENTS_VIEW),
    manageRelationships: hasPermission(
      PermissionCodes.DRM_RELATIONSHIPS_CREATE
    ),
    // The server decides whose documents a caller may move (admins any, a department head their people's).
    transferOwnership: hasPermission(PermissionCodes.DOT_TRANSFER_INITIATE),
    markInactive: hasPermission(PermissionCodes.CRM_MARK_INACTIVE),
    ocrTrigger: hasPermission(PermissionCodes.OS_OCR_TRIGGER),
    // Who can get into a folder (V53) - viewing the list or changing it.
    seeAccess: hasAnyPermission(
      PermissionCodes.DSC_FOLDER_ACCESS_VIEW,
      PermissionCodes.DSC_FOLDER_ACCESS_ASSIGN
    ),
    // Share (1.5): internal access plus external links and guests. The sheet hides what the caller may not do.
    share: hasAnyPermission(
      PermissionCodes.DSC_FOLDER_ACCESS_VIEW,
      PermissionCodes.DSC_FOLDER_ACCESS_ASSIGN,
      PermissionCodes.SEA_CREATE_LINK,
      PermissionCodes.SEA_INVITE_GUEST,
      PermissionCodes.SEA_VIEW_GUESTS
    ),
  }

  // One cached probe for the whole screen - every row's menu reads the
  // same answer rather than asking per document.
  const watermark = useWatermarkAvailability().data ?? {
    present: false,
    usable: false,
    unavailableMessage: null,
    templates: [],
  }
  const ocrAvailable = useOcrAvailability().data ?? false

  const view = useBrowserView()
  const tileSize = useTileSize()
  const folders = useFolders()
  const relatedDocument = useDocument(related?.relatedTo ?? "")
  const [query, setQuery] = useState("")
  const [page, setPage] = useState(1)
  const [checked, setChecked] = useState<Set<string>>(new Set())
  // Folders can be selected too (by dragging a box over them, or their checkbox).
  const [checkedFolders, setCheckedFolders] = useState<Set<string>>(new Set())
  // What was selected when a Ctrl/Shift drag began - the box adds to it.
  const marqueeBase = useRef<{
    docs: Set<string>
    folders: Set<string>
  } | null>(null)
  const [dialog, setDialog] = useState<Dialog>(null)
  // Lives here, not in the sheet: the sheet closes right after the check, and the loader should outlast it.
  const [checkingDuplicates, setCheckingDuplicates] = useState(false)
  const [upload, setUpload] = useState<{
    key: number
    /** Dragged in from the computer. */
    files?: DroppedFile[]
    /** Where they were dropped, when not the open folder. */
    folderId?: string
  } | null>(null)
  const [preview, setPreview] = useState<DocumentListItemDto | null>(null)
  const [templatesOpen, setTemplatesOpen] = useState(false)
  const [scanOpen, setScanOpen] = useState(false)
  const [cameraOpen, setCameraOpen] = useState(false)
  const folderInputRef = useRef<HTMLInputElement | null>(null)

  const current = folderId ? folders.byId.get(folderId) : undefined
  // The top level is open to everyone; inside a folder, the caller's own level applies.
  const canEditHere = hasAccess(current?.myAccess, "edit")
  const documents = useQuery({
    queryKey: [
      "documents",
      "browse",
      scope,
      mine ? me : null,
      current?.folderId,
      query,
      page,
      related,
    ],
    enabled: !mine || Boolean(me),
    queryFn: () =>
      fetchDocuments({
        folderId: related ? null : (current?.folderId ?? null),
        // Top of My Documents: only what I own that is not filed in a folder (a filed one is found by opening its
        // folder, so it is not listed twice) - but a search from the top looks through everything I own. Inside a
        // folder: what it holds.
        all: related !== null || (mine && !current && query.trim() !== ""),
        // My Documents: what I own at the top, whatever I can see inside a folder. Documents: only what is open to
        // the organisation.
        ...(mine ? (current ? {} : { ownerId: me }) : { openOnly: true }),
        q: query,
        page: page - 1,
        size: PAGE_SIZE,
        ...(related ?? {}),
      }),
  })
  const rows = documents.data?.content ?? []
  // Where each document on this page stands in its newest approval - one call for the whole page.
  const approvals = useDocumentWorkflowStatuses(rows.map((r) => r.documentId))
  // Which of this page's documents the caller bookmarked - one status call for the whole page (BD-NFR-002).
  const bookmarkStatus = useBookmarkStatus(rows.map((r) => r.documentId))

  function open(next: string | null) {
    router.push(
      next ? `${pathname}?folder=${encodeURIComponent(next)}` : pathname,
      { scroll: false }
    )
  }

  function toggleFolder(folderId: string) {
    const next = new Set(checkedFolders)
    if (next.has(folderId)) next.delete(folderId)
    else next.add(folderId)
    setCheckedFolders(next)
  }

  function clearSelection() {
    setChecked(new Set())
    setCheckedFolders(new Set())
  }

  function toggle(documentId: string) {
    const next = new Set(checked)
    if (next.has(documentId)) next.delete(documentId)
    else next.add(documentId)
    setChecked(next)
  }

  function refresh() {
    void queryClient.invalidateQueries({ queryKey: FOLDERS_KEY })
    void queryClient.invalidateQueries({ queryKey: ["documents"] })
  }

  async function attempt(
    action: () => Promise<unknown>,
    success: string,
    fallback: string
  ): Promise<string | null> {
    try {
      await action()
      toast.success(success)
      refresh()
      return null
    } catch (error) {
      return friendlyMessage(error, fallback)
    }
  }

  /** A folder as one ZIP, its subfolders kept - prepared in the panel at the bottom right, then saved. */
  function downloadFolder(folder: FolderNode) {
    startZipDownload(
      { folderId: folder.folderId, includeSubfolders: true },
      `${folder.name}.zip`
    )
  }

  /** The selected documents: one is downloaded as it is, several as one ZIP. */
  function downloadSelected() {
    const selected = rows.filter((r) => checked.has(r.documentId))
    if (selected.length === 1) {
      void download(selected[0])
      return
    }
    startZipDownload(
      { documentIds: [...checked] },
      `${checked.size} documents.zip`
    )
  }

  async function download(row: DocumentListItemDto) {
    try {
      saveDownloadedFile(await downloadDocumentFile(row.documentId))
    } catch (error) {
      toast.error(friendlyMessage(error, "Could not download the document."))
    }
  }

  // Removing or filing away a document is its owner's call (or its folder's managers'): edit alone on a shared
  // document is not enough - the server refuses it, so the menu does not offer it.
  const ownsOrManages = (row: DocumentListItemDto) =>
    hasAccess(row.myAccess, "manage") ||
    (hasAccess(row.myAccess, "edit") && Boolean(me) && row.ownerUserId === me)

  const canMoveDocument = (row: DocumentListItemDto) =>
    can.moveDocuments && ownsOrManages(row)
  const canMoveFolder = (folder: FolderNode) =>
    can.renameMove && hasAccess(folder.myAccess, "manage")

  const dnd = useBrowserDragDrop({
    here: current ?? null,
    canUploadTo: (target) =>
      mine && can.upload && !missing && hasAccess(target?.myAccess, "edit"),
    canMoveInto: (items, target) => {
      const targetId = target?.folderId ?? null
      if (!hasAccess(target?.myAccess, "edit")) return false
      // Never into itself or one of its own subfolders.
      if (targetId && items.folders.some((f) => subtreeIds(f).has(targetId)))
        return false
      // Somewhere new for at least one of them.
      return (
        (items.documents.length > 0 &&
          targetId !== (current?.folderId ?? null)) ||
        items.folders.some((f) => (f.parentFolderId ?? null) !== targetId)
      )
    },
    onUpload: (files, target) => void uploadDropped(files, target),
    onMove: (items, target) => void moveDragged(items, target),
  })

  /** A document's drag carries the whole selection when it's part of it. */
  function documentDrag(row: DocumentListItemDto) {
    if (!canMoveDocument(row)) return undefined
    const inSelection = checked.has(row.documentId)
    const documents = inSelection
      ? rows.filter((r) => checked.has(r.documentId) && canMoveDocument(r))
      : [row]
    const folders = inSelection
      ? shownFolders.filter(
          (f) => checkedFolders.has(f.folderId) && canMoveFolder(f)
        )
      : []
    return dnd.source({ documents, folders })
  }

  /** A folder's drag carries the whole selection, folders and documents, when it's part of it. */
  function folderDrag(folder: FolderNode) {
    if (!canMoveFolder(folder)) return undefined
    if (!checkedFolders.has(folder.folderId))
      return dnd.source({ documents: [], folders: [folder] })
    return dnd.source({
      documents: rows.filter(
        (r) => checked.has(r.documentId) && canMoveDocument(r)
      ),
      folders: shownFolders.filter(
        (f) => checkedFolders.has(f.folderId) && canMoveFolder(f)
      ),
    })
  }

  async function uploadDropped(
    dropped: Promise<DroppedFile[]>,
    target: FolderNode | null
  ) {
    let files: DroppedFile[]
    try {
      files = await dropped
    } catch {
      toast.error("Could not read the files you dropped.")
      return
    }
    if (files.length === 0) {
      toast.error(
        "There are no files in what you dropped - empty folders aren't uploaded."
      )
      return
    }
    setUpload({ key: ++droppedUploads, files, folderId: target?.folderId })
  }

  async function moveDragged(items: DragItems, target: FolderNode | null) {
    const targetId = target?.folderId ?? null
    const from = current?.folderId ?? null
    const documents = targetId === from ? [] : items.documents
    const folders = items.folders.filter(
      (f) => (f.parentFolderId ?? null) !== targetId
    )
    const movedDocuments: string[] = []
    const movedFolders: FolderNode[] = []
    const failed: string[] = []
    if (documents.length > 0) {
      try {
        await moveDocuments(
          documents.map((d) => d.documentId),
          targetId
        )
        movedDocuments.push(...documents.map((d) => d.documentId))
      } catch (error) {
        failed.push(friendlyMessage(error, "Could not move the documents."))
      }
    }
    for (const folder of folders) {
      try {
        await moveFolder(folder.folderId, targetId)
        movedFolders.push(folder)
      } catch (error) {
        failed.push(
          `"${folder.name}": ${friendlyMessage(error, "could not be moved.")}`
        )
      }
    }
    failed.forEach((message) => toast.error(message))
    if (movedDocuments.length + movedFolders.length === 0) return
    clearSelection()
    refresh()

    async function undo() {
      try {
        if (movedDocuments.length > 0) await moveDocuments(movedDocuments, from)
        for (const folder of movedFolders)
          await moveFolder(folder.folderId, folder.parentFolderId ?? null)
        toast.success("Moved back.")
      } catch (error) {
        toast.error(friendlyMessage(error, "Could not move them back."))
      }
      refresh()
    }
    const label = countLabel({
      documents: documents.filter((d) => movedDocuments.includes(d.documentId)),
      folders: movedFolders,
    })
    toast.success(`Moved ${label} to "${target?.name ?? "Documents"}".`, {
      action: { label: "Undo", onClick: () => void undo() },
    })
  }

  function folderActions(folder: FolderNode): ItemAction[] {
    const actions: ItemAction[] = [
      {
        label: "Open",
        icon: FolderOpen,
        onSelect: () => open(folder.folderId),
      },
    ]
    if (can.export)
      actions.push({
        label: "Download",
        icon: Download,
        onSelect: () => downloadFolder(folder),
      })
    if (can.renameMove && hasAccess(folder.myAccess, "edit"))
      actions.push({
        label: "Rename",
        icon: Pencil,
        onSelect: () => setDialog({ kind: "rename", folder, key: Date.now() }),
      })
    if (can.renameMove && hasAccess(folder.myAccess, "manage"))
      actions.push({
        label: "Move to",
        icon: FolderInput,
        onSelect: () =>
          setDialog({ kind: "move-folder", folder, key: Date.now() }),
      })
    if (can.share)
      actions.push({
        label: "Share",
        icon: Share2,
        onSelect: () =>
          setDialog({
            kind: "share",
            target: { kind: "folder", id: folder.folderId, name: folder.name },
            key: Date.now(),
          }),
      })
    if (can.seeAccess)
      actions.push({
        label: "Manage access",
        icon: ShieldCheck,
        onSelect: () =>
          setDialog({
            kind: "access",
            target: { kind: "folder", id: folder.folderId, name: folder.name },
            key: Date.now(),
          }),
      })
    if (can.deleteFolder && hasAccess(folder.myAccess, "manage"))
      actions.push({
        label: "Delete",
        icon: Trash2,
        danger: true,
        onSelect: () => setDialog({ kind: "delete-folder", folder }),
      })
    return actions
  }

  function documentActions(row: DocumentListItemDto): ItemAction[] {
    const actions: ItemAction[] = [
      { label: "Open", icon: Eye, onSelect: () => setPreview(row) },
      {
        label: "View details",
        icon: FileSearch,
        onSelect: () => router.push(`/documents/${row.documentId}`),
      },
      { label: "Download", icon: Download, onSelect: () => void download(row) },
    ]
    // Submitting is offered only while nothing is already in approval - the same rule the
    // document page applies to SubmitToWorkflowButton, and the server checks it again.
    if (
      can.submitForApproval &&
      !approvals.isPending &&
      approvals.data?.get(row.documentId)?.status !== "in_progress"
    )
      actions.push({
        label: "Submit for approval",
        icon: Send,
        onSelect: () =>
          setDialog({
            kind: "submit-for-approval",
            row,
            key: Date.now(),
          }),
      })
    // PID-FR-001: pin from the list (and from search results, which are this list).
    // Pinning opens the audience sheet: you choose who sees the pin as part of pinning it.
    if (pins.canToggle(row.documentId)) {
      const mine = pins.isMine(row.documentId)
      actions.push({
        label: mine ? "Change who sees pin…" : "Pin…",
        icon: Pin,
        onSelect: () => pins.openPin(row),
      })
      if (mine && pins.canUnpin)
        actions.push({
          label: "Unpin",
          icon: PinOff,
          onSelect: () => void pins.unpin(row).catch(() => {}),
        })
    }
    // BD-NFR-001: bookmark from the list (and from search results, which are this list). Unlike
    // pinning, a bookmark has no audience to choose, so this is a plain one-click toggle.
    const isBookmarked = bookmarkStatus.isBookmarked(row.documentId)
    if (isBookmarked || hasPermission(PermissionCodes.BD_BOOKMARK)) {
      actions.push({
        label: isBookmarked ? "Remove bookmark" : "Bookmark",
        icon: isBookmarked ? BookmarkMinus : Bookmark,
        onSelect: () =>
          void bookmarks.toggle(row.documentId, isBookmarked).catch(() => {}),
      })
    }
    if (can.versions)
      actions.push({
        label: "Version history",
        icon: History,
        onSelect: () => setDialog({ kind: "versions", row, key: Date.now() }),
      })
    // Every document the caller can open has a Related Documents panel.
    actions.push({
      label: "Relationships",
      icon: Link2,
      onSelect: () => router.push(`/documents/${row.documentId}#relationships`),
    })
    if (can.moveDocuments && ownsOrManages(row))
      actions.push({
        label: "Move to",
        icon: FolderInput,
        onSelect: () =>
          setDialog({
            kind: "move-documents",
            ids: [row.documentId],
            key: Date.now(),
          }),
      })
    if (can.manageRelationships && hasAccess(row.myAccess, "edit"))
      actions.push({
        label: "Link to…",
        icon: Link2,
        onSelect: () =>
          setDialog({ kind: "link-to", rows: [row], key: Date.now() }),
      })
    // 6.1: switch an active document off. Not offered under legal hold (its status is locked); normal listings only
    // ever hold active documents, so this is the only direction here - bringing one back is done from Inactive & Archive.
    if (
      can.markInactive &&
      hasAccess(row.myAccess, "edit") &&
      row.lockState !== "legal_hold"
    )
      actions.push({
        label: "Mark inactive",
        icon: CirclePause,
        onSelect: () =>
          setDialog({ kind: "mark-inactive", row, key: Date.now() }),
      })
    if (can.transferOwnership)
      actions.push({
        label: "Transfer ownership",
        icon: UserRoundCog,
        onSelect: () =>
          setDialog({ kind: "transfer-ownership", row, key: Date.now() }),
      })
    // Watermarking needs only document-view: the copy it produces is of a
    // document the caller can already read, and it never replaces the
    // original. The row is shown disabled rather than hidden for a file
    // type the renderer can't handle, so "why isn't this here?" has an
    // answer; the whole action disappears only when the feature is off.
    if (watermark.present && can.viewDocuments) {
      const support = watermarkSupport(row)
      actions.push({
        label: "Add watermark",
        icon: Droplet,
        disabled: !support.supported || !watermark.usable,
        hint: support.reason ?? watermark.unavailableMessage ?? undefined,
        onSelect: () => setDialog({ kind: "watermark", row, key: Date.now() }),
      })
    }
    // OCR re-run overwrites the document's OCR-sourced metadata, so it
    // needs edit access, not just view - the same pairing the backend
    // enforces (os.perform-ocr-extraction.trigger PLUS edit on the row).
    if (ocrAvailable && can.ocrTrigger && hasAccess(row.myAccess, "edit")) {
      actions.push({
        label: "OCR scan",
        icon: ScanLine,
        onSelect: () => setDialog({ kind: "ocr", row, key: Date.now() }),
      })
    }
    if (can.export)
      actions.push({
        label: "Export",
        icon: FileDown,
        onSelect: () =>
          startZipDownload({ documentIds: [row.documentId] }, row.title),
      })
    if (can.share && hasAccess(row.myAccess, "manage"))
      actions.push({
        label: "Share",
        icon: Share2,
        onSelect: () =>
          setDialog({
            kind: "share",
            target: { kind: "document", id: row.documentId, name: row.title },
            key: Date.now(),
          }),
      })
    if (can.seeAccess && hasAccess(row.myAccess, "manage"))
      actions.push({
        label: "Manage access",
        icon: ShieldCheck,
        onSelect: () =>
          setDialog({
            kind: "access",
            target: { kind: "document", id: row.documentId, name: row.title },
            key: Date.now(),
          }),
      })
    if (can.deleteDocuments && ownsOrManages(row))
      actions.push({
        label: "Delete",
        icon: Trash2,
        danger: true,
        onSelect: () => setDialog({ kind: "delete-documents", rows: [row] }),
      })
    return actions
  }

  // Path to the current folder, top level first.
  const trail: FolderNode[] = []
  for (
    let node = current;
    node;
    node = node.parentFolderId
      ? folders.byId.get(node.parentFolderId)
      : undefined
  ) {
    trail.unshift(node)
  }
  // Documents lists only folders open to the organisation; My Documents the caller's own (private until shared), with
  // folders others shared with them on the Shared with me page.
  const children = current
    ? mine
      ? current.children
      : current.children.filter((c) => !c.restricted)
    : mine
      ? [...folders.byId.values()]
          .filter(
            (f) =>
              Boolean(me) &&
              f.createdBy === me &&
              (!f.parentFolderId ||
                folders.byId.get(f.parentFolderId)?.createdBy !== me)
          )
          .sort((a, b) => a.name.localeCompare(b.name))
      : folders.roots.filter((r) => !r.restricted)
  const folderQuery = query.trim().toLowerCase()
  const shownFolders = folderQuery
    ? children.filter((c) => c.name.toLowerCase().includes(folderQuery))
    : children
  // The selection: documents on this page and folders shown here (a stale id from elsewhere is ignored).
  const selectedDocuments = rows.filter((r) => checked.has(r.documentId))
  const selectedFolders = shownFolders.filter((f) =>
    checkedFolders.has(f.folderId)
  )
  const hasFolders = selectedFolders.length > 0
  const selectionCount = checked.size + selectedFolders.length
  // What each bulk action may actually touch when folders are part of the selection.
  // What each bulk action may touch: permission AND access to that very item, decided in one place (see
  // lib/documents/bulk-selection.ts) so the button, the confirmation and the action cannot disagree.
  const canDeleteDocument = (row: DocumentListItemDto) =>
    can.deleteDocuments && ownsOrManages(row)
  const canDeleteFolderNow = (folder: FolderNode) =>
    can.deleteFolder && hasAccess(folder.myAccess, "manage")
  const movePlanDocuments = planBulk(selectedDocuments, canMoveDocument)
  const movePlanFolders = planBulk(selectedFolders, canMoveFolder)
  const deletePlanDocuments = planBulk(selectedDocuments, canDeleteDocument)
  const deletePlanFolders = planBulk(selectedFolders, canDeleteFolderNow)
  const movableDocuments = movePlanDocuments.eligible
  const movableFolders = movePlanFolders.eligible
  const deletableDocuments = deletePlanDocuments.eligible
  const deletableFolders = deletePlanFolders.eligible
  // A link to a folder that was deleted (or never existed).
  const missing = folderId !== null && !folders.isPending && !current
  const loadingDocuments = !missing && documents.isPending
  const documentTotal = documents.data?.totalElements ?? 0
  const summary =
    folders.isPending || loadingDocuments || missing
      ? undefined
      : [
          children.length > 0 &&
            `${children.length} ${children.length === 1 ? "folder" : "folders"}`,
          documentTotal > 0 &&
            `${documentTotal} ${documentTotal === 1 ? "document" : "documents"}`,
        ]
          .filter(Boolean)
          .join(" · ") || undefined
  const marquee = useMarqueeSelect({
    enabled: !folders.isPending && !loadingDocuments && !missing,
    onStart: (additive) => {
      marqueeBase.current = additive
        ? { docs: new Set(checked), folders: new Set(checkedFolders) }
        : { docs: new Set(), folders: new Set() }
    },
    onSelect: (keys) => {
      const base = marqueeBase.current
      const docs = new Set(base?.docs)
      const folderIds = new Set(base?.folders)
      keys.forEach((key) => {
        if (key.startsWith("doc:")) docs.add(key.slice(4))
        else if (key.startsWith("folder:")) folderIds.add(key.slice(7))
      })
      setChecked(docs)
      setCheckedFolders(folderIds)
    },
    onClickEmpty: clearSelection,
  })
  const emptyMessage = folderQuery
    ? "Nothing here matches your search."
    : current
      ? "This folder is empty. Drag files here, upload documents or create a folder."
      : "Nothing here yet. Drag files here, upload documents or create a folder to get started."

  return (
    // Fills the window down to the bottom, as in Google Drive, so files can be
    // dropped anywhere below the list too - not only on it.
    <div
      className="relative flex min-h-[calc(100dvh-300px)] min-w-0 flex-col"
      {...dnd.area.handlers}
    >
      {dnd.area.over && (
        <div
          aria-hidden="true"
          className="pointer-events-none absolute -inset-2 z-10 rounded-xl border-2 border-primary bg-primary/5"
        />
      )}
      <DropHint hint={dnd.hint} />
      {related && (
        <div className="mb-3 flex flex-wrap items-center gap-2 text-[12.5px]">
          <span className="flex items-center gap-1.5 rounded-btn border border-primary/40 bg-primary/5 px-2.5 py-1">
            {related.relationshipType === "SUPERSEDES" &&
            related.direction === "source"
              ? "Documents that supersede"
              : "Documents related to"}{" "}
            <strong>{relatedDocument.data?.title ?? "this document"}</strong>
            <button
              type="button"
              aria-label="Clear the relationship filter"
              className="text-muted-foreground hover:text-foreground"
              onClick={() => router.push(pathname, { scroll: false })}
            >
              ×
            </button>
          </span>
        </div>
      )}
      <div className="mb-3 rounded-lg border border-border bg-card shadow-[var(--ledger-shadow)]">
        {/* One row: where you are, what you can do here, then the counts, search and view. It wraps on narrow screens. */}
        <div className="flex flex-wrap items-center gap-x-1.5 gap-y-1 px-3 py-1.5">
          <FolderPath trail={trail} onOpen={open} dropTarget={dnd.target} />
          <span
            aria-hidden="true"
            className="mx-1.5 hidden h-5 w-px bg-border sm:block"
          />
          {/* My Documents only. A top-level folder is private to its creator until shared, and becomes a scan/upload destination. */}
          {mine && can.createFolder && canEditHere && !missing && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => setDialog({ kind: "new-folder", key: Date.now() })}
            >
              <FolderPlus />
              New folder
            </Button>
          )}
          {mine && can.upload && canEditHere && !missing && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => setUpload({ key: Date.now() })}
            >
              <Upload />
              Upload
            </Button>
          )}
          {/* A photo of a paper document, saved as a scan-style page or the original photo; same permission as Upload. */}
          {mine && can.upload && canEditHere && !missing && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => setCameraOpen(true)}
            >
              <Camera />
              Camera
            </Button>
          )}
          {/* Scanning files into a folder through a gateway; needs an open folder to file into. */}
          {mine && can.upload && (
            <Button variant="ghost" size="sm" onClick={() => setScanOpen(true)}>
              <ScanLine />
              Scan
            </Button>
          )}
          {mine && can.upload && canEditHere && !missing && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => folderInputRef.current?.click()}
            >
              <FolderUp />
              Upload folder
            </Button>
          )}
          <input
            // webkitdirectory isn't in React's types - set it on the element.
            ref={(input) => {
              folderInputRef.current = input
              input?.setAttribute("webkitdirectory", "")
            }}
            type="file"
            multiple
            hidden
            onChange={(e) => {
              const files = fromFolderPicker(e.target.files ?? [])
              e.target.value = ""
              if (files.length > 0) setUpload({ key: ++droppedUploads, files })
              else toast.error("That folder has no files to upload.")
            }}
          />
          {mine && !missing && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => setTemplatesOpen(true)}
            >
              <FilePlus2 />
              New from template
            </Button>
          )}
          {/* Folder-level actions (download as a ZIP, share, who has access) sit in a menu so the toolbar stays on one line. */}
          {current && (
            <ItemMenu
              label={current.name}
              buttonLabel="Folder actions"
              actions={folderActions(current).filter((action) =>
                ["Download", "Share", "Manage access"].includes(action.label)
              )}
            />
          )}
          <div className="ml-auto flex flex-wrap items-center gap-2">
            {summary && (
              <span className="hidden text-[12.5px] whitespace-nowrap text-muted-foreground 2xl:inline">
                {summary}
              </span>
            )}
            <SearchInput
              value={query}
              onChange={(value) => {
                setQuery(value)
                setPage(1)
              }}
              placeholder={current ? "Search this folder…" : "Search…"}
              aria-label={current ? "Search this folder" : "Search Documents"}
              className="w-[220px] max-w-full"
            />
            {view === "grid" && <TileSizeControl />}
            <div
              role="radiogroup"
              aria-label="View"
              className="inline-flex rounded-btn border border-border p-0.5"
            >
              {(
                [
                  { value: "grid", label: "Grid view", icon: LayoutGrid },
                  { value: "list", label: "List view", icon: List },
                ] as const
              ).map((option) => (
                <button
                  key={option.value}
                  type="button"
                  role="radio"
                  aria-checked={view === option.value}
                  aria-label={option.label}
                  title={option.label}
                  onClick={() => setBrowserView(option.value)}
                  className={cn(
                    "flex size-7 items-center justify-center rounded",
                    view === option.value
                      ? "bg-primary/15 text-foreground"
                      : "text-muted-foreground hover:text-foreground"
                  )}
                >
                  <option.icon size={15} />
                </button>
              ))}
            </div>
          </div>
        </div>
      </div>

      {selectionCount > 0 && (
        <div
          data-no-marquee
          className="mb-3 flex flex-wrap items-center gap-2 rounded-btn border border-primary/40 bg-primary/5 px-3.5 py-2 text-[13px]"
        >
          <span className="font-semibold">{selectionCount} selected</span>
          {(hasFolders
            ? offersBulkAction(movePlanDocuments, movePlanFolders)
            : canEditHere && offersBulkAction(movePlanDocuments)) && (
            <Button
              variant="outline"
              size="sm"
              onClick={() =>
                setDialog(
                  checkedFolders.size > 0
                    ? {
                        kind: "move-selection",
                        documents: movableDocuments,
                        folders: movableFolders,
                        key: ++selectionDialogs,
                        notice: skippedNotice(
                          "move",
                          movePlanDocuments,
                          movePlanFolders
                        ),
                      }
                    : {
                        kind: "move-documents",
                        // Only what this person may move, as in the item menu (permission AND own/manage access).
                        ids: movableDocuments.map((r) => r.documentId),
                        key: ++selectionDialogs,
                        notice: skippedNotice("move", movePlanDocuments),
                        skipped: movePlanDocuments.skipped.length,
                      }
                )
              }
            >
              <FolderInput />
              Move to
            </Button>
          )}
          {can.manageRelationships &&
            checked.size > 0 &&
            selectedDocuments.every((r) => hasAccess(r.myAccess, "edit")) && (
              <Button
                variant="outline"
                size="sm"
                onClick={() =>
                  setDialog({
                    kind: "link-to",
                    rows: selectedDocuments,
                    key: Date.now(),
                  })
                }
              >
                <Link2 />
                Link to…
              </Button>
            )}
          {can.export && checked.size > 0 && (
            <Button variant="outline" size="sm" onClick={downloadSelected}>
              <Download />
              Download
            </Button>
          )}
          {offersBulkAction(
            deletePlanDocuments,
            hasFolders ? deletePlanFolders : undefined
          ) && (
            <Button
              variant="outline"
              size="sm"
              onClick={() =>
                setDialog(
                  checkedFolders.size > 0
                    ? {
                        kind: "delete-selection",
                        rows: deletableDocuments,
                        folders: deletableFolders,
                        notice: skippedNotice(
                          "delete",
                          deletePlanDocuments,
                          deletePlanFolders
                        ),
                        skipped:
                          deletePlanDocuments.skipped.length +
                          deletePlanFolders.skipped.length,
                      }
                    : {
                        kind: "delete-documents",
                        rows: deletableDocuments,
                        notice: skippedNotice("delete", deletePlanDocuments),
                        skipped: deletePlanDocuments.skipped.length,
                      }
                )
              }
            >
              <Trash2 />
              Delete
            </Button>
          )}
          <Button variant="outline" size="sm" onClick={clearSelection}>
            Clear
          </Button>
          {hasFolders &&
            checked.size > 0 &&
            (can.export || can.manageRelationships) && (
              <span className="text-[12px] text-muted-foreground">
                Download and Link to use the selected documents only.
              </span>
            )}
        </div>
      )}

      {/* Drag a box over empty space here to select several folders and documents at once. */}
      <div {...marquee.containerProps} className="flex flex-1 flex-col">
        {folders.isPending || loadingDocuments ? (
          <LoadingState message="Loading…" />
        ) : missing ? (
          <div className="rounded-lg border border-dashed border-[var(--border-strong)] bg-card px-6 py-12 text-center">
            <p className="text-[13.5px] font-medium">
              This folder doesn&apos;t exist any more.
            </p>
            <p className="mt-1 text-[12.5px] text-muted-foreground">
              It may have been deleted or moved.{" "}
              <button
                type="button"
                className="text-primary hover:underline"
                onClick={() => open(null)}
              >
                Go to Documents
              </button>
            </p>
          </div>
        ) : current && documents.isError ? (
          <LoadFailed
            error={documents.error}
            fallback="Could not load documents."
          />
        ) : view === "list" ? (
          <BrowserList
            folders={shownFolders}
            rows={rows}
            checked={checked}
            onToggle={toggle}
            checkedFolders={checkedFolders}
            onToggleFolder={toggleFolder}
            onToggleAll={(on) => {
              const next = new Set(checked)
              rows.forEach((r) =>
                on ? next.add(r.documentId) : next.delete(r.documentId)
              )
              setChecked(next)
            }}
            onOpenFolder={(folder) => open(folder.folderId)}
            onOpenDocument={(row) => setPreview(row)}
            folderActions={folderActions}
            documentActions={documentActions}
            approvals={approvals.data}
            bookmarkedIds={bookmarkStatus.bookmarkedIds}
            empty={emptyMessage}
            folderDrag={folderDrag}
            folderDrop={dnd.target}
            documentDrag={documentDrag}
          />
        ) : shownFolders.length === 0 && rows.length === 0 ? (
          <p className="flex min-h-[240px] flex-1 items-center justify-center rounded-lg border border-dashed border-[var(--border-strong)] bg-card px-6 py-12 text-center text-[13px] text-muted-foreground">
            {emptyMessage}
          </p>
        ) : (
          <ul {...tileGridProps(tileSize)}>
            {shownFolders.map((folder) => (
              <FolderTile
                key={folder.folderId}
                folder={folder}
                checked={checkedFolders.has(folder.folderId)}
                onToggle={() => toggleFolder(folder.folderId)}
                onOpen={() => open(folder.folderId)}
                actions={folderActions(folder)}
                drag={folderDrag(folder)}
                drop={dnd.target(folder)}
              />
            ))}
            {rows.map((row) => (
              <DocumentTile
                key={row.documentId}
                row={row}
                checked={checked.has(row.documentId)}
                onToggle={() => toggle(row.documentId)}
                onOpen={() => setPreview(row)}
                actions={documentActions(row)}
                drag={documentDrag(row)}
                approval={approvals.data?.get(row.documentId)}
                bookmarked={bookmarkStatus.isBookmarked(row.documentId)}
              />
            ))}
          </ul>
        )}
      </div>
      {marquee.overlay}
      {(documents.data?.totalPages ?? 0) > 1 && (
        <TablePagination
          currentPage={page}
          totalPages={documents.data?.totalPages ?? 1}
          onPageChange={setPage}
        />
      )}

      {dialog?.kind === "new-folder" && (
        <FolderNameDialog
          key={dialog.key}
          open
          onOpenChange={(open) => !open && setDialog(null)}
          title={current ? `New folder in "${current.name}"` : "New folder"}
          confirmLabel="Create folder"
          onSubmit={(name) =>
            attempt(
              () => createFolder(name, current?.folderId ?? null, mine),
              `Created "${name}".`,
              "Could not create the folder."
            )
          }
        />
      )}
      {dialog?.kind === "rename" && (
        <FolderNameDialog
          key={dialog.key}
          open
          onOpenChange={(open) => !open && setDialog(null)}
          title={`Rename "${dialog.folder.name}"`}
          initialName={dialog.folder.name}
          confirmLabel="Rename"
          onSubmit={(name) =>
            attempt(
              () => renameFolder(dialog.folder.folderId, name),
              `Renamed to "${name}".`,
              "Could not rename the folder."
            )
          }
        />
      )}
      {dialog?.kind === "move-folder" && (
        <MoveDialog
          key={dialog.key}
          title={`Move "${dialog.folder.name}"`}
          description="Choose where the folder (and everything in it) goes."
          noneLabel="Top level"
          initial={dialog.folder.parentFolderId ?? ""}
          exclude={subtreeIds(dialog.folder)}
          onClose={() => setDialog(null)}
          onMove={(target) =>
            attempt(
              () => moveFolder(dialog.folder.folderId, target || null),
              "Folder moved.",
              "Could not move the folder."
            )
          }
        />
      )}
      {dialog?.kind === "link-to" && (
        <LinkToDialog
          key={dialog.key}
          sources={dialog.rows}
          open
          onOpenChange={(next) => !next && setDialog(null)}
          onLinked={() => {
            setChecked(new Set())
            toast.success("Documents linked.")
          }}
        />
      )}
      {dialog?.kind === "mark-inactive" && (
        <ReasonDialog
          key={dialog.key}
          required={false}
          title={`Mark "${dialog.row.title}" inactive?`}
          description="It disappears from normal listings and search, and moves to Inactive & Archive for people allowed to see it. You can bring it back at any time."
          confirmLabel="Mark inactive"
          onConfirm={(reason) =>
            markInactive.mutateAsync({
              documentId: dialog.row.documentId,
              status: "inactive",
              reason,
            })
          }
          onOpenChange={(next) => !next && setDialog(null)}
        />
      )}
      {dialog?.kind === "transfer-ownership" && (
        <TransferDialog
          key={dialog.key}
          subject={{
            kind: "document",
            documentId: dialog.row.documentId,
            title: dialog.row.title,
          }}
          open
          onOpenChange={(next) => !next && setDialog(null)}
          onDone={() => {
            void queryClient.invalidateQueries({ queryKey: ["ownership"] })
            void queryClient.invalidateQueries({ queryKey: ["documents"] })
            toast.success("Ownership transferred.")
          }}
        />
      )}
      {dialog?.kind === "move-documents" && (
        <MoveDialog
          key={dialog.key}
          title={`Move ${dialog.ids.length} ${dialog.ids.length === 1 ? "document" : "documents"}`}
          description={`${dialog.notice ? `${dialog.notice} ` : ""}Choose the folder to file them in.`}
          noneLabel="No folder (top level)"
          initial={current?.folderId ?? ""}
          onClose={() => setDialog(null)}
          onMove={async (target) => {
            // Permission or access may have changed since the dialog opened: ask again now, move only what still qualifies.
            const still = planBulk(dialog.ids, (id) => {
              const row = rows.find((r) => r.documentId === id)
              return row !== undefined && canMoveDocument(row)
            })
            if (still.eligible.length === 0)
              return "You no longer have permission to move the selected documents."
            return attempt(
              async () => {
                await moveDocuments(still.eligible, target || null)
                setChecked(new Set())
              },
              dialog.ids.length > 1 || dialog.notice
                ? bulkResult(
                    "moved",
                    still.eligible.length,
                    still.skipped.length + (dialog.skipped ?? 0),
                    0,
                    "document"
                  )
                : "Documents moved.",
              "Could not move the documents."
            )
          }}
        />
      )}
      {dialog?.kind === "move-selection" && (
        <MoveDialog
          key={dialog.key}
          title={`Move ${countLabel({ documents: dialog.documents, folders: dialog.folders })}`}
          description={`${dialog.notice ? `${dialog.notice} ` : ""}Choose where they go. A folder takes everything in it along.`}
          noneLabel="Top level"
          initial={current?.folderId ?? ""}
          exclude={new Set(dialog.folders.flatMap((f) => [...subtreeIds(f)]))}
          onClose={() => setDialog(null)}
          onMove={async (target) => {
            // Reports its own result (and offers Undo), like a drag onto a folder.
            await moveDragged(
              { documents: dialog.documents, folders: dialog.folders },
              (target && folders.byId.get(target)) || null
            )
            return null
          }}
        />
      )}
      <ConfirmActionDialog
        open={dialog?.kind === "delete-selection"}
        onOpenChange={(open) => !open && setDialog(null)}
        title={
          dialog?.kind === "delete-selection"
            ? `Delete ${countLabel({ documents: dialog.rows, folders: dialog.folders })}?`
            : ""
        }
        description={`${dialog?.kind === "delete-selection" && dialog.notice ? `${dialog.notice} ` : ""}Documents move to the recycle bin, where they can be restored. A folder can only be deleted when it is empty - one that still holds something is left as it is.`}
        confirmLabel="Delete"
        pendingLabel="Deleting…"
        onConfirm={async () => {
          if (dialog?.kind !== "delete-selection") return null
          // Permission or access may have changed since the dialog opened: ask again now, delete only what still qualifies.
          const docsNow = planBulk(dialog.rows, (r) =>
            canDeleteDocument(
              rows.find((x) => x.documentId === r.documentId) ?? r
            )
          )
          const foldersNow = planBulk(dialog.folders, canDeleteFolderNow)
          const dropped =
            docsNow.skipped.length +
            foldersNow.skipped.length +
            (dialog.skipped ?? 0)
          if (docsNow.eligible.length + foldersNow.eligible.length === 0)
            return "You no longer have permission to delete the selected items."
          let deleted = 0
          let failures = 0
          for (const row of docsNow.eligible) {
            try {
              await deleteDocument(row.documentId)
              deleted++
            } catch (error) {
              failures++
              toast.error(
                `${row.title}: ${friendlyMessage(error, "could not be deleted")}`
              )
            }
          }
          for (const folder of foldersNow.eligible) {
            try {
              await deleteFolder(folder.folderId)
              deleted++
            } catch (error) {
              failures++
              toast.error(
                `"${folder.name}": ${friendlyMessage(error, "could not be deleted.")}`
              )
            }
          }
          if (deleted > 0) {
            toast.success(
              dropped > 0 || failures > 0
                ? bulkResult("deleted", deleted, dropped, failures)
                : `Deleted ${deleted} ${deleted === 1 ? "item" : "items"}.`
            )
            clearSelection()
            refresh()
          }
          return null
        }}
      />
      <ConfirmActionDialog
        open={dialog?.kind === "delete-folder"}
        onOpenChange={(open) => !open && setDialog(null)}
        title={
          dialog?.kind === "delete-folder"
            ? `Delete "${dialog.folder.name}"?`
            : ""
        }
        description="Only an empty folder can be deleted - move its documents and subfolders out first."
        confirmLabel="Delete folder"
        pendingLabel="Deleting…"
        onConfirm={async () => {
          if (dialog?.kind !== "delete-folder") return null
          return attempt(
            () => deleteFolder(dialog.folder.folderId),
            "Folder deleted.",
            "Could not delete the folder."
          )
        }}
      />

      {dialog?.kind === "share" && (
        <ShareSheet
          key={dialog.key}
          target={dialog.target}
          open
          onOpenChange={(open) => !open && setDialog(null)}
        />
      )}

      {dialog?.kind === "access" && (
        <AccessSheet
          key={dialog.key}
          target={dialog.target}
          open
          onOpenChange={(open) => !open && setDialog(null)}
        />
      )}

      <ConfirmActionDialog
        open={dialog?.kind === "delete-documents"}
        onOpenChange={(open) => !open && setDialog(null)}
        title={
          dialog?.kind === "delete-documents"
            ? dialog.rows.length === 1
              ? `Delete "${dialog.rows[0].title}"?`
              : `Delete ${dialog.rows.length} documents?`
            : ""
        }
        description={
          dialog?.kind === "delete-documents"
            ? // The skipped-items notice belongs to a bulk selection even when only ONE document is eligible: without it,
              // "Delete "X"?" hides that other selected documents are being left alone (F-7).
              `${dialog.notice ? `${dialog.notice} ` : ""}${
                dialog.rows.length > 1
                  ? "They move to the recycle bin, where they can be restored until they're deleted for good."
                  : "It moves to the recycle bin, where it can be restored until it's deleted for good."
              }`
            : "It moves to the recycle bin, where it can be restored until it's deleted for good."
        }
        confirmLabel="Delete"
        pendingLabel="Deleting…"
        onConfirm={async () => {
          if (dialog?.kind !== "delete-documents") return null
          // Permission or access may have changed since the dialog opened: ask again now, delete only what still qualifies.
          const now = planBulk(dialog.rows, (r) =>
            canDeleteDocument(
              rows.find((x) => x.documentId === r.documentId) ?? r
            )
          )
          if (now.eligible.length === 0)
            return "You no longer have permission to delete the selected documents."
          const failed: string[] = []
          for (const row of now.eligible) {
            try {
              await deleteDocument(row.documentId)
            } catch (error) {
              failed.push(
                `${row.title}: ${friendlyMessage(error, "could not be deleted")}`
              )
            }
          }
          const deleted = now.eligible.length - failed.length
          if (deleted > 0) {
            toast.success(
              now.skipped.length + (dialog.skipped ?? 0) > 0
                ? bulkResult(
                    "deleted",
                    deleted,
                    now.skipped.length + (dialog.skipped ?? 0),
                    failed.length,
                    "document"
                  )
                : `Deleted ${deleted} ${deleted === 1 ? "document" : "documents"}.`
            )
            setChecked(new Set())
            refresh()
          }
          return failed.length ? failed.join(" ") : null
        }}
      />

      {dialog?.kind === "versions" && (
        <VersionHistorySheet
          key={dialog.key}
          documentId={dialog.row.documentId}
          title={dialog.row.title}
          canUpload={can.upload && hasAccess(dialog.row.myAccess, "edit")}
          canRestore={
            can.restoreVersion && hasAccess(dialog.row.myAccess, "edit")
          }
          onOpenChange={(open) => !open && setDialog(null)}
          onChanged={refresh}
        />
      )}

      {dialog?.kind === "submit-for-approval" && (
        <SubmitToWorkflowDialog
          key={dialog.key}
          documentId={dialog.row.documentId}
          documentTitle={dialog.row.title}
          documentTypeId={dialog.row.documentTypeId}
          onOpenChange={(open) => !open && setDialog(null)}
          onSubmitted={refresh}
        />
      )}

      {dialog?.kind === "watermark" && (
        <WatermarkDialog
          key={dialog.key}
          documentId={dialog.row.documentId}
          documentTitle={dialog.row.title}
          templates={watermark.templates}
          open
          onOpenChange={(open) => !open && setDialog(null)}
        />
      )}

      {dialog?.kind === "ocr" && (
        <OcrScanDialog
          key={dialog.key}
          documentId={dialog.row.documentId}
          documentTitle={dialog.row.title}
          documentTypeId={dialog.row.documentTypeId}
          open
          onOpenChange={(open) => !open && setDialog(null)}
        />
      )}

      {preview && (
        <DocumentPreview
          key={preview.documentId}
          row={preview}
          onOpenChange={(open) => !open && setPreview(null)}
          onDownload={() => void download(preview)}
          onViewDetails={() => router.push(`/documents/${preview.documentId}`)}
          onWatermark={
            watermark.present && can.viewDocuments
              ? () =>
                  setDialog({
                    kind: "watermark",
                    row: preview,
                    key: Date.now(),
                  })
              : undefined
          }
          watermarkHint={
            watermarkSupport(preview).reason ??
            watermark.unavailableMessage ??
            undefined
          }
          watermarkDisabled={
            !watermarkSupport(preview).supported || !watermark.usable
          }
        />
      )}

      <TemplatePickerSheet
        open={templatesOpen}
        onOpenChange={setTemplatesOpen}
        folderId={current?.folderId ?? null}
        folderName={current ? `"${current.name}"` : "Documents"}
        canCreate={can.upload && canEditHere}
        onCreated={refresh}
      />

      {cameraOpen && (
        <CameraCaptureSheet
          onClose={() => setCameraOpen(false)}
          onCapture={(file) => {
            setCameraOpen(false)
            setUpload({ key: ++droppedUploads, files: [{ file, dir: [] }] })
          }}
        />
      )}

      {scanOpen && (
        <ScanDialog
          destinations={folders.flat
            .filter((f) => hasAccess(f.myAccess, "edit"))
            .map((f) => ({ folderId: f.folderId, path: f.path }))}
          onOpenChange={(open) => {
            if (!open) {
              setScanOpen(false)
              refresh()
            }
          }}
        />
      )}

      <CenteredLoader
        active={checkingDuplicates}
        message="Checking for duplicates…"
      />

      {upload && (
        <BulkUploadSheet
          key={upload.key}
          open
          onOpenChange={(open) => !open && setUpload(null)}
          initialFolderId={upload.folderId ?? current?.folderId}
          initialDrop={upload.files}
          canCreateFolders={can.createFolder}
          onUploaded={refresh}
          onCheckingChange={setCheckingDuplicates}
        />
      )}
    </div>
  )
}

function MoveDialog({
  title,
  description,
  noneLabel,
  initial,
  exclude,
  onClose,
  onMove,
}: {
  title: string
  description: string
  noneLabel: string
  initial: string
  exclude?: Set<string>
  onClose: () => void
  onMove: (target: string) => Promise<string | null>
}) {
  const [target, setTarget] = useState(initial)
  return (
    <ActionDialog
      open
      onOpenChange={(open) => !open && onClose()}
      title={title}
      description={description}
      confirmLabel="Move"
      pendingLabel="Moving…"
      onConfirm={() => onMove(target)}
    >
      <FolderSelect
        value={target}
        onChange={setTarget}
        exclude={exclude}
        noneLabel={noneLabel}
        className="w-full"
        inline
      />
    </ActionDialog>
  )
}
