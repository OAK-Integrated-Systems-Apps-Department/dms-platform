"use client"

import { useEffect, useState, type FormEvent } from "react"
import { useSearchParams } from "next/navigation"
import { useMutation } from "@tanstack/react-query"
import { CheckCircle2, Eye, EyeOff, Lock, XCircle } from "lucide-react"
import { toast } from "sonner"

import {
  AuthHeading,
  AuthShell,
  authButtonClass,
  authFieldClass,
  authInputClass,
  authInputIconClass,
  authInputToggleClass,
} from "@/components/auth/auth-shell"
import { API_BASE_URL } from "@/lib/api-config"
import { APP_NAME, ROUTES } from "@/lib/app-config"

type TokenStatus = "checking" | "valid" | "invalid"

/** Mirrors `PasswordResetToken.TokenKind` on the backend. */
type TokenKind = "NEW_USER" | "PASSWORD_RESET"

interface ValidateTokenResult {
  valid: boolean
  kind: TokenKind | null
}

async function validateToken(token: string): Promise<ValidateTokenResult> {
  const response = await fetch(
    `${API_BASE_URL}/api/v1/auth/reset-password/validate?token=${encodeURIComponent(token)}`
  )
  if (!response.ok) return { valid: false, kind: null }
  const body = await response.json().catch(() => ({ valid: false, kind: null }))
  return { valid: Boolean(body.valid), kind: body.kind ?? null }
}

async function submitNewPassword(
  token: string,
  newPassword: string
): Promise<void> {
  const response = await fetch(`${API_BASE_URL}/api/v1/auth/reset-password`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ token, newPassword }),
  })
  if (!response.ok) {
    const body = await response.json().catch(() => ({}))
    throw new Error(body.message ?? "Something went wrong. Please try again.")
  }
}

/**
 * Public page (see PUBLIC_PATHS in proxy.ts) — lands here from the link in
 * either a password-reset email (`PasswordResetService.requestReset` /
 * `issueForAdminReset` — see the /reset-password page for step one of the
 * self-service flow) or a new-user invite email (`issueForNewUser`).
 * Entirely on our own domain and styled to match the rest of Ledger:
 * unlike the account-creation flow, this never redirects to Keycloak's
 * own hosted UPDATE_PASSWORD required-action page — dms-core verifies the
 * `token` query param itself (`GET /api/v1/auth/reset-password/validate`,
 * which also returns which of the two kinds below this token is) and, on
 * submit, redeems it (`POST /api/v1/auth/reset-password`), which sets the
 * real password in Keycloak via the Admin API without ever routing the
 * browser through it.
 * <p>
 * `tokenKind` only changes the heading/subtext/button copy on the
 * "valid, show the form" branch — the checking/invalid/success branches
 * render identically either way, since a plain "invalid or expired" or
 * "password updated" message reads fine regardless of which flow sent the
 * person here.
 */
