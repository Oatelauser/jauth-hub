import { isRecord } from './authorization'
import { requestPortal } from './portal'

const deletionStates = ['NONE', 'REQUESTED', 'PROCESSING', 'COMPLETED'] as const
export type DeletionState = typeof deletionStates[number]
export type DeletionFilter = 'REQUESTED' | 'PROCESSING' | ''

interface DeletionStatus {
  state: DeletionState
  requestedAt: string | null
}

export interface ManagedAccount {
  id: string
  username: string | null
  verifiedEmail: string | null
  enabled: boolean
  admin: boolean
  developer: boolean
  localPassword: boolean
  mfaEnrolled: boolean
  deletionState: DeletionState
  deletionRequestedAt: string | null
  deletionStartedAt: string | null
  deletedAt: string | null
}

export interface OwnedApplication {
  id: string
  clientId: string
  name: string
  enabled: boolean
  kind: 'PUBLIC' | 'CONFIDENTIAL'
}

export interface AccountDetail {
  account: ManagedAccount
  applications: OwnedApplication[]
}

export type AccountOperation = 'enable' | 'disable' | 'beginDeletion' | 'completeDeletion'
export type LifecycleAction =
  | { operation: AccountOperation }
  | { operation: 'dispose'; app: OwnedApplication }
  | { operation: 'transfer'; app: OwnedApplication; recipient: ManagedAccount }

const accountPath = '/api/admin/accounts'
const deletionPath = '/api/account/deletion'
const accountActions: Record<AccountOperation, string> = {
  enable: 'enable',
  disable: 'disable',
  beginDeletion: 'deletion/begin',
  completeDeletion: 'deletion/complete',
}

function isDeletionState(value: unknown): value is DeletionState {
  return deletionStates.some(state => state === value)
}

function isDate(value: unknown): value is string | null {
  return value === null || (typeof value === 'string' && Number.isFinite(Date.parse(value)))
}

function isDeletionStatus(value: unknown): value is DeletionStatus {
  return isRecord(value) && isDeletionState(value.state) && isDate(value.requestedAt)
}

function isManagedAccount(value: unknown): value is ManagedAccount {
  return isRecord(value) && typeof value.id === 'string' && value.id.length > 0
    && (value.username === null || typeof value.username === 'string')
    && (value.verifiedEmail === null || typeof value.verifiedEmail === 'string')
    && typeof value.enabled === 'boolean' && typeof value.admin === 'boolean' && typeof value.developer === 'boolean'
    && typeof value.localPassword === 'boolean' && typeof value.mfaEnrolled === 'boolean'
    && isDeletionState(value.deletionState) && isDate(value.deletionRequestedAt)
    && isDate(value.deletionStartedAt) && isDate(value.deletedAt)
}

function isAccountList(value: unknown): value is ManagedAccount[] {
  return Array.isArray(value) && value.every(isManagedAccount)
}

function isOwnedApplication(value: unknown): value is OwnedApplication {
  return isRecord(value) && typeof value.id === 'string' && typeof value.clientId === 'string'
    && typeof value.name === 'string' && typeof value.enabled === 'boolean'
    && (value.kind === 'PUBLIC' || value.kind === 'CONFIDENTIAL')
}

function isAccountDetail(value: unknown): value is AccountDetail {
  return isRecord(value) && isManagedAccount(value.account) && Array.isArray(value.applications)
    && value.applications.every(isOwnedApplication)
}

function isApplied(value: unknown): value is { status: 'APPLIED' | 'UNCHANGED' } {
  return isRecord(value) && (value.status === 'APPLIED' || value.status === 'UNCHANGED')
}

export function getAccountDeletion() {
  return requestPortal(deletionPath, isDeletionStatus)
}

export function requestAccountDeletion() {
  return requestPortal(deletionPath, isDeletionStatus, 'POST', { confirmed: true })
}

export function getManagedAccounts(query: string, deletionState: DeletionFilter = '') {
  const params = new URLSearchParams()
  if (query.trim()) params.set('q', query.trim())
  if (deletionState) params.set('deletionState', deletionState)
  return requestPortal(params.size ? `${accountPath}?${params}` : accountPath, isAccountList)
}

export function getManagedAccount(id: string) {
  return requestPortal(`${accountPath}/${encodeURIComponent(id)}`, isAccountDetail)
}

export function changeManagedAccount(accountId: string, action: LifecycleAction) {
  const path = `${accountPath}/${encodeURIComponent(accountId)}`
  if (action.operation === 'transfer') {
    return requestPortal(`${path}/apps/${encodeURIComponent(action.app.id)}/transfer`, isApplied, 'POST', {
      confirmed: true,
      recipientId: action.recipient.id,
    })
  }
  if (action.operation === 'dispose') {
    return requestPortal(`${path}/apps/${encodeURIComponent(action.app.id)}/dispose`, isApplied, 'POST', { confirmed: true })
  }
  return requestPortal(`${path}/${accountActions[action.operation]}`, isApplied, 'POST', { confirmed: true })
}
