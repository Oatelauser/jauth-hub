<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getDeveloperContext } from '../api/developer'
import type { PortalIssue } from '../api/portal'
import { findRecoveryTarget, issueIntranetPasswordReset, resetAccountMfa, type RecoveryTarget } from '../api/recovery'
import { adminMessages } from '../locales/admin'
import { accountLifecycleMessages } from '../locales/accountLifecycle'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import '../styles/developer.css'

type RecoveryAction = 'issuePassword' | 'resetMfa'
const recovery = recoveryMessages['zh-CN']
const copy = recovery.admin
const username = ref('')
const target = ref<RecoveryTarget>()
const loading = ref(true)
const searching = ref(false)
const busy = ref(false)
const accessIssue = ref<PortalIssue>()
const searchIssue = ref<PortalIssue>()
const actionIssue = ref<PortalIssue>()
const action = ref<RecoveryAction>()
const secret = shallowRef<PortalDialogState>()
const resetDone = ref(false)
const resetNotice = ref<HTMLElement>()
const canIssue = computed(() => target.value?.hasPassword && target.value.intranetRecovery)
const dialog = computed<PortalDialogState | undefined>(() => {
  if (secret.value) return secret.value
  if (!action.value || !target.value) return undefined
  return { type: 'confirm', name: target.value.username, ...copy[action.value], danger: action.value === 'resetMfa' }
})

async function loadAccess() {
  loading.value = true
  accessIssue.value = undefined
  const result = await getDeveloperContext()
  if (!result.ok) accessIssue.value = result.issue
  else if (!result.data.admin) accessIssue.value = 'forbidden'
  loading.value = false
}

function clearSearch() {
  target.value = undefined
  searchIssue.value = undefined
  resetDone.value = false
}

async function lookup() {
  const exactName = username.value.trim()
  if (!exactName || searching.value || busy.value) return
  clearSearch()
  searching.value = true
  const result = await findRecoveryTarget(exactName)
  searching.value = false
  if (username.value.trim() !== exactName) return
  if (result.ok) target.value = result.data
  else searchIssue.value = result.issue
}

function startAction(operation: RecoveryAction) {
  if (!target.value || busy.value) return
  actionIssue.value = undefined
  resetDone.value = false
  action.value = operation
}

function dismiss() {
  if (busy.value) return
  secret.value = undefined
  action.value = undefined
  actionIssue.value = undefined
}

async function runAction() {
  const account = target.value
  if (!account || !action.value || busy.value) return
  busy.value = true
  actionIssue.value = undefined
  if (action.value === 'issuePassword') {
    const result = await issueIntranetPasswordReset(account.id)
    if (result.ok) {
      action.value = undefined
      secret.value = { type: 'secret', name: account.username, value: result.data.token, labels: copy.token }
    } else actionIssue.value = result.issue
  } else {
    const result = await resetAccountMfa(account.id)
    if (result.ok) {
      action.value = undefined
      target.value = { ...account, mfaEnrolled: false }
      resetDone.value = true
    } else actionIssue.value = result.issue
  }
  busy.value = false
  if (resetDone.value) {
    await nextTick()
    resetNotice.value?.focus()
  }
}

function clearSecret() {
  secret.value = undefined
}

onMounted(() => {
  void loadAccess()
  window.addEventListener('pagehide', clearSecret)
})
onBeforeUnmount(() => window.removeEventListener('pagehide', clearSecret))
</script>

