export type ServiceReadiness = 'ready' | 'notReady' | 'unreachable'

const readinessEndpoint = '/actuator/health/readiness'
const timeoutMs = 5_000

function hasStatus(payload: unknown): payload is { status: string } {
  return typeof payload === 'object' && payload !== null
    && 'status' in payload && typeof payload.status === 'string'
}

export async function getServiceReadiness(): Promise<ServiceReadiness> {
  try {
    const response = await fetch(readinessEndpoint, {
      cache: 'no-store',
      headers: { Accept: 'application/json' },
      redirect: 'error',
      signal: AbortSignal.timeout(timeoutMs),
    })

    if (!response.ok && response.status !== 503) {
      return 'unreachable'
    }

    const payload: unknown = await response.json()
    if (!hasStatus(payload)) {
      return 'unreachable'
    }
    if (response.ok && payload.status === 'UP') {
      return 'ready'
    }
    return 'notReady'
  } catch {
    return 'unreachable'
  }
}