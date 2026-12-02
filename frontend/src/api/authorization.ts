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
