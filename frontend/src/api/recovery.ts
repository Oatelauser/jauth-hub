import { getCsrfFields, getFlowJson, isRecord } from './authorization'
import { requestPortal } from './portal'

interface RecoveryPolicy {
  mode: 'email' | 'intranet'
  available: boolean
}

interface PasswordSettings {
  hasPassword: boolean
  hostManagedPassword?: boolean
}

export interface RecoveryTarget {
  id: string
  username: string
  hasPassword: boolean
  mfaEnrolled: boolean
  intranetRecovery: boolean
}

const recoveryPath = '/api/session/password-recovery'
const adminPath = '/api/admin/accounts'
const writeErrors = [
  'invalid_password', 'invalid_current_password', 'invalid_challenge', 'reauth_required', 'password_managed_by_host',
] as const
type WriteIssue = typeof writeErrors[number] | 'unauthorized' | 'expired' | 'unavailable' | 'rate_limited'
type WriteResult = { ok: true } | { ok: false; issue: WriteIssue }

function isRecoveryPolicy(value: unknown): value is RecoveryPolicy {
  return isRecord(value) && (value.mode === 'email' || value.mode === 'intranet') && typeof value.available === 'boolean'
}

function isPasswordSettings(value: unknown): value is PasswordSettings {
  return isRecord(value) && typeof value.hasPassword === 'boolean'
    && (value.hostManagedPassword === undefined || typeof value.hostManagedPassword === 'boolean')
}

function isRecoveryTarget(value: unknown): value is RecoveryTarget {
  return isPasswordSettings(value) && isRecord(value) && typeof value.id === 'string' && value.id.length > 0
    && typeof value.username === 'string' && value.username.length > 0 && typeof value.mfaEnrolled === 'boolean'
    && typeof value.intranetRecovery === 'boolean'
}

export function isResetToken(value: unknown): value is string {
  return typeof value === 'string' && /^[A-Za-z0-9_-]{43}$/.test(value)
}

function isIssuedToken(value: unknown): value is { token: string } {
  return isRecord(value) && isResetToken(value.token)
}

function isMfaReset(value: unknown): value is { status: 'reset' } {
  return isRecord(value) && value.status === 'reset'
}

export function getRecoveryPolicy() {
  return getFlowJson(recoveryPath, isRecoveryPolicy)
}

export function getPasswordSettings() {
  return getFlowJson('/api/account/security', isPasswordSettings)
}

export function findRecoveryTarget(username: string) {
  const params = new URLSearchParams({ username })
  return requestPortal(`${adminPath}/recovery-target?${params}`, isRecoveryTarget)
}

export function issueIntranetPasswordReset(accountId: string) {
  return requestPortal(`${adminPath}/${encodeURIComponent(accountId)}/password-recovery`, isIssuedToken, 'POST', { confirmed: true })
}

export function resetAccountMfa(accountId: string) {
  return requestPortal(`${adminPath}/${encodeURIComponent(accountId)}/mfa-reset`, isMfaReset, 'POST', { confirmed: true })
}

async function writePasswordForm(
  path: string,
  fields: Record<string, string>,
  expected: 'changed' | 'accepted',
  requiresSession: boolean,
): Promise<WriteResult> {
  const csrf = await getCsrfFields()
  if (!csrf.ok) return { ok: false, issue: csrf.issue === 'unreachable' ? 'unavailable' : 'expired' }
  if (requiresSession && !csrf.data.authenticated) return { ok: false, issue: 'unauthorized' }
  try {
    const response = await fetch(path, {
      method: 'POST',
      body: new URLSearchParams({ ...fields, [csrf.data.parameterName]: csrf.data.token }),
      headers: { Accept: 'application/json' },
      cache: 'no-store',
      credentials: 'same-origin',
      redirect: 'error',
      signal: AbortSignal.timeout(8_000),
    })
    const value: unknown = await response.json().catch(() => undefined)
    const status = expected === 'accepted' ? 202 : 200
    if (response.status === status && isRecord(value) && value.status === expected) return { ok: true }
    if ((response.status === 400 || response.status === 403 || response.status === 409) && isRecord(value)) {
      const issue = writeErrors.find(code => code === value.code)
      if (issue) return { ok: false, issue }
    }
    if (response.status === 401) return { ok: false, issue: 'unauthorized' }
    if (response.status === 403) return { ok: false, issue: 'expired' }
    if (response.status === 429) return { ok: false, issue: 'rate_limited' }
  } catch {
    // 响应丢失时不重试，密码或一次性凭据可能已经变更。
  }
  return { ok: false, issue: 'unavailable' }
}

export function requestPasswordReset(email: string) {
  return writePasswordForm(recoveryPath, { email }, 'accepted', false)
}

export function completePasswordReset(token: string, newPassword: string) {
  return writePasswordForm(`${recoveryPath}/complete`, { token, newPassword }, 'changed', false)
}

export function changeAccountPassword(currentPassword: string, newPassword: string) {
  return writePasswordForm('/api/account/password', { currentPassword, newPassword }, 'changed', true)
}
