import { isGenericProviderId, isProviderId, isRecord, type ProviderId } from './authorization'
import { requestPortal } from './portal'

export const providerKinds = ['github', 'google', 'oidc'] as const
export type ProviderKind = typeof providerKinds[number]

export interface ManagedProvider {
  id: ProviderId
  kind: ProviderKind
  displayName: string
  issuer: string | null
  clientId: string
  enabled: boolean
  trustVerifiedEmail: boolean
  version: number
  source: 'deployment' | 'database'
  callbackUri: string
  hasSecret: boolean
  available?: boolean
}

interface ProviderSettings {
  displayName: string
  clientId: string
  enabled: boolean
  trustVerifiedEmail: boolean
}

export interface NewProvider extends ProviderSettings {
  id: ProviderId
  kind: ProviderKind
  issuer?: string
  clientSecret: string
}

export interface ProviderUpdate extends ProviderSettings {
  expectedVersion: number
  clientSecret?: string
}

interface ProviderDirectory {
  providers: ManagedProvider[]
  allowedIssuers: string[]
}

const endpoint = '/api/admin/providers'

function matchingKind(id: ProviderId, kind: unknown): kind is ProviderKind {
  return kind === 'oidc' ? isGenericProviderId(id) : (kind === 'github' || kind === 'google') && id === kind
}

function isProvider(value: unknown): value is ManagedProvider {
  return isRecord(value) && isProviderId(value.id) && matchingKind(value.id, value.kind)
    && typeof value.displayName === 'string' && typeof value.clientId === 'string'
    && (typeof value.issuer === 'string' || (value.issuer === null && value.kind !== 'oidc'))
    && typeof value.enabled === 'boolean' && typeof value.trustVerifiedEmail === 'boolean'
    && typeof value.version === 'number' && Number.isSafeInteger(value.version) && value.version >= 0
    && (value.source === 'database' || value.source === 'deployment')
    && typeof value.callbackUri === 'string' && typeof value.hasSecret === 'boolean'
    && (value.available === undefined || typeof value.available === 'boolean')
    && !('clientSecret' in value)
}

function isProviderDirectory(value: unknown): value is ProviderDirectory {
  return isRecord(value) && Array.isArray(value.providers) && value.providers.every(isProvider)
    && Array.isArray(value.allowedIssuers) && value.allowedIssuers.every(issuer => typeof issuer === 'string')
}

export function getProviderDirectory() {
  return requestPortal(endpoint, isProviderDirectory)
}

export async function readProviderIssuer(): Promise<string | undefined> {
  try {
    const response = await fetch('/.well-known/openid-configuration', { signal: AbortSignal.timeout(5000) })
    if (!response.ok) return undefined
    const metadata: unknown = await response.json()
    if (!isRecord(metadata) || typeof metadata.issuer !== 'string') return undefined
    const issuer = new URL(metadata.issuer)
    if (!/^https?:\/\/[^\\/?#\s]+$/.test(metadata.issuer) || issuer.username || issuer.password) {
      return undefined
    }
    return metadata.issuer
  } catch {
    return undefined
  }
}

export function registerProvider(input: NewProvider) {
  return requestPortal(endpoint, isProvider, 'POST', input)
}

export function updateProvider(id: ProviderId, input: ProviderUpdate) {
  return requestPortal(endpoint + '/' + encodeURIComponent(id), isProvider, 'PUT', input)
}

export function setProviderEnabled(provider: ManagedProvider, enabled: boolean) {
  return requestPortal(endpoint + '/' + encodeURIComponent(provider.id) + '/enabled', isProvider,
    'PUT', { expectedVersion: provider.version, enabled })
}
