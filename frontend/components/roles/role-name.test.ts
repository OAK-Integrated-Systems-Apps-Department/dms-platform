import { describe, expect, it } from "vitest"

import { normalizeRoleName } from "./role-name"
import { toBackendRoleName } from "./role-utils"
import { roleFormSchema } from "./schema"

const form = (name: string) =>
  roleFormSchema.safeParse({
    name,
    description: "",
    status: "Active",
    permissions: [],
  })

describe("normalizeRoleName", () => {
  it.each([
    ["assistant_manager", "ASSISTANT MANAGER"],
    ["Assistant   Manager", "ASSISTANT MANAGER"],
    ["senior___manager", "SENIOR MANAGER"],
    ["document_reviewer", "DOCUMENT REVIEWER"],
    ["  _ a _ _ b\t c _ ", "A B C"],
  ])("%s -> %s", (raw, expected) => {
    expect(normalizeRoleName(raw)).toBe(expected)
  })

  it("is idempotent", () => {
    expect(normalizeRoleName(normalizeRoleName("Doc_Reviewer"))).toBe(
      "DOC REVIEWER"
    )
  })
})

describe("role form schema", () => {
  it("normalizes the name on submit", () => {
    const r = form("document_reviewer")
    expect(r.success && r.data.name).toBe("DOCUMENT REVIEWER")
  })

  it("validates length after normalization", () => {
    expect(form(" _ a _ ").success).toBe(false)
    expect(form("x".repeat(61)).success).toBe(false)
  })
})

describe("toBackendRoleName", () => {
  it("always sends the canonical name", () => {
    expect(toBackendRoleName("Senior___Manager")).toBe("SENIOR MANAGER")
  })

  it("normalizes an unedited legacy name on an explicit save", () => {
    // The edit form shows the stored name with underscores as spaces; saving it submits the canonical form.
    expect(toBackendRoleName("Assitant Manager")).toBe("ASSITANT MANAGER")
    expect(toBackendRoleName("Assitant_Manager")).toBe("ASSITANT MANAGER")
  })
})
