import { isRecord } from './authorization'
import { requestPortal, type PortalResult } from './portal'

export type ClientProfile = 'confidential' | 'public'
export type ApplicationAction = 'rotate' | 'disable' | 'replace-secret' | 'enable'
export type { PortalIssue as DeveloperIssue } from './portal'

export interface ClientSettings {
  name: string
  redirectUris: string[]
  scopes: string[]
}

export interface ClientDraft extends ClientSettings {
  profile: ClientProfile
  resourceId: string
}

export interface DeveloperApplication extends ClientDraft {
  id: string
  clientId: string
  enabled: boolean
  activeCredentials?: number
}

export interface DeveloperScope {
  id: string
  label: string
  description: string
}

export interface DeveloperResource {
  id: string
  name: string
  scopes: DeveloperScope[]
}

interface DeveloperWorkspace {
  applications: DeveloperApplication[]
  resources: DeveloperResource[]
}

interface DeveloperContext {
  canManage: boolean
  admin: boolean
}

interface ApplicationWrite {
  application: DeveloperApplication
  clientSecret?: string | null
  previousValidUntil?: string | null
}

const endpoint = '/api/developer/apps'

function stringList(value: unknown): value is string[] {
  return Array.isArray(value) && value.every(item => typeof item === 'string')
}

function isDeveloperApplication(value: unknown): value is DeveloperApplication {
  return isRecord(value)
    && typeof value.id === 'string' && !!value.id
    && typeof value.clientId === 'string' && !!value.clientId
    && typeof value.name === 'string' && typeof value.resourceId === 'string'
    && (value.profile === 'confidential' || value.profile === 'public')
    && typeof value.enabled === 'boolean'
    && stringList(value.redirectUris) && stringList(value.scopes)
    && (value.activeCredentials === undefined || value.activeCredentials === 0
      || value.activeCredentials === 1 || value.activeCredentials === 2)
}

function isDeveloperScope(value: unknown): value is DeveloperScope {
  return isRecord(value) && typeof value.id === 'string' && typeof value.label === 'string'
    && typeof value.description === 'string'
}

function isDeveloperResource(value: unknown): value is DeveloperResource {
  return isRecord(value) && typeof value.id === 'string' && typeof value.name === 'string'
    && Array.isArray(value.scopes) && value.scopes.every(isDeveloperScope)
}

function isWorkspace(value: unknown): value is DeveloperWorkspace {
  return isRecord(value) && Array.isArray(value.applications) && value.applications.every(isDeveloperApplication)
    && Array.isArray(value.resources) && value.resources.every(isDeveloperResource)
}

function isDeveloperContext(value: unknown): value is DeveloperContext {
  return isRecord(value) && typeof value.canManage === 'boolean' && typeof value.admin === 'boolean'
}

function isApplicationWrite(value: unknown): value is ApplicationWrite {
  return isRecord(value) && isDeveloperApplication(value.application)
    && (value.clientSecret === undefined || value.clientSecret === null
      || (typeof value.clientSecret === 'string' && !!value.clientSecret))
    && (value.previousValidUntil === undefined || value.previousValidUntil === null
      || (typeof value.previousValidUntil === 'string' && Number.isFinite(Date.parse(value.previousValidUntil))))
}

export function getDeveloperApps() {
  return requestPortal(endpoint, isWorkspace)
}

export function getDeveloperContext() {
  return requestPortal('/api/developer/context', isDeveloperContext)
}

export function createDeveloperApplication(draft: ClientDraft) {
  return requestPortal(endpoint, isApplicationWrite, 'POST', draft)
}

export function updateDeveloperApplication(id: string, settings: ClientSettings) {
  return requestPortal(endpoint + '/' + encodeURIComponent(id), isDeveloperApplication, 'PUT', settings)
}

export function actOnDeveloperApplication(id: string, action: ApplicationAction) {
  const path = endpoint + '/' + encodeURIComponent(id) + '/' + action
  if (action === 'rotate' || action === 'replace-secret') return requestPortal(path, isApplicationWrite, 'POST')
  return requestPortal(path, isDeveloperApplication, 'POST').then((result): PortalResult<ApplicationWrite> =>
    result.ok ? { ok: true, data: { application: result.data } } : result,
  )
}
