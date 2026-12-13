import { describe, expect, it } from "vitest"

import {
  bulkResult,
  hasSkipped,
  offersBulkAction,
  planBulk,
  skippedNotice,
} from "@/lib/documents/bulk-selection"

type Doc = { id: number; mine: boolean }
const docs = (n: number, mine: (i: number) => boolean): Doc[] =>
  Array.from({ length: n }, (_, i) => ({ id: i, mine: mine(i) }))
const eligible = (d: Doc) => d.mine

describe("planBulk / offersBulkAction", () => {
  it("no eligible resources: nothing to do, the action is not offered, no notice about skipping is needed to hide it", () => {
    const plan = planBulk(
      docs(4, () => false),
      eligible
    )
    expect(plan.eligible).toHaveLength(0)
    expect(plan.skipped).toHaveLength(4)
    expect(offersBulkAction(plan)).toBe(false)
  })

  it("all eligible: the action is offered and there is nothing to warn about", () => {
    const plan = planBulk(
      docs(5, () => true),
      eligible
    )
    expect(plan.skipped).toHaveLength(0)
    expect(offersBulkAction(plan)).toBe(true)
    expect(hasSkipped(plan)).toBe(false)
    expect(skippedNotice("delete", plan)).toBeNull()
  })

  it("mixed: only the eligible ones are touched, and the person is told how many are skipped", () => {
    const plan = planBulk(
      docs(10, (i) => i < 3),
      eligible
    )
    expect(plan.eligible.map((d) => d.id)).toEqual([0, 1, 2])
    expect(plan.skipped).toHaveLength(7)
    expect(offersBulkAction(plan)).toBe(true)
    expect(skippedNotice("delete", plan)).toBe(
      "10 documents selected. You have permission to delete 3 documents. The remaining 7 documents will be skipped."
    )
  })

  it("mixed documents and folders: counts both kinds, in one sentence", () => {
    const d = planBulk(
      docs(8, (i) => i < 3),
      eligible
    )
    const f = planBulk(
      docs(2, (i) => i === 0),
      eligible
    )
    expect(offersBulkAction(d, f)).toBe(true)
    expect(skippedNotice("move", d, f)).toBe(
      "10 items selected (8 documents and 2 folders). You have permission to move 3 documents and 1 folder. The remaining 6 items will be skipped."
    )
  })

  it("is offered for folders alone when no document qualifies, and hidden when neither qualifies", () => {
    const none = planBulk(
      docs(3, () => false),
      eligible
    )
    const someFolder = planBulk(
      docs(2, () => true),
      eligible
    )
    expect(offersBulkAction(none, someFolder)).toBe(true)
    expect(
      offersBulkAction(
        none,
        planBulk(
          docs(2, () => false),
          eligible
        )
      )
    ).toBe(false)
  })

  it("uses singular wording for one", () => {
    const plan = planBulk(
      docs(2, (i) => i === 0),
      eligible
    )
    expect(skippedNotice("delete", plan)).toBe(
      "2 documents selected. You have permission to delete 1 document. The remaining 1 document will be skipped."
    )
  })

  it("re-evaluates against the CURRENT rule, so a permission or access change after selecting is respected", () => {
    const selected = docs(4, () => true)
    let allowed = true
    const rule = (d: Doc) => allowed && d.mine
    expect(planBulk(selected, rule).eligible).toHaveLength(4)
    allowed = false // permission removed while the selection (or the dialog) was open
    const now = planBulk(selected, rule)
    expect(now.eligible).toHaveLength(0)
    expect(offersBulkAction(now)).toBe(false)
  })

  it("re-evaluates when resource-level access changes between the dialog opening and submitting", () => {
    const rows = docs(3, () => true)
    const access = new Map([
      [0, true],
      [1, true],
      [2, true],
    ])
    const rule = (d: Doc) => access.get(d.id) === true
    const atOpen = planBulk(rows, rule)
    expect(atOpen.eligible).toHaveLength(3)
    access.set(1, false) // someone revoked this person's access to document 1 before they confirmed
    const atSubmit = planBulk(atOpen.eligible, rule)
    expect(atSubmit.eligible.map((d) => d.id)).toEqual([0, 2])
    expect(atSubmit.skipped.map((d) => d.id)).toEqual([1])
  })
})

describe("bulkResult", () => {
  it("reports exactly what happened", () => {
    expect(bulkResult("deleted", 3, 7, 0, "document")).toBe(
      "Deleted 3 documents. 7 documents skipped (no permission)."
    )
    expect(bulkResult("deleted", 1, 0, 0, "document")).toBe(
      "Deleted 1 document."
    )
  })

  it("includes backend refusals (a 403 or 409 from the server) separately from skips", () => {
    expect(bulkResult("moved", 2, 1, 2)).toBe(
      "Moved 2 items. 1 item skipped (no permission). 2 items could not be moved."
    )
  })
})