<template>
  <section class="flow-card" aria-labelledby="account-recovery-admin-title">
    <h1 id="account-recovery-admin-title" class="flow-title">{{ copy.title }}</h1>
    <nav class="recovery-navigation" :aria-label="copy.title">
      <a class="flow-link" href="/account/connections">{{ recovery.password.back }}</a>
      <a v-if="!loading && !accessIssue" class="flow-link" href="/admin/catalog">{{ adminMessages['zh-CN'].title }}</a>
      <a v-if="!loading && !accessIssue" class="flow-link" href="/admin/accounts">{{ accountLifecycleMessages['zh-CN'].admin.title }}</a>
    </nav>
    <p v-if="loading" class="flow-message" role="status">{{ recovery.loading }}</p>
    <template v-else-if="accessIssue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[accessIssue] }}</p>
      <a v-if="accessIssue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="accessIssue === 'unavailable'" class="flow-button secondary-button" @click="loadAccess">
        {{ recovery.retry }}
      </ElButton>
    </template>
    <template v-else>
      <p class="flow-intro">{{ copy.intro }}</p>
      <form class="flow-form" method="post" @submit.prevent="lookup">
        <label class="flow-label" for="recovery-username">{{ copy.username }}</label>
        <div class="recovery-search">
          <input
            id="recovery-username" v-model="username" class="flow-input" autocomplete="off" autocapitalize="none"
            maxlength="128" spellcheck="false" :disabled="busy" required @input="clearSearch"
          >
          <ElButton class="flow-button" type="primary" native-type="submit" :disabled="searching || busy">
            {{ searching ? copy.searching : copy.search }}
          </ElButton>
        </div>
      </form>
      <p v-if="searchIssue" class="flow-message" data-tone="error" role="alert">
        {{ copy.errors[searchIssue] }}
        <a v-if="searchIssue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
      </p>
      <section v-if="target" class="recovery-target" aria-labelledby="recovery-target-heading">
        <h2 id="recovery-target-heading">{{ copy.subject }}</h2>
        <p class="recovery-username">{{ target.username }}</p>
        <dl class="recovery-state">
          <div><dt>{{ copy.password }}</dt><dd>{{ target.hasPassword ? copy.active : copy.inactive }}</dd></div>
          <div><dt>{{ copy.authenticator }}</dt><dd>{{ target.mfaEnrolled ? copy.active : copy.inactive }}</dd></div>
        </dl>
        <p v-if="resetDone" ref="resetNotice" class="flow-message" role="status" tabindex="-1">{{ copy.resetDone }}</p>
        <p v-if="target.hasPassword && !target.intranetRecovery" class="flow-help">
          {{ copy.emailPolicy }}
        </p>
        <p v-else-if="!canIssue && !target.mfaEnrolled && !resetDone" class="flow-help">{{ copy.noAction }}</p>
        <div v-if="canIssue || target.mfaEnrolled" class="flow-actions">
          <ElButton
            v-if="canIssue" class="flow-button secondary-button" aria-haspopup="dialog" :disabled="busy"
            @click="startAction('issuePassword')"
          >{{ copy.issuePassword.title }}</ElButton>
          <ElButton
            v-if="target.mfaEnrolled" class="flow-button secondary-button" aria-haspopup="dialog" :disabled="busy"
            @click="startAction('resetMfa')"
          >{{ copy.resetMfa.title }}</ElButton>
        </div>
      </section>
    </template>
    <PortalActionDialog
      :state="dialog" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? copy.errors[actionIssue] : undefined"
      @confirm="runAction" @dismiss="dismiss"
    />
  </section>
</template>

<style scoped>
.recovery-navigation,
.recovery-search {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-xs);
  align-items: center;
}

.recovery-navigation {
  margin-block: var(--space-xs) var(--space-sm);
}

.recovery-search > .flow-input {
  flex: 1 1 min(100%, 12rem);
}

.recovery-search > .flow-button {
  margin: 0;
}

.recovery-target {
  margin-block-start: var(--space-md);
  padding-block-start: var(--space-sm);
  border-block-start: 1px solid var(--color-border);
}

.recovery-target h2 {
  margin: 0;
  color: var(--color-muted);
  font-size: 0.9rem;
}

.recovery-username {
  margin-block: var(--space-2xs) var(--space-sm);
  font-size: 1.25rem;
  font-weight: 650;
  overflow-wrap: anywhere;
}

.recovery-state {
  margin: 0 0 var(--space-sm);
}

.recovery-state > div {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: var(--space-xs);
  padding-block: var(--space-2xs);
  border-block-end: 1px solid var(--color-border);
}

.recovery-state dd {
  margin: 0;
  color: var(--color-muted);
}
</style>
