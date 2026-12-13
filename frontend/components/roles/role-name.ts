/**
 * Canonical role name - the same rule the backend applies (RoleNames):
 * upper case, underscores read as spaces, whitespace collapsed, trimmed.
 */
export function normalizeRoleName(raw: string): string {
  return raw.replace(/_/g, " ").trim().replace(/\s+/g, " ").toUpperCase()
}
