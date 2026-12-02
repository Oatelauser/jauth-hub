import { getFlowJson, isRecord } from './authorization'

interface Branding {
  name: string
  accent: string | null
  logoPath: '/api/session/branding/logo' | null
}

function isBranding(value: unknown): value is Branding {
  return isRecord(value)
    && typeof value.name === 'string'
    && value.name.length > 0 && value.name.length <= 80
    && (value.accent === null || (typeof value.accent === 'string' && /^#[0-9a-f]{6}$/.test(value.accent)))
    && (value.logoPath === null || value.logoPath === '/api/session/branding/logo')
}

export function getBranding() {
  return getFlowJson('/api/session/branding', isBranding)
}
