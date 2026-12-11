"use client"

import { useState } from "react"
import Link from "next/link"
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { CheckCircle2, Loader2, ScanLine, XCircle } from "lucide-react"
import { toast } from "sonner"

import { SELECT_CLASS } from "@/components/scanning/select-class"
import { Button, buttonVariants } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { LoadingState } from "@/components/ui/loading-state"
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetHeader,
  SheetTitle,
} from "@/components/ui/sheet"
import { friendlyMessage } from "@/lib/api-error"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"
import { fetchAllDocumentTypes } from "@/lib/document-types/api"
import {
  cancelScanJob,
  createScanJob,
  fetchScanDevices,
  fetchScanJob,
  TERMINAL_JOB_STATUSES,
  type ScanJobDto,
  type ScanJobStatus,
  type ScannerDto,
  type ScanSettings,
} from "@/lib/scanning/api"

const STATUS_TEXT: Record<ScanJobStatus, string> = {
  queued: "Waiting for the scanner…",
  claimed: "The scanner is getting ready…",
  scanning: "Scanning - keep the paper in place…",
  uploading: "Uploading the scan to DMS…",
  completed: "Done - the scan is in the folder.",
  failed: "The scan failed.",
  cancelled: "Cancelled.",
  expired: "The scan did not finish.",
}

/**
 * Scan straight into a folder from the browser, through an office gateway (docs/DMS-Scanner-Integration-Guide.md).
 * Only scanners that are online and that the caller may scan to this folder from are offered; the settings offered are
 * the ones the chosen device advertises. The whole page of progress is the job's own status, polled until it ends.
 */
