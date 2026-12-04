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
export type ProviderId = typeof providerIds[number] | `oidc-${string}`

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
  hostManagedPassword?: boolean
}

export interface AuthorizedApplication {
  id: string
  clientId: string
  name: string
  scopes: string[]
  lastUsedAt: string | null
}

interface AuthorizedApplications {
  applications: AuthorizedApplication[]
}

export interface ExternalSignup {
  confirmationId: string
  providerName: string
  eligibility: 'ready' | 'closed' | 'verified_email_required'
  maskedEmail?: string | null
  emailState?: 'sent' | 'retry' | null
}

export interface MfaInteraction {
  stage: 'challenge' | 'required-setup' | 'setup' | 'recovery-codes'
  interactionId: string
}

export interface MfaSetup {
  setupId: string
  secret: string
  uri: string
}

export interface MfaAccount {
  enrolled: boolean
  canConfirmWithPassword: boolean
}

interface MfaEnrollment {
  recoveryCodes: string[]
}

type MfaWriteResult<T> = FlowResult<T> | { ok: false; issue: 'bad_code' | 'rate_limited' }

const timeoutMs = 5_000

export function isRecord(value: unknown): value is Record<string, unknown> {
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
  return providerIds.some(id => id === value) || isGenericProviderId(value)
}

export function isGenericProviderId(value: unknown): value is `oidc-${string}` {
  return typeof value === 'string' && /^oidc-[a-z0-9](?:[a-z0-9-]{0,57}[a-z0-9])?$/.test(value)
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
    && (value.hostManagedPassword === undefined || typeof value.hostManagedPassword === 'boolean')
    && Array.isArray(value.providers) && value.providers.every(isAccountProvider)
}

function isExternalSignup(value: unknown): value is ExternalSignup {
  if (!isRecord(value) || typeof value.confirmationId !== 'string' || !value.confirmationId
    || typeof value.providerName !== 'string' || !value.providerName.trim()) return false
  const eligibility = value.eligibility
  return (eligibility === 'ready' || eligibility === 'closed' || eligibility === 'verified_email_required')
    && (value.maskedEmail === undefined || value.maskedEmail === null || typeof value.maskedEmail === 'string')
    && (value.emailState === undefined || value.emailState === null
      || value.emailState === 'sent' || value.emailState === 'retry')
}

function hasText(value: unknown): value is string {
  return typeof value === 'string' && value.length > 0
}

function isAuthorizedApplication(value: unknown): value is AuthorizedApplication {
  return isRecord(value) && hasText(value.id) && hasText(value.clientId) && hasText(value.name)
    && Array.isArray(value.scopes) && value.scopes.every(hasText)
    && (value.lastUsedAt === null || (hasText(value.lastUsedAt) && Number.isFinite(Date.parse(value.lastUsedAt))))
}

function isAuthorizedApplications(value: unknown): value is AuthorizedApplications {
  return isRecord(value) && Array.isArray(value.applications) && value.applications.every(isAuthorizedApplication)
}

function isMfaInteraction(value: unknown): value is MfaInteraction {
  return isRecord(value) && hasText(value.interactionId)
    && typeof value.stage === 'string'
    && ['challenge', 'required-setup', 'setup', 'recovery-codes'].includes(value.stage)
}

function isMfaSetup(value: unknown): value is MfaSetup {
  return isRecord(value) && hasText(value.setupId) && hasText(value.secret)
    && hasText(value.uri) && value.uri.startsWith('otpauth://totp/')
}

function isMfaAccount(value: unknown): value is MfaAccount {
  return isRecord(value) && typeof value.enrolled === 'boolean' && typeof value.canConfirmWithPassword === 'boolean'
}

function isMfaEnrollment(value: unknown): value is MfaEnrollment {
  return isRecord(value) && Array.isArray(value.recoveryCodes)
    && value.recoveryCodes.length > 0 && value.recoveryCodes.every(hasText)
}

export async function getFlowJson<T>(path: string, isResponse: (value: unknown) => value is T): Promise<FlowResult<T>> {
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

export function getAuthorizedApplications(): Promise<FlowResult<AuthorizedApplications>> {
  return getFlowJson('/api/account/authorizations', isAuthorizedApplications)
}

export function getExternalSignup(): Promise<FlowResult<ExternalSignup>> {
  return getFlowJson('/api/session/external-signup', isExternalSignup)
}

export function getMfaInteraction(): Promise<FlowResult<MfaInteraction>> {
  return getFlowJson('/api/session/mfa', isMfaInteraction)
}

export function getMfaAccount(): Promise<FlowResult<MfaAccount>> {
  return getFlowJson('/api/account/mfa', isMfaAccount)
}

async function postMfaJson<T>(
  action: 'setup' | 'enroll',
  csrf: CsrfFields,
  inputs: Record<string, string>,
  isResponse: (value: unknown) => value is T,
): Promise<MfaWriteResult<T>> {
  try {
    const response = await fetch('/api/session/mfa/' + action, {
      method: 'POST',
      cache: 'no-store',
      credentials: 'same-origin',
      headers: { Accept: 'application/json' },
      body: new URLSearchParams({ ...inputs, [csrf.parameterName]: csrf.token }),
      redirect: 'error',
      signal: AbortSignal.timeout(timeoutMs),
    })
    if (response.status === 400) return { ok: false, issue: 'bad_code' }
    if (response.status === 401 || response.status === 403) return { ok: false, issue: 'unauthorized' }
    if (response.status === 404 || response.status === 409 || response.status === 410) return { ok: false, issue: 'expired' }
    if (response.status === 429) return { ok: false, issue: 'rate_limited' }
    if (!response.ok) return { ok: false, issue: 'unreachable' }
    const value: unknown = await response.json()
    return isResponse(value) ? { ok: true, data: value } : { ok: false, issue: 'unreachable' }
  } catch {
    return { ok: false, issue: 'unreachable' }
  }
}

export function startMfaSetup(csrf: CsrfFields, interactionId: string): Promise<MfaWriteResult<MfaSetup>> {
  return postMfaJson('setup', csrf, { interactionId }, isMfaSetup)
}

export function enrollMfa(
  csrf: CsrfFields,
  interactionId: string,
  setupId: string,
  code: string,
): Promise<MfaWriteResult<MfaEnrollment>> {
  return postMfaJson('enroll', csrf, { interactionId, setupId, code }, isMfaEnrollment)
}
