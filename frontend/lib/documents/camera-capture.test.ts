import { describe, expect, it } from "vitest"

import {
  captureFileName,
  cameraErrorMessage,
  fitWithin,
  flattenPixels,
} from "./camera-capture"

describe("fitWithin", () => {
  it("leaves a small photo alone", () => {
    expect(fitWithin(1200, 800, 2600)).toEqual({ width: 1200, height: 800 })
  })
  it("scales a big photo so the longest side fits, keeping the shape", () => {
    expect(fitWithin(4000, 3000, 2000)).toEqual({ width: 2000, height: 1500 })
    expect(fitWithin(3000, 4000, 2000)).toEqual({ width: 1500, height: 2000 })
  })
})

describe("captureFileName", () => {
  const at = new Date(2026, 11, 18, 14, 30, 5)
  it("names the original photo", () => {
    expect(captureFileName(at, "original")).toBe("Camera-20261218-143005.jpg")
  })
  it("marks the scanned version", () => {
    expect(captureFileName(at, "scan")).toBe("Camera-scan-20261218-143005.jpg")
  })
})

describe("cameraErrorMessage", () => {
  it("explains a blocked camera and a missing one", () => {
    expect(
      cameraErrorMessage(new DOMException("x", "NotAllowedError"))
    ).toMatch(/blocked/)
    expect(cameraErrorMessage(new DOMException("x", "NotFoundError"))).toMatch(
      /No camera/
    )
    expect(cameraErrorMessage(new Error("x"))).toMatch(/could not be opened/)
  })
})

describe("flattenPixels", () => {
  it("makes shaded paper white and keeps ink dark", () => {
    // one shaded paper pixel (180 where the paper around it is 180) and one ink pixel (60 on the same paper)
    const pixels = new Uint8ClampedArray([180, 180, 180, 255, 60, 60, 60, 255])
    const background = new Uint8ClampedArray([
      180, 180, 180, 255, 180, 180, 180, 255,
    ])
    flattenPixels(pixels, background)
    expect(pixels[0]).toBeGreaterThan(240) // paper is now (nearly) white
    expect(pixels[4]).toBeLessThan(100) // ink stays dark
    expect(pixels[3]).toBe(255)
  })
  it("never produces a value above 255", () => {
    const pixels = new Uint8ClampedArray([250, 250, 250, 255])
    const background = new Uint8ClampedArray([100, 100, 100, 255])
    flattenPixels(pixels, background)
    expect(Math.max(pixels[0], pixels[1], pixels[2])).toBeLessThanOrEqual(255)
  })
})

import { laplacianVariance, sharpnessLevel } from "./camera-capture"

describe("laplacianVariance", () => {
  function image(
    w: number,
    h: number,
    value: (x: number, y: number) => number
  ) {
    const d = new Uint8ClampedArray(w * h * 4)
    for (let y = 0; y < h; y++)
      for (let x = 0; x < w; x++) {
        const v = value(x, y)
        const i = (y * w + x) * 4
        d[i] = d[i + 1] = d[i + 2] = v
        d[i + 3] = 255
      }
    return d
  }
  it("is zero for a flat picture and high for hard edges", () => {
    const flat = laplacianVariance(
      image(40, 40, () => 200),
      40,
      40
    )
    const edges = laplacianVariance(
      image(40, 40, (x) => (x % 2 === 0 ? 0 : 255)),
      40,
      40
    )
    expect(flat).toBe(0)
    expect(edges).toBeGreaterThan(1000)
  })
  it("scores a soft gradient far below a sharp pattern", () => {
    const soft = laplacianVariance(
      image(60, 60, (x) => x * 4),
      60,
      60
    )
    const sharp = laplacianVariance(
      image(60, 60, (x, y) => ((x + y) % 2) * 255),
      60,
      60
    )
    expect(soft).toBeLessThan(sharp / 100)
  })
  it("labels the scores", () => {
    expect(sharpnessLevel(5)).toBe("blurry")
    expect(sharpnessLevel(80)).toBe("ok")
    expect(sharpnessLevel(400)).toBe("sharp")
  })
})
