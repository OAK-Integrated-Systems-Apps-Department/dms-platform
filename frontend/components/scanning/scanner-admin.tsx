"use client"

import { useState } from "react"
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import {
  ArrowLeft,
  Copy,
  KeyRound,
  Loader2,
  Pencil,
  Plus,
  RefreshCw,
  Trash2,
} from "lucide-react"
import { toast } from "sonner"

import { AddScannerWizard } from "@/components/scanning/add-scanner-wizard"
import { ConnectOffice } from "@/components/scanning/connect-office"
import {
  GATEWAY_DOWNLOADS_KEY,
  GatewayDownload,
} from "@/components/scanning/gateway-download"
import { SELECT_CLASS } from "@/components/scanning/select-class"
import { Tip } from "@/components/scanning/tip"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { ConfirmActionDialog } from "@/components/ui/confirm-action-dialog"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { LoadFailed } from "@/components/ui/load-failed"
import { LoadingState } from "@/components/ui/loading-state"
import { Panel } from "@/components/ui/panel"
import { Switch } from "@/components/ui/switch"
import { PermissionCodes } from "@/lib/auth/permission-codes"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import { usePermissions } from "@/lib/auth/use-permissions"
import { OS_LABEL, updateAvailable } from "@/lib/scanning/gateway-downloads"
import { standingOf } from "@/lib/scanning/problems"
import { getTooltip } from "@/lib/tooltips"
import { friendlyMessage } from "@/lib/api-error"
import { fetchAllDocumentTypes } from "@/lib/document-types/api"
import { useFolders } from "@/lib/folders/use-folders"
import {
  addScanner,
  deleteGateway,
  deleteScanner,
  deleteSource,
  fetchAllScanners,
  fetchBuiltInGateway,
  fetchGatewayDownloads,
  fetchGateways,
  fetchScannerGateways,
  fetchSources,
  registerGateway,
  rotateGatewayCredential,
  saveSource,
  setBuiltInGateway,
  setGatewayEnabled,
  requestScannerCheck,
  setScannerEnabled,
  updateScanner,
  type CheckKind,
  type GatewayDto,
  type GatewayRegisteredDto,
  type ScannerDto,
  type ScannerInput,
  type SourceDto,
  type SourceType,
} from "@/lib/scanning/api"

const KEY = ["scan-admin"] as const

function when(iso: string | null): string {
  return iso
    ? new Date(iso).toLocaleString(undefined, {
        dateStyle: "medium",
        timeStyle: "short",
      })
    : "never"
}

/**
 * The scanner integration screen: office gateways (and their one-time credential) and watched-folder sources mapped to
 * DMS folders - tenant administrators only - and the scanners, which anyone holding the manage-scanners permission can
 * add, edit, switch and remove.
 */
export function ScannerAdmin() {
  const [issued, setIssued] = useState<GatewayRegisteredDto | null>(null)
  const [foldersOpen, setFoldersOpen] = useState(false)
  const { isTenantAdmin } = useIsTenantAdmin()
  return (
    <div className="flex flex-col gap-5">
      {issued && (
        <KeyNotice issued={issued} onDismiss={() => setIssued(null)} />
      )}
      <ScannersPanel onOpenFolders={() => setFoldersOpen(true)} />
      {isTenantAdmin && <GatewaysPanel onIssued={setIssued} />}
      {isTenantAdmin && (
        <details
          id="scan-folders"
          open={foldersOpen}
          onToggle={(e) => setFoldersOpen(e.currentTarget.open)}
          className="group rounded-lg border border-border bg-card px-5 py-3 shadow-[var(--ledger-shadow)]"
        >
          <summary className="cursor-pointer font-heading text-[16.5px] font-semibold">
            Scan-to-folder (optional)
          </summary>
          <p className="mt-2 mb-3 text-[13px] text-muted-foreground">
            You only need this if a scanner or app saves PDFs into a shared
            folder by itself. Nobody is at the screen when those files arrive,
            so DMS needs a folder, document type and title ready to file them.
            The Scan button does not use it: it asks for the folder, type and
            title each time you scan.
          </p>
          <SourcesPanel />
        </details>
      )}
    </div>
  )
}

/** The credential is shown exactly once: the server keeps only its hash. */
function KeyNotice({
  issued,
  onDismiss,
}: {
  issued: GatewayRegisteredDto
  onDismiss: () => void
}) {
  return (
    <div
      role="alert"
      className="rounded-lg border border-primary/40 bg-primary/5 p-4"
    >
      <p className="text-[14px] font-semibold">
        Credential for “{issued.gateway.label}” - copy it now
      </p>
      <p className="mt-1 text-[13px] text-muted-foreground">
        This is the only time it is shown. Put it in the gateway&apos;s
        configuration (<code>DMS_GATEWAY_KEY</code>). If it is lost, issue a new
        one - the old key stops working.
      </p>
      <div className="mt-3 flex items-center gap-2">
        <code className="min-w-0 flex-1 truncate rounded-btn bg-muted px-3 py-2 text-[12.5px]">
          {issued.key}
        </code>
        <Button
          variant="outline"
          onClick={() => {
            void navigator.clipboard.writeText(issued.key)
            toast.success("Credential copied.")
          }}
        >
          <Copy /> Copy
        </Button>
        <Button variant="ghost" onClick={onDismiss}>
          I have saved it
        </Button>
      </div>
    </div>
  )
}