export function ScanDialog({
  folderId: fixedFolderId,
  folderName: fixedFolderName,
  destinations,
  onOpenChange,
}: {
  /** Scan into this folder... */
  folderId?: string
  folderName?: string
  /** ...or let the person pick one of these (folders they can add to). */
  destinations?: { folderId: string; path: string }[]
  onOpenChange: (open: boolean) => void
}) {
  const queryClient = useQueryClient()
  const { hasPermission } = usePermissions()
  const { isTenantAdmin } = useIsTenantAdmin()
  const canManageScanners =
    isTenantAdmin || hasPermission(PermissionCodes.SCAN_SCANNERS_MANAGE)
  const [pickedFolderId, setPickedFolderId] = useState("")
  const folderId =
    fixedFolderId ?? (pickedFolderId || destinations?.[0]?.folderId || "")
  const folderName =
    fixedFolderName ??
    destinations?.find((d) => d.folderId === folderId)?.path ??
    "a folder"
  const [scannerId, setScannerId] = useState("")
  const [typeId, setTypeId] = useState("")
  const [title, setTitle] = useState("")
  const [settings, setSettings] = useState<ScanSettings>({})
  const [jobId, setJobId] = useState<string | null>(null)

  const devices = useQuery({
    queryKey: ["scan-devices", folderId],
    queryFn: () => fetchScanDevices(folderId),
    enabled: folderId !== "",
    refetchInterval: 15_000,
  })
  const types = useQuery({
    queryKey: ["document-types"],
    queryFn: fetchAllDocumentTypes,
    retry: false,
  })
  const activeTypes = (types.data ?? []).filter((t) => t.status === "active")
  const scanner: ScannerDto | undefined =
    devices.data?.find((d) => d.scannerId === scannerId) ?? devices.data?.[0]
  const effectiveTypeId = typeId || activeTypes[0]?.documentTypeId || ""
  const caps = scanner?.capabilities ?? {}

  const job = useQuery({
    queryKey: ["scan-job", jobId],
    queryFn: () => fetchScanJob(jobId as string),
    enabled: jobId !== null,
    refetchInterval: (query) =>
      query.state.data &&
      TERMINAL_JOB_STATUSES.includes(query.state.data.status)
        ? false
        : 1500,
  })

  const start = useMutation({
    mutationFn: () =>
      createScanJob({
        folderId,
        scannerId: (scanner as ScannerDto).scannerId,
        documentTypeId: effectiveTypeId,
        title: title.trim(),
        settings,
      }),
    onSuccess: (created) => setJobId(created.jobId),
    onError: (error) =>
      toast.error(friendlyMessage(error, "Could not start the scan.")),
  })

  const cancel = useMutation({
    mutationFn: () => cancelScanJob(jobId as string),
    onError: (error) =>
      toast.error(friendlyMessage(error, "Could not cancel the scan.")),
  })

  const current: ScanJobDto | undefined = job.data
  const finished = current
    ? TERMINAL_JOB_STATUSES.includes(current.status)
    : false
  if (finished && current?.status === "completed") {
    void queryClient.invalidateQueries({ queryKey: ["documents"] })
  }
  const canStart =
    folderId !== "" &&
    Boolean(scanner) &&
    effectiveTypeId !== "" &&
    title.trim() !== "" &&
    !start.isPending

  function field<K extends keyof ScanSettings>(key: K, value: ScanSettings[K]) {
    setSettings((s) => ({ ...s, [key]: value === "" ? undefined : value }))
  }

  return (
    <Sheet open onOpenChange={onOpenChange}>
      <SheetContent side="right" className="w-full gap-0 sm:max-w-[480px]">
        <SheetHeader className="border-b border-border">
          <SheetTitle>Scan to {folderName}</SheetTitle>
          <SheetDescription>
            Scan with an office scanner. The document is added to this folder
            and is private to you until you share it.
          </SheetDescription>
        </SheetHeader>

        <div className="flex flex-col gap-4 overflow-y-auto px-4 py-4">
          {jobId === null && !fixedFolderId && (
            <div>
              <Label htmlFor="scan-folder">Scan into folder</Label>
              {destinations && destinations.length > 0 ? (
                <select
                  id="scan-folder"
                  className={SELECT_CLASS}
                  value={folderId}
                  onChange={(e) => {
                    setPickedFolderId(e.target.value)
                    setScannerId("")
                  }}
                >
                  {destinations.map((d) => (
                    <option key={d.folderId} value={d.folderId}>
                      {d.path}
                    </option>
                  ))}
                </select>
              ) : (
                <p className="text-[13px] text-muted-foreground">
                  You need a folder you can add to before you can scan. Ask for
                  edit access to one, or create a folder.
                </p>
              )}
            </div>
          )}
          {jobId === null ? (
            folderId === "" ? null : devices.isPending ? (
              <LoadingState message="Looking for scanners…" />
            ) : devices.isError ? (
              <p className="text-[13px] text-destructive">
                {friendlyMessage(devices.error, "Could not load the scanners.")}
              </p>
            ) : devices.data.length === 0 ? (
              <p className="rounded-lg border border-dashed border-[var(--border-strong)] px-4 py-8 text-center text-[13px] text-muted-foreground">
                No scanner is available right now. Check that the office gateway
                is running, or add the scanner by its IP address. You can still
                upload a PDF.
                {canManageScanners && (
                  <>
                    <br />
                    <Link
                      href="/admin/scanning"
                      className="mt-2 inline-block font-medium text-primary underline"
                    >
                      Add a scanner by IP address
                    </Link>
                  </>
                )}
              </p>
            ) : (
              <>
                <div>
                  <Label htmlFor="scan-device">Scanner</Label>
                  <select
                    id="scan-device"
                    className={SELECT_CLASS}
                    value={scanner?.scannerId ?? ""}
                    onChange={(e) => {
                      setScannerId(e.target.value)
                      setSettings({})
                    }}
                  >
                    {devices.data.map((d) => (
                      <option key={d.scannerId} value={d.scannerId}>
                        {d.label}
                      </option>
                    ))}
                  </select>
                </div>
                <div>
                  <Label htmlFor="scan-title">Document title</Label>
                  <Input
                    id="scan-title"
                    value={title}
                    maxLength={300}
                    onChange={(e) => setTitle(e.target.value)}
                    placeholder="e.g. Supplier invoice 1042"
                  />
                </div>
                <div>
                  <Label htmlFor="scan-type">Document type</Label>
                  <select
                    id="scan-type"
                    className={SELECT_CLASS}
                    value={effectiveTypeId}
                    onChange={(e) => setTypeId(e.target.value)}
                    disabled={types.isLoading || activeTypes.length === 0}
                  >
                    {activeTypes.map((t) => (
                      <option key={t.documentTypeId} value={t.documentTypeId}>
                        {t.typeName}
                      </option>
                    ))}
                  </select>
                </div>
                <div className="grid grid-cols-2 gap-3">
                  {caps.sources && caps.sources.length > 0 && (
                    <OptionSelect
                      label="Paper source"
                      value={settings.source ?? ""}
                      options={caps.sources}
                      onChange={(v) => field("source", v)}
                    />
                  )}
                  {caps.colorModes && caps.colorModes.length > 0 && (
                    <OptionSelect
                      label="Colour"
                      value={settings.colorMode ?? ""}
                      options={caps.colorModes}
                      onChange={(v) => field("colorMode", v)}
                    />
                  )}
                  {caps.resolutions && caps.resolutions.length > 0 && (
                    <OptionSelect
                      label="Resolution (dpi)"
                      value={settings.resolution?.toString() ?? ""}
                      options={caps.resolutions.map(String)}
                      onChange={(v) =>
                        field("resolution", v ? Number(v) : undefined)
                      }
                    />
                  )}
                </div>
                {caps.duplex && (
                  <label className="flex items-center gap-2 text-[13px]">
                    <input
                      type="checkbox"
                      checked={settings.duplex === true}
                      onChange={(e) => field("duplex", e.target.checked)}
                    />
                    Scan both sides
                  </label>
                )}
                <Button disabled={!canStart} onClick={() => start.mutate()}>
                  {start.isPending ? (
                    <Loader2 className="animate-spin" />
                  ) : (
                    <ScanLine />
                  )}
                  Start scan
                </Button>
              </>
            )
          ) : (
            <Progress
              job={current}
              finished={finished}
              cancelling={cancel.isPending}
              onCancel={() => cancel.mutate()}
              onClose={() => onOpenChange(false)}
              onAgain={() => {
                setJobId(null)
                setTitle("")
              }}
            />
          )}
        </div>
      </SheetContent>
    </Sheet>
  )
}

