import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { PermissionCodes } from "@/lib/auth/permission-codes"
import type { DocumentListItemDto } from "@/lib/documents/api"
import { buildFolderTree, type FolderDto } from "@/lib/folders/api"

import { DocumentBrowser } from "./document-browser"

const ME = "user-me"
const OTHER = "user-other"

let granted: string[] = []
let docs: DocumentListItemDto[] = []
let folderDtos: FolderDto[] = []

const moveDocuments = vi.fn()
const deleteDocument = vi.fn()
const deleteFolder = vi.fn()
const toastSuccess = vi.fn()
const toastError = vi.fn()

vi.mock("sonner", () => ({
  toast: Object.assign(vi.fn(), {
    success: (...a: unknown[]) => toastSuccess(...a),
    error: (...a: unknown[]) => toastError(...a),
    message: vi.fn(),
  }),
}))
vi.mock("next/navigation", () => ({
  useSearchParams: () => new URLSearchParams(),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
  usePathname: () => "/documents",
}))
vi.mock("@/lib/auth/use-permissions", () => ({
  usePermissions: () => ({
    hasPermission: (c: string) => granted.includes(c),
    hasAnyPermission: (...c: string[]) => c.some((x) => granted.includes(x)),
  }),
}))
vi.mock("@/lib/auth/use-current-user", () => ({
  useCurrentUser: () => ({ data: { userId: ME } }),
}))
vi.mock("@/lib/folders/use-folders", () => ({
  FOLDERS_KEY: ["folders"],
  useFolders: () => {
    const { roots, byId } = buildFolderTree(folderDtos)
    return { data: folderDtos, roots, byId, flat: [...byId.values()] }
  },
}))
vi.mock("@/lib/documents/api", async (orig) => ({
  ...(await orig<typeof import("@/lib/documents/api")>()),
  fetchDocuments: () =>
    Promise.resolve({
      content: docs,
      totalElements: docs.length,
      totalPages: 1,
      number: 0,
      size: 50,
    }),
  moveDocuments: (...a: unknown[]) => moveDocuments(...a),
  deleteDocument: (...a: unknown[]) => deleteDocument(...a),
}))
vi.mock("@/lib/folders/api", async (orig) => ({
  ...(await orig<typeof import("@/lib/folders/api")>()),
  deleteFolder: (...a: unknown[]) => deleteFolder(...a),
}))
vi.mock("@/lib/pins/api", () => ({ fetchPins: () => Promise.resolve([]) }))
vi.mock("@/lib/pins/use-pins", () => ({
  PINS_KEY: ["pins"],
  usePins: () => ({
    pinOf: () => undefined,
    isLoading: false,
    canToggle: () => false,
    canUnpin: () => false,
    isMine: () => false,
    openPin: vi.fn(),
    unpin: vi.fn(),
  }),
}))
vi.mock("@/lib/bookmarks/use-bookmarks", () => ({
  useBookmarkToggle: () => ({ toggle: vi.fn() }),
  useBookmarkStatus: () => ({
    isBookmarked: () => false,
    bookmarkedIds: new Set<string>(),
  }),
}))
vi.mock("@/lib/retention/use-retention", () => ({
  useChangeStatus: () => ({ mutateAsync: vi.fn() }),
}))
vi.mock("@/lib/watermarks/use-watermark-availability", () => ({
  useWatermarkAvailability: () => ({ data: undefined }),
}))
vi.mock("@/lib/documents/use-ocr-availability", () => ({
  useOcrAvailability: () => ({ data: false }),
}))
vi.mock("@/lib/workflow/use-document-workflow-statuses", () => ({
  useDocumentWorkflowStatuses: () => ({
    isPending: false,
    data: new Map(),
  }),
}))
vi.mock("@/lib/documents/use-document", () => ({
  useDocument: () => ({ data: undefined }),
}))

const MOVE = PermissionCodes.DOCM_DOCUMENTS_MOVE
const DELETE = PermissionCodes.DOCM_DOCUMENTS_DELETE
const FOLDER_DELETE = PermissionCodes.DSC_FOLDERS_DELETE
const FOLDER_MOVE = PermissionCodes.DSC_FOLDERS_RENAME_MOVE
const VIEW = PermissionCodes.DOCM_DOCUMENTS_VIEW

function doc(
  id: string,
  over: Partial<DocumentListItemDto> = {}
): DocumentListItemDto {
  return {
    documentId: id,
    title: `Doc ${id}`,
    documentTypeId: "t",
    documentTypeName: "General",
    folderId: null,
    fileName: `${id}.txt`,
    sizeBytes: 10,
    mimeType: "text/plain",
    versionNumber: 1,
    ownerUserId: ME,
    createdAt: "2026-01-01T00:00:00Z",
    restricted: false,
    myAccess: "edit", // own document: edit + owner
    ...over,
  } as DocumentListItemDto
}
// Someone else's document the caller can only edit: neither owner nor manager.
const notMine = (id: string) =>
  doc(id, { ownerUserId: OTHER, myAccess: "edit" })
