"use client"

import { useState } from "react"
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { Download, FileCheck2, Trash2 } from "lucide-react"
import { toast } from "sonner"

import { SELECT_CLASS } from "@/components/scanning/select-class"
import { Button } from "@/components/ui/button"
import { ConfirmActionDialog } from "@/components/ui/confirm-action-dialog"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { LoadFailed } from "@/components/ui/load-failed"
import { LoadingState } from "@/components/ui/loading-state"
import { Panel } from "@/components/ui/panel"
import { friendlyMessage } from "@/lib/api-error"
import { fetchAllDocumentTypes } from "@/lib/document-types/api"
import { saveDownloadedFile } from "@/lib/download-file"
import { useFolders } from "@/lib/folders/use-folders"
import {
  discardInboxItem,
  downloadInboxItem,
  fetchInbox,
  fileInboxItem,
  type InboxItemDto,
} from "@/lib/scanning/api"

export const INBOX_KEY = ["scan-inbox"]

function size(bytes: number): string {
  return bytes < 1024 * 1024
    ? `${Math.max(1, Math.round(bytes / 1024))} KB`
    : `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

/**
 * Scans that arrived from a scanner's scan-to-folder button with no folder or type set up. Each waits here until
 * someone chooses where it goes; nothing is a document until then.
 */
export function ScanInbox() {
  const qc = useQueryClient()
  const inbox = useQuery({
    queryKey: INBOX_KEY,
    queryFn: fetchInbox,
    retry: false,
  })
  const [filing, setFiling] = useState<InboxItemDto | null>(null)
  const [discarding, setDiscarding] = useState<InboxItemDto | null>(null)

  const discard = useMutation({
    mutationFn: (i: InboxItemDto) => discardInboxItem(i.itemId),
    onSuccess: () => {
      setDiscarding(null)
      void qc.invalidateQueries({ queryKey: INBOX_KEY })
      toast.success("Scan discarded.")
    },
  })
  const download = useMutation({
    mutationFn: downloadInboxItem,
    onSuccess: saveDownloadedFile,
    onError: (e) => toast.error(friendlyMessage(e, "Could not download it.")),
  })

  return (
    <Panel title="Waiting to be filed">
      <p className="mb-3 text-[13px] text-muted-foreground">
        These scans came from a scanner&apos;s scan to folder button. Choose a
        folder, document type and title for each one to make it a document. It
        is virus-checked at that point, and starts private to you.
      </p>
      {inbox.isPending ? (
        <LoadingState message="Loading the inbox…" />
      ) : inbox.isError ? (
        <LoadFailed
          error={inbox.error}
          fallback="Could not load the scan inbox."
        />
      ) : inbox.data.content.length === 0 ? (
        <p className="py-3 text-[13px] text-muted-foreground">
          Nothing is waiting.
        </p>
      ) : (
        <ul className="divide-y divide-border">
          {inbox.data.content.map((i) => (
            <li key={i.itemId} className="py-3">
              <div className="flex flex-wrap items-center gap-3">
                <div className="min-w-0 flex-1">
                  <p className="truncate text-[13.5px] font-medium">
                    {i.originalFilename}
                  </p>
                  <p className="text-[12px] text-muted-foreground">
                    {i.sourceLabel} · {size(i.sizeBytes)} ·{" "}
                    {new Date(i.receivedAt).toLocaleString()}
                    {i.filing && " · being filed by someone"}
                  </p>
                </div>
                <Button
                  size="xs"
                  variant="outline"
                  disabled={download.isPending}
                  onClick={() => download.mutate(i)}
                >
                  <Download className="size-3.5" /> Download
                </Button>
                <Button size="xs" onClick={() => setFiling(i)}>
                  <FileCheck2 className="size-3.5" /> File
                </Button>
                <Button
                  size="xs"
                  variant="destructive"
                  onClick={() => setDiscarding(i)}
                >
                  <Trash2 className="size-3.5" /> Discard
                </Button>
              </div>
              {filing?.itemId === i.itemId && (
                <FileForm item={i} onDone={() => setFiling(null)} />
              )}
            </li>
          ))}
        </ul>
      )}
      <ConfirmActionDialog
        open={discarding !== null}
        onOpenChange={(o) => !o && setDiscarding(null)}
        title="Discard this scan?"
        description={`"${discarding?.originalFilename ?? ""}" will be thrown away. This cannot be undone.`}
        confirmLabel="Discard"
        pendingLabel="Discarding…"
        onConfirm={async () => {
          try {
            if (discarding) await discard.mutateAsync(discarding)
            return null
          } catch (e) {
            return friendlyMessage(e, "Could not discard it.")
          }
        }}
      />
    </Panel>
  )
}

function FileForm({
  item,
  onDone,
}: {
  item: InboxItemDto
  onDone: () => void
}) {
  const qc = useQueryClient()
  const folders = useFolders()
  const types = useQuery({
    queryKey: ["document-types"],
    queryFn: fetchAllDocumentTypes,
    retry: false,
  })
  const activeTypes = (types.data ?? []).filter((t) => t.status === "active")
  const [folderId, setFolderId] = useState("")
  const [typeId, setTypeId] = useState("")
  const [title, setTitle] = useState(item.suggestedTitle)

  const save = useMutation({
    mutationFn: () =>
      fileInboxItem(item.itemId, {
        folderId,
        documentTypeId: typeId,
        title: title.trim(),
      }),
    onSuccess: (r) => {
      void qc.invalidateQueries({ queryKey: INBOX_KEY })
      void qc.invalidateQueries({ queryKey: ["documents"] })
      if (r.status === "rejected") {
        toast.error(r.message ?? "The file was not accepted.")
      } else {
        toast.success(r.message ?? "Filed. It is in My Documents.")
      }
      onDone()
    },
    onError: (e) => toast.error(friendlyMessage(e, "Could not file the scan.")),
  })
  const ready = folderId && typeId && title.trim()

  return (
    <div className="mt-3 grid gap-3 rounded-md border border-border p-3 sm:grid-cols-3">
      <div>
        <Label htmlFor={`f-${item.itemId}`}>Folder</Label>
        <select
          id={`f-${item.itemId}`}
          className={SELECT_CLASS}
          value={folderId}
          onChange={(e) => setFolderId(e.target.value)}
        >
          <option value="">Choose a folder…</option>
          {folders.flat.map((f) => (
            <option key={f.folderId} value={f.folderId}>
              {f.path}
            </option>
          ))}
        </select>
      </div>
      <div>
        <Label htmlFor={`t-${item.itemId}`}>Document type</Label>
        <select
          id={`t-${item.itemId}`}
          className={SELECT_CLASS}
          value={typeId}
          onChange={(e) => setTypeId(e.target.value)}
        >
          <option value="">Choose a type…</option>
          {activeTypes.map((t) => (
            <option key={t.documentTypeId} value={t.documentTypeId}>
              {t.typeName}
            </option>
          ))}
        </select>
      </div>
      <div>
        <Label htmlFor={`n-${item.itemId}`}>Title</Label>
        <Input
          id={`n-${item.itemId}`}
          value={title}
          maxLength={300}
          onChange={(e) => setTitle(e.target.value)}
        />
      </div>
      <div className="flex gap-2 sm:col-span-3">
        <Button
          size="sm"
          disabled={!ready || save.isPending}
          onClick={() => save.mutate()}
        >
          {save.isPending ? "Filing…" : "File it"}
        </Button>
        <Button size="sm" variant="ghost" onClick={onDone}>
          Cancel
        </Button>
      </div>
    </div>
  )
}
