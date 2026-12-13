import { describe, expect, it } from "vitest"

import { exportOutcomeMessage, type ExportJobDto } from "./api"

const job = (over: Partial<ExportJobDto>): ExportJobDto => ({
  exportJobId: "j",
  status: "completed",
  downloadAvailable: true,
  documentCount: 1,
  fileSizeBytes: 10,
  failureReason: null,
  ...over,
})

describe("exportOutcomeMessage", () => {
  it("says nothing when everything chosen was included", () => {
    expect(
      exportOutcomeMessage(
        job({ requestedCount: 2, unavailableCount: 0, documentCount: 2 })
      )
    ).toBeUndefined()
  })

  it("does not mislead when some of the selection was left out, and does not say why", () => {
    const m = exportOutcomeMessage(
      job({ requestedCount: 3, unavailableCount: 2, documentCount: 1 })
    )!
    expect(m).toContain("1 of 3 selected items included")
    expect(m).toContain("2 were not available to you")
    expect(m).not.toMatch(
      /exist|other (tenant|organisation)|forbidden|denied|hidden/i
    )
  })

  it("is singular for one", () => {
    expect(
      exportOutcomeMessage(
        job({ requestedCount: 2, unavailableCount: 1, documentCount: 1 })
      )
    ).toContain("1 was not available to you and was left out")
  })

  it("keeps the worker's own note (files that could not be included)", () => {
    expect(
      exportOutcomeMessage(
        job({
          failureReason:
            "1 file(s) could not be included - see the Note column.",
        })
      )
    ).toContain("could not be included")
  })

  it("folder exports have no selection to compare with", () => {
    expect(
      exportOutcomeMessage(job({ requestedCount: null, unavailableCount: 0 }))
    ).toBeUndefined()
  })

  it("works against a server that does not send the new fields (older backend)", () => {
    expect(exportOutcomeMessage(job({}))).toBeUndefined()
    expect(exportOutcomeMessage(job({ failureReason: "note" }))).toBe("note")
  })
})
