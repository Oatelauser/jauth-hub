import { getFlowJson, isRecord, type CsrfFields, type FlowResult } from './authorization'

export interface LocalRegistration {
  enabled: boolean
  emailRequired: boolean
  available: boolean
}

const registrationErrors = [
  'invalid_username',
  'invalid_password',
  'invalid_email',
  'signup_closed',
  'account_conflict',
  'email_unavailable',
  'invalid_verification',
  'rate_limited',
  'unreachable',
] as const

type RegistrationError = typeof registrationErrors[number]
type RegistrationResult =
  | { ok: true; status: 'created' | 'verification_sent' }
  | { ok: false; issue: RegistrationError }

const path = '/api/session/registration'

function isLocalRegistration(value: unknown): value is LocalRegistration {
  return isRecord(value) && typeof value.enabled === 'boolean'
    && typeof value.emailRequired === 'boolean' && typeof value.available === 'boolean'
}

export function getLocalRegistration(): Promise<FlowResult<LocalRegistration>> {
  return getFlowJson(path, isLocalRegistration)
}

async function submitRegistration(
  endpoint: string,
  csrf: CsrfFields,
  fields: Record<string, string>,
): Promise<RegistrationResult> {
  try {
    const response = await fetch(endpoint, {
      method: 'POST',
      cache: 'no-store',
      credentials: 'same-origin',
      headers: { Accept: 'application/json' },
      body: new URLSearchParams({ ...fields, [csrf.parameterName]: csrf.token }),
      redirect: 'error',
      signal: AbortSignal.timeout(5_000),
    })
    const value: unknown = await response.json()
    if (isRecord(value)) {
      if (response.status === 201 && value.status === 'created') return { ok: true, status: 'created' }
      if (response.status === 202 && value.status === 'verification_sent') {
        return { ok: true, status: 'verification_sent' }
      }
      if (!response.ok) {
        const issue = registrationErrors.find(key => key === value.code)
        if (issue) return { ok: false, issue }
      }
    }
  } catch {
    // 请求结果未知时保留手动处理机会，避免自行重试写请求。
  }
  return { ok: false, issue: 'unreachable' }
}

export function createLocalAccount(csrf: CsrfFields, username: string, password: string, email: string) {
  return submitRegistration(path, csrf, { username, password, email })
}

export function confirmRegistrationEmail(csrf: CsrfFields, token: string) {
  return submitRegistration(path + '/verify', csrf, { token })
}