const managed = (id: string) =>
  doc(id, { ownerUserId: OTHER, myAccess: "manage" })

function folder(id: string, myAccess: "view" | "edit" | "manage"): FolderDto {
  return {
    folderId: id,
    parentFolderId: null,
    name: `Folder ${id}`,
    documentCount: 0,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: null,
    accessMode: "everyone",
    restricted: false,
    myAccess,
    createdBy: null,
  }
}

function renderBrowser() {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  const view = render(
    <QueryClientProvider client={client}>
      <DocumentBrowser />
    </QueryClientProvider>
  )
  return { ...view, client }
}

async function select(...titles: string[]) {
  for (const t of titles)
    fireEvent.click(await screen.findByLabelText(`Select ${t}`))
}
const bar = (name: RegExp) => screen.queryByRole("button", { name })

beforeEach(() => {
  granted = [VIEW, MOVE, DELETE]
  docs = []
  folderDtos = []
  moveDocuments.mockReset().mockResolvedValue({ moved: 1 })
  deleteDocument.mockReset().mockResolvedValue(undefined)
  deleteFolder.mockReset().mockResolvedValue(undefined)
  toastSuccess.mockReset()
  toastError.mockReset()
})

describe("DocumentBrowser bulk buttons", () => {
  it("shows Move and Delete when everything selected is eligible", async () => {
    docs = [doc("a"), doc("b")]
    renderBrowser()
    await select("Doc a", "Doc b")
    expect(bar(/^move to$/i)).not.toBeNull()
    expect(bar(/^delete$/i)).not.toBeNull()
  })

  it("hides both when the permission is missing, whatever the access on the documents", async () => {
    granted = [VIEW]
    docs = [doc("a")]
    renderBrowser()
    await select("Doc a")
    expect(bar(/^move to$/i)).toBeNull()
    expect(bar(/^delete$/i)).toBeNull()
  })

  it("hides both when the person holds the permission but owns or manages none of the selection", async () => {
    docs = [notMine("a"), notMine("b")]
    renderBrowser()
    await select("Doc a", "Doc b")
    expect(bar(/^move to$/i)).toBeNull()
    expect(bar(/^delete$/i)).toBeNull()
  })

  it("decides Move and Delete independently", async () => {
    granted = [VIEW, DELETE] // may delete, may not move
    docs = [doc("a")]
    renderBrowser()
    await select("Doc a")
    expect(bar(/^move to$/i)).toBeNull()
    expect(bar(/^delete$/i)).not.toBeNull()
  })

  it("offers folder actions only for the folders the person manages, in a mixed selection", async () => {
    granted = [VIEW, FOLDER_DELETE, FOLDER_MOVE] // no document permissions
    docs = [doc("a")]
    folderDtos = [folder("f1", "manage"), folder("f2", "view")]
    renderBrowser()
    await select("Doc a")
    await select("Folder f2")
    // Only a folder they cannot manage plus a document they may not act on: nothing to offer.
    expect(bar(/^delete$/i)).toBeNull()
    fireEvent.click(screen.getByLabelText("Select Folder f2")) // unselect
    await select("Folder f1")
    expect(bar(/^delete$/i)).not.toBeNull()
    expect(bar(/^move to$/i)).not.toBeNull()
  })
})

