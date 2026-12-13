"use client"

import { useEffect, useRef, useState } from "react"
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import {
  ArrowLeft,
  CheckCircle2,
  FolderInput,
  Loader2,
  Network,
  Plug,
  ScanLine,
  Server,
  TriangleAlert,
  Upload,
} from "lucide-react"
import { toast } from "sonner"

import { SELECT_CLASS } from "@/components/scanning/select-class"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { friendlyMessage } from "@/lib/api-error"
import { useIsTenantAdmin } from "@/lib/auth/use-is-tenant-admin"
import {
  addScanner,
  fetchBuiltInGateway,
  fetchDirectInfo,
  fetchLatestCheck,
  fetchScannerGateways,
  requestScannerCheck,
  setBuiltInGateway,
  type CheckKind,
  type GatewayDto,
  type ScannerDto,
} from "@/lib/scanning/api"
import { problemFor, standingOf } from "@/lib/scanning/problems"

const KEY = ["scan-admin"] as const

type Way = "network" | "usb" | "folder" | "vendor"

/**
 * "Add scanner": asks how the scanner connects, then walks the administrator through only the steps that apply -
 * direct from the server, through an office gateway (paired with a code), a USB/legacy scanner on a gateway PC, the
 * scanner panel's scan-to-folder, or a vendor app's export folder. Everything ends in a check, so "it is saved" is never
 * mistaken for "it works".
 */
export function AddScannerWizard({
  onClose,
  onOpenFolders,
  onSetUpGateway,
}: {
  onClose: () => void
  onOpenFolders: () => void
  /** Goes to Gateways (download, connect) and keeps this wizard, and what was typed in it, waiting. */
  onSetUpGateway: () => void
}) {
  const [way, setWay] = useState<Way | null>(null)
  return (
    <div className="mb-4 rounded-lg border border-primary/40 bg-primary/5 p-4">
      <div className="mb-3 flex items-center gap-2">
        {way && (
          <Button variant="ghost" size="xs" onClick={() => setWay(null)}>
            <ArrowLeft /> Back
          </Button>
        )}
        <p className="flex-1 font-heading text-[15px] font-semibold">
          Add a scanner
        </p>
        <Button variant="ghost" size="xs" onClick={onClose}>
          Close
        </Button>
      </div>
      {!way && <Choose onPick={setWay} />}
      {way === "network" && (
        <NetworkWay onDone={onClose} onSetUpGateway={onSetUpGateway} />
      )}
      {way === "usb" && <UsbWay />}
      {(way === "folder" || way === "vendor") && (
        <FolderWay
          vendor={way === "vendor"}
          onSetUp={() => {
            onOpenFolders()
            onClose()
          }}
        />
      )}
    </div>
  )
}

function Choose({ onPick }: { onPick: (w: Way) => void }) {
  const options: {
    way: Way
    icon: React.ReactNode
    title: string
    text: string
  }[] = [
    {
      way: "network",
      icon: <Network className="size-5" />,
      title: "A network scanner or office copier",
      text: "It has an IP address and supports AirScan/eSCL. Staff start the scan from DMS.",
    },
    {
      way: "usb",
      icon: <Plug className="size-5" />,
      title: "A USB or older scanner",
      text: "Plugged into an office PC. Staff still start the scan from DMS.",
    },
    {
      way: "folder",
      icon: <FolderInput className="size-5" />,
      title: "The scanner's own Scan button",
      text: "The scanner saves a PDF to a shared folder and DMS files it automatically.",
    },
    {
      way: "vendor",
      icon: <Upload className="size-5" />,
      title: "The scanner maker's app",
      text: "Scan with the vendor's program and DMS picks the PDF up from its export folder.",
    },
  ]
  return (
    <div>
      <p className="mb-3 text-[13px] text-muted-foreground">
        How does this scanner connect? Pick the closest match - you can add
        others later.
      </p>
      <div className="grid gap-3 sm:grid-cols-2">
        {options.map((o) => (
          <button
            key={o.way}
            type="button"
            onClick={() => onPick(o.way)}
            className="flex items-start gap-3 rounded-lg border border-border bg-card p-3 text-left hover:border-primary"
          >
            <span className="mt-0.5 text-primary">{o.icon}</span>
            <span>
              <span className="block text-[13.5px] font-medium">{o.title}</span>
              <span className="block text-[12.5px] text-muted-foreground">
                {o.text}
              </span>
            </span>
          </button>
        ))}
      </div>
    </div>
  )
}

