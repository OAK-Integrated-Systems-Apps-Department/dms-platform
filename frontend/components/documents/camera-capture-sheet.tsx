"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import {
  Camera,
  FileImage,
  Flashlight,
  RotateCcw,
  ScanText,
  Upload,
} from "lucide-react"

import { Button } from "@/components/ui/button"
import {
  Sheet,
  SheetContent,
  SheetDescription,
  SheetHeader,
  SheetTitle,
} from "@/components/ui/sheet"
import {
  CAPTURE_MAX_SIDE,
  captureFileName,
  cameraErrorMessage,
  enhanceDocument,
  fitWithin,
  laplacianVariance,
  sharpnessLevel,
  type CaptureMode,
  type Sharpness,
} from "@/lib/documents/camera-capture"
import { cn } from "@/lib/utils"

/** The camera controls a browser may or may not offer (MediaStreamTrack capabilities); each is shown only if present. */
interface RangeCap {
  min: number
  max: number
  step: number
}
interface TrackControls {
  focusModes: string[]
  focusDistance: RangeCap | null
  zoom: RangeCap | null
  torch: boolean
}
type FancyCaps = MediaTrackCapabilities & {
  focusMode?: string[]
  focusDistance?: RangeCap
  zoom?: RangeCap
  torch?: boolean
}

function controlsOf(track: MediaStreamTrack): TrackControls {
  const caps: FancyCaps =
    typeof track.getCapabilities === "function" ? track.getCapabilities() : {}
  return {
    focusModes: caps.focusMode ?? [],
    focusDistance: caps.focusDistance ?? null,
    zoom: caps.zoom && caps.zoom.max > caps.zoom.min ? caps.zoom : null,
    torch: caps.torch === true,
  }
}

const SHARP_TEXT: Record<
  Sharpness,
  { text: string; cls: string; bar: string }
> = {
  blurry: {
    text: "Blurry - hold steady or adjust the focus",
    cls: "text-destructive",
    bar: "w-1/4 bg-destructive",
  },
  ok: {
    text: "Readable - a little closer or steadier would be sharper",
    cls: "text-amber-600",
    bar: "w-2/3 bg-amber-500",
  },
  sharp: {
    text: "Sharp - ready to take",
    cls: "text-emerald-600",
    bar: "w-full bg-emerald-600",
  },
}

/**
 * Take a photo of a paper document with the device camera and upload it. After the shot the person chooses how it is
 * filed: "Scanned document" (the page is flattened to an even white background so it reads like a scan) or "Original
 * photo" (exactly as the camera took it). The result is handed back as an ordinary image file; the normal upload sheet
 * does the rest, so every upload rule (duplicate check, type, folder access, virus scan) applies unchanged.
 *
 * While the camera is live the sheet shows a large preview, a sharpness meter (so the person can tell the page is in
 * focus before pressing the button) and, where the browser exposes them, auto / manual focus, zoom and torch controls.
 *
 * Browsers only give a page the live camera on https or localhost. On plain http (a LAN install) the page falls back to
 * the phone's own camera app through a file input, which works everywhere and reaches the same review step.
 */