// --- gateways -----------------------------------------------------------------------------------

function GatewaysPanel({
  onIssued,
}: {
  onIssued: (r: GatewayRegisteredDto) => void
}) {
  const qc = useQueryClient()
  const gateways = useQuery({
    queryKey: [...KEY, "gateways"],
    queryFn: fetchGateways,
    refetchInterval: 15_000,
  })
  const latest = useQuery({
    queryKey: GATEWAY_DOWNLOADS_KEY,
    queryFn: fetchGatewayDownloads,
  })
  const latestVersion = latest.data?.version ?? null
  const [label, setLabel] = useState("")
  const [site, setSite] = useState("")
  const [removing, setRemoving] = useState<GatewayDto | null>(null)
  const [revoking, setRevoking] = useState<GatewayDto | null>(null)
  const [rotating, setRotating] = useState<GatewayDto | null>(null)
  const refresh = () => qc.invalidateQueries({ queryKey: KEY })
  const fail = (m: string) => (e: unknown) => toast.error(friendlyMessage(e, m))

  const register = useMutation({
    mutationFn: () =>
      registerGateway({
        label: label.trim(),
        siteLabel: site.trim() || undefined,
      }),
    onSuccess: (r) => {
      setLabel("")
      setSite("")
      onIssued(r)
      void refresh()
    },
    onError: fail("Could not register the gateway."),
  })
  const toggle = useMutation({
    mutationFn: (g: GatewayDto) => setGatewayEnabled(g.gatewayId, !g.enabled),
    onSuccess: () => void refresh(),
    onError: fail("Could not change the gateway."),
  })
  const rotate = useMutation({
    mutationFn: (g: GatewayDto) => rotateGatewayCredential(g.gatewayId),
    onSuccess: (r) => {
      onIssued(r)
      void refresh()
    },
    onError: fail("Could not issue a new credential."),
  })
  const remove = useMutation({
    mutationFn: (g: GatewayDto) => deleteGateway(g.gatewayId),
    onSuccess: () => {
      setRemoving(null)
      void refresh()
    },
  })

  const scanners = useQuery({
    queryKey: [...KEY, "scanners"],
    queryFn: fetchAllScanners,
    refetchInterval: 15_000,
  })
  const scannersOf = (g: GatewayDto) =>
    (scanners.data ?? []).filter((s) => s.gatewayId === g.gatewayId)

  return (
    <div id="scan-gateways" className="scroll-mt-4">
      <Panel title="Gateways">
        <p className="mb-3 text-[13px] text-muted-foreground">
          A gateway is a small program on an always-on office computer. It
          connects out to DMS over HTTPS, drives the scanners on the office
          network and watches scan-to-folder shares. Everything to set one up -
          download, connect, update - is on this page.
        </p>
        <DirectScanning />
        <div className="mb-4 rounded-lg border border-border p-4">
          <div className="mb-1 flex flex-wrap items-center gap-2">
            <p className="flex-1 font-heading text-[14px] font-semibold">
              1. Download the gateway
            </p>
            <Button
              variant="outline"
              size="xs"
              disabled={latest.isFetching}
              onClick={() => {
                void latest.refetch()
                void gateways.refetch()
              }}
            >
              {latest.isFetching ? (
                <Loader2 className="animate-spin" />
              ) : (
                <RefreshCw />
              )}{" "}
              Check for updates
            </Button>
          </div>
          <p className="mb-3 text-[12.5px] text-muted-foreground">
            Install it once on an always-on PC in each office, then connect it
            with a pairing code (step 2). Adding more scanners later needs no
            new pairing.
          </p>
          <GatewayDownload />
        </div>
        <p className="mb-1 font-heading text-[14px] font-semibold">
          2. Connect an office
        </p>
        <ConnectOffice
          gateways={gateways.data ?? []}
          onDone={() => void refresh()}
        />
        <p className="mb-1 font-heading text-[14px] font-semibold">
          3. Your gateways
        </p>
        {gateways.isPending ? (
          <LoadingState message="Loading gateways…" />
        ) : gateways.isError ? (
          <LoadFailed
            error={gateways.error}
            fallback="Could not load the gateways."
          />
        ) : (
          <ul className="mb-4 divide-y divide-border">
            {gateways.data.length === 0 && (
              <li className="py-3 text-[13px] text-muted-foreground">
                No gateway connected yet. Download one above, then use Connect
                an office.
              </li>
            )}
            {gateways.data.map((g) => {
              const mine = scannersOf(g)
              const outdated =
                !g.builtin && updateAvailable(g.gatewayVersion, latestVersion)
              return (
                <li
                  key={g.gatewayId}
                  className="flex flex-col gap-2 py-3 sm:flex-row sm:items-start sm:gap-3"
                >
                  <div className="min-w-0 flex-1">
                    <p className="flex flex-wrap items-center gap-2 text-[13.5px] font-medium">
                      {g.label}
                      {g.siteLabel ? (
                        <span className="font-normal text-muted-foreground">
                          · {g.siteLabel}
                        </span>
                      ) : null}
                      <Badge variant={g.online ? "default" : "outline"}>
                        {!g.enabled
                          ? "Revoked"
                          : g.online
                            ? "Online"
                            : "Offline"}
                      </Badge>
                      {outdated && (
                        <Badge variant="outline">Update available</Badge>
                      )}
                    </p>
                    <p className="text-[12px] text-muted-foreground">
                      {g.builtin
                        ? "Runs inside the DMS server"
                        : g.gatewayVersion
                          ? `Version ${g.gatewayVersion}${g.gatewayOs ? ` · ${OS_LABEL[g.gatewayOs] ?? g.gatewayOs}` : ""}`
                          : "Version not reported (an older gateway)"}{" "}
                      · last contact {when(g.lastHeartbeatAt)}
                      {g.builtin ? "" : ` · key ${g.credentialPrefix}…`}
                    </p>
                    <p className="text-[12px] text-muted-foreground">
                      {mine.length === 0
                        ? "No scanners yet"
                        : `Scanners (${mine.length}): ${mine.map((s) => s.label).join(", ")}`}
                    </p>
                    {outdated && (
                      <p className="text-[12px] text-primary">
                        Version {latestVersion} is available. Download it above,
                        replace the gateway on that PC and start it - it stays
                        paired.
                      </p>
                    )}
                  </div>
                  {!g.builtin && (
                    <div className="flex flex-wrap items-center gap-2">
                      <label className="flex items-center gap-2 text-[12px] text-muted-foreground">
                        <Switch
                          checked={g.enabled}
                          aria-label={`Allow ${g.label} to connect`}
                          onCheckedChange={() =>
                            g.enabled ? setRevoking(g) : toggle.mutate(g)
                          }
                        />
                        {g.enabled ? "Allowed" : "Revoked"}
                      </label>
                      <Button
                        variant="outline"
                        size="xs"
                        disabled={rotate.isPending}
                        onClick={() => setRotating(g)}
                      >
                        <KeyRound /> New key
                      </Button>
                      <Button
                        variant="destructive"
                        size="xs"
                        onClick={() => setRemoving(g)}
                      >
                        <Trash2 /> Remove
                      </Button>
                    </div>
                  )}
                </li>
              )
            })}
          </ul>
        )}
        <details className="rounded-lg border border-border p-3">
          <summary className="cursor-pointer text-[13px] font-medium">
            Advanced: register by key
          </summary>
          <div className="mt-3">
            <form
              className="flex flex-wrap items-end gap-3"
              onSubmit={(e) => {
                e.preventDefault()
                if (label.trim()) register.mutate()
              }}
            >
              <div className="min-w-[200px] flex-1">
                <Label htmlFor="gw-label">Gateway name</Label>
                <Input
                  id="gw-label"
                  value={label}
                  maxLength={120}
                  onChange={(e) => setLabel(e.target.value)}
                  placeholder="Head office gateway"
                />
              </div>
              <div className="min-w-[160px]">
                <Label htmlFor="gw-site">Site (optional)</Label>
                <Input
                  id="gw-site"
                  value={site}
                  maxLength={120}
                  onChange={(e) => setSite(e.target.value)}
                  placeholder="Colombo"
                />
              </div>
              <Button
                type="submit"
                disabled={!label.trim() || register.isPending}
              >
                {register.isPending ? (
                  <Loader2 className="animate-spin" />
                ) : (
                  <Plus />
                )}{" "}
                Register by key
              </Button>
            </form>
            <p className="mt-2 text-[12px] text-muted-foreground">
              Registering by key shows a key to type into a gateway&apos;s
              settings. Pairing with a code (step 2) is the simpler way and is
              what the installers expect.
            </p>
          </div>
        </details>
        <ConfirmActionDialog
          open={revoking !== null}
          onOpenChange={(o) => !o && setRevoking(null)}
          title={`Revoke ${revoking?.label ?? "gateway"}?`}
          description="Its key stops working at once: the gateway goes offline and its scanners cannot scan until you allow it again. Nothing is deleted, and it reconnects with the same key once allowed."
          confirmLabel="Revoke access"
          pendingLabel="Revoking…"
          onConfirm={async () => {
            try {
              if (revoking) await toggle.mutateAsync(revoking)
              setRevoking(null)
              return null
            } catch (e) {
              return friendlyMessage(e, "Could not revoke the gateway.")
            }
          }}
        />
        <ConfirmActionDialog
          open={rotating !== null}
          onOpenChange={(o) => !o && setRotating(null)}
          title={`Issue a new key for ${rotating?.label ?? "gateway"}?`}
          description="The current key stops working at once. The gateway on that PC must be given the new key (or paired again with a code) before it reconnects."
          confirmLabel="Issue new key"
          pendingLabel="Issuing…"
          onConfirm={async () => {
            try {
              if (rotating) await rotate.mutateAsync(rotating)
              setRotating(null)
              return null
            } catch (e) {
              return friendlyMessage(e, "Could not issue a new key.")
            }
          }}
        />
        <ConfirmActionDialog
          open={removing !== null}
          onOpenChange={(o) => !o && setRemoving(null)}
          title={`Remove ${removing?.label ?? "gateway"}?`}
          description="The gateway, its scanners and its watched folders are deleted and its key stops working. A gateway that has already scanned documents cannot be removed - revoke it instead. Documents already received are kept."
          confirmLabel="Remove gateway"
          pendingLabel="Removing…"
          onConfirm={async () => {
            try {
              if (removing) await remove.mutateAsync(removing)
              return null
            } catch (e) {
              return friendlyMessage(e, "Could not remove the gateway.")
            }
          }}
        />
      </Panel>
    </div>
  )
}