describe("DocumentBrowser partial eligibility", () => {
  it("tells the person how many documents will be skipped and deletes only the eligible ones", async () => {
    docs = [doc("a"), doc("b"), notMine("c"), notMine("d")]
    renderBrowser()
    await select("Doc a", "Doc b", "Doc c", "Doc d")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    expect(dialog.textContent).toContain("4 documents selected")
    expect(dialog.textContent).toContain(
      "You have permission to delete 2 documents. The remaining 2 documents will be skipped."
    )
    fireEvent.click(within(dialog).getByRole("button", { name: /^delete$/i }))
    await waitFor(() => expect(deleteDocument).toHaveBeenCalledTimes(2))
    expect(deleteDocument.mock.calls.map((c) => c[0]).sort()).toEqual([
      "a",
      "b",
    ])
    await waitFor(() =>
      expect(toastSuccess).toHaveBeenCalledWith(
        "Deleted 2 documents. 2 documents skipped (no permission)."
      )
    )
  })

  it("still says documents will be skipped when exactly ONE of the selection is eligible (F-7)", async () => {
    docs = [doc("a"), notMine("c"), notMine("d")]
    renderBrowser()
    await select("Doc a", "Doc c", "Doc d")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    expect(dialog.textContent).toContain('Delete "Doc a"?')
    expect(dialog.textContent).toContain("3 documents selected")
    expect(dialog.textContent).toContain(
      "You have permission to delete 1 document. The remaining 2 documents will be skipped."
    )
    fireEvent.click(within(dialog).getByRole("button", { name: /^delete$/i }))
    await waitFor(() => expect(deleteDocument).toHaveBeenCalledTimes(1))
    expect(deleteDocument.mock.calls[0][0]).toBe("a")
    await waitFor(() =>
      expect(toastSuccess).toHaveBeenCalledWith(
        "Deleted 1 document. 2 documents skipped (no permission)."
      )
    )
  })

  it("a single document deleted on its own gets no skipped notice", async () => {
    docs = [doc("a"), notMine("c")]
    renderBrowser()
    await select("Doc a")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    expect(dialog.textContent).not.toMatch(/skipped/i)
  })

  it("sends only eligible ids when moving and never requests the ineligible ones", async () => {
    docs = [doc("a"), managed("m"), notMine("x")]
    folderDtos = [folder("dest", "edit")]
    renderBrowser()
    await select("Doc a", "Doc m", "Doc x")
    fireEvent.click(bar(/^move to$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    expect(dialog.textContent).toContain("will be skipped")
    fireEvent.click(within(dialog).getByRole("button", { name: /^move$/i }))
    await waitFor(() => expect(moveDocuments).toHaveBeenCalledTimes(1))
    const [ids] = moveDocuments.mock.calls[0]
    expect([...ids].sort()).toEqual(["a", "m"])
    expect(ids).not.toContain("x")
    await waitFor(() =>
      expect(toastSuccess).toHaveBeenCalledWith(
        "Moved 2 documents. 1 document skipped (no permission)."
      )
    )
  })

  it("makes no request for a selection of folders and documents it may not touch", async () => {
    granted = [VIEW]
    docs = [doc("a")]
    renderBrowser()
    await select("Doc a")
    expect(bar(/^delete$/i)).toBeNull()
    expect(deleteDocument).not.toHaveBeenCalled()
    expect(moveDocuments).not.toHaveBeenCalled()
  })

  it("deletes eligible documents and folders together from a mixed selection and skips the rest", async () => {
    granted = [VIEW, DELETE, FOLDER_DELETE]
    docs = [doc("a"), notMine("x")]
    folderDtos = [folder("f1", "manage"), folder("f2", "view")]
    renderBrowser()
    await select("Doc a", "Doc x", "Folder f1", "Folder f2")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    expect(dialog.textContent).toMatch(/skipped/)
    fireEvent.click(within(dialog).getByRole("button", { name: /^delete$/i }))
    await waitFor(() => expect(deleteDocument).toHaveBeenCalledWith("a"))
    await waitFor(() => expect(deleteFolder).toHaveBeenCalledTimes(1))
    expect(deleteFolder.mock.calls[0][0]).toBe("f1")
    expect(deleteDocument).not.toHaveBeenCalledWith("x")
  })
})

describe("DocumentBrowser revalidation", () => {
  it("re-checks permission when the person confirms: nothing is sent once it was revoked", async () => {
    docs = [doc("a"), doc("b")]
    const { rerender, client } = renderBrowser()
    await select("Doc a", "Doc b")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    // The permission is revoked while the confirmation is open, and the screen picks it up.
    granted = [VIEW, MOVE]
    rerender(
      <QueryClientProvider client={client}>
        <DocumentBrowser />
      </QueryClientProvider>
    )
    fireEvent.click(within(dialog).getByRole("button", { name: /^delete$/i }))
    await waitFor(() =>
      expect(toastError).toHaveBeenCalledWith(
        "You no longer have permission to delete the selected documents.",
        expect.anything()
      )
    )
    expect(deleteDocument).not.toHaveBeenCalled()
  })

  it("drops the toolbar buttons when the permission is revoked after selecting", async () => {
    docs = [doc("a")]
    const { rerender, client } = renderBrowser()
    await select("Doc a")
    expect(bar(/^delete$/i)).not.toBeNull()
    granted = [VIEW]
    rerender(
      <QueryClientProvider client={client}>
        <DocumentBrowser />
      </QueryClientProvider>
    )
    await waitFor(() => expect(bar(/^delete$/i)).toBeNull())
    expect(bar(/^move to$/i)).toBeNull()
  })

  it("reports a failure on one document without hiding the ones that succeeded", async () => {
    docs = [doc("a"), doc("b")]
    deleteDocument.mockImplementation((id: string) =>
      id === "b" ? Promise.reject(new Error("locked")) : Promise.resolve()
    )
    renderBrowser()
    await select("Doc a", "Doc b")
    fireEvent.click(bar(/^delete$/i)!)
    const dialog = await screen.findByRole("alertdialog")
    fireEvent.click(within(dialog).getByRole("button", { name: /^delete$/i }))
    await waitFor(() => expect(deleteDocument).toHaveBeenCalledTimes(2))
    await waitFor(() =>
      expect(toastSuccess).toHaveBeenCalledWith("Deleted 1 document.")
    )
    await waitFor(() =>
      expect(toastError).toHaveBeenCalledWith(
        expect.stringContaining("Doc b"),
        expect.anything()
      )
    )
  })
})