// --- network scanner ------------------------------------------------------------------------------

function NetworkWay({
  onDone,
  onSetUpGateway,
}: {
  onDone: () => void
  onSetUpGateway: () => void
}) {
  const qc = useQueryClient()
  const { isTenantAdmin } = useIsTenantAdmin()
  const direct = useQuery({
    queryKey: [...KEY, "direct"],
    queryFn: fetchDirectInfo,
  })
  const builtIn = useQuery({
    queryKey: [...KEY, "builtin"],
    queryFn: fetchBuiltInGateway,
    enabled: isTenantAdmin,
  })
  const gateways = useQuery({
    queryKey: [...KEY, "scanner-gateways"],
    queryFn: fetchScannerGateways,
    refetchInterval: 5000,
  })
  const [route, setRoute] = useState<"direct" | "gateway" | null>(null)
  const [added, setAdded] = useState<ScannerDto | null>(null)

  if (added) {
    return (
      <Verify
        scanner={added}
        onFinish={() => {
          void qc.invalidateQueries({ queryKey: KEY })
          onDone()
        }}
      />
    )
  }
  const available = direct.data?.available ?? false
  return (
    <div className="flex flex-col gap-3">
      <p className="text-[13px] text-muted-foreground">
        Where does the DMS server run compared with this scanner?
      </p>
      <div className="grid gap-3 sm:grid-cols-2">
        <button
          type="button"
          disabled={!available}
          onClick={() => setRoute("direct")}
          className={`flex items-start gap-3 rounded-lg border p-3 text-left ${
            route === "direct"
              ? "border-primary bg-card"
              : "border-border bg-card"
          } disabled:cursor-not-allowed disabled:opacity-60`}
        >
          <Server className="mt-0.5 size-5 text-primary" />
          <span>
            <span className="block text-[13.5px] font-medium">
              The DMS server can reach it
            </span>
            <span className="block text-[12.5px] text-muted-foreground">
              {available
                ? "Nothing to install. The server talks to the scanner directly."
                : direct.data?.deploymentApproved === false
                  ? "Not available: this installation has no network approved for direct scanning."
                  : "Not available: your platform administrator has not approved your office network for direct scanning."}
            </span>
          </span>
        </button>
        <button
          type="button"
          onClick={() => setRoute("gateway")}
          className={`flex items-start gap-3 rounded-lg border p-3 text-left ${
            route === "gateway"
              ? "border-primary bg-card"
              : "border-border bg-card"
          }`}
        >
          <Network className="mt-0.5 size-5 text-primary" />
          <span>
            <span className="block text-[13.5px] font-medium">
              It is on a private office network
            </span>
            <span className="block text-[12.5px] text-muted-foreground">
              One small program (the gateway) on an always-on office PC connects
              out to DMS. Staff PCs need nothing.
            </span>
          </span>
        </button>
      </div>

      {route === "direct" && direct.data && (
        <DirectSetup
          ranges={direct.data.ranges}
          builtIn={builtIn.data}
          canEnable={isTenantAdmin}
          onAdded={setAdded}
        />
      )}
      {route === "gateway" && (
        <GatewaySetup
          gateways={(gateways.data ?? []).filter((g) => !g.builtin)}
          canSetUp={isTenantAdmin}
          onSetUp={onSetUpGateway}
          onAdded={setAdded}
        />
      )}
    </div>
  )
}

