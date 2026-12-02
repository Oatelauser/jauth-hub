<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields } from '../api/authorization'
import { confirmRegistrationEmail } from '../api/registration'
import { messages } from '../locales/messages'

const copy = messages.auth.registration
const token = ref<string | null>(null)
const heading = ref<HTMLElement>()
const busy = ref(false)
const created = ref(false)
const issue = ref('')

function readVerificationProof() {
  const hash = window.location.hash
  const proof = new URLSearchParams(hash.slice(1)).get('token')
  if (hash) window.history.replaceState(null, '', window.location.pathname)
  token.value = proof && proof.length <= 256 ? proof : null
  busy.value = false
  created.value = false
  issue.value = token.value ? '' : copy.errors.invalid_verification
}

async function confirm() {
  const proof = token.value
  if (!proof || busy.value) return
  busy.value = true
  issue.value = ''
  const csrf = await getCsrfFields()
  if (token.value !== proof) return
  if (!csrf.ok) {
    busy.value = false
    issue.value = copy.errors.unreachable
    return
  }
  const result = await confirmRegistrationEmail(csrf.data, proof)
  if (token.value !== proof) return
  busy.value = false
  if (!result.ok) {
    issue.value = copy.errors[result.issue]
    if (result.issue !== 'unreachable') token.value = null
    return
  }
  if (result.status === 'created') {
    token.value = null
    created.value = true
    await nextTick()
    heading.value?.focus()
    return
  }
  issue.value = copy.errors.unreachable
}

readVerificationProof()
onMounted(() => window.addEventListener('hashchange', readVerificationProof))
onBeforeUnmount(() => window.removeEventListener('hashchange', readVerificationProof))
</script>

<template>
  <section class="flow-card" aria-labelledby="verify-registration-title">
    <h1 id="verify-registration-title" ref="heading" class="flow-title" tabindex="-1">
      {{ created ? copy.createdTitle : copy.verifyTitle }}
    </h1>
    <p v-if="issue" class="flow-message" data-tone="error" role="alert">{{ issue }}</p>
    <p v-if="created" class="flow-intro">{{ copy.createdNote }}</p>
    <p v-else-if="token" class="flow-intro">{{ copy.verifyNote }}</p>
    <div class="flow-actions">
      <a class="flow-link verify-back" href="/login">
        {{ created ? copy.signIn : messages.auth.returnToLogin }}
      </a>
      <ElButton v-if="token" class="flow-button" type="primary" :disabled="busy" @click="confirm">
        {{ busy ? copy.submitting : copy.verify }}
      </ElButton>
    </div>
  </section>
</template>

<style scoped>
.verify-back {
  margin-inline-end: auto;
}
</style>
