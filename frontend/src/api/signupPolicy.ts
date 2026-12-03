import { isRecord } from './authorization'
import { requestPortal } from './portal'

export const signupKinds = ['local', 'external'] as const
export type SignupKind = typeof signupKinds[number]

interface SignupSetting {
  enabled: boolean
  source: 'database' | 'deployment'
}

export interface SignupPolicy {
  signup: Record<SignupKind, SignupSetting> & { version: number }
  emailRequired: boolean
  developersOpen: boolean
}

const path = '/api/admin/signup-policy'

function isSetting(value: unknown): value is SignupSetting {
  return isRecord(value)
    && typeof value.enabled === 'boolean'
    && (value.source === 'database' || value.source === 'deployment')
}

function isPolicy(value: unknown): value is SignupPolicy {
  return isRecord(value) && isRecord(value.signup)
    && isSetting(value.signup.local) && isSetting(value.signup.external)
    && typeof value.signup.version === 'number'
    && Number.isSafeInteger(value.signup.version) && value.signup.version >= 0
    && typeof value.emailRequired === 'boolean' && typeof value.developersOpen === 'boolean'
}

export function getSignupPolicy() {
  return requestPortal(path, isPolicy)
}

export function changeSignupPolicy(kind: SignupKind, enabled: boolean, expectedVersion: number) {
  return requestPortal(path, isPolicy, 'PUT', { kind, enabled, expectedVersion })
}
