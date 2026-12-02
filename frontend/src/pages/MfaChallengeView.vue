<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, getMfaInteraction, type CsrfFields, type MfaInteraction } from '../api/authorization'
import { messages } from '../locales/messages'

const copy = messages.auth.mfa
const params = new URLSearchParams(window.location.search)
const error = params.get('error')
const initialError = error === 'bad_code' || error === 'expired' || error === 'unavailable' || error === 'rate_limited'
  ? copy.errors[error] : undefined
const method = ref<'totp' | 'recovery'>(params.get('method') === 'recovery' ? 'recovery' : 'totp')
const codeField = ref<HTMLInputElement>()
const interaction = ref<MfaInteraction>()
const csrf = ref<CsrfFields>()
const loading = ref(true)
const issue = ref<'expired' | 'unreachable'>()
const submitting = ref<'verify' | 'cancel'>()

async function loadChallenge() {
  loading.value = true
  issue.value = undefined
  const [state, fields] = await Promise.all([getMfaInteraction(), getCsrfFields()])
  if (state.ok && fields.ok) {
    if (state.data.stage !== 'challenge') {
      window.location.replace('/auth/mfa/setup')
      return
    }
    interaction.value = state.data
    csrf.value = fields.data
  } else {
    issue.value = (!state.ok && state.issue === 'unreachable') || (!fields.ok && fields.issue === 'unreachable')
      ? 'unreachable' : 'expired'
  }
  loading.value = false
  await nextTick()
  codeField.value?.focus()
}

async function switchMethod() {
  method.value = method.value === 'totp' ? 'recovery' : 'totp'
  await nextTick()
  codeField.value?.focus()
}

function submit(event: SubmitEvent, action: 'verify' | 'cancel') {
  if (submitting.value || !interaction.value || !csrf.value) {
    event.preventDefault()
    return
  }
  submitting.value = action
}

onMounted(loadChallenge)
</script>

<template>
  <section class="flow-card" aria-labelledby="mfa-title">
    <h1 id="mfa-title" class="flow-title">{{ copy.challengeTitle }}</h1>
    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadChallenge">
        {{ copy.checkStatus }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>
    <template v-else-if="interaction && csrf">
      <p id="mfa-intro" class="flow-intro">{{ method === 'totp' ? copy.challengeIntro : copy.recoveryIntro }}</p>
      <p v-if="initialError" class="flow-message" data-tone="error" role="alert">{{ initialError }}</p>
      <form class="flow-form" method="post" action="/api/session/mfa/verify" @submit="submit($event, 'verify')">
        <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
        <input type="hidden" name="interactionId" :value="interaction.interactionId">
        <input type="hidden" name="method" :value="method">
        <label class="flow-label" for="mfa-code">{{ method === 'totp' ? copy.code : copy.recoveryCode }}</label>
        <input
          id="mfa-code"
          :key="method"
          ref="codeField"
          name="code"
          class="flow-input"
          :inputmode="method === 'totp' ? 'numeric' : 'text'"
          :pattern="method === 'totp' ? '[0-9]{6}' : undefined"
          :maxlength="method === 'totp' ? 6 : 64"
          :autocomplete="method === 'totp' ? 'one-time-code' : 'off'"
          autocapitalize="none"
          spellcheck="false"
          aria-describedby="mfa-intro"
          required
        >
        <div class="flow-actions">
          <ElButton class="flow-button secondary-button" :disabled="!!submitting" @click="switchMethod">
            {{ method === 'totp' ? copy.useRecovery : copy.useAuthenticator }}
          </ElButton>
          <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!submitting">
            {{ submitting === 'verify' ? copy.submitting : copy.verify }}
          </ElButton>
        </div>
      </form>
      <form method="post" action="/api/session/mfa/cancel" @submit="submit($event, 'cancel')">
        <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
        <input type="hidden" name="interactionId" :value="interaction.interactionId">
        <button type="submit" class="flow-link text-button" :aria-disabled="!!submitting">
          {{ submitting === 'cancel' ? copy.submitting : copy.cancelSignIn }}
        </button>
      </form>
    </template>
  </section>
</template>
