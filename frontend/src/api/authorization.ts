type RequestIssue = 'unauthorized' | 'expired' | 'unreachable'

export type FlowResult<T> = { ok: true; data: T } | { ok: false; issue: RequestIssue }

export interface CsrfFields {
  token: string
  parameterName: string
  authenticated: boolean
}

export interface RequestedScope {
  id: string
  label: string
  description: string
  required: boolean
  previouslyGranted: boolean
}

export interface ConsentRequest {
  clientId: string
  clientName: string
  state: string
  scopes: RequestedScope[]
}

const providerIds = ['github', 'google'] as const
export type ProviderId = typeof providerIds[number]

export interface LoginProvider {
  id: ProviderId
  name: string
}

export interface AccountProvider extends LoginProvider {
  bound: boolean
  enabled: boolean
}

export interface AccountProviders {
  providers: AccountProvider[]
  canConfirmWithPassword: boolean
}

export interface ExternalSignup {
  confirmationId: string
  providerName: string
  eligibility: 'ready' | 'closed' | 'verified_email_required'
  maskedEmail?: string | null
}

const timeoutMs = 5_000

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null
}

function isCsrfFields(data: unknown): data is CsrfFields {
  return isRecord(data) && typeof data.token === 'string' && data.token.length > 0
    && typeof data.parameterName === 'string' && data.parameterName.length > 0
    && typeof data.authenticated === 'boolean'
}

function isRequestedScope(scope: unknown): scope is RequestedScope {
  return isRecord(scope) && typeof scope.id === 'string' && scope.id.length > 0
    && typeof scope.label === 'string' && typeof scope.description === 'string'
    && typeof scope.required === 'boolean' && typeof scope.previouslyGranted === 'boolean'
}

function isConsentRequest(data: unknown): data is ConsentRequest {
  return isRecord(data) && typeof data.clientId === 'string' && typeof data.clientName === 'string'
    && typeof data.state === 'string' && Array.isArray(data.scopes) && data.scopes.every(isRequestedScope)
}

export function isProviderId(value: unknown): value is ProviderId {
  return providerIds.some(id => id === value)
}

function isLoginProvider(value: unknown): value is LoginProvider {
  return isRecord(value) && isProviderId(value.id)
    && typeof value.name === 'string' && value.name.trim().length > 0
}

function isLoginProviderList(value: unknown): value is LoginProvider[] {
  return Array.isArray(value) && value.every(isLoginProvider)
}

function isAccountProvider(value: unknown): value is AccountProvider {
  return isRecord(value) && isLoginProvider(value)
    && typeof value.bound === 'boolean' && typeof value.enabled === 'boolean'
}

function isAccountProviders(value: unknown): value is AccountProviders {
  return isRecord(value) && typeof value.canConfirmWithPassword === 'boolean'
    && Array.isArray(value.providers) && value.providers.every(isAccountProvider)
}

function isExternalSignup(value: unknown): value is ExternalSignup {
  if (!isRecord(value) || typeof value.confirmationId !== 'string' || !value.confirmationId
    || typeof value.providerName !== 'string' || !value.providerName.trim()) return false
  const eligibility = value.eligibility
  return (eligibility === 'ready' || eligibility === 'closed' || eligibility === 'verified_email_required')
    && (value.maskedEmail === undefined || value.maskedEmail === null || typeof value.maskedEmail === 'string')
}

async function getFlowJson<T>(path: string, isResponse: (value: unknown) => value is T): Promise<FlowResult<T>> {
  try {
    const response = await fetch(path, {
      cache: 'no-store',
      credentials: 'same-origin',
      headers: { Accept: 'application/json' },
      redirect: 'error',
      signal: AbortSignal.timeout(timeoutMs),
    })
    if (response.status === 401 || response.status === 403) return { ok: false, issue: 'unauthorized' }
    if (response.status === 404 || response.status === 410) return { ok: false, issue: 'expired' }
    if (!response.ok) return { ok: false, issue: 'unreachable' }
    const data: unknown = await response.json()
    return isResponse(data) ? { ok: true, data } : { ok: false, issue: 'unreachable' }
  } catch {
    return { ok: false, issue: 'unreachable' }
  }
}

export function getCsrfFields(): Promise<FlowResult<CsrfFields>> {
  return getFlowJson('/api/session/csrf', isCsrfFields)
}

export function getConsentRequest(state: string): Promise<FlowResult<ConsentRequest>> {
  const params = new URLSearchParams({ state })
  return getFlowJson('/api/authorization/consent?' + params, isConsentRequest)
}

export function getLoginProviders(): Promise<FlowResult<LoginProvider[]>> {
  return getFlowJson('/api/session/providers', isLoginProviderList)
}

export function getAccountProviders(): Promise<FlowResult<AccountProviders>> {
  return getFlowJson('/api/account/upstream', isAccountProviders)
}

export function getExternalSignup(): Promise<FlowResult<ExternalSignup>> {
  return getFlowJson('/api/session/external-signup', isExternalSignup)
}
