<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, type CsrfFields } from '../api/authorization'
import { getServiceReadiness } from '../api/readiness'
import atrium from '../assets/atrium.webp'
import { messages } from '../locales/messages'

const copy = messages.auth.login
const query = new URLSearchParams(window.location.search)
const invalidCredentials = query.has('error')
const expired = query.has('expired')
const fields = ref<CsrfFields>()
const serviceIssue = ref(copy.failed)
const loading = ref(false)
const submitting = ref(false)

async function loadForm() {
  if (loading.value) return
  loading.value = true
  const result = await getCsrfFields()
  if (result.ok) {
    fields.value = result.data
  } else {
    serviceIssue.value = await getServiceReadiness() === 'notReady' ? copy.notReady : copy.failed
  }
  loading.value = false
}

function submitForm(event: SubmitEvent) {
  if (!fields.value || submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = true
}

onMounted(loadForm)
</script>

<template>
  <section class="login-panel" aria-labelledby="login-title">
    <img class="atrium" :src="atrium" alt="" width="1600" height="900">

    <div class="login-content">
      <h1 id="login-title" class="flow-title">{{ copy.title }}</h1>

      <p v-if="expired" class="flow-message" data-tone="error" role="alert">{{ copy.expired }}</p>
      <p v-else-if="invalidCredentials" class="flow-message" data-tone="error" role="alert">{{ copy.invalid }}</p>
      <p v-else-if="fields?.authenticated" class="flow-message" role="status">{{ copy.signedIn }}</p>
      <p v-else class="intro">{{ copy.description }}</p>

      <form
        v-if="fields && !fields.authenticated && !expired"
        class="login-form"
        method="post"
        action="/api/session/login"
        @submit="submitForm"
      >
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <label for="login-username">{{ copy.username }}</label>
        <input id="login-username" name="username" autocomplete="username" autocapitalize="none" maxlength="128" required>
        <label for="login-password">{{ copy.password }}</label>
        <input id="login-password" type="password" name="password" autocomplete="current-password" maxlength="256" required>
        <ElButton class="flow-button login-button" type="primary" native-type="submit" :aria-disabled="submitting">
          {{ submitting ? copy.signingIn : copy.submit }}
        </ElButton>
      </form>
      <p v-else-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
      <div v-else-if="!fields && !expired">
        <p class="flow-message" data-tone="error" role="alert">{{ serviceIssue }}</p>
        <ElButton class="flow-button login-button" type="primary" @click="loadForm">{{ copy.retry }}</ElButton>
      </div>
    </div>
  </section>
</template>

<style scoped>
.login-panel {
  display: grid;
  grid-template-columns: minmax(0, 54fr) minmax(0, 46fr);
  max-width: var(--content-width);
  min-height: 32rem;
  overflow: hidden;
  margin-inline: auto;
  color: var(--color-text);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-panel);
  box-shadow: var(--shadow-panel);
}

.atrium {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: 60% center;
}

.login-content {
  align-self: center;
  padding: var(--space-xl);
}

.intro {
  margin: var(--space-xs) 0 var(--space-lg);
  color: var(--color-muted);
}

.login-form {
  display: grid;
  gap: var(--space-2xs);
}

label {
  font-size: 0.9rem;
  font-weight: 600;
}

input:not([type=hidden]) {
  width: 100%;
  min-height: var(--control-height);
  padding: var(--space-2xs) var(--space-xs);
  color: var(--color-text);
  background: var(--color-surface);
  border: 1px solid var(--color-control-border);
  border-radius: var(--radius-control);
  font: inherit;
}

input:not([type=hidden]) + label {
  margin-block-start: var(--space-xs);
}

.login-button {
  width: 100%;
  margin-block-start: var(--space-md);
}

@media (max-width: 760px) {
  .login-panel {
    display: block;
    min-height: auto;
  }

  .atrium {
    display: none;
  }
}
</style>
