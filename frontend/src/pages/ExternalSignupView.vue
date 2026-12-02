<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, getExternalSignup, type CsrfFields, type ExternalSignup } from '../api/authorization'
import { formatProviderName, messages } from '../locales/messages'

const copy = messages.auth.externalSignup
const formErrors = [
  'email', 'mail_cooldown', 'mail_unavailable', 'expired', 'username', 'unavailable', 'conflict', 'rate_limited',
] as const
const error = new URLSearchParams(window.location.search).get('error')
const formIssue = ref(formErrors.find(value => value === error))
const signup = ref<ExternalSignup>()
const fields = ref<CsrfFields>()
const heading = ref<HTMLElement>()
const emailInput = ref<HTMLInputElement>()
const verificationToken = ref<string>()
const editingEmail = ref(error === 'email' || error === 'username' || error === 'conflict')
const loading = ref(false)
const issue = ref<'expired' | 'unreachable'>()
type FormAction = 'continue' | 'verify' | 'resend' | 'cancel'
const submitting = ref<FormAction>()

const requiresContactEmail = computed(() => signup.value?.eligibility === 'verified_email_required')
const displayedIssue = computed(() => {
  if (verificationToken.value && requiresContactEmail.value && !signup.value?.emailState) return 'expired'
  return formIssue.value
})
const step = computed(() => {
  if (signup.value?.eligibility === 'closed') return 'closed'
  if (!requiresContactEmail.value || !signup.value?.emailState) return 'details'
  if (verificationToken.value) return 'verify'
  return editingEmail.value ? 'details' : 'waiting'
})
const title = computed(() => {
  if (step.value === 'verify') return copy.verifyTitle
  if (step.value === 'waiting') return signup.value?.emailState === 'sent' ? copy.sentTitle : copy.retryTitle
  return copy.title
})

async function loadSignup() {
  if (loading.value) return
  loading.value = true
  issue.value = undefined
  const [request, csrf] = await Promise.all([getExternalSignup(), getCsrfFields()])
  const unreachable = (!request.ok && request.issue === 'unreachable')
    || (!csrf.ok && csrf.issue === 'unreachable')
  if (request.ok && csrf.ok && !csrf.data.authenticated) {
    signup.value = request.data
    fields.value = csrf.data
  } else {
    signup.value = undefined
    fields.value = undefined
    issue.value = unreachable ? 'unreachable' : 'expired'
  }
  loading.value = false
}

