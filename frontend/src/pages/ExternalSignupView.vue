<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, getExternalSignup, type CsrfFields, type ExternalSignup } from '../api/authorization'
import { formatProviderName, messages } from '../locales/messages'

const copy = messages.auth.externalSignup
const error = new URLSearchParams(window.location.search).get('error')
const initialError = error === 'username' || error === 'conflict' || error === 'expired' || error === 'unavailable'
  ? copy.errors[error] : undefined
const signup = ref<ExternalSignup>()
const fields = ref<CsrfFields>()
const loading = ref(false)
const issue = ref<'expired' | 'unreachable'>()
const submitting = ref<'confirm' | 'cancel'>()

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
    issue.value = unreachable ? 'unreachable' : 'expired'
  }
  loading.value = false
}

function submit(event: SubmitEvent, action: 'confirm' | 'cancel') {
  if (!fields.value || submitting.value || (action === 'confirm' && signup.value?.eligibility !== 'ready')) {
    event.preventDefault()
    return
  }
  submitting.value = action
}

onMounted(loadSignup)
</script>

<template>
  <section class="flow-card" aria-labelledby="signup-title">
    <h1 id="signup-title" class="flow-title">{{ copy.title }}</h1>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadSignup">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>

    <template v-else-if="signup && fields">
      <p class="flow-intro">{{ formatProviderName(copy.providerIntro, signup.providerName) }}</p>
      <p v-if="initialError" class="flow-message" data-tone="error" role="alert">{{ initialError }}</p>
      <p v-if="signup.eligibility === 'closed'" class="flow-message" role="status">{{ copy.closed }}</p>
      <p v-else-if="signup.eligibility === 'verified_email_required'" class="flow-message" role="status">
        {{ copy.verifiedEmailRequired }}
      </p>

      <form
        v-else
        class="flow-form"
        method="post"
        action="/api/session/external-signup"
        @submit="submit($event, 'confirm')"
      >
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <input type="hidden" name="confirmationId" :value="signup.confirmationId">
        <p class="flow-help signup-note">{{ copy.confirmationNote }}</p>
        <dl v-if="signup.maskedEmail" class="verified-email">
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
            {{ submitting === 'confirm' ? copy.submitting : copy.confirm }}
          </ElButton>
        </div>
      </form>

      <form
        id="external-signup-cancel"
        method="post"
        action="/api/session/external-signup/cancel"
        @submit="submit($event, 'cancel')"
      >
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <input type="hidden" name="confirmationId" :value="signup.confirmationId">
        <ElButton
          v-if="signup.eligibility !== 'ready'"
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
