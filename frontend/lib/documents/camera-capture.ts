/**
 * Helpers for "take a photo of a document": sizing, the file name, camera error wording and the "scanned document" look.
 * The pixel maths is a plain function over arrays so it is tested without a browser.
 */

export type CaptureMode = "scan" | "original"

/** A phone photo is 12+ megapixels; the longest side is capped so the upload stays a sensible size. */
export const CAPTURE_MAX_SIDE = 2600

export function fitWithin(
  width: number,
  height: number,
  maxSide: number
): { width: number; height: number } {
  const longest = Math.max(width, height)
  if (longest <= maxSide) return { width, height }
  const scale = maxSide / longest
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  }
}

function two(n: number): string {
  return String(n).padStart(2, "0")
}

/** Camera-20261218-143005.jpg, or Camera-scan-20261218-143005.jpg for the scanned look. */
export function captureFileName(at: Date, mode: CaptureMode): string {
  const stamp =
    `${at.getFullYear()}${two(at.getMonth() + 1)}${two(at.getDate())}` +
    `-${two(at.getHours())}${two(at.getMinutes())}${two(at.getSeconds())}`
  return `Camera-${mode === "scan" ? "scan-" : ""}${stamp}.jpg`
}

/** What to tell the person when the browser refuses or cannot find a camera. */
export function cameraErrorMessage(e: unknown): string {
  const name = e instanceof DOMException ? e.name : ""
  switch (name) {
    case "NotAllowedError":
    case "SecurityError":
      return "Camera access was blocked. Allow the camera for this site in your browser's address bar (the camera icon or the padlock), then try again."
    case "NotFoundError":
    case "OverconstrainedError":
      return "No camera was found on this device."
    case "NotReadableError":
    case "AbortError":
      return "The camera is busy or not available. Close other apps that use it and try again."
    default:
      return "The camera could not be opened."
  }
}

/**
 * Evens out the lighting of a photographed page: each pixel is divided by the paper brightness around it (the
 * "background"), so shadows and uneven light go away and the paper becomes white, then a gentle curve darkens the ink.
 * `pixels` and `background` are RGBA of the same size; the result is written into `pixels`.
 */
export function flattenPixels(
  pixels: Uint8ClampedArray,
  background: Uint8ClampedArray
): void {
  const GAMMA = 1.5
  const WHITE_POINT = 0.92 // anything within 8% of the paper around it counts as paper and becomes white
  for (let i = 0; i < pixels.length; i += 4) {
    for (let c = 0; c < 3; c++) {
      const bg = Math.max(60, background[i + c])
      const ratio = Math.min(1, pixels[i + c] / bg / WHITE_POINT)
      pixels[i + c] = Math.round(255 * Math.pow(ratio, GAMMA))
    }
    pixels[i + 3] = 255
  }
}

/** The "scanned document" version of a photo, as image data ready to draw on a canvas. */
export function enhanceDocument(source: HTMLCanvasElement): ImageData {
  const { width, height } = source
  const ctx = source.getContext("2d")
  if (!ctx) throw new Error("no 2d context")
  const image = ctx.getImageData(0, 0, width, height)

  // paper brightness: the photo shrunk a lot and stretched back (smoothing makes it a blur of the page)
  const small = document.createElement("canvas")
  small.width = Math.max(1, Math.ceil(width / 24))
  small.height = Math.max(1, Math.ceil(height / 24))
  const sctx = small.getContext("2d")
  if (!sctx) throw new Error("no 2d context")
  sctx.imageSmoothingEnabled = true
  sctx.drawImage(source, 0, 0, small.width, small.height)
  const blurred = document.createElement("canvas")
  blurred.width = width
  blurred.height = height
  const bctx = blurred.getContext("2d")
  if (!bctx) throw new Error("no 2d context")
  bctx.imageSmoothingEnabled = true
  bctx.imageSmoothingQuality = "high"
  bctx.drawImage(small, 0, 0, width, height)
  const background = bctx.getImageData(0, 0, width, height)

  flattenPixels(image.data, background.data)
  return image
}

/**
 * How sharp a picture is: the variance of its Laplacian (the "edge energy") over a grey copy. Text on a page in focus has
 * many hard edges, so the number is high; a blurred page is flat, so it is low. `rgba` is canvas image data.
 */
export function laplacianVariance(
  rgba: Uint8ClampedArray,
  width: number,
  height: number
): number {
  if (width < 3 || height < 3) return 0
  const grey = new Float32Array(width * height)
  for (let i = 0, p = 0; i < grey.length; i++, p += 4) {
    grey[i] = 0.299 * rgba[p] + 0.587 * rgba[p + 1] + 0.114 * rgba[p + 2]
  }
  let sum = 0
  let sumSq = 0
  let n = 0
  for (let y = 1; y < height - 1; y++) {
    for (let x = 1; x < width - 1; x++) {
      const i = y * width + x
      const lap =
        4 * grey[i] -
        grey[i - 1] -
        grey[i + 1] -
        grey[i - width] -
        grey[i + width]
      sum += lap
      sumSq += lap * lap
      n++
    }
  }
  const mean = sum / n
  return sumSq / n - mean * mean
}

export type Sharpness = "blurry" | "ok" | "sharp"

/** Rule-of-thumb limits for a page photographed at about 480 px wide; they are a hint to the person, not a gate. */
export function sharpnessLevel(score: number): Sharpness {
  if (score < 40) return "blurry"
  if (score < 120) return "ok"
  return "sharp"
}
