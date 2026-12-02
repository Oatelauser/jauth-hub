<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getMfaAccount, type CsrfFields, type MfaAccount } from '../api/authorization'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import PortalReloginButton from './PortalReloginButton.vue'

defineProps<{ csrf: CsrfFields }>()
const copy = messages.auth.mfa
const recovery = recoveryMessages['zh-CN']
const result = new URLSearchParams(window.location.search).get('mfa')
const initialError = result === 'password' || result === 'unavailable' || result === 'rate_limited'
  ? copy.errors[result] : result === 'reauth' ? recovery.errors.reauth_required : undefined
const account = ref<MfaAccount>()
const setupButton = ref<InstanceType<typeof ElButton>>()
const password = ref<HTMLInputElement>()
const confirm = ref<InstanceType<typeof ElButton>>()
const editing = ref(result === 'password')
const loading = ref(true)
const issue = ref<'expired' | 'unreachable'>()
const submitting = ref(false)

async function loadAccount() {
  loading.value = true
  issue.value = undefined
  const state = await getMfaAccount()
  if (state.ok) account.value = state.data
  else issue.value = state.issue === 'unreachable' ? 'unreachable' : 'expired'
  loading.value = false
  await nextTick()
  if (editing.value) focusConfirmation()
}

async function start() {
  editing.value = true
  await nextTick()
  focusConfirmation()
}

function focusConfirmation() {
  const target = password.value ?? confirm.value?.ref
  target?.focus()
}

async function cancel() {
  editing.value = false
  await nextTick()
  setupButton.value?.ref?.focus()
}

function submit(event: SubmitEvent) {
  if (submitting.value || !editing.value) {
    event.preventDefault()
    return
  }
  submitting.value = true
}

onMounted(loadAccount)
</script>

<template>
  <section class="mfa-settings" aria-labelledby="mfa-settings-title">
    <h2 id="mfa-settings-title">{{ copy.settingsTitle }}</h2>
    <p v-if="loading" class="flow-help" role="status">{{ copy.loading }}</p>
    <template v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadAccount">
        {{ copy.checkStatus }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </template>
    <template v-else-if="account">
      <div v-if="initialError" class="flow-message" data-tone="error" role="alert">
        {{ initialError }}
        <PortalReloginButton v-if="result === 'reauth'" />
      </div>
      <p v-if="account.enrolled" class="flow-help" role="status">{{ copy.enrolled }}</p>
      <template v-else>
        <p class="flow-help">{{ copy.settingsIntro }}</p>
        <ElButton
          v-if="!editing"
          ref="setupButton"
          class="flow-button secondary-button"
          @click="start"
        >{{ copy.start }}</ElButton>
        <form v-else class="flow-form" method="post" action="/api/account/mfa/start" @submit="submit">
          <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
          <template v-if="account.canConfirmWithPassword">
            <label class="flow-label" for="setup-mfa-password">{{ copy.password }}</label>
            <input
              id="setup-mfa-password" ref="password" class="flow-input" type="password" name="password"
              autocomplete="current-password" maxlength="256" required
            >
          </template>
          <div class="flow-actions">
            <ElButton class="flow-button secondary-button" :disabled="submitting" @click="cancel">{{ copy.cancel }}</ElButton>
            <ElButton ref="confirm" class="flow-button" type="primary" native-type="submit" :aria-disabled="submitting">
              {{ submitting ? copy.submitting : account.canConfirmWithPassword ? copy.confirmPassword : copy.start }}
            </ElButton>
          </div>
        </form>
      </template>
    </template>
  </section>
</template>

<style scoped>
.mfa-settings {
  display: grid;
  gap: var(--space-xs);
  justify-items: start;
  margin-block: var(--space-md) var(--space-xs);
  padding-block: var(--space-sm);
  border-block: 1px solid var(--color-border);
}

.mfa-settings h2 {
  margin: 0;
  font-size: 1.125rem;
}

.mfa-settings .flow-form {
  width: 100%;
}
</style>
