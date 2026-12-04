<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getAccountDeletion, requestAccountDeletion } from '../api/accountLifecycle'
import type { PortalIssue } from '../api/portal'
import { accountLifecycleMessages, formatAccountDate } from '../locales/accountLifecycle'
import { messages } from '../locales/messages'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import '../styles/developer.css'
import '../styles/account-workspace.css'

const { common, self: copy } = accountLifecycleMessages['zh-CN']
const loading = ref(true)
const busy = ref(false)
const issue = ref<PortalIssue>()
const actionIssue = ref<PortalIssue>()
const confirmation = ref<PortalDialogState>()
const status = ref<Awaited<ReturnType<typeof getAccountDeletion>>>()
const stateNotice = ref<HTMLElement>()

async function load() {
  loading.value = true
  issue.value = undefined
  const result = await getAccountDeletion()
  status.value = result
  if (!result.ok) issue.value = result.issue
  loading.value = false
}

function confirm() {
  if (busy.value) return
  actionIssue.value = undefined
  confirmation.value = { type: 'confirm', name: '', title: copy.confirmTitle, detail: copy.confirmDetail, confirm: copy.confirm, danger: true }
}

function dismiss() {
  if (!busy.value) confirmation.value = undefined
}

async function submit() {
  if (busy.value || !confirmation.value) return
  busy.value = true
  const result = await requestAccountDeletion()
  busy.value = false
  if (!result.ok) {
    actionIssue.value = result.issue
    return
  }
  confirmation.value = undefined
  status.value = result
  await nextTick()
  stateNotice.value?.focus()
}

onMounted(load)
</script>

<template>
  <section class="account-settings flow-card" aria-labelledby="account-deletion-title">
    <h1 id="account-deletion-title" class="flow-title">{{ copy.title }}</h1>
    <a class="flow-link" href="/account/security">{{ copy.back }}</a>
    <p v-if="loading" class="flow-message" role="status">{{ common.waiting }}</p>
    <template v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ common.errors[issue] }}</p>
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="issue !== 'forbidden'" class="flow-button secondary-button" @click="load">{{ common.retry }}</ElButton>
    </template>
    <template v-else-if="status?.ok">
      <template v-if="status.data.state === 'NONE'">
        <p class="flow-intro">{{ copy.intro }}</p>
        <div class="flow-actions">
          <ElButton class="flow-button secondary-button" aria-haspopup="dialog" @click="confirm">{{ copy.request }}</ElButton>
        </div>
      </template>
      <template v-else>
        <p ref="stateNotice" class="flow-message" tabindex="-1" role="status">
          {{ status.data.state === 'REQUESTED' ? copy.received : status.data.state === 'PROCESSING' ? copy.processing : copy.completed }}
        </p>
        <p v-if="status.data.requestedAt" class="flow-help">
          {{ copy.requestedAt }} <time :datetime="status.data.requestedAt">{{ formatAccountDate(status.data.requestedAt) }}</time>
        </p>
      </template>
    </template>
    <PortalActionDialog
      :state="confirmation" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? common.errors[actionIssue] : undefined"
      @confirm="submit" @dismiss="dismiss"
    />
  </section>
</template>
