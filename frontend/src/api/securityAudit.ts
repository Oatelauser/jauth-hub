import { isRecord } from './authorization'
import { requestPortal } from './portal'

export interface AuditFilter {
  eventType: string
  actorAccountId: string
  targetAccountId: string
}

interface AuditEntry {
  eventId: string
  eventType: string
  occurredAt: string
  actorAccountId: string | null
  targetAccountId: string | null
  registeredClientId: string | null
  providerId: string | null
  peerIp: string | null
  userAgent: string | null
}

interface AuditPage {
  entries: AuditEntry[]
  nextCursor: string | null
}

const metadataFields = ['actorAccountId', 'targetAccountId', 'registeredClientId', 'providerId', 'peerIp', 'userAgent'] as const

function isAuditEntry(value: unknown): value is AuditEntry {
  return isRecord(value) && typeof value.eventId === 'string' && value.eventId.length > 0
    && typeof value.eventType === 'string' && value.eventType.length > 0
    && typeof value.occurredAt === 'string' && Number.isFinite(Date.parse(value.occurredAt))
    && metadataFields.every(field => value[field] === null || typeof value[field] === 'string')
}

function isAuditPage(value: unknown): value is AuditPage {
  return isRecord(value) && Array.isArray(value.entries) && value.entries.every(isAuditEntry)
    && (value.nextCursor === null || (typeof value.nextCursor === 'string' && value.nextCursor.length > 0))
}

export function getSecurityAudit(filter: AuditFilter, cursor: string | null = null) {
  const params = new URLSearchParams()
  if (filter.eventType.trim()) params.set('eventType', filter.eventType.trim())
  if (filter.actorAccountId.trim()) params.set('actorAccountId', filter.actorAccountId.trim())
  if (filter.targetAccountId.trim()) params.set('targetAccountId', filter.targetAccountId.trim())
  if (cursor) params.set('cursor', cursor)
  return requestPortal(params.size ? `/api/admin/audit?${params}` : '/api/admin/audit', isAuditPage)
}

export type { AuditEntry }