function submit(event: SubmitEvent, action: FormAction) {
  if (!fields.value || !signup.value || submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = action
}

function readVerificationLink() {
  const fragment = new URLSearchParams(window.location.hash.slice(1))
  if (!fragment.has('token')) return false
  const token = fragment.get('token')
  window.history.replaceState(window.history.state, '', window.location.pathname + window.location.search)
  if (token && /^[A-Za-z0-9_-]{1,128}$/.test(token)) {
    verificationToken.value = token
    formIssue.value = undefined
  } else {
    verificationToken.value = undefined
    formIssue.value = 'expired'
  }
  return true
}

async function changeEmail() {
  editingEmail.value = true
  formIssue.value = undefined
  await nextTick()
  emailInput.value?.focus()
}

function restoreForm(event: PageTransitionEvent) {
  if (event.persisted) {
    submitting.value = undefined
    void loadSignup()
  }
}

async function openVerificationLink() {
  if (!readVerificationLink()) return
  await loadSignup()
  await nextTick()
  heading.value?.focus()
}

readVerificationLink()
onMounted(() => {
  void loadSignup()
  window.addEventListener('hashchange', openVerificationLink)
  window.addEventListener('pageshow', restoreForm)
})
onBeforeUnmount(() => {
  window.removeEventListener('hashchange', openVerificationLink)
  window.removeEventListener('pageshow', restoreForm)
})
</script>

<template>
  <section class="flow-card" aria-labelledby="signup-title">
    <h1 id="signup-title" ref="heading" class="flow-title" tabindex="-1">{{ title }}</h1>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadSignup">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>

    <template v-else-if="signup && fields">
      <p v-if="step === 'details' || step === 'closed'" class="flow-intro">
        {{ formatProviderName(copy.providerIntro, signup.providerName) }}
      </p>
      <p v-if="displayedIssue" class="flow-message" data-tone="error" role="alert">{{ copy.errors[displayedIssue] }}</p>
      <p v-if="step === 'closed'" class="flow-message" role="status">{{ copy.closed }}</p>

      <form
        v-else-if="step === 'details'"
        class="flow-form"
        method="post"
        action="/api/session/external-signup"
        @submit="submit($event, 'continue')"
      >
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <input type="hidden" name="confirmationId" :value="signup.confirmationId">
        <p class="flow-help signup-note">{{ requiresContactEmail ? copy.verifiedEmailRequired : copy.confirmationNote }}</p>
        <dl v-if="signup.maskedEmail && !requiresContactEmail" class="verified-email">
          <dt>{{ copy.verifiedEmail }}</dt>
          <dd>{{ signup.maskedEmail }}</dd>
        </dl>
        <label class="flow-label" for="signup-username">{{ copy.username }}</label>
        <input
          id="signup-username"
          name="username"
          class="flow-input"
          autocomplete="username"
          autocapitalize="none"
          maxlength="96"
          pattern="[a-zA-Z0-9_.\-]{1,96}"
          aria-describedby="signup-username-hint"
          required
        >
        <p id="signup-username-hint" class="flow-help">{{ copy.usernameHint }}</p>
        <template v-if="requiresContactEmail">
          <label class="flow-label" for="signup-email">{{ copy.email }}</label>
          <input
            id="signup-email"
            ref="emailInput"
            name="email"
            type="email"
            class="flow-input"
            autocomplete="email"
            autocapitalize="none"
            maxlength="254"
            required
          >
        </template>

        <div class="flow-actions">
          <ElButton
            class="flow-button secondary-button"
            form="external-signup-cancel"
            native-type="submit"
            :aria-disabled="!!submitting"
          >
            {{ submitting === 'cancel' ? copy.submitting : copy.cancel }}
          </ElButton>
          <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!submitting">
            {{ submitting === 'continue' ? copy.submitting : requiresContactEmail ? copy.send : copy.confirm }}
          </ElButton>
        </div>
      </form>

      <template v-else>
        <p class="flow-intro">
          {{ step === 'verify' ? copy.verifyNote : signup.emailState === 'sent' ? copy.sentNote : copy.retryNote }}
        </p>
        <dl v-if="signup.maskedEmail" class="verified-email">
          <dt>{{ copy.email }}</dt>
          <dd>{{ signup.maskedEmail }}</dd>
        </dl>
        <form
          v-if="step === 'verify'"
          method="post"
          action="/api/session/external-signup/verify"
          @submit="submit($event, 'verify')"
        >
          <input type="hidden" :name="fields.parameterName" :value="fields.token">
          <input type="hidden" name="confirmationId" :value="signup.confirmationId">
          <input type="hidden" name="token" :value="verificationToken">
          <div class="flow-actions">
            <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!submitting">
              {{ submitting === 'verify' ? copy.submitting : copy.confirm }}
            </ElButton>
          </div>
        </form>
        <form
          v-else
          method="post"
          action="/api/session/external-signup/resend"
          @submit="submit($event, 'resend')"
        >
          <input type="hidden" :name="fields.parameterName" :value="fields.token">
          <input type="hidden" name="confirmationId" :value="signup.confirmationId">
          <div class="flow-actions">
            <ElButton
              class="flow-button secondary-button"
              :disabled="!!submitting"
              @click="changeEmail"
            >{{ copy.editEmail }}</ElButton>
            <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!submitting">
              {{ submitting === 'resend' ? copy.submitting : copy.resend }}
            </ElButton>
          </div>
        </form>
      </template>

      <form
        id="external-signup-cancel"
        method="post"
        action="/api/session/external-signup/cancel"
        @submit="submit($event, 'cancel')"
      >
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <input type="hidden" name="confirmationId" :value="signup.confirmationId">
        <ElButton
          v-if="step !== 'details'"
          class="flow-button secondary-button"
          native-type="submit"
          :aria-disabled="!!submitting"
        >
          {{ submitting ? copy.submitting : messages.auth.returnToLogin }}
        </ElButton>
      </form>
    </template>
  </section>
</template>

<style scoped>
.signup-note {
  margin-block-end: var(--space-sm);
}

.verified-email {
  display: grid;
  gap: var(--space-2xs);
  margin: 0 0 var(--space-sm);
  padding: var(--space-xs);
  border-radius: var(--radius-control);
  background: var(--color-muted-surface);
  overflow-wrap: anywhere;
}

.verified-email dt {
  color: var(--color-muted);
  font-size: 0.9rem;
}

.verified-email dd {
  margin: 0;
  font-weight: 610;
}
</style>
