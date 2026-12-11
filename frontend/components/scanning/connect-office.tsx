"use client"

import { useEffect, useRef, useState } from "react"
import { useMutation, useQueryClient } from "@tanstack/react-query"
import { Copy, KeyRound, Loader2 } from "lucide-react"
import { toast } from "sonner"

import { Tip } from "@/components/scanning/tip"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { API_BASE_URL } from "@/lib/api-config"
import { friendlyMessage } from "@/lib/api-error"
import {
  createPairingCode,
  type GatewayDto,
  type PairingDto,
} from "@/lib/scanning/api"
import { getTooltip } from "@/lib/tooltips"

const KEY = ["scan-admin"] as const

/**
 * "Connect an office": a short one-time code to type into the gateway app on the office PC. The page watches for the new
 * gateway and confirms when it connects - no key is copied by anyone.
 */
export function ConnectOffice({
  gateways,
  onDone,
}: {
  gateways: GatewayDto[]
  onDone: () => void
}) {
  const [label, setLabel] = useState("")
  const [pairing, setPairing] = useState<PairingDto | null>(null)
  const [now, setNow] = useState(() => Date.now())
  const seen = useRef<Set<string>>(new Set())
  const qc = useQueryClient()
  const create = useMutation({
    mutationFn: () => createPairingCode(label.trim() || undefined),
    onSuccess: (p) => {
      seen.current = new Set(gateways.map((g) => g.gatewayId))
      setPairing(p)
    },
    onError: (e) =>
      toast.error(friendlyMessage(e, "Could not create a pairing code.")),
  })
  const secondsLeft = pairing
    ? Math.max(
        0,
        Math.round((new Date(pairing.expiresAt).getTime() - now) / 1000)
      )
    : 0

  useEffect(() => {
    if (!pairing) return
    const t = setInterval(() => {
      setNow(Date.now())
      void qc.invalidateQueries({ queryKey: [...KEY, "gateways"] })
    }, 3000)
    return () => clearInterval(t)
  }, [pairing, qc])

  useEffect(() => {
    if (!pairing) return
    const fresh = gateways.find((g) => !seen.current.has(g.gatewayId))
    if (fresh) {
      toast.success(`“${fresh.label}” is connected.`)
      setPairing(null)
      setLabel("")
      onDone()
    }
  }, [gateways, pairing, onDone])

  const url =
    API_BASE_URL ||
    (typeof window === "undefined" ? "" : window.location.origin)
  if (!pairing || secondsLeft === 0) {
    return (
      <div className="mb-4 flex flex-wrap items-end gap-3 rounded-lg border border-border p-4">
        <div className="min-w-[200px] flex-1">
          <p className="text-[13.5px] font-medium">Connect an office</p>
          <p className="mb-2 text-[12.5px] text-muted-foreground">
            {pairing
              ? "That code expired. Create a new one."
              : "Get a short code, type it into the DMS gateway app on the office PC, and it connects by itself."}
          </p>
          <Label htmlFor="co-label">Name (optional)</Label>
          <Input
            id="co-label"
            value={label}
            maxLength={120}
            onChange={(e) => setLabel(e.target.value)}
            placeholder="Branch office"
          />
        </div>
        <Tip text={getTooltip("scanners.connectOffice")}>
          <Button disabled={create.isPending} onClick={() => create.mutate()}>
            {create.isPending ? (
              <Loader2 className="animate-spin" />
            ) : (
              <KeyRound />
            )}{" "}
            Connect an office
          </Button>
        </Tip>
      </div>
    )
  }
  const mm = String(Math.floor(secondsLeft / 60))
  const ss = String(secondsLeft % 60).padStart(2, "0")
  return (
    <div
      role="status"
      className="mb-4 flex flex-col gap-3 rounded-lg border border-primary/40 bg-primary/5 p-4"
    >
      <p className="text-[13px] text-muted-foreground">
        On the office PC, open the DMS gateway app and enter this address and
        code. This page will confirm when it connects.
      </p>
      <div className="flex flex-wrap items-center gap-4">
        <code className="rounded-btn bg-background px-4 py-2 text-[26px] font-semibold tracking-[0.2em]">
          {pairing.code}
        </code>
        <div className="text-[12.5px] text-muted-foreground">
          <p>
            DMS address: <code>{url}</code>
          </p>
          <p>
            Expires at{" "}
            {new Date(pairing.expiresAt).toLocaleTimeString(undefined, {
              hour: "2-digit",
              minute: "2-digit",
            })}{" "}
            ({mm}:{ss} left) · works once
          </p>
        </div>
        <Button
          variant="outline"
          onClick={() => {
            void navigator.clipboard.writeText(pairing.code)
            toast.success("Code copied.")
          }}
        >
          <Copy /> Copy code
        </Button>
        <Button variant="ghost" onClick={() => setPairing(null)}>
          Cancel
        </Button>
      </div>
    </div>
  )
}