/**
 * Direct scanning: when the DMS server can reach the scanners itself (same network), it runs the gateway on its own, so
 * adding a scanner on this page is all that is needed. The office gateways below are for offices the server cannot reach.
 */
function DirectScanning() {
  const qc = useQueryClient()
  const status = useQuery({
    queryKey: [...KEY, "builtin"],
    queryFn: fetchBuiltInGateway,
    refetchInterval: 15_000,
  })
  const toggle = useMutation({
    mutationFn: (enabled: boolean) => setBuiltInGateway(enabled),
    onSuccess: () => void qc.invalidateQueries({ queryKey: KEY }),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not change direct scanning.")),
  })
  if (status.isPending || status.isError) return null
  const s = status.data
  return (
    <div className="mb-4 flex flex-wrap items-center gap-3 rounded-lg border border-border p-4">
      <div className="min-w-0 flex-1">
        <p className="text-[13.5px] font-medium">Scan from this server</p>
        <p className="text-[12.5px] text-muted-foreground">
          Use this when the DMS server is on the same network as your scanners.
          Nothing to install: add a scanner by its IP address and scan.
          {s.enabled && !s.online && s.running
            ? " Starting - this takes up to a minute."
            : ""}
          {s.enabled && !s.running
            ? " The server's scanning service is not running; it will retry shortly."
            : ""}
        </p>
      </div>
      {s.enabled && (
        <Badge variant={s.online ? "default" : "outline"}>
          {s.online ? "Online" : "Starting"}
        </Badge>
      )}
      <Tip
        text={getTooltip(
          s.enabled ? "scanners.directOff" : "scanners.directOn"
        )}
      >
        <Switch
          checked={s.enabled}
          disabled={toggle.isPending}
          aria-label="Scan from this server"
          onCheckedChange={(v) => toggle.mutate(v)}
        />
      </Tip>
    </div>
  )
}

