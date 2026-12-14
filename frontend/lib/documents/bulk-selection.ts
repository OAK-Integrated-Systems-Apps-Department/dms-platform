/**
 * What a bulk action (Move, Delete, ...) may do with a mixed selection.
 *
 * Two rules decide it for every selected item: the person's permission for the operation AND their access to that
 * particular document or folder. The browser used to apply only the permission for a selection of documents, so a
 * button showed for documents they could not touch (and the server refused). Everything is decided here, in one place,
 * so the button, the confirmation and the action itself cannot disagree.
 *
 * - nothing eligible -> the action is not offered at all;
 * - everything eligible -> it runs as before;
 * - some eligible -> the person is told, in the confirmation, how many will be skipped, and only the eligible ones are
 *   touched. A partial destructive action is never silent.
 *
 * The server still validates every item on its own; this only keeps the page honest about what will happen.
 */
export interface BulkPlan<T> {
  /** The items the action will touch. */
  eligible: T[]
  /** The items it will leave alone. */
  skipped: T[]
}

export type BulkVerb = "delete" | "move"

/** Splits a selection by an eligibility rule that is evaluated NOW (so a changed permission or access is respected). */
export function planBulk<T>(
  selected: readonly T[],
  isEligible: (item: T) => boolean
): BulkPlan<T> {
  const eligible: T[] = []
  const skipped: T[] = []
  for (const item of selected)
    (isEligible(item) ? eligible : skipped).push(item)
  return { eligible, skipped }
}

/** Whether the action is offered at all: only when it can do something. */
export function offersBulkAction(
  documents: BulkPlan<unknown>,
  folders: BulkPlan<unknown> = { eligible: [], skipped: [] }
): boolean {
  return documents.eligible.length + folders.eligible.length > 0
}

/** True when something is selected that the action will leave alone. */
export function hasSkipped(
  documents: BulkPlan<unknown>,
  folders: BulkPlan<unknown> = { eligible: [], skipped: [] }
): boolean {
  return documents.skipped.length + folders.skipped.length > 0
}

function plural(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`
}

function describe(documents: number, folders: number): string {
  const parts: string[] = []
  if (documents > 0) parts.push(plural(documents, "document", "documents"))
  if (folders > 0) parts.push(plural(folders, "folder", "folders"))
  return parts.join(" and ")
}

/**
 * The sentence shown in the confirmation when only part of the selection is eligible, or null when all of it is.
 * Example: "10 documents selected. You have permission to delete 3 documents. The remaining 7 documents will be skipped."
 */
export function skippedNotice(
  verb: BulkVerb,
  documents: BulkPlan<unknown>,
  folders: BulkPlan<unknown> = { eligible: [], skipped: [] }
): string | null {
  if (!hasSkipped(documents, folders)) return null
  const selectedDocs = documents.eligible.length + documents.skipped.length
  const selectedFolders = folders.eligible.length + folders.skipped.length
  const mixed = selectedDocs > 0 && selectedFolders > 0
  const total = selectedDocs + selectedFolders
  const selected = mixed
    ? `${plural(total, "item", "items")} selected (${describe(selectedDocs, selectedFolders)}).`
    : `${describe(selectedDocs, selectedFolders)} selected.`
  const can = describe(documents.eligible.length, folders.eligible.length)
  const skipped = documents.skipped.length + folders.skipped.length
  const remaining = mixed
    ? plural(skipped, "item", "items")
    : describe(documents.skipped.length, folders.skipped.length)
  return `${selected} You have permission to ${verb} ${can}. The remaining ${remaining} will be skipped.`
}

/** The result sentence after the action ran: what was done, what was skipped, what failed. Counts are never rounded off. */
export function bulkResult(
  verb: "deleted" | "moved",
  done: number,
  skipped: number,
  failed: number,
  noun: "document" | "item" = "item"
): string {
  const parts = [
    `${verb === "deleted" ? "Deleted" : "Moved"} ${plural(done, noun, `${noun}s`)}.`,
  ]
  if (skipped > 0)
    parts.push(`${plural(skipped, noun, `${noun}s`)} skipped (no permission).`)
  if (failed > 0)
    parts.push(`${plural(failed, noun, `${noun}s`)} could not be ${verb}.`)
  return parts.join(" ")
}