function ScannerFields({
  gatewayId,
  hint,
  onAdded,
}: {
  gatewayId: string
  hint?: string
  onAdded: (s: ScannerDto) => void
}) {
  const [label, setLabel] = useState("")
  const [ip, setIp] = useState("")
  const add = useMutation({
    mutationFn: () =>
      addScanner({
        label: label.trim(),
        ipAddress: ip.trim(),
        adapterType: "escl",
        gatewayId,
      }),
    onSuccess: onAdded,
    onError: (e) => {
      const msg = friendlyMessage(e, "Could not add the scanner.")
      toast.error(msg)
    },
  })
  return (
    <form
      className="grid gap-3 rounded-lg border border-border bg-card p-3 sm:grid-cols-2"
      onSubmit={(e) => {
        e.preventDefault()
        if (label.trim() && ip.trim() && gatewayId) add.mutate()
      }}
    >
      <div>
        <Label htmlFor="wz-label">Name</Label>
        <Input
          id="wz-label"
          value={label}
          maxLength={120}
          onChange={(e) => setLabel(e.target.value)}
          placeholder="Front desk scanner"
        />
      </div>
      <div>
        <Label htmlFor="wz-ip">IP address</Label>
        <Input
          id="wz-ip"
          value={ip}
          maxLength={45}
          inputMode="decimal"
          onChange={(e) => setIp(e.target.value)}
          placeholder="192.168.1.50"
        />
      </div>
      <p className="text-[12px] text-muted-foreground sm:col-span-2">
        {hint ??
          "Find the address on the scanner's own screen (Network or Settings menu), or on a printed network report. Give it a fixed address so it does not change."}
      </p>
      <div className="sm:col-span-2">
        <Button
          type="submit"
          disabled={!label.trim() || !ip.trim() || !gatewayId || add.isPending}
        >
          {add.isPending ? <Loader2 className="animate-spin" /> : <ScanLine />}{" "}
          Add and check connection
        </Button>
      </div>
    </form>
  )
}

function DirectSetup({
  ranges,
  builtIn,
  canEnable,
  onAdded,
}: {
  ranges: { cidr: string; siteLabel: string | null }[]
  builtIn: { gatewayId: string | null; enabled: boolean } | undefined
  canEnable: boolean
  onAdded: (s: ScannerDto) => void
}) {
  const qc = useQueryClient()
  const enable = useMutation({
    mutationFn: () => setBuiltInGateway(true),
    onSuccess: () => void qc.invalidateQueries({ queryKey: KEY }),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not turn on direct scanning.")),
  })
  const on = builtIn?.enabled && builtIn.gatewayId
  return (
    <div className="flex flex-col gap-3">
      <p className="text-[12.5px] text-muted-foreground">
        Approved networks for your organisation:{" "}
        {ranges
          .map((r) => `${r.cidr}${r.siteLabel ? ` (${r.siteLabel})` : ""}`)
          .join(", ")}
        . The scanner must be inside one of them.
      </p>
      {!on ? (
        canEnable ? (
          <div>
            <Button disabled={enable.isPending} onClick={() => enable.mutate()}>
              {enable.isPending && <Loader2 className="animate-spin" />} Turn on
              scanning from this server
            </Button>
          </div>
        ) : (
          <p className="text-[13px]">
            Ask a tenant administrator to turn on &ldquo;Scan from this
            server&rdquo;, then come back.
          </p>
        )
      ) : (
        <ScannerFields
          gatewayId={builtIn?.gatewayId ?? ""}
          hint={`Must be inside an approved network (${ranges.map((r) => r.cidr).join(", ")}).`}
          onAdded={onAdded}
        />
      )}
    </div>
  )
}

/**
 * The private-office route: pick one of this organisation's existing gateways - an already connected one is reused, never
 * paired again. Downloading and connecting a gateway happens in one place only, Administration > Scanners > Gateways.
 */