const SOURCE_TYPES: { value: SourceType; label: string }[] = [
  { value: "scanner_panel", label: "Scanner panel (scan-to-folder preset)" },
  { value: "vendor_export", label: "Vendor scanning app export" },
]

function SourcesPanel() {
  const qc = useQueryClient()
  const sources = useQuery({
    queryKey: [...KEY, "sources"],
    queryFn: fetchSources,
  })
  const gateways = useQuery({
    queryKey: [...KEY, "gateways"],
    queryFn: fetchGateways,
  })
  const types = useQuery({
    queryKey: ["document-types"],
    queryFn: fetchAllDocumentTypes,
    retry: false,
  })
  const folders = useFolders()
  const activeTypes = (types.data ?? []).filter((t) => t.status === "active")

  const [gatewayId, setGatewayId] = useState("")
  const [label, setLabel] = useState("")
  const [sourceType, setSourceType] = useState<SourceType>("scanner_panel")
  const [folderId, setFolderId] = useState("")
  const [typeId, setTypeId] = useState("")
  const [template, setTemplate] = useState("{filename}")
  const [open, setOpen] = useState(true)
  const [removing, setRemoving] = useState<SourceDto | null>(null)

  const gw = gatewayId || gateways.data?.[0]?.gatewayId || ""
  // Empty means "choose when filing": the files wait in the Scan inbox.
  const folder = folderId
  const type = typeId
  const refresh = () => qc.invalidateQueries({ queryKey: KEY })

  const add = useMutation({
    mutationFn: () =>
      saveSource(null, {
        gatewayId: gw,
        label: label.trim(),
        sourceType,
        destinationFolderId: folder || null,
        documentTypeId: type || null,
        titleTemplate: template,
        openToFolder: open,
        enabled: true,
      }),
    onSuccess: () => {
      setLabel("")
      void refresh()
      toast.success("Source saved.")
    },
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not save the source.")),
  })
  const toggle = useMutation({
    mutationFn: (s: SourceDto) =>
      saveSource(s.sourceId, { ...s, enabled: !s.enabled }),
    onSuccess: () => void refresh(),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not change the source.")),
  })
  const remove = useMutation({
    mutationFn: (s: SourceDto) => deleteSource(s.sourceId),
    onSuccess: () => {
      setRemoving(null)
      void refresh()
    },
  })

  const folderName = (id: string | null) =>
    id ? (folders.byId.get(id)?.path ?? "(folder)") : "Scan inbox"
  const gatewayName = (id: string) =>
    gateways.data?.find((g) => g.gatewayId === id)?.label ?? "(gateway)"
  const ready = gw && label.trim() && Boolean(folder) === Boolean(type)

  return (
    <Panel title="Watched folders">
      <p className="mb-3 text-[13px] text-muted-foreground">
        Map a folder the gateway watches - a scanner panel&apos;s scan-to-folder
        preset, or a vendor app&apos;s export folder - to one DMS folder. PDFs
        that land there are filed automatically. Give each source its own
        folder.
      </p>
      {sources.isPending ? (
        <LoadingState message="Loading sources…" />
      ) : sources.isError ? (
        <LoadFailed
          error={sources.error}
          fallback="Could not load the sources."
        />
      ) : (
        <ul className="mb-4 divide-y divide-border">
          {sources.data.length === 0 && (
            <li className="py-3 text-[13px] text-muted-foreground">
              No watched folder mapped yet.
            </li>
          )}
          {sources.data.map((s) => (
            <li
              key={s.sourceId}
              className="flex flex-wrap items-center gap-3 py-3"
            >
              <div className="min-w-0 flex-1">
                <p className="text-[13.5px] font-medium">{s.label}</p>
                <p className="text-[12px] text-muted-foreground">
                  {gatewayName(s.gatewayId)} →{" "}
                  {folderName(s.destinationFolderId)} ·{" "}
                  {s.openToFolder
                    ? "visible to the folder"
                    : "private to the intake user"}
                </p>
                <p
                  className={`text-[12px] ${
                    s.lastResult?.state === "rejected"
                      ? "text-destructive"
                      : "text-muted-foreground"
                  }`}
                >
                  {s.lastResult
                    ? s.lastResult.state === "accepted"
                      ? `Last file filed ${when(s.lastResult.at)}.`
                      : s.lastResult.state === "rejected"
                        ? `Last file refused ${when(s.lastResult.at)}${s.lastResult.message ? `: ${s.lastResult.message}` : "."}`
                        : `Last file received ${when(s.lastResult.at)} - being checked.`
                    : "No file received yet. Scan a test page from the scanner's panel to confirm it works."}
                </p>
              </div>
              <Badge variant="outline">
                {s.sourceType === "scanner_panel" ? "Panel" : "Vendor export"}
              </Badge>
              <Switch
                checked={s.enabled}
                aria-label={`Enable ${s.label}`}
                onCheckedChange={() => toggle.mutate(s)}
              />
              <Button
                variant="destructive"
                size="xs"
                onClick={() => setRemoving(s)}
              >
                <Trash2 /> Remove
              </Button>
            </li>
          ))}
        </ul>
      )}
      <form
        className="grid gap-3 sm:grid-cols-2"
        onSubmit={(e) => {
          e.preventDefault()
          if (ready) add.mutate()
        }}
      >
        <div>
          <Label htmlFor="src-gw">Gateway</Label>
          <select
            id="src-gw"
            className={SELECT_CLASS}
            value={gw}
            onChange={(e) => setGatewayId(e.target.value)}
          >
            {(gateways.data ?? []).map((g) => (
              <option key={g.gatewayId} value={g.gatewayId}>
                {g.label}
              </option>
            ))}
          </select>
        </div>
        <div>
          <Label htmlFor="src-label">Source name</Label>
          <Input
            id="src-label"
            value={label}
            maxLength={120}
            onChange={(e) => setLabel(e.target.value)}
            placeholder="Finance Scanner Panel"
          />
          <p className="mt-1 text-[11.5px] text-muted-foreground">
            Must match the watched folder&apos;s label in the gateway
            configuration.
          </p>
        </div>
        <div>
          <Label htmlFor="src-type">Kind</Label>
          <select
            id="src-type"
            className={SELECT_CLASS}
            value={sourceType}
            onChange={(e) => setSourceType(e.target.value as SourceType)}
          >
            {SOURCE_TYPES.map((t) => (
              <option key={t.value} value={t.value}>
                {t.label}
              </option>
            ))}
          </select>
          <p className="mt-1 text-[11.5px] text-muted-foreground">
            Where the PDFs come from: the scanner&apos;s own scan-to-folder
            button, or a scanning program on a PC that saves into the folder.
            Both are filed the same way - this only records the origin.
          </p>
        </div>
        <div>
          <Label htmlFor="src-folder">Destination folder</Label>
          <select
            id="src-folder"
            className={SELECT_CLASS}
            value={folder}
            onChange={(e) => setFolderId(e.target.value)}
          >
            <option value="">Scan inbox - choose when filing</option>
            {folders.flat.map((f) => (
              <option key={f.folderId} value={f.folderId}>
                {f.path}
              </option>
            ))}
          </select>
        </div>
        <div>
          <Label htmlFor="src-doctype">Document type</Label>
          <select
            id="src-doctype"
            className={SELECT_CLASS}
            value={type}
            onChange={(e) => setTypeId(e.target.value)}
          >
            <option value="">Scan inbox - choose when filing</option>
            {activeTypes.map((t) => (
              <option key={t.documentTypeId} value={t.documentTypeId}>
                {t.typeName}
              </option>
            ))}
          </select>
        </div>
        <div>
          <Label htmlFor="src-title">Title</Label>
          <Input
            id="src-title"
            value={template}
            maxLength={200}
            onChange={(e) => setTemplate(e.target.value)}
          />
          <p className="mt-1 text-[11.5px] text-muted-foreground">
            Nobody types a title when a file arrives by itself, so this gives
            each one its name. {"{filename}, {date} and {source}"} are filled
            in.
          </p>
        </div>
        <label className="flex items-center gap-2 text-[13px] sm:col-span-2">
          <input
            type="checkbox"
            checked={open}
            onChange={(e) => setOpen(e.target.checked)}
          />
          Everyone with access to the destination folder can see these documents
          <span className="text-muted-foreground">
            (otherwise only the intake user)
          </span>
        </label>
        <div className="sm:col-span-2">
          <Button type="submit" disabled={!ready || add.isPending}>
            {add.isPending ? <Loader2 className="animate-spin" /> : <Plus />}{" "}
            Map folder
          </Button>
        </div>
      </form>
      <ConfirmActionDialog
        open={removing !== null}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={`Remove ${removing?.label ?? "source"}?`}
        description="Files that land in that watched folder are no longer filed. Documents already received are kept."
        confirmLabel="Remove source"
        pendingLabel="Removing…"
        onConfirm={async () => {
          try {
            if (removing) await remove.mutateAsync(removing)
            return null
          } catch (e) {
            return friendlyMessage(e, "Could not remove the source.")
          }
        }}
      />
    </Panel>
  )
}

