<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, type CsrfFields } from '../api/authorization'
import { createLocalAccount, getLocalRegistration, type LocalRegistration } from '../api/registration'
import { messages } from '../locales/messages'

const copy = messages.auth.registration
const registration = ref<LocalRegistration>()
const csrf = ref<CsrfFields>()
const heading = ref<HTMLElement>()
const fieldError = ref('')
const issue = ref<'unreachable' | 'signup_closed' | 'email_unavailable'>()
const loading = ref(true)
const authenticated = ref(false)
const outcome = ref<'created' | 'verification_sent'>()
const submitting = ref(false)

async function loadRegistration() {
  loading.value = true
  issue.value = undefined
  const [state, fields] = await Promise.all([getLocalRegistration(), getCsrfFields()])
  if (state.ok && fields.ok) {
    if (fields.data.authenticated) authenticated.value = true
    else if (!state.data.enabled) issue.value = 'signup_closed'
    else if (!state.data.available) issue.value = 'email_unavailable'
    else {
      registration.value = state.data
      csrf.value = fields.data
    }
  } else {
    issue.value = 'unreachable'
  }
  loading.value = false
}

async function submit(event: SubmitEvent) {
  if (!csrf.value || submitting.value || !(event.currentTarget instanceof HTMLFormElement)) return
  const form = event.currentTarget
  const data = new FormData(form)
  const username = data.get('username')
  const password = data.get('password')
  const email = data.get('email') ?? ''
  if (typeof username !== 'string' || typeof password !== 'string' || typeof email !== 'string') return
  const bytes = new TextEncoder().encode(password).length
  if (Array.from(password).length < 12 || bytes > 72) {
    fieldError.value = copy.errors.invalid_password
    form.querySelector<HTMLInputElement>('input[name=password]')?.focus()
    return
  }
  fieldError.value = ''
  submitting.value = true
  const result = await createLocalAccount(csrf.value, username, password, email.trim())
  submitting.value = false
  if (!result.ok) {
    fieldError.value = copy.errors[result.issue]
    return
  }
  form.reset()
  outcome.value = result.status
  await nextTick()
  heading.value?.focus()
}

onMounted(loadRegistration)
</script>

<template>
  <section class="flow-card" aria-labelledby="register-title">
    <h1 id="register-title" ref="heading" class="flow-title" tabindex="-1">
      {{ outcome === 'created' ? copy.createdTitle : outcome === 'verification_sent' ? copy.sentTitle : copy.title }}
    </h1>
    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <template v-else-if="authenticated">
      <p class="flow-intro" role="status">{{ messages.auth.login.signedIn }}</p>
      <a class="flow-link" href="/account/connections">{{ messages.auth.login.connections }}</a>
    </template>
    <template v-else-if="outcome">
      <p class="flow-intro">{{ outcome === 'created' ? copy.createdNote : copy.sentNote }}</p>
      <a class="flow-link" href="/login">{{ copy.signIn }}</a>
    </template>
    <template v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue !== 'signup_closed'" class="flow-button secondary-button" @click="loadRegistration">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </template>
    <template v-else-if="registration">
      <p class="flow-intro">{{ registration.emailRequired ? copy.verifyIntro : copy.intro }}</p>
      <p v-if="fieldError" class="flow-message" data-tone="error" role="alert">{{ fieldError }}</p>
      <form class="flow-form signup-form" @submit.prevent="submit">
        <div>
          <label class="flow-label" for="register-username">{{ copy.username }}</label>
          <input
            id="register-username"
            class="flow-input"
            name="username"
            autocomplete="username"
            autocapitalize="none"
            pattern="[a-zA-Z0-9_.\-]{1,96}"
            maxlength="96"
            aria-describedby="register-name-hint"
            required
          >
          <p id="register-name-hint" class="flow-help">{{ messages.auth.externalSignup.usernameHint }}</p>
        </div>
        <div>
          <label class="flow-label" for="register-password">{{ copy.password }}</label>
          <input
            id="register-password"
            class="flow-input"
            name="password"
            type="password"
            autocomplete="new-password"
            minlength="12"
            aria-describedby="register-password-hint"
            required
          >
          <p id="register-password-hint" class="flow-help">{{ copy.passwordHint }}</p>
        </div>
        <div v-if="registration.emailRequired">
          <label class="flow-label" for="register-email">{{ copy.email }}</label>
          <input
            id="register-email"
            class="flow-input"
            name="email"
            type="email"
            autocomplete="email"
            maxlength="254"
            required
          >
        </div>
        <div class="flow-actions">
          <a class="flow-link signup-cancel" href="/login">{{ messages.auth.returnToLogin }}</a>
          <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="submitting">
            {{ submitting ? copy.submitting : registration.emailRequired ? copy.send : copy.create }}
          </ElButton>
        </div>
      </form>
    </template>
  </section>
</template>

<style scoped>
.signup-form {
  gap: var(--space-xs);
}

.signup-cancel {
  margin-inline-end: auto;
}
</style>
