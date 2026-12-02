<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getRecoveryPolicy, requestPasswordReset } from '../api/recovery'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'

const recovery = recoveryMessages['zh-CN']
const copy = recovery.forgot
const policy = ref<Awaited<ReturnType<typeof getRecoveryPolicy>>>()
const heading = ref<HTMLElement>()
const emailInput = ref<HTMLInputElement>()
const loading = ref(true)
const busy = ref(false)
const accepted = ref(false)
const issue = ref('')

async function loadPolicy() {
  loading.value = true
  issue.value = ''
  policy.value = await getRecoveryPolicy()
  loading.value = false
}

async function requestReset() {
  if (!emailInput.value || busy.value) return
  const email = emailInput.value.value.trim()
  if (!email || !emailInput.value.checkValidity()) {
    issue.value = recovery.errors.invalid_email
    return
  }
  busy.value = true
  issue.value = ''
  const result = await requestPasswordReset(email)
  busy.value = false
  if (result.ok) {
    accepted.value = true
    await nextTick()
    heading.value?.focus()
  } else {
    issue.value = result.issue === 'unavailable' ? copy.unavailable : recovery.errors[result.issue]
  }
}

async function useAnotherAddress() {
  accepted.value = false
  await nextTick()
  emailInput.value?.focus()
}

onMounted(loadPolicy)
</script>

<template>
  <section class="flow-card" aria-labelledby="forgot-password-title">
    <h1 id="forgot-password-title" ref="heading" class="flow-title" tabindex="-1">
      {{ accepted ? copy.acceptedTitle : copy.title }}
    </h1>
    <template v-if="accepted">
      <p class="flow-intro" role="status">{{ copy.accepted }}</p>
      <ElButton class="flow-button secondary-button" @click="useAnotherAddress">{{ copy.useAnother }}</ElButton>
    </template>
    <p v-else-if="loading" class="flow-message" role="status">{{ recovery.loading }}</p>
    <template v-else-if="policy?.ok && policy.data.mode === 'intranet'">
      <p class="flow-intro">{{ copy.intranet }}</p>
      <a class="flow-link" href="/password/reset">{{ copy.enterCode }}</a>
    </template>
    <template v-else-if="policy?.ok && policy.data.available">
      <p class="flow-intro">{{ copy.intro }}</p>
      <p v-if="issue" class="flow-message" data-tone="error" role="alert">{{ issue }}</p>
      <form class="flow-form" method="post" @submit.prevent="requestReset">
        <label class="flow-label" for="recovery-email">{{ copy.email }}</label>
        <input
          id="recovery-email" ref="emailInput" class="flow-input" type="email" name="email" autocomplete="email"
          autocapitalize="none" spellcheck="false" maxlength="254" required
        >
        <div class="flow-actions">
          <ElButton class="flow-button" type="primary" native-type="submit" :disabled="busy">
            {{ busy ? copy.sending : copy.send }}
          </ElButton>
        </div>
      </form>
    </template>
    <template v-else>
      <p class="flow-message" data-tone="error" role="alert">{{ copy.unavailable }}</p>
      <ElButton class="flow-button secondary-button" @click="loadPolicy">{{ recovery.retry }}</ElButton>
    </template>
    <div class="flow-actions back-actions">
      <a class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>
  </section>
</template>

<style scoped>
.back-actions {
  justify-content: flex-start;
}
</style>
