import { isRecord } from './authorization'
import { requestPortal } from './portal'

export interface CatalogResource {
  id: string
  name: string
  introspectionClientId: string | null
  enabled: boolean
}

export interface CatalogScope {
  id: string
  resourceId: string | null
  name: string
  description: string
  enabled: boolean
  securityVersion: number
}

export interface DeveloperAccount {
  id: string
  username: string
  enabled: boolean
  admin: boolean
  developer: boolean
}

interface Catalog {
  resources: CatalogResource[]
  scopes: CatalogScope[]
}

export interface NewResource {
  id: string
  name: string
}

export interface NewScope extends NewResource {
  resourceId: string
  description: string
}

const catalogPath = '/api/admin/catalog'
const developerPath = '/api/admin/developers'

function isResource(value: unknown): value is CatalogResource {
  return isRecord(value) && typeof value.id === 'string' && typeof value.name === 'string'
    && (typeof value.introspectionClientId === 'string' || value.introspectionClientId === null)
    && typeof value.enabled === 'boolean'
}

function isScope(value: unknown): value is CatalogScope {
  return isRecord(value) && typeof value.id === 'string' && typeof value.name === 'string'
    && (typeof value.resourceId === 'string' || value.resourceId === null)
    && typeof value.description === 'string' && typeof value.enabled === 'boolean'
    && Number.isInteger(value.securityVersion)
}

function isCatalog(value: unknown): value is Catalog {
  return isRecord(value) && Array.isArray(value.resources) && value.resources.every(isResource)
    && Array.isArray(value.scopes) && value.scopes.every(isScope)
}

function isDeveloperAccount(value: unknown): value is DeveloperAccount {
  return isRecord(value) && typeof value.id === 'string' && typeof value.username === 'string'
    && typeof value.enabled === 'boolean' && typeof value.admin === 'boolean' && typeof value.developer === 'boolean'
}

function isDeveloperList(value: unknown): value is { accounts: DeveloperAccount[] } {
  return isRecord(value) && Array.isArray(value.accounts) && value.accounts.every(isDeveloperAccount)
}

function isIssuedResource(value: unknown): value is { resource: CatalogResource; clientSecret: string } {
  return isRecord(value) && isResource(value.resource) && typeof value.clientSecret === 'string' && !!value.clientSecret
}

function isEnabled(value: unknown): value is { enabled: boolean } {
  return isRecord(value) && typeof value.enabled === 'boolean'
}

export function getAdminCatalog() {
  return requestPortal(catalogPath, isCatalog)
}

export function createCatalogResource(input: NewResource) {
  return requestPortal(catalogPath + '/resources', isIssuedResource, 'POST', input)
}

export function createCatalogScope(input: NewScope) {
  return requestPortal(catalogPath + '/scopes', isScope, 'POST', input)
}

export function setCatalogScopeEnabled(id: string, enabled: boolean) {
  return requestPortal(catalogPath + '/scopes/enabled', isEnabled, 'PUT', { id, enabled })
}

export function getAdminDevelopers(query: string) {
  const parameters = new URLSearchParams({ query })
  return requestPortal(developerPath + '?' + parameters, isDeveloperList)
}

export function setDeveloperEnabled(id: string, enabled: boolean) {
  return requestPortal(developerPath + '/' + encodeURIComponent(id), isEnabled, 'PUT', { enabled })
}