// --- scanners -----------------------------------------------------------------------------------

/** A tooltip around one control; the control must accept a ref and DOM props. */

function ScannersPanel({ onOpenFolders }: { onOpenFolders: () => void }) {
  const qc = useQueryClient()
  const { hasPermission } = usePermissions()
  const { isTenantAdmin } = useIsTenantAdmin()
  // The same rule the endpoints enforce: the manage permission (administrators hold it implicitly).
  const canManage =
    isTenantAdmin || hasPermission(PermissionCodes.SCAN_SCANNERS_MANAGE)
  const scanners = useQuery({
    queryKey: [...KEY, "scanners"],
    queryFn: fetchAllScanners,
    // quickly while a check is running, so the answer shows up as soon as the gateway gives it
    refetchInterval: (q) =>
      q.state.data?.some((s) =>
        ["pending", "running"].includes(s.lastCheck?.state ?? "")
      )
        ? 2_000
        : 15_000,
  })
  const gateways = useQuery({
    queryKey: [...KEY, "scanner-gateways"],
    queryFn: fetchScannerGateways,
    enabled: canManage,
  })
  const [adding, setAdding] = useState(false)
  // While a gateway is being set up the wizard stays mounted (hidden), so nothing typed in it is lost.
  const [paused, setPaused] = useState(false)
  const [editing, setEditing] = useState<ScannerDto | null>(null)
  const check = useMutation({
    mutationFn: (v: { id: string; kind: CheckKind }) =>
      requestScannerCheck(v.id, v.kind),
    onSuccess: () => void qc.invalidateQueries({ queryKey: KEY }),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not start the check.")),
  })
  const [removing, setRemoving] = useState<ScannerDto | null>(null)
  const refresh = () => qc.invalidateQueries({ queryKey: KEY })

  const toggle = useMutation({
    mutationFn: (v: { id: string; enabled: boolean }) =>
      setScannerEnabled(v.id, v.enabled),
    onSuccess: () => void refresh(),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not change the scanner.")),
  })
  const remove = useMutation({
    mutationFn: (s: ScannerDto) => deleteScanner(s.scannerId),
    onSuccess: () => {
      toast.success("Scanner removed.")
      void refresh()
    },
  })

  return (
    <Panel title="Scanners">
      <div className="mb-3 flex flex-wrap items-center gap-3">
        <p className="min-w-[240px] flex-1 text-[13px] text-muted-foreground">
          Your scanners, where each one connects, and whether it works. Switch
          one off to hide it from the Scan button.
        </p>
        {canManage && (
          <Tip text={getTooltip("scanners.add")}>
            <Button
              size="sm"
              onClick={() => {
                setEditing(null)
                setAdding(true)
              }}
            >
              <Plus /> Add scanner
            </Button>
          </Tip>
        )}
      </div>
      {canManage && adding && paused && (
        <div
          role="status"
          className="mb-4 flex flex-wrap items-center gap-3 rounded-lg border border-primary/40 bg-primary/5 p-3 text-[13px]"
        >
          <span className="min-w-0 flex-1">
            Adding a scanner is waiting while you set up the gateway (below).
            When it shows <strong>Online</strong>, come back.
          </span>
          <Button
            size="sm"
            onClick={() => {
              setPaused(false)
              requestAnimationFrame(() =>
                document
                  .getElementById("scan-add-wizard")
                  ?.scrollIntoView({ behavior: "smooth", block: "start" })
              )
            }}
          >
            <ArrowLeft /> Resume adding a scanner
          </Button>
        </div>
      )}
      {canManage && adding && (
        <div id="scan-add-wizard" className={paused ? "hidden" : "scroll-mt-4"}>
          <AddScannerWizard
            onClose={() => {
              setAdding(false)
              setPaused(false)
              void refresh()
            }}
            onOpenFolders={onOpenFolders}
            onSetUpGateway={() => {
              setPaused(true)
              requestAnimationFrame(() =>
                document
                  .getElementById("scan-gateways")
                  ?.scrollIntoView({ behavior: "smooth", block: "start" })
              )
            }}
          />
        </div>
      )}
      {canManage && editing && (
        <ScannerForm
          key={editing.scannerId}
          scanner={editing}
          gateways={gateways.data ?? []}
          onDone={() => {
            setEditing(null)
            void refresh()
          }}
          onCancel={() => setEditing(null)}
        />
      )}
      {scanners.isPending ? (
        <LoadingState message="Loading scanners…" />
      ) : scanners.isError ? (
        <LoadFailed
          error={scanners.error}
          fallback="Could not load the scanners."
        />
      ) : scanners.data.length === 0 ? (
        <p className="text-[13px] text-muted-foreground">
          No scanner yet. Add one by its IP address, or start a gateway so it
          can report them.
        </p>
      ) : (
        <ul className="divide-y divide-border">
          {scanners.data.map((s) => (
            <li
              key={s.scannerId}
              className="flex flex-wrap items-center gap-3 py-3"
            >
              <div className="min-w-0 flex-1">
                <p className="text-[13.5px] font-medium">{s.label}</p>
                <p className="text-[12px] text-muted-foreground">
                  {s.adapterType.toUpperCase()}
                  {s.address ? ` · ${s.address}` : ""} ·{" "}
                  {s.direct
                    ? "scanned directly by the server"
                    : `via ${s.gatewayLabel ?? "a gateway"}`}
                  {s.siteLabel ? ` · ${s.siteLabel}` : ""} · last seen{" "}
                  {when(s.lastSeenAt)}
                  {s.capabilities.duplex ? " · duplex" : ""}
                </p>
                <Standing scanner={s} />
              </div>
              <Badge variant={s.online ? "default" : "outline"}>
                {s.online ? "Online" : "Offline"}
              </Badge>
              {canManage && (
                <>
                  <Tip text={getTooltip("scanners.testConnection")}>
                    <Button
                      variant="outline"
                      size="xs"
                      disabled={
                        check.isPending ||
                        s.lastCheck?.state === "pending" ||
                        s.lastCheck?.state === "running"
                      }
                      onClick={() =>
                        check.mutate({ id: s.scannerId, kind: "connection" })
                      }
                    >
                      Test connection
                    </Button>
                  </Tip>
                  <Tip text={getTooltip("scanners.testScan")}>
                    <Button
                      variant="outline"
                      size="xs"
                      disabled={
                        check.isPending ||
                        s.lastCheck?.state === "pending" ||
                        s.lastCheck?.state === "running"
                      }
                      onClick={() =>
                        check.mutate({ id: s.scannerId, kind: "test_scan" })
                      }
                    >
                      Test scan
                    </Button>
                  </Tip>
                  <Tip text={getTooltip("scanners.edit")}>
                    <Button
                      variant="ghost"
                      size="xs"
                      aria-label={`Edit ${s.label}`}
                      onClick={() => {
                        setAdding(false)
                        setEditing(s)
                      }}
                    >
                      <Pencil /> Edit
                    </Button>
                  </Tip>
                  <Tip text={getTooltip("scanners.remove")}>
                    <Button
                      variant="destructive"
                      size="xs"
                      aria-label={`Remove ${s.label}`}
                      onClick={() => setRemoving(s)}
                    >
                      <Trash2 /> Remove
                    </Button>
                  </Tip>
                  <Tip
                    text={getTooltip(
                      s.enabled ? "scanners.switchOff" : "scanners.switchOn"
                    )}
                  >
                    <Switch
                      checked={s.enabled}
                      aria-label={`Enable ${s.label}`}
                      onCheckedChange={(enabled) =>
                        toggle.mutate({ id: s.scannerId, enabled })
                      }
                    />
                  </Tip>
                </>
              )}
            </li>
          ))}
        </ul>
      )}
      <ConfirmActionDialog
        open={removing !== null}
        onOpenChange={(o) => !o && setRemoving(null)}
        title={`Remove ${removing?.label ?? "scanner"}?`}
        description="It disappears from the Scan button. A scanner that has already been used to scan cannot be removed - switch it off instead. A gateway that is still set up with this scanner will report it again."
        confirmLabel="Remove scanner"
        pendingLabel="Removing…"
        onConfirm={async () => {
          try {
            if (removing) await remove.mutateAsync(removing)
            return null
          } catch (e) {
            return friendlyMessage(e, "Could not remove the scanner.")
          }
        }}
      />
    </Panel>
  )
}