export function CameraCaptureSheet({
  onClose,
  onCapture,
}: {
  onClose: () => void
  onCapture: (file: File) => void
}) {
  const liveCamera =
    typeof window !== "undefined" &&
    window.isSecureContext &&
    typeof navigator !== "undefined" &&
    !!navigator.mediaDevices?.getUserMedia

  const videoRef = useRef<HTMLVideoElement>(null)
  const previewRef = useRef<HTMLCanvasElement>(null)
  const shotRef = useRef<HTMLCanvasElement | null>(null)
  const pickRef = useRef<HTMLInputElement>(null)
  const trackRef = useRef<MediaStreamTrack | null>(null)
  const [phase, setPhase] = useState<"camera" | "review">("camera")
  const [mode, setMode] = useState<CaptureMode>("scan")
  const [ready, setReady] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [controls, setControls] = useState<TrackControls | null>(null)
  const [autoFocus, setAutoFocus] = useState(true)
  const [focusValue, setFocusValue] = useState<number | null>(null)
  const [zoomValue, setZoomValue] = useState<number | null>(null)
  const [torchOn, setTorchOn] = useState(false)
  const [sharp, setSharp] = useState<Sharpness | null>(null)
  const [reviewSharp, setReviewSharp] = useState<Sharpness | null>(null)

  const applyAdvanced = useCallback((constraint: Record<string, unknown>) => {
    const track = trackRef.current
    if (!track) return
    // a control the device refuses is simply ignored; the picture keeps working
    track
      .applyConstraints({
        advanced: [constraint],
      } as unknown as MediaTrackConstraints)
      .catch(() => undefined)
  }, [])

  // the live camera only runs while the sheet is on the camera step, and is always released afterwards
  useEffect(() => {
    if (!liveCamera || phase !== "camera") return
    let stream: MediaStream | null = null
    let cancelled = false
    navigator.mediaDevices
      .getUserMedia({
        video: {
          facingMode: { ideal: "environment" },
          width: { ideal: 3840 },
          height: { ideal: 2160 },
        },
        audio: false,
      })
      .then((s) => {
        if (cancelled) {
          s.getTracks().forEach((t) => t.stop())
          return
        }
        stream = s
        const track = s.getVideoTracks()[0]
        trackRef.current = track
        const c = controlsOf(track)
        setControls(c)
        setAutoFocus(true)
        setTorchOn(false)
        setFocusValue(c.focusDistance ? c.focusDistance.min : null)
        setZoomValue(c.zoom ? c.zoom.min : null)
        if (c.focusModes.includes("continuous")) {
          applyAdvanced({ focusMode: "continuous" })
        }
        const video = videoRef.current
        if (video) {
          video.srcObject = s
          void video.play().then(() => setReady(true))
        }
      })
      .catch((e: unknown) => {
        if (!cancelled) setError(cameraErrorMessage(e))
      })
    return () => {
      cancelled = true
      trackRef.current = null
      stream?.getTracks().forEach((t) => t.stop())
    }
  }, [liveCamera, phase, applyAdvanced])

  // sharpness meter: a small grey copy of the live picture, a couple of times a second
  useEffect(() => {
    if (!liveCamera || phase !== "camera" || !ready) return
    const probe = document.createElement("canvas")
    const timer = window.setInterval(() => {
      const video = videoRef.current
      if (!video || video.videoWidth === 0) return
      const w = 480
      const h = Math.max(
        1,
        Math.round((video.videoHeight / video.videoWidth) * w)
      )
      probe.width = w
      probe.height = h
      const ctx = probe.getContext("2d", { willReadFrequently: true })
      if (!ctx) return
      ctx.drawImage(video, 0, 0, w, h)
      setSharp(
        sharpnessLevel(
          laplacianVariance(ctx.getImageData(0, 0, w, h).data, w, h)
        )
      )
    }, 500)
    return () => window.clearInterval(timer)
  }, [liveCamera, phase, ready])

  // draws what will be uploaded: the photo as taken, or the flattened page
  useEffect(() => {
    if (phase !== "review") return
    const shot = shotRef.current
    const target = previewRef.current
    if (!shot || !target) return
    target.width = shot.width
    target.height = shot.height
    const ctx = target.getContext("2d")
    if (!ctx) return
    if (mode === "original") {
      ctx.drawImage(shot, 0, 0)
    } else {
      ctx.putImageData(enhanceDocument(shot), 0, 0)
    }
  }, [phase, mode])

  function showShot(canvas: HTMLCanvasElement) {
    shotRef.current = canvas
    // a blurry photo is flagged on the review step, where Retake is one click away
    const w = 480
    const h = Math.max(1, Math.round((canvas.height / canvas.width) * w))
    const probe = document.createElement("canvas")
    probe.width = w
    probe.height = h
    const ctx = probe.getContext("2d", { willReadFrequently: true })
    if (ctx) {
      ctx.drawImage(canvas, 0, 0, w, h)
      setReviewSharp(
        sharpnessLevel(
          laplacianVariance(ctx.getImageData(0, 0, w, h).data, w, h)
        )
      )
    }
    setPhase("review")
  }

  const takeShot = useCallback(() => {
    const video = videoRef.current
    if (!video || video.videoWidth === 0) return
    const { width, height } = fitWithin(
      video.videoWidth,
      video.videoHeight,
      CAPTURE_MAX_SIDE
    )
    const canvas = document.createElement("canvas")
    canvas.width = width
    canvas.height = height
    canvas.getContext("2d")?.drawImage(video, 0, 0, width, height)
    showShot(canvas)
  }, [])

  async function loadPicked(file: File) {
    setError(null)
    try {
      const bitmap = await createImageBitmap(file) // keeps the phone's rotation
      const { width, height } = fitWithin(
        bitmap.width,
        bitmap.height,
        CAPTURE_MAX_SIDE
      )
      const canvas = document.createElement("canvas")
      canvas.width = width
      canvas.height = height
      canvas.getContext("2d")?.drawImage(bitmap, 0, 0, width, height)
      bitmap.close()
      showShot(canvas)
    } catch {
      setError("That photo could not be read. Try taking it again.")
    }
  }

  function useIt() {
    const target = previewRef.current
    if (!target) return
    setBusy(true)
    target.toBlob(
      (blob) => {
        setBusy(false)
        if (!blob) {
          setError("The photo could not be prepared. Try again.")
          return
        }
        onCapture(
          new File([blob], captureFileName(new Date(), mode), {
            type: "image/jpeg",
          })
        )
      },
      "image/jpeg",
      0.92
    )
  }

  const hasManualFocus =
    !!controls?.focusDistance && controls.focusModes.includes("manual")
  const hasAutoFocus = !!controls && controls.focusModes.includes("continuous")

  return (
    <Sheet open onOpenChange={(open) => !open && onClose()}>
      <SheetContent side="right" className="w-full gap-0 sm:max-w-[820px]">
        <SheetHeader className="border-b border-border">
          <SheetTitle>Take a photo of a document</SheetTitle>
          <SheetDescription>
            Fill the frame with the page, wait for &quot;Sharp&quot;, then take
            the photo. You choose how it is saved next, and then the normal
            upload asks for the folder and details.
          </SheetDescription>
        </SheetHeader>

        <div className="flex flex-col gap-4 overflow-y-auto px-4 py-4">
          {error && (
            <p
              role="alert"
              className="rounded-md border border-destructive/40 bg-destructive/5 px-3 py-2 text-[13px] text-destructive"
            >
              {error}
            </p>
          )}

          {phase === "camera" && liveCamera && (
            <>
              <div className="overflow-hidden rounded-lg border border-border bg-black">
                <video
                  ref={videoRef}
                  playsInline
                  muted
                  className="h-[58vh] w-full object-contain"
                />
              </div>

              {ready && sharp && (
                <div aria-live="polite" className="flex flex-col gap-1">
                  <div className="h-1.5 w-full overflow-hidden rounded-full bg-muted">
                    <div
                      className={cn(
                        "h-full rounded-full transition-all",
                        SHARP_TEXT[sharp].bar
                      )}
                    />
                  </div>
                  <p
                    className={cn(
                      "text-[12.5px] font-medium",
                      SHARP_TEXT[sharp].cls
                    )}
                  >
                    {SHARP_TEXT[sharp].text}
                  </p>
                </div>
              )}

              {controls &&
                (hasAutoFocus ||
                  hasManualFocus ||
                  controls.zoom ||
                  controls.torch) && (
                  <div className="flex flex-col gap-3 rounded-lg border border-border bg-card p-3">
                    {(hasAutoFocus || hasManualFocus) && (
                      <div className="flex flex-col gap-2">
                        <div className="flex flex-wrap items-center gap-2">
                          <span className="text-[13px] font-medium">Focus</span>
                          {hasAutoFocus && (
                            <Button
                              type="button"
                              size="xs"
                              variant={autoFocus ? "default" : "outline"}
                              aria-pressed={autoFocus}
                              onClick={() => {
                                setAutoFocus(true)
                                applyAdvanced({ focusMode: "continuous" })
                              }}
                            >
                              Auto
                            </Button>
                          )}
                          {hasManualFocus && (
                            <Button
                              type="button"
                              size="xs"
                              variant={!autoFocus ? "default" : "outline"}
                              aria-pressed={!autoFocus}
                              onClick={() => {
                                setAutoFocus(false)
                                applyAdvanced({
                                  focusMode: "manual",
                                  ...(focusValue !== null
                                    ? { focusDistance: focusValue }
                                    : {}),
                                })
                              }}
                            >
                              Manual
                            </Button>
                          )}
                        </div>
                        {hasManualFocus &&
                          !autoFocus &&
                          controls.focusDistance &&
                          focusValue !== null && (
                            <label className="flex items-center gap-3 text-[12px] text-muted-foreground">
                              Near
                              <input
                                type="range"
                                className="flex-1"
                                aria-label="Manual focus distance"
                                min={controls.focusDistance.min}
                                max={controls.focusDistance.max}
                                step={controls.focusDistance.step || 0.01}
                                value={focusValue}
                                onChange={(e) => {
                                  const v = Number(e.target.value)
                                  setFocusValue(v)
                                  applyAdvanced({
                                    focusMode: "manual",
                                    focusDistance: v,
                                  })
                                }}
                              />
                              Far
                            </label>
                          )}
                      </div>
                    )}

                    {controls.zoom && zoomValue !== null && (
                      <label className="flex items-center gap-3 text-[13px]">
                        <span className="font-medium">Zoom</span>
                        <input
                          type="range"
                          className="flex-1"
                          aria-label="Zoom"
                          min={controls.zoom.min}
                          max={controls.zoom.max}
                          step={controls.zoom.step || 0.1}
                          value={zoomValue}
                          onChange={(e) => {
                            const v = Number(e.target.value)
                            setZoomValue(v)
                            applyAdvanced({ zoom: v })
                          }}
                        />
                        <span className="w-10 text-right text-[12px] text-muted-foreground">
                          {zoomValue.toFixed(1)}x
                        </span>
                      </label>
                    )}

                    {controls.torch && (
                      <div>
                        <Button
                          type="button"
                          size="xs"
                          variant={torchOn ? "default" : "outline"}
                          aria-pressed={torchOn}
                          onClick={() => {
                            const next = !torchOn
                            setTorchOn(next)
                            applyAdvanced({ torch: next })
                          }}
                        >
                          <Flashlight /> Light {torchOn ? "on" : "off"}
                        </Button>
                      </div>
                    )}
                  </div>
                )}

              <Button size="lg" disabled={!ready} onClick={takeShot}>
                <Camera /> Take photo
              </Button>
              <p className="text-[12px] text-muted-foreground">
                Your browser asks once for permission to use the camera. The
                camera is only on while this window is open.
                {controls &&
                  !hasAutoFocus &&
                  !hasManualFocus &&
                  " This camera does not let the page change its focus; move the page a little closer or further until it says Sharp."}
              </p>
            </>
          )}

          {phase === "camera" && !liveCamera && (
            <>
              <p className="text-[13px] text-muted-foreground">
                This page cannot open the live camera (browsers only allow that
                on https). Use your device&apos;s camera app instead: on a phone
                this opens the camera; on a computer it lets you choose a photo.
              </p>
              <Button size="lg" onClick={() => pickRef.current?.click()}>
                <Camera /> Take or choose a photo
              </Button>
            </>
          )}

          <input
            ref={pickRef}
            type="file"
            accept="image/*"
            capture="environment"
            hidden
            onChange={(e) => {
              const file = e.target.files?.[0]
              e.target.value = ""
              if (file) void loadPicked(file)
            }}
          />

          {phase === "review" && (
            <>
              {reviewSharp === "blurry" && (
                <p
                  role="alert"
                  className="rounded-md border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-[13px] text-amber-700"
                >
                  This photo looks blurry, so the text may be hard to read.
                  Retake it holding the camera steady, or adjust the focus.
                </p>
              )}
              <fieldset className="flex flex-col gap-2">
                <legend className="mb-1 text-[13px] font-medium">
                  Save it as
                </legend>
                <div className="grid grid-cols-2 gap-2">
                  <Button
                    type="button"
                    variant={mode === "scan" ? "default" : "outline"}
                    aria-pressed={mode === "scan"}
                    onClick={() => setMode("scan")}
                  >
                    <ScanText /> Scanned document
                  </Button>
                  <Button
                    type="button"
                    variant={mode === "original" ? "default" : "outline"}
                    aria-pressed={mode === "original"}
                    onClick={() => setMode("original")}
                  >
                    <FileImage /> Original photo
                  </Button>
                </div>
                <p className="text-[12px] text-muted-foreground">
                  {mode === "scan"
                    ? "Evens out the lighting and whitens the paper so the page reads like a scan."
                    : "Keeps the photo exactly as the camera took it."}
                </p>
              </fieldset>
              <div className="overflow-hidden rounded-lg border border-border bg-muted/30">
                <canvas
                  ref={previewRef}
                  className="h-auto max-h-[58vh] w-full object-contain"
                />
              </div>
              <div className="flex gap-2">
                <Button
                  variant="outline"
                  onClick={() => {
                    shotRef.current = null
                    setReady(false)
                    setError(null)
                    setSharp(null)
                    setReviewSharp(null)
                    setPhase("camera")
                  }}
                >
                  <RotateCcw /> Retake
                </Button>
                <Button className="flex-1" disabled={busy} onClick={useIt}>
                  <Upload /> Continue to upload
                </Button>
              </div>
            </>
          )}
        </div>
      </SheetContent>
    </Sheet>
  )
}
