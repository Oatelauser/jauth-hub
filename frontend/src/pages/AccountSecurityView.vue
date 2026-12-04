<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { changeAccountPassword, getPasswordSettings } from '../api/recovery'
import { accountLifecycleMessages } from '../locales/accountLifecycle'
import { messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import NewPasswordFields from './NewPasswordFields.vue'
import PortalReloginButton from './PortalReloginButton.vue'
import '../styles/account-workspace.css'

const recovery = recoveryMessages['zh-CN']
const copy = recovery.password
const loading = ref(true)
const busy = ref(false)
const settings = ref<Awaited<ReturnType<typeof getPasswordSettings>>>()
const confirmationIssue = ref(false)
const issue = ref<Exclude<Awaited<ReturnType<typeof changeAccountPassword>>, { ok: true }>['issue']>()

async function loadSettings() {
  loading.value = true
  settings.value = await getPasswordSettings()
  loading.value = false
}

async function changePassword(event: SubmitEvent) {
  if (!(event.currentTarget instanceof HTMLFormElement) || busy.value) return
  const form = event.currentTarget
  const fields = new FormData(form)
  const updated = String(fields.get('newPassword') ?? '')
  confirmationIssue.value = updated !== fields.get('repeatPassword')
  issue.value = undefined
  if (confirmationIssue.value) return
  busy.value = true
  const result = await changeAccountPassword(String(fields.get('currentPassword') ?? ''), updated)
  busy.value = false
  form.reset()
  if (result.ok) window.location.replace('/login?password=changed')
  else issue.value = result.issue
}

onMounted(loadSettings)
</script>

<template>
  <section class="account-settings flow-card" aria-labelledby="account-security-title">
    <h1 id="account-security-title" class="flow-title">{{ copy.title }}</h1>
    <a v-if="settings?.ok" class="flow-link security-back" href="/account/connections#mfa-settings-title">{{ messages.auth.mfa.settingsTitle }}</a>
    <p v-if="loading" class="flow-message" role="status">{{ recovery.loading }}</p>
    <template v-else-if="settings?.ok">
      <h2 class="security-section-title">{{ copy.section }}</h2>
      <p v-if="settings.data.hostManagedPassword" class="flow-intro">{{ copy.hostManaged }}</p>
      <p v-else-if="!settings.data.hasPassword" class="flow-intro">{{ copy.noPassword }}</p>
      <template v-else>
        <p class="flow-intro">{{ copy.intro }}</p>
        <p v-if="confirmationIssue" class="flow-message" data-tone="error" role="alert">{{ copy.mismatch }}</p>
        <div v-else-if="issue" class="flow-message" data-tone="error" role="alert">
          {{ recovery.errors[issue] }}
          <PortalReloginButton v-if="issue === 'reauth_required'" />
          <a v-if="issue === 'unauthorized'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
        </div>
        <form class="flow-form" method="post" @submit.prevent="changePassword">
          <label class="flow-label" for="current-password">{{ copy.current }}</label>
          <input
            id="current-password" class="flow-input current-password" type="password" name="currentPassword"
            autocomplete="current-password" maxlength="256" required
          >
          <NewPasswordFields />
          <div class="flow-actions">
            <ElButton class="flow-button" type="primary" native-type="submit" :disabled="busy">
              {{ busy ? copy.saving : copy.save }}
            </ElButton>
          </div>
        </form>
      </template>
      <a class="flow-link account-deletion-link" href="/account/deletion">
        {{ accountLifecycleMessages['zh-CN'].self.request }}
      </a>
    </template>
    <template v-else-if="settings?.issue === 'unauthorized'">
      <p class="flow-message" data-tone="error" role="alert">{{ recovery.errors.unauthorized }}</p>
      <a class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </template>
    <template v-else>
      <p class="flow-message" data-tone="error" role="alert">{{ recovery.errors.unavailable }}</p>
      <ElButton class="flow-button secondary-button" @click="loadSettings">{{ recovery.retry }}</ElButton>
    </template>
  </section>
</template>

<style scoped>
.security-back {
  margin-block-end: var(--space-sm);
}

.security-section-title {
  margin: 0;
  font-size: 1.25rem;
}

.current-password {
  margin-block-end: var(--space-xs);
}

.account-deletion-link {
  margin-block-start: var(--space-md);
}
</style>