function GatewaySetup({
  gateways,
  canSetUp,
  onSetUp,
  onAdded,
}: {
  gateways: GatewayDto[]
  canSetUp: boolean
  onSetUp: () => void
  onAdded: (s: ScannerDto) => void
}) {
  const [chosen, setChosen] = useState("")
  const gatewayId =
    chosen || (gateways.length === 1 ? gateways[0].gatewayId : "")
  if (gateways.length === 0) {
    return (
      <div className="rounded-lg border border-border bg-card p-3">
        <p className="text-[13.5px] font-medium">
          No office gateway is connected yet
        </p>
        <p className="mt-1 mb-3 text-[12.5px] text-muted-foreground">
          A scanner on a private office network is reached through a gateway: a
          small program on an always-on PC in that office. Set one up first -
          you can come straight back here.
        </p>
        {canSetUp ? (
          <Button onClick={onSetUp}>
            <Server /> Set up gateway
          </Button>
        ) : (
          <p className="text-[12.5px]">
            Ask a tenant administrator to set up a gateway (Administration &gt;
            Scanners &gt; Gateways).
          </p>
        )}
      </div>
    )
  }
  return (
    <div className="flex flex-col gap-3">
      <div className="rounded-lg border border-border bg-card p-3">
        <Label htmlFor="wz-gw">Office gateway</Label>
        <select
          id="wz-gw"
          className={SELECT_CLASS}
          value={gatewayId}
          onChange={(e) => setChosen(e.target.value)}
        >
          <option value="">Choose a gateway…</option>
          {gateways.map((g) => (
            <option key={g.gatewayId} value={g.gatewayId}>
              {g.label}
              {g.siteLabel ? ` - ${g.siteLabel}` : ""} (
              {g.online ? "online" : "offline"})
            </option>
          ))}
        </select>
        <p className="mt-1 text-[12px] text-muted-foreground">
          Scanners on the same office network can all use this gateway - no need
          to pair again.
        </p>
        {gatewayId &&
          !gateways.find((g) => g.gatewayId === gatewayId)?.online && (
            <p className="mt-1 text-[12.5px] text-destructive">
              This gateway is offline right now. You can still add the scanner;
              checks will work once the gateway is back.
            </p>
          )}
        {canSetUp && (
          <Button className="mt-2" variant="ghost" size="xs" onClick={onSetUp}>
            Another office? Set up a gateway
          </Button>
        )}
      </div>
      {gatewayId && <ScannerFields gatewayId={gatewayId} onAdded={onAdded} />}
    </div>
  )
}

// --- verifying what was added ---------------------------------------------------------------------

