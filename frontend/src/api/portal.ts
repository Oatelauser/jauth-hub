import { getCsrfFields, isRecord } from './authorization'

export type PortalIssue = 'login' | 'forbidden' | 'reauth' | 'invalid' | 'conflict' | 'missing' | 'unavailable'
export type PortalResult<T> = { ok: true; data: T } | { ok: false; issue: PortalIssue }

const issues: Readonly<Partial<Record<number, PortalIssue>>> = {
  400: 'invalid',
  401: 'login',
  403: 'forbidden',
  404: 'missing',
  409: 'conflict',
}

async function readIssue(response: Response): Promise<PortalIssue> {
  if (response.status === 403) {
    const error: unknown = await response.json().catch(() => undefined)
    if (isRecord(error) && error.code === 'reauth_required') return 'reauth'
  }
  return issues[response.status] ?? 'unavailable'
}

export async function requestPortal<T>(
  path: string,
  validate: (value: unknown) => value is T,
  method: 'GET' | 'POST' | 'PUT' = 'GET',
  body?: object,
): Promise<PortalResult<T>> {
  try {
    const headers = new Headers({ Accept: 'application/json' })
    if (method !== 'GET') {
      const csrf = await getCsrfFields()
      if (!csrf.ok) return { ok: false, issue: csrf.issue === 'unreachable' ? 'unavailable' : 'login' }
      if (!csrf.data.authenticated) return { ok: false, issue: 'login' }
      headers.set('X-CSRF-TOKEN', csrf.data.token)
    }
    if (body) headers.set('Content-Type', 'application/json')
    const response = await fetch(path, {
      method,
      headers,
      body: body ? JSON.stringify(body) : undefined,
      credentials: 'same-origin',
      redirect: 'error',
      cache: 'no-store',
      signal: AbortSignal.timeout(8_000),
    })
    if (!response.ok) return { ok: false, issue: await readIssue(response) }
    const envelope: unknown = await response.json()
    if (!isRecord(envelope) || envelope.success !== true || !validate(envelope.data)) {
      return { ok: false, issue: 'unavailable' }
    }
    return { ok: true, data: envelope.data }
  } catch {
    return { ok: false, issue: 'unavailable' }
  }
}
