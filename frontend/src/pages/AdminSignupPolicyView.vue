<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { changeSignupPolicy, getSignupPolicy, signupKinds, type SignupKind, type SignupPolicy } from '../api/signupPolicy'
import type { PortalIssue } from '../api/portal'
import { adminMessages } from '../locales/admin'
import { messages } from '../locales/messages'
import { signupPolicyCopy as copy } from '../locales/signupPolicy'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import '../styles/developer.css'
import '../styles/admin.css'

const errors = adminMessages['zh-CN'].errors
const policy = ref<SignupPolicy>()
const loading = ref(true)
const busy = ref(false)
const issue = ref<PortalIssue>()
const actionIssue = ref<PortalIssue>()
const notice = ref(false)
const action = ref<{ kind: SignupKind; enabled: boolean; version: number }>()

const dialog = computed<PortalDialogState | undefined>(() => {
  const current = action.value
  if (!current) return
  const title = current.enabled ? copy.enable : copy.disable
  return {
    type: 'confirm',
    title,
    name: copy[current.kind],
    detail: current.enabled ? copy.enableDetail : copy.disableDetail,
    confirm: title,
    danger: !current.enabled,
  }
})

async function load() {
  issue.value = undefined
  loading.value = true
  const result = await getSignupPolicy()
  if (result.ok) policy.value = result.data
  else issue.value = result.issue
  loading.value = false
}

function propose(kind: SignupKind) {
  const current = policy.value?.signup
  if (!current || current[kind].source !== 'database') return
  actionIssue.value = undefined
  notice.value = false
  action.value = { kind, enabled: !current[kind].enabled, version: current.version }
}

async function confirm() {
  const change = action.value
  if (!change || busy.value) return
  busy.value = true
  const result = await changeSignupPolicy(change.kind, change.enabled, change.version)
  if (result.ok) {
    policy.value = result.data
    notice.value = true
    action.value = undefined
  } else {
    actionIssue.value = result.issue
  }
  busy.value = false
}

onMounted(load)
</script>

<template>
  <section class="developer-workspace" aria-labelledby="signup-policy-title">
    <a class="flow-link developer-back" href="/admin/catalog">{{ adminMessages['zh-CN'].title }}</a>
    <header class="developer-header">
      <div>
        <h1 id="signup-policy-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
      <ElButton v-if="!loading && !issue" class="flow-button secondary-button" :disabled="busy" @click="load">
        {{ copy.loadAgain }}
      </ElButton>
    </header>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ errors[issue] }}</p>
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="issue !== 'forbidden'" class="flow-button secondary-button" @click="load">
        {{ messages.auth.retry }}
      </ElButton>
    </div>
    <template v-else-if="policy">
      <p v-if="notice" class="flow-message" role="status">{{ copy.changesSaved }}</p>
      <ul class="admin-records">
        <li v-for="kind in signupKinds" :key="kind" class="admin-record">
          <span class="admin-record-identity">
            <strong>{{ copy[kind] }}</strong>
            <small>{{ copy[policy.signup[kind].source] }}</small>
          </span>
          <span>{{ policy.signup[kind].enabled ? copy.enabled : copy.disabled }}</span>
          <ElButton v-if="policy.signup[kind].source === 'database'" class="flow-button secondary-button"
            :aria-label="(policy.signup[kind].enabled ? copy.disable : copy.enable) + ' · ' + copy[kind]"
            :disabled="busy" @click="propose(kind)"
          >{{ policy.signup[kind].enabled ? copy.disable : copy.enable }}</ElButton>
        </li>
      </ul>
      <dl class="developer-record-fields admin-section">
        <div>
          <dt>{{ copy.emailTitle }}</dt>
          <dd>{{ policy.emailRequired ? copy.emailRequired : copy.emailOptional }}</dd>
          <dd>{{ copy.deployment }}</dd>
        </div>
        <div>
          <dt>{{ copy.developerTitle }}</dt>
          <dd>{{ policy.developersOpen ? copy.developersOpen : copy.developersRestricted }}</dd>
          <dd>{{ copy.deployment }}</dd>
        </div>
      </dl>
    </template>
    <PortalActionDialog :state="dialog" :busy="busy" :issue="actionIssue"
      @dismiss="action = undefined" @confirm="confirm"
    />
  </section>
</template>