export function UpdatePasswordPageContent() {
  const searchParams = useSearchParams()
  const token = searchParams.get("token") ?? ""

  const [tokenStatus, setTokenStatus] = useState<TokenStatus>(
    token ? "checking" : "invalid"
  )
  const [tokenKind, setTokenKind] = useState<TokenKind | null>(null)
  const [newPassword, setNewPassword] = useState("")
  const [confirmPassword, setConfirmPassword] = useState("")
  const [showPassword, setShowPassword] = useState(false)

  // Live, not just checked on submit - so the button below can stay
  // disabled until both actually pass, same as every other form.
  const passwordTooShort = newPassword.length > 0 && newPassword.length < 8
  const passwordsMismatch =
    confirmPassword.length > 0 && newPassword !== confirmPassword
  const canSubmit = newPassword.length >= 8 && newPassword === confirmPassword

  // A token that goes missing is invalid straight away - adjusted during
  // render rather than in the effect below, which only validates.
  const [prevToken, setPrevToken] = useState(token)
  if (token !== prevToken) {
    setPrevToken(token)
    if (!token) setTokenStatus("invalid")
  }

  useEffect(() => {
    if (!token) return
    let cancelled = false
    validateToken(token)
      .then((result) => {
        if (cancelled) return
        setTokenStatus(result.valid ? "valid" : "invalid")
        setTokenKind(result.kind)
      })
      .catch(() => {
        if (!cancelled) setTokenStatus("invalid")
      })
    return () => {
      cancelled = true
    }
  }, [token])

  const isNewUser = tokenKind === "NEW_USER"

  const mutation = useMutation({
    mutationFn: () => submitNewPassword(token, newPassword),
    onSuccess: () => {
      toast.success("Password updated.")
    },
    onError: (error) => {
      toast.error(
        error instanceof Error
          ? error.message
          : "Something went wrong. Please try again."
      )
    },
  })

  function handleSubmit(event: FormEvent) {
    event.preventDefault()
    // The submit button is disabled until canSubmit is true, but a
    // keyboard Enter in a text field can still fire this - guard the
    // mutation itself rather than relying solely on the disabled attribute.
    if (!canSubmit) return
    mutation.mutate()
  }

  return (
    <AuthShell>
      {tokenStatus === "checking" && (
        <p className="text-center text-[13.5px] leading-[1.5] text-muted-foreground lg:text-left">
          Checking your link…
        </p>
      )}

      {tokenStatus === "invalid" && (
        <>
          <div className="mb-3 flex justify-center lg:justify-start">
            <XCircle size={32} className="text-[var(--rust)]" />
          </div>
          <AuthHeading
            title="Link invalid or expired"
            subtitle="This password reset link is no longer valid. Request a new one to continue."
          />
          <a href="/reset-password" className={authButtonClass}>
            Request a new link
          </a>
        </>
      )}

      {tokenStatus === "valid" && mutation.isSuccess && (
        <>
          <div className="mb-3 flex justify-center">
            <CheckCircle2 size={32} className="text-primary" />
          </div>
          <AuthHeading
            title="Password updated"
            subtitle="Your password has been changed. You can now sign in with your new password."
          />
          <a href={ROUTES.LOGIN} className={authButtonClass}>
            Go to login
          </a>
        </>
      )}

      {tokenStatus === "valid" && !mutation.isSuccess && (
        <>
          <AuthHeading
            title={
              isNewUser ? `Welcome to ${APP_NAME}` : "Choose a new password"
            }
            subtitle={
              isNewUser
                ? "Set your password to get started. Must be at least 8 characters."
                : "Must be at least 8 characters."
            }
          />

          <form onSubmit={handleSubmit} className="space-y-3 sm:space-y-5">
            <div>
              <label
                htmlFor="newPassword"
                className="mb-1 block text-[12.5px] font-semibold text-foreground max-lg:sr-only sm:mb-2 sm:text-[13px]"
              >
                New password
              </label>
              <div className={authFieldClass}>
                <Lock size={16} className={authInputIconClass} />
                <input
                  id="newPassword"
                  type={showPassword ? "text" : "password"}
                  placeholder="New password"
                  autoComplete="new-password"
                  value={newPassword}
                  onChange={(e) => setNewPassword(e.target.value)}
                  className={`${authInputClass} pr-11`}
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((prev) => !prev)}
                  tabIndex={-1}
                  aria-label={showPassword ? "Hide password" : "Show password"}
                  aria-pressed={showPassword}
                  className={authInputToggleClass}
                >
                  <span className="text-[11px] font-bold tracking-[0.1em] uppercase max-lg:hidden">
                    {showPassword ? "Hide" : "Show"}
                  </span>
                  <span className="lg:hidden">
                    {showPassword ? <EyeOff size={18} /> : <Eye size={18} />}
                  </span>
                </button>
              </div>
              {passwordTooShort && (
                <p className="mt-1.5 text-[12px] text-[var(--rust)]">
                  Password must be at least 8 characters.
                </p>
              )}
            </div>

            <div>
              <label
                htmlFor="confirmPassword"
                className="mb-1 block text-[12.5px] font-semibold text-foreground max-lg:sr-only sm:mb-2 sm:text-[13px]"
              >
                Confirm new password
              </label>
              <div className={authFieldClass}>
                <Lock size={16} className={authInputIconClass} />
                <input
                  id="confirmPassword"
                  type={showPassword ? "text" : "password"}
                  placeholder="Confirm new password"
                  autoComplete="new-password"
                  value={confirmPassword}
                  onChange={(e) => setConfirmPassword(e.target.value)}
                  className={authInputClass}
                />
              </div>
              {passwordsMismatch && (
                <p className="mt-1.5 text-[12px] text-[var(--rust)]">
                  Passwords don&apos;t match.
                </p>
              )}
            </div>

            {mutation.isError && (
              <p className="text-[12.5px] text-[var(--rust)]">
                {(mutation.error as Error)?.message}
              </p>
            )}

            <button
              type="submit"
              disabled={mutation.isPending || !canSubmit}
              className={authButtonClass}
            >
              {isNewUser
                ? mutation.isPending
                  ? "Setting up…"
                  : "Set password"
                : mutation.isPending
                  ? "Updating…"
                  : "Update password"}
            </button>
          </form>
        </>
      )}

      {/* Not on the set-password form or the success screen - the form has its own submit and the success
          screen already has "Go to login". Kept for the checking / invalid-link states, where it is the way out. */}
      {tokenStatus !== "valid" && (
        <a
          href={ROUTES.LOGIN}
          className="mt-6 flex items-center justify-center gap-[5px] text-[13px] font-semibold text-primary hover:underline lg:justify-start"
        >
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth={2.5}
            className="size-[13px]"
          >
            <polyline points="15 18 9 12 15 6" />
          </svg>
          Back to login
        </a>
      )}
    </AuthShell>
  )
}
