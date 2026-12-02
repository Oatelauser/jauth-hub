<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  changeManagedAccount, getManagedAccount, getManagedAccounts,
  type AccountDetail, type DeletionFilter, type LifecycleAction, type ManagedAccount,
} from '../api/accountLifecycle'
import type { PortalIssue } from '../api/portal'
import { accountLifecycleMessages } from '../locales/accountLifecycle'
import { adminMessages } from '../locales/admin'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import { auditMessages } from '../locales/securityAudit'
import AdminAccountDetails from './AdminAccountDetails.vue'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import '../styles/developer.css'
import '../styles/account-lifecycle.css'

const { common, admin: copy } = accountLifecycleMessages['zh-CN']
const search = ref('')
const filter = ref<DeletionFilter>('')
const appliedQuery = ref('')
const appliedFilter = ref<DeletionFilter>('')
const accounts = ref<ManagedAccount[]>([])
const loading = ref(false)
const loaded = ref(false)
const listIssue = ref<PortalIssue>()
const selected = ref<string>()
const detail = ref<AccountDetail>()
const loadingDetail = ref(false)
const detailIssue = ref<PortalIssue>()
const detailRegion = ref<HTMLElement>()
const busy = ref(false)
const notice = ref('')
const noticeElement = ref<HTMLElement>()
const action = ref<LifecycleAction>()
const actionIssue = ref<PortalIssue>()
let selectionVersion = 0

const confirmation = computed<PortalDialogState | undefined>(() => {
  if (!action.value || !detail.value) return undefined
  const operation = action.value.operation
  const labels = copy.operations[operation]
  const name = 'app' in action.value ? action.value.app.name : detail.value.account.username ?? copy.deletedAccount
  const recipient = operation === 'transfer' ? action.value.recipient.username ?? action.value.recipient.id : ''
  return {
    type: 'confirm', name, ...labels,
    detail: labels.detail.replace('{recipient}', () => recipient),
    danger: operation !== 'enable',
  }
})

async function loadAccounts() {
  if (loading.value) return
  loading.value = true
  listIssue.value = undefined
  const result = await getManagedAccounts(appliedQuery.value, appliedFilter.value)
  loading.value = false
  if (result.ok) {
    accounts.value = result.data
    loaded.value = true
  } else {
    listIssue.value = result.issue
    accounts.value = []
    if (result.issue === 'login' || result.issue === 'forbidden') {
      loaded.value = false
      selected.value = undefined
      detail.value = undefined
    }
  }
}

function searchAccounts() {
  if (loading.value || busy.value) return
  appliedQuery.value = search.value.trim()
  appliedFilter.value = filter.value
  void loadAccounts()
}

async function loadDetail(accountId: string, focus = true) {
  const version = ++selectionVersion
  selected.value = accountId
  detail.value = undefined
  detailIssue.value = undefined
  loadingDetail.value = true
  const result = await getManagedAccount(accountId)
  if (version !== selectionVersion || selected.value !== accountId) return
  loadingDetail.value = false
  if (result.ok) {
    detail.value = result.data
    if (focus) {
      await nextTick()
      detailRegion.value?.querySelector<HTMLElement>('#account-detail-heading')?.focus()
    }
  } else detailIssue.value = result.issue
}

function selectAccount(accountId: string) {
  if (busy.value) return
  notice.value = ''
  void loadDetail(accountId)
}

function startAction(value: LifecycleAction) {
  if (busy.value) return
  notice.value = ''
  actionIssue.value = undefined
  action.value = value
}

function dismiss() {
  if (!busy.value) action.value = undefined
}

async function applyAction() {
  const current = action.value
  const id = detail.value?.account.id
  if (!current || !id || busy.value) return
  busy.value = true
  const result = await changeManagedAccount(id, current)
  if (result.ok) {
    action.value = undefined
    notice.value = result.data.status === 'APPLIED' ? copy.saved : copy.unchanged
    await Promise.all([loadDetail(id, false), loadAccounts()])
    await nextTick()
    noticeElement.value?.focus()
  } else actionIssue.value = result.issue
  busy.value = false
}

