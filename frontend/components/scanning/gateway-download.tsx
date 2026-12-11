"use client"

import { useState } from "react"
import { useMutation, useQuery } from "@tanstack/react-query"
import { Check, Copy, Download, Loader2, PackageX } from "lucide-react"
import { toast } from "sonner"

import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { LoadFailed } from "@/components/ui/load-failed"
import { LoadingState } from "@/components/ui/loading-state"
import { friendlyMessage } from "@/lib/api-error"
import {
  downloadGatewayFile,
  fetchGatewayDownloads,
  type GatewayPackageDto,
} from "@/lib/scanning/api"
import {
  detectLinuxFormat,
  detectOs,
  formatSize,
  isNativeInstaller,
  instructionsFor,
  OS_LABEL,
  packageTitle,
  recommended,
} from "@/lib/scanning/gateway-downloads"

export const GATEWAY_DOWNLOADS_KEY = [
  "scan-admin",
  "gateway-downloads",
] as const

/**
 * "Download the gateway": the packages this DMS offers (version, system, size, checksum) and what to do with each. The
 * files come from the DMS itself through the signed-in session, never from GitHub or a shared link. When the DMS has
 * nothing to offer it says so and shows no button - there is no link that could be broken.
 */
export function GatewayDownload() {
  const downloads = useQuery({
    queryKey: GATEWAY_DOWNLOADS_KEY,
    queryFn: fetchGatewayDownloads,
  })
  const [chosen, setChosen] = useState<string | null>(null)
  const [copied, setCopied] = useState<string | null>(null)
  const get = useMutation({
    mutationFn: (id: string) => downloadGatewayFile(id),
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not download the gateway.")),
  })

  if (downloads.isPending)
    return <LoadingState message="Checking for the gateway…" />
  if (downloads.isError)
    return (
      <LoadFailed
        error={downloads.error}
        onRetry={() => void downloads.refetch()}
        fallback="Could not load the gateway downloads."
      />
    )
  const d = downloads.data
  // only native installers are ever shown, whatever the server lists
  const packages = d.packages.filter(isNativeInstaller)
  if (!d.available || packages.length === 0) {
    return (
      <div className="rounded-lg border border-border bg-card p-3 text-[13px]">
        <p className="flex items-center gap-2 font-medium">
          <PackageX className="size-4 text-muted-foreground" /> No gateway
          download is available on this DMS yet
        </p>
        <p className="mt-1 text-muted-foreground">
          The gateway installers are published to this server by whoever runs
          DMS. Ask them to publish the latest gateway release. Until then you
          can scan directly from the server if your organisation has that set
          up.
        </p>
      </div>
    )
  }

  const os =
    typeof navigator === "undefined" ? null : detectOs(navigator.userAgent)
  const suggested = recommended(
    packages,
    os,
    typeof navigator === "undefined"
      ? null
      : detectLinuxFormat(navigator.userAgent)
  )
  const selected =
    packages.find((p) => p.id === (chosen ?? suggested?.id)) ?? null

  const copy = (p: GatewayPackageDto) => {
    void navigator.clipboard.writeText(p.sha256)
    setCopied(p.id)
    setTimeout(() => setCopied(null), 2000)
  }

  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-2">
        <p className="text-[13.5px] font-medium">
          Gateway {d.version ? `version ${d.version}` : ""}
        </p>
        <Badge variant="outline">Includes Java - nothing else to install</Badge>
      </div>
      <ul className="divide-y divide-border rounded-lg border border-border bg-card">
        {packages.map((p) => (
          <li key={p.id} className="flex flex-wrap items-center gap-3 p-3">
            <div className="min-w-0 flex-1">
              <p className="text-[13.5px] font-medium">
                {packageTitle(p)}
                {suggested?.id === p.id && (
                  <Badge className="ml-2" variant="default">
                    Recommended for this computer
                  </Badge>
                )}
              </p>
              <p className="text-[12px] text-muted-foreground">
                {OS_LABEL[p.os] ?? p.os} · {formatSize(p.sizeBytes)}
              </p>
              <details className="text-[11.5px] text-muted-foreground">
                <summary className="cursor-pointer">SHA-256 checksum</summary>
                <p className="mt-1 flex items-center gap-1 font-mono break-all">
                  {p.sha256}
                  <Button
                    variant="ghost"
                    size="xs"
                    aria-label="Copy checksum"
                    onClick={() => copy(p)}
                  >
                    {copied === p.id ? <Check /> : <Copy />}
                  </Button>
                </p>
                <p className="mt-1">
                  Check it after downloading:{" "}
                  <code>Get-FileHash &lt;file&gt;</code> (Windows) or{" "}
                  <code>shasum -a 256 &lt;file&gt;</code> (macOS/Linux).
                </p>
              </details>
            </div>
            <Button
              size="sm"
              variant={suggested?.id === p.id ? "default" : "outline"}
              disabled={get.isPending}
              onClick={() => {
                setChosen(p.id)
                get.mutate(p.id)
              }}
            >
              {get.isPending && get.variables === p.id ? (
                <Loader2 className="animate-spin" />
              ) : (
                <Download />
              )}
              Download
            </Button>
            <Button variant="ghost" size="xs" onClick={() => setChosen(p.id)}>
              How to install
            </Button>
          </li>
        ))}
      </ul>
      {selected && (
        <div className="rounded-lg border border-border bg-card p-3">
          <p className="mb-2 text-[13px] font-medium">
            Installing: {packageTitle(selected)}
          </p>
          <ol className="list-decimal space-y-1 pl-5 text-[12.5px] text-muted-foreground">
            {instructionsFor(selected).map((step) => (
              <li key={step}>{step}</li>
            ))}
          </ol>
        </div>
      )}
      {!selected && (
        <p className="text-[12px] text-muted-foreground">
          Choose <strong>How to install</strong> on a package for step-by-step
          instructions.
        </p>
      )}
    </div>
  )
}
