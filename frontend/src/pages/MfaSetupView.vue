<script setup lang="ts">
import { defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  enrollMfa,
  getCsrfFields,
  getMfaInteraction,
  startMfaSetup,
  type CsrfFields,
  type MfaInteraction,
  type MfaSetup,
} from '../api/authorization'
import { messages } from '../locales/messages'
import RecoveryCodesPanel from './RecoveryCodesPanel.vue'

const MfaQr = defineAsyncComponent(() => import('./MfaQr.vue'))
const copy = messages.auth.mfa
const interaction = ref<MfaInteraction>()
const csrf = ref<CsrfFields>()
const setup = ref<MfaSetup>()
const codes = ref<string[]>([])
const codeInput = ref<HTMLInputElement>()
const title = ref<HTMLElement>()
const loading = ref(true)
const issue = ref<'expired' | 'unreachable'>()
const actionError = ref('')
const copyStatus = ref('')
const busy = ref<'start' | 'enroll' | 'cancel'>()
const accountLink = ref(false)

async function loadSetup() {
  loading.value = true
  issue.value = undefined
  actionError.value = ''
  setup.value = undefined
  const [state, fields] = await Promise.all([getMfaInteraction(), getCsrfFields()])
  accountLink.value = fields.ok && fields.data.authenticated
  if (state.ok && fields.ok) {
    if (state.data.stage === 'challenge') {
      window.location.replace('/auth/mfa')
      return
    }
    interaction.value = state.data
    csrf.value = fields.data
  } else {
    issue.value = (!state.ok && state.issue === 'unreachable') || (!fields.ok && fields.issue === 'unreachable')
      ? 'unreachable' : 'expired'
  }
  loading.value = false
}

async function readKey() {
  if (!csrf.value || !interaction.value || busy.value) return
  busy.value = 'start'
  actionError.value = ''
  const result = await startMfaSetup(csrf.value, interaction.value.interactionId)
  busy.value = undefined
  if (result.ok) {
    setup.value = result.data
    return
  }
  showWriteError(result.issue)
}

async function enableMfa(event: SubmitEvent) {
  if (!csrf.value || !interaction.value || !setup.value || !codeInput.value || busy.value) return
  busy.value = 'enroll'
  actionError.value = ''
  const target = interaction.value
  const code = new FormData(event.currentTarget as HTMLFormElement).get('code')
  if (typeof code !== 'string') {
    busy.value = undefined
    return
  }
  const result = await enrollMfa(csrf.value, target.interactionId, setup.value.setupId, code)
  busy.value = undefined
  if (!result.ok) {
    showWriteError(result.issue)
    if (result.issue === 'bad_code') {
      await nextTick()
      codeInput.value?.select()
    }
    return
  }
  codes.value = result.data.recoveryCodes
  setup.value = undefined
  interaction.value = { ...target, stage: 'recovery-codes' }
  await nextTick()
  title.value?.focus()
}

function showWriteError(reason: 'bad_code' | 'expired' | 'unauthorized' | 'unreachable' | 'rate_limited') {
  switch (reason) {
    case 'bad_code':
      actionError.value = copy.errors.badSetupCode
      break
    case 'rate_limited':
      actionError.value = copy.errors.rate_limited
      break
    default:
      setup.value = undefined
      issue.value = reason === 'unreachable' ? 'unreachable' : 'expired'
  }
}

async function copyKey() {
  if (!setup.value) return
  try {
    await navigator.clipboard.writeText(setup.value.secret)
    copyStatus.value = copy.copied
  } catch {
    copyStatus.value = copy.copyFailed
  }
}

function cancel(event: SubmitEvent) {
  if (busy.value || !interaction.value) {
    event.preventDefault()
    return
  }
  busy.value = 'cancel'
}

function clearSecrets() {
  setup.value = undefined
  codes.value = []
}

onMounted(() => {
  window.addEventListener('pagehide', clearSecrets)
  void loadSetup()
})
onBeforeUnmount(() => window.removeEventListener('pagehide', clearSecrets))
</script>

<template>
  <section class="flow-card" aria-labelledby="mfa-setup-title">
    <h1 id="mfa-setup-title" ref="title" class="flow-title" tabindex="-1">
      {{ interaction?.stage === 'recovery-codes' ? copy.recoveryTitle : copy.setupTitle }}
    </h1>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadSetup">
        {{ copy.checkStatus }}
      </ElButton>
      <a v-else-if="accountLink" class="flow-link" href="/account/connections">{{ copy.backToSettings }}</a>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>
    <template v-else-if="interaction && csrf">
      <RecoveryCodesPanel
        v-if="interaction.stage === 'recovery-codes'"
        :codes="codes"
        :csrf="csrf"
        :interaction-id="interaction.interactionId"
      />
      <template v-else>
        <p class="flow-intro">{{ interaction.stage === 'required-setup' ? copy.requiredIntro : copy.settingsIntro }}</p>
        <p v-if="actionError" class="flow-message" data-tone="error" role="alert">{{ actionError }}</p>

        <template v-if="setup">
          <p class="flow-help">{{ copy.setupIntro }}</p>
          <div class="setup-key">
            <MfaQr :uri="setup.uri" :label="copy.qrLabel" />
            <div class="manual-key">
              <strong>{{ copy.setupKey }}</strong>
              <code class="manual-value">{{ setup.secret }}</code>
              <p class="flow-help">{{ copy.manualHint }}</p>
              <ElButton class="flow-button secondary-button" @click="copyKey">{{ copy.copyKey }}</ElButton>
              <p v-if="copyStatus" class="flow-help" role="status">{{ copyStatus }}</p>
            </div>
          </div>
          <form class="flow-form" @submit.prevent="enableMfa">
            <label class="flow-label" for="mfa-setup-code">{{ copy.code }}</label>
            <input
              id="mfa-setup-code"
              ref="codeInput"
              class="flow-input"
              name="code"
              autocomplete="one-time-code"
              inputmode="numeric"
              pattern="[0-9]{6}"
              maxlength="6"
              required
            >
            <div class="flow-actions">
              <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!busy">
                {{ busy === 'enroll' ? copy.submitting : copy.enroll }}
              </ElButton>
            </div>
          </form>
        </template>
        <ElButton v-else class="flow-button" type="primary" :disabled="!!busy" @click="readKey">
          {{ busy === 'start' ? copy.submitting : copy.showKey }}
        </ElButton>
        <form method="post" action="/api/session/mfa/cancel" @submit="cancel">
          <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
          <input type="hidden" name="interactionId" :value="interaction.interactionId">
          <button type="submit" class="flow-link text-button" :aria-disabled="!!busy">
            {{ busy === 'cancel' ? copy.submitting : copy.cancel }}
          </button>
        </form>
      </template>
    </template>
  </section>
</template>

<style scoped>
.setup-key {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 10rem), 1fr));
  align-items: start;
  gap: var(--space-sm);
  margin-block: var(--space-sm);
  padding: var(--space-sm);
  background: var(--color-muted-surface);
  border-radius: var(--radius-control);
}

.manual-key {
  display: grid;
  justify-items: start;
  min-width: 0;
  gap: var(--space-2xs);
}

.manual-value {
  user-select: all;
  overflow-wrap: anywhere;
  font-size: 0.9375rem;
}
</style>
