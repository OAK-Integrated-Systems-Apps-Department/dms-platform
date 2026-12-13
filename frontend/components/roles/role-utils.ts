import { normalizeRoleName } from "./role-name"

/**
 * Role names are stored underscore-separated with no spaces — Keycloak
 * realm role names are space-sensitive throughout the rest of the app
 * (JwtAuthConverter's `"ROLE_" + name.toUpperCase()` mapping, `hasRole(...)`
 * checks), so keeping the canonical name space-free avoids that whole
 * class of mismatch. The Add/Edit Role form never shows this underscored
 * form to the user, though — see `toBackendRoleName` below for the
 * corresponding space→underscore conversion applied on submit. This
 * function is purely a *display* transform for read-only surfaces
 * (tables, headings, badges, dropdown option labels) — never apply it to
 * a value before submitting a form or otherwise sending a name to the
 * backend, and never use its output to compare against a stored role name
 * (matching/lookups should always use the raw, underscored value).
 */
export function formatRoleNameForDisplay(name: string): string {
  return name.replace(/_/g, " ")
}

/**
 * The name sent to the backend: the canonical form (upper case, single spaces - see `normalizeRoleName`). The backend
 * applies the same rule, so what the person saw and what is stored are equal. Saving a role always sends the
 * canonical form, even for a legacy name that was not retyped (Assitant_Manager -> ASSITANT MANAGER).
 */
export function toBackendRoleName(name: string): string {
  return normalizeRoleName(name)
}
