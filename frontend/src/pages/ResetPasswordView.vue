<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { completePasswordReset, getRecoveryPolicy, isResetToken } from '../api/recovery'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import NewPasswordFields from './NewPasswordFields.vue'

const recovery = recoveryMessages['zh-CN']
const copy = recovery.reset
const token = ref<string>()
const manual = ref(false)
const loading = ref(false)
const busy = ref(false)
const issue = ref('')
let linkVersion = 0

function readResetLink() {
  const fragment = window.location.hash
  if (!fragment) return
  const proof = new URLSearchParams(fragment.slice(1)).get('token')
  window.history.replaceState(window.history.state, '', window.location.pathname)
  token.value = isResetToken(proof) ? proof : undefined
  issue.value = token.value ? '' : recovery.errors.invalid_challenge
  linkVersion++
}

async function loadPolicy() {
  loading.value = true
  const policy = await getRecoveryPolicy()
  manual.value = policy.ok && policy.data.mode === 'intranet'
  loading.value = false
}

async function resetPassword(event: SubmitEvent) {
  if (!(event.currentTarget instanceof HTMLFormElement) || busy.value) return
  const form = event.currentTarget
  const fields = new FormData(form)
  const proof = token.value ?? String(fields.get('token') ?? '').trim()
  const password = String(fields.get('newPassword') ?? '')
  if (!isResetToken(proof)) {
    issue.value = recovery.errors.invalid_challenge
    return
  }
  if (password !== fields.get('repeatPassword')) {
    issue.value = recovery.password.mismatch
    return
  }
  busy.value = true
  issue.value = ''
  const version = linkVersion
  const result = await completePasswordReset(proof, password)
  busy.value = false
  form.reset()
  if (version !== linkVersion) return
  if (result.ok) {
    token.value = undefined
    window.location.replace('/login?password=changed')
  } else {
    issue.value = recovery.errors[result.issue]
    if (result.issue === 'invalid_challenge') token.value = undefined
  }
}

readResetLink()
onMounted(() => {
  if (!token.value) void loadPolicy()
  window.addEventListener('hashchange', readResetLink)
})
onBeforeUnmount(() => window.removeEventListener('hashchange', readResetLink))
</script>

<template>
  <section class="flow-card" aria-labelledby="reset-password-title">
    <h1 id="reset-password-title" class="flow-title">{{ copy.title }}</h1>
    <p v-if="issue" class="flow-message" data-tone="error" role="alert">{{ issue }}</p>
    <p v-if="loading" class="flow-message" role="status">{{ recovery.loading }}</p>
    <template v-else-if="token || manual">
      <p class="flow-intro">{{ copy.intro }}</p>
      <form class="flow-form" method="post" @submit.prevent="resetPassword">
        <template v-if="!token">
          <label class="flow-label" for="password-reset-code">{{ copy.token }}</label>
          <input
            id="password-reset-code" class="flow-input recovery-code" type="text" name="token"
            autocomplete="off" autocapitalize="none" spellcheck="false" maxlength="43" required
          >
        </template>
        <NewPasswordFields />
        <div class="flow-actions">
          <ElButton class="flow-button" type="primary" native-type="submit" :disabled="busy">
            {{ busy ? recovery.password.saving : copy.submit }}
          </ElButton>
        </div>
      </form>
    </template>
    <p v-else-if="!issue" class="flow-intro">{{ copy.tokenMissing }}</p>
    <div class="flow-actions recovery-choices">
      <a class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      <a class="flow-link" href="/password/forgot">{{ copy.getLink }}</a>
    </div>
  </section>
</template>

<style scoped>
.recovery-code {
  margin-block-end: var(--space-xs);
  font-family: ui-monospace, monospace;
}

.recovery-choices {
  justify-content: space-between;
}
</style>