/** The result of the latest check, in plain words: verified and test-scanned are different things. */
function Standing({ scanner }: { scanner: ScannerDto }) {
  const st = standingOf(scanner)
  const at =
    scanner.lastCheck?.completedAt ?? scanner.lastCheck?.createdAt ?? null
  if (st.kind === "none") return null
  if (st.kind === "running")
    return (
      <p className="flex items-center gap-1 text-[12px] text-muted-foreground">
        <Loader2 className="size-3 animate-spin" /> Checking…
      </p>
    )
  if (st.kind === "verified")
    return (
      <p className="text-[12px] text-primary">
        Connection verified {when(at)} - run a test scan to confirm it scans.
      </p>
    )
  if (st.kind === "scanned")
    return (
      <p className="text-[12px] text-primary">
        Test scan succeeded {when(at)}.
      </p>
    )
  return (
    <p className="text-[12px] text-destructive">
      {st.test ? "Test scan failed: " : ""}
      {st.problem.title} - {st.problem.advice}
      {st.detail ? ` (${st.detail})` : ""}
    </p>
  )
}

/** Add a scanner, or - given one - change its name and address. */
function ScannerForm({
  scanner,
  gateways,
  onDone,
  onCancel,
}: {
  scanner: ScannerDto | null
  gateways: GatewayDto[]
  onDone: () => void
  onCancel: () => void
}) {
  const [label, setLabel] = useState(scanner?.label ?? "")
  const [ip, setIp] = useState(scanner?.address ?? "")
  // The only gateway is used without asking; with several, one has to be chosen.
  const [gatewayId, setGatewayId] = useState(scanner?.gatewayId ?? "")
  const effectiveGateway =
    gatewayId || (gateways.length === 1 ? gateways[0].gatewayId : "")
  const needsGateway = !scanner && gateways.length > 1
  const save = useMutation({
    mutationFn: () => {
      const input: ScannerInput = {
        label: label.trim(),
        ipAddress: ip.trim(),
        adapterType: "escl",
        // a new scanner names its gateway; an existing one only when it is being moved to another
        ...(effectiveGateway &&
        (!scanner || effectiveGateway !== scanner.gatewayId)
          ? { gatewayId: effectiveGateway }
          : {}),
      }
      return scanner
        ? updateScanner(scanner.scannerId, input)
        : addScanner(input)
    },
    onSuccess: () => {
      toast.success(scanner ? "Scanner updated." : "Scanner added.")
      onDone()
    },
    onError: (e) =>
      toast.error(
        friendlyMessage(
          e,
          scanner
            ? "Could not update the scanner."
            : "Could not add the scanner."
        )
      ),
  })
  const valid =
    label.trim() !== "" &&
    ip.trim() !== "" &&
    (!needsGateway || effectiveGateway !== "")
  return (
    <form
      className="mb-4 grid gap-3 rounded-lg border border-border p-3 sm:grid-cols-2"
      onSubmit={(e) => {
        e.preventDefault()
        if (valid) save.mutate()
      }}
    >
      <div>
        <Label htmlFor="sc-label">Name</Label>
        <Input
          id="sc-label"
          value={label}
          maxLength={120}
          onChange={(e) => setLabel(e.target.value)}
          placeholder="Front desk scanner"
        />
      </div>
      <div>
        <Label htmlFor="sc-ip">IP address</Label>
        <Input
          id="sc-ip"
          value={ip}
          maxLength={45}
          inputMode="decimal"
          onChange={(e) => setIp(e.target.value)}
          placeholder="192.168.1.50"
        />
      </div>
      <p className="text-[11.5px] text-muted-foreground sm:col-span-2">
        By IP address works for network scanners and MFPs that support eSCL
        (AirScan) - most models from the last ten years. A USB scanner is set up
        on the gateway computer and shows up here by itself. Any other scanner
        can use scan-to-folder, and its files arrive in the Scan inbox.
      </p>
      {(!scanner || gateways.length > 1) && (
        <div>
          <Label htmlFor="sc-gateway">Gateway</Label>
          {gateways.length === 1 ? (
            <p className="pt-2 text-[13px]">{gateways[0].label}</p>
          ) : (
            <select
              id="sc-gateway"
              className={SELECT_CLASS}
              value={gatewayId}
              onChange={(e) => setGatewayId(e.target.value)}
            >
              <option value="">Choose a gateway…</option>
              {gateways.map((g) => (
                <option key={g.gatewayId} value={g.gatewayId}>
                  {g.label}
                  {g.online ? "" : " (offline)"}
                </option>
              ))}
            </select>
          )}
          {scanner && effectiveGateway !== scanner.gatewayId && (
            <p className="mt-1 text-[11.5px] text-muted-foreground">
              Moves this scanner to the chosen gateway and keeps its name,
              settings and history. It shows as offline until that gateway
              reports in. Not possible while a scan is waiting or running on it.
            </p>
          )}
        </div>
      )}
      <div className="flex items-center gap-2 sm:col-span-2">
        <Tip text={getTooltip("scanners.save")}>
          <Button type="submit" size="sm" disabled={!valid || save.isPending}>
            {save.isPending ? <Loader2 className="animate-spin" /> : null}
            {scanner ? "Save changes" : "Add scanner"}
          </Button>
        </Tip>
        <Tip text={getTooltip("scanners.cancel")}>
          <Button type="button" variant="ghost" size="sm" onClick={onCancel}>
            Cancel
          </Button>
        </Tip>
      </div>
    </form>
  )
}