onMounted(loadAccounts)
</script>

<template>
  <section class="developer-workspace" aria-labelledby="managed-accounts-title">
    <nav class="account-nav developer-back" :aria-label="copy.title">
      <a href="/account/connections" class="flow-link">{{ adminMessages['zh-CN'].account }}</a>
      <a v-if="loaded" href="/admin/catalog" class="flow-link">{{ adminMessages['zh-CN'].title }}</a>
      <a v-if="loaded" href="/admin/recovery" class="flow-link">{{ recoveryMessages['zh-CN'].admin.title }}</a>
      <a v-if="loaded" href="/admin/audit" class="flow-link">{{ auditMessages['zh-CN'].title }}</a>
    </nav>
    <header class="developer-header">
      <div>
        <h1 id="managed-accounts-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
    </header>
    <form v-if="loaded" class="account-search" method="post" @submit.prevent="searchAccounts">
      <div>
        <label class="flow-label" for="managed-account-query">{{ copy.keyword }}</label>
        <input
          id="managed-account-query" v-model="search" class="flow-input" maxlength="96" spellcheck="false"
          autocapitalize="none" autocomplete="off" :disabled="busy"
        >
      </div>
      <div>
        <label class="flow-label" for="managed-account-filter">{{ copy.filter }}</label>
        <select id="managed-account-filter" v-model="filter" class="flow-input" :disabled="busy">
          <option value="">{{ copy.all }}</option>
          <option value="REQUESTED">{{ common.states.REQUESTED }}</option>
          <option value="PROCESSING">{{ common.states.PROCESSING }}</option>
        </select>
      </div>
      <ElButton class="flow-button" type="primary" native-type="submit" :disabled="loading || busy">
        {{ loading ? common.searching : common.search }}
      </ElButton>
    </form>
    <p v-if="notice" ref="noticeElement" class="flow-message" tabindex="-1" role="status">{{ notice }}</p>
    <div v-if="listIssue" class="flow-message" data-tone="error" role="alert">
      {{ listIssue === 'forbidden' ? copy.roleDenied : common.errors[listIssue] }}
      <a v-if="listIssue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="listIssue !== 'forbidden'" class="flow-button secondary-button" @click="loadAccounts">
        {{ common.retry }}
      </ElButton>
    </div>
    <div v-else class="account-split">
      <section aria-labelledby="managed-accounts-list-title">
        <h2 id="managed-accounts-list-title">{{ copy.results }}</h2>
        <p v-if="loading" class="flow-help" role="status">{{ common.waiting }}</p>
        <p v-else-if="!accounts.length" class="flow-help" role="status">{{ copy.noResults }}</p>
        <ul v-else class="account-lines">
          <li v-for="account in accounts" :key="account.id">
            <button class="account-candidate" type="button" :aria-pressed="selected === account.id" :disabled="busy" @click="selectAccount(account.id)">
              <strong>{{ account.username ?? copy.deletedAccount }}</strong>
              <span class="flow-help">
                {{ account.deletionState === 'NONE' ? (account.enabled ? copy.enabled : copy.disabled) : common.states[account.deletionState] }}
              </span>
            </button>
          </li>
        </ul>
      </section>
      <div ref="detailRegion" class="account-detail-region">
        <p v-if="loadingDetail" class="flow-help" role="status">{{ common.waiting }}</p>
        <div v-else-if="detailIssue" class="flow-message" data-tone="error" role="alert">
          {{ common.errors[detailIssue] }}
          <a v-if="detailIssue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
          <ElButton v-else-if="detailIssue !== 'forbidden' && selected" class="flow-button secondary-button" @click="loadDetail(selected)">
            {{ common.retry }}
          </ElButton>
        </div>
        <AdminAccountDetails v-else-if="detail" :detail="detail" :busy="busy" @action="startAction" />
        <p v-else class="flow-help">{{ copy.choose }}</p>
      </div>
    </div>
    <PortalActionDialog
      :state="confirmation" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? common.errors[actionIssue] : undefined"
      @dismiss="dismiss" @confirm="applyAction"
    />
  </section>
</template>