function OptionSelect({
  label,
  value,
  options,
  onChange,
}: {
  label: string
  value: string
  options: string[]
  onChange: (value: string) => void
}) {
  return (
    <div>
      <Label>{label}</Label>
      <select
        className={SELECT_CLASS}
        value={value}
        onChange={(e) => onChange(e.target.value)}
      >
        <option value="">Default</option>
        {options.map((o) => (
          <option key={o} value={o}>
            {o}
          </option>
        ))}
      </select>
    </div>
  )
}

function Progress({
  job,
  finished,
  cancelling,
  onCancel,
  onClose,
  onAgain,
}: {
  job: ScanJobDto | undefined
  finished: boolean
  cancelling: boolean
  onCancel: () => void
  onClose: () => void
  onAgain: () => void
}) {
  if (!job) return <LoadingState message="Starting…" />
  const ok = job.status === "completed"
  return (
    <div
      className="flex flex-col items-center gap-3 py-6 text-center"
      role="status"
    >
      {ok ? (
        <CheckCircle2 size={28} className="text-primary" />
      ) : finished ? (
        <XCircle size={28} className="text-destructive" />
      ) : (
        <Loader2 size={28} className="animate-spin text-muted-foreground" />
      )}
      <p className="text-[14px] font-medium">
        {job.cancelRequested && !finished
          ? "Stopping…"
          : STATUS_TEXT[job.status]}
      </p>
      {job.errorMessage && finished && !ok && (
        <p className="text-[13px] text-muted-foreground">{job.errorMessage}</p>
      )}
      <div className="flex flex-wrap justify-center gap-2 pt-2">
        {ok && job.documentId && (
          <Link
            href={`/documents/${job.documentId}`}
            className={buttonVariants()}
          >
            Open document
          </Link>
        )}
        {!finished && (
          <Button
            variant="outline"
            disabled={cancelling || job.cancelRequested}
            onClick={onCancel}
          >
            Cancel scan
          </Button>
        )}
        {finished && (
          <>
            <Button variant="outline" onClick={onAgain}>
              Scan another
            </Button>
            <Button variant="ghost" onClick={onClose}>
              Close
            </Button>
          </>
        )}
      </div>
    </div>
  )
}