/** Runs the connection check, then offers a test scan. "Verified" and "test scan succeeded" are shown as different things. */
function Verify({
  scanner,
  onFinish,
}: {
  scanner: ScannerDto
  onFinish: () => void
}) {
  const [kind, setKind] = useState<CheckKind>("connection")
  const started = useRef(false)
  const ask = useMutation({
    mutationFn: (k: CheckKind) => requestScannerCheck(scanner.scannerId, k),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not start the check.")),
  })
  useEffect(() => {
    if (!started.current) {
      started.current = true
      ask.mutate("connection")
    }
  }, [ask])
  const latest = useQuery({
    queryKey: [...KEY, "check", scanner.scannerId, ask.data?.checkId],
    queryFn: () => fetchLatestCheck(scanner.scannerId),
    enabled: ask.isSuccess,
    refetchInterval: (q) => {
      const s = q.state.data?.state
      return s === "pending" || s === "running" || !s ? 1500 : false
    },
  })
  const c = latest.data
  const running =
    ask.isPending || !c || c.state === "pending" || c.state === "running"
  const standing = standingOf({ lastCheck: c ?? null })
  return (
    <div className="flex flex-col gap-3 rounded-lg border border-border bg-card p-3">
      <p className="text-[13.5px] font-medium">{scanner.label} was added</p>
      {running ? (
        <p className="flex items-center gap-2 text-[13px] text-muted-foreground">
          <Loader2 className="size-4 animate-spin" />
          {kind === "test_scan"
            ? "Scanning a test page (not saved)…"
            : "Checking the connection…"}
        </p>
      ) : standing.kind === "verified" ? (
        <p className="flex items-center gap-2 text-[13px]">
          <CheckCircle2 className="size-4 text-primary" /> Connection verified -
          DMS can reach and talk to the scanner. That does not yet prove it
          scans: run a test scan to be sure.
        </p>
      ) : standing.kind === "scanned" ? (
        <p className="flex items-center gap-2 text-[13px]">
          <CheckCircle2 className="size-4 text-primary" /> Test scan succeeded -
          a page was scanned (and not saved). The scanner is ready to use.
        </p>
      ) : standing.kind === "problem" ? (
        <div className="rounded-btn border border-destructive/40 bg-destructive/5 p-3">
          <p className="flex items-center gap-2 text-[13px] font-medium">
            <TriangleAlert className="size-4 text-destructive" />
            {standing.test ? "Test scan failed: " : ""}
            {standing.problem.title}
          </p>
          <p className="mt-1 text-[12.5px]">{standing.problem.advice}</p>
          {standing.detail && (
            <p className="mt-1 text-[12px] text-muted-foreground">
              {standing.detail}
            </p>
          )}
        </div>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <Button
          variant="outline"
          size="sm"
          disabled={running}
          onClick={() => {
            setKind("connection")
            ask.mutate("connection")
          }}
        >
          Check again
        </Button>
        <Button
          variant="outline"
          size="sm"
          disabled={running || standing.kind === "none"}
          onClick={() => {
            setKind("test_scan")
            ask.mutate("test_scan")
          }}
        >
          Run a test scan
        </Button>
        <Button size="sm" onClick={onFinish}>
          Done
        </Button>
      </div>
      {standing.kind === "problem" && !standing.test && (
        <p className="text-[12px] text-muted-foreground">
          You can leave it as it is: the scanner stays in the list as{" "}
          {problemFor(c?.errorCode ?? null).title.toLowerCase()} until a check
          passes. Fix the address with Edit, or remove it.
        </p>
      )}
    </div>
  )
}

// --- USB / legacy ---------------------------------------------------------------------------------

function UsbWay() {
  return (
    <div className="flex flex-col gap-3 text-[13px]">
      <Badge variant="outline" className="w-fit">
        Needs an office gateway on the PC the scanner is plugged into
      </Badge>
      <ol className="list-decimal space-y-2 pl-5">
        <li>
          Connect that PC as an office gateway (Administration → Scanners →{" "}
          <em>Gateways</em>: download it, then Connect an office), and install
          the scanner&apos;s own driver on it.
        </li>
        <li>
          A USB scanner is driven through a helper program on that PC (SANE,
          NAPS2 or a vendor tool). Set it up in the gateway&apos;s settings file
          with a <code>usb.&lt;id&gt;.*</code> block - see the scanner guide (
          <code>docs/DMS-Scanner-Integration-Guide.md</code>).
        </li>
        <li>
          After the gateway restarts, the scanner appears in the Scanners list
          by itself. Use <strong>Test connection</strong> on it: if the helper
          or driver is missing, DMS says so and what to install.
        </li>
        <li>
          Then staff pick it in the normal Scan dialog from any PC. If a scanner
          has no usable driver, use its Scan button with <em>scan-to-folder</em>
          , or upload the PDF in DMS.
        </li>
      </ol>
    </div>
  )
}

// --- folders --------------------------------------------------------------------------------------

function FolderWay({
  vendor,
  onSetUp,
}: {
  vendor: boolean
  onSetUp: () => void
}) {
  return (
    <div className="flex flex-col gap-3 text-[13px]">
      <ol className="list-decimal space-y-2 pl-5">
        <li>
          Pick a folder on the office gateway PC for the PDFs (for example{" "}
          <code>C:\Scans\Finance</code>), and make sure the gateway can read it.
          A gateway must be connected first - see{" "}
          <em>Administration → Scanners → Gateways</em> if you have not.
        </li>
        {vendor ? (
          <li>
            In the scanner maker&apos;s app, set its export (or &ldquo;save
            to&rdquo;) folder to that folder and the format to PDF.{" "}
            <strong>If the app cannot export to a folder</strong>, staff can
            save the PDF and use <em>Upload PDF</em> in the DMS folder instead.
          </li>
        ) : (
          <li>
            On the scanner&apos;s panel, set a <em>Scan to network folder</em>{" "}
            (SMB) preset that saves PDFs into that folder.
          </li>
        )}
        <li>
          In DMS, register the folder as an intake source: choose the gateway,
          give it a label, the DMS folder the documents should land in and the
          document type. The gateway adds <code>watch.1.label</code>/
          <code>watch.1.dir</code> with exactly that label to its settings and
          waits until each file is complete before sending it.
        </li>
        <li>
          Each source shows its last upload result, so you can see at once if
          files are arriving.
        </li>
      </ol>
      <div>
        <Button onClick={onSetUp}>Register the folder now</Button>
      </div>
    </div>
  )
}
