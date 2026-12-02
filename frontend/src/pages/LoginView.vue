<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, getLoginProviders, isGenericProviderId, type CsrfFields, type LoginProvider } from '../api/authorization'
import { getServiceReadiness } from '../api/readiness'
import { getLocalRegistration } from '../api/registration'
import atrium from '../assets/atrium.webp'
import { formatProviderName, messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'

const copy = messages.auth.login
const recovery = recoveryMessages['zh-CN']
const query = new URLSearchParams(window.location.search)
const invalidCredentials = query.has('error')
const rateLimited = query.has('rate_limited')
const expired = query.has('expired')
const signedOutAllDevices = query.has('all-devices')
const passwordChanged = query.get('password') === 'changed'
const identityUnlinked = query.get('identity') === 'unlinked'
const upstream = query.get('upstream')
const upstreamMessage = upstream === 'expired' ? copy.upstreamExpired
  : upstream === 'disabled' ? copy.upstreamDisabled
    : upstream ? copy.upstreamFailed : undefined
const fields = ref<CsrfFields>()
const serviceIssue = ref(copy.failed)
const loading = ref(false)
const submitting = ref(false)
const remember = ref(false)
const providers = ref<LoginProvider[]>([])
const loadingProviders = ref(false)
const providerListFailed = ref(false)
const showSignup = ref(false)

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

async function loadProviders() {
  if (loadingProviders.value) return
  loadingProviders.value = true
  const result = await getLoginProviders()
  providers.value = result.ok ? result.data : []
  providerListFailed.value = !result.ok
  loadingProviders.value = false
}

async function loadRegistration() {
  const state = await getLocalRegistration()
  showSignup.value = state.ok && state.data.enabled
}

function submitForm(event: SubmitEvent) {
  if (!fields.value || submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = true
}

onMounted(() => {
  void loadForm()
  if (!expired) {
    void loadProviders()
    void loadRegistration()
  }
})
</script>

<template>
  <section class="login-panel" aria-labelledby="login-title">
    <img class="atrium" :src="atrium" alt="" width="1600" height="900">

    <div class="login-content">
      <h1 id="login-title" class="flow-title">{{ copy.title }}</h1>

      <p v-if="expired" class="flow-message" data-tone="error" role="alert">{{ copy.expired }}</p>
      <p v-else-if="rateLimited" class="flow-message" data-tone="error" role="alert">{{ copy.rateLimited }}</p>
      <p v-else-if="invalidCredentials" class="flow-message" data-tone="error" role="alert">{{ copy.invalid }}</p>
      <p v-else-if="upstreamMessage" class="flow-message" data-tone="error" role="alert">{{ upstreamMessage }}</p>
      <p v-else-if="fields?.authenticated" class="flow-message" role="status">{{ copy.signedIn }}</p>
      <p v-else-if="fields && passwordChanged" class="flow-message" role="status">{{ recovery.reset.changed }}</p>
      <p v-else-if="fields && identityUnlinked" class="flow-message" role="status">{{ recovery.connections.done }}</p>
      <p v-else-if="fields && signedOutAllDevices" class="flow-message" role="status">
        {{ messages.auth.grants.sessions.signedOut }}
      </p>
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
        <label class="flow-check remember-login">
          <input v-model="remember" type="checkbox" name="remember" value="true">
          <span>{{ copy.remember }}</span>
        </label>
        <ElButton class="flow-button login-button" type="primary" native-type="submit" :aria-disabled="submitting">
          {{ submitting ? copy.signingIn : copy.submit }}
        </ElButton>
      </form>
      <p v-else-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
      <div v-else-if="!fields && !expired">
        <p class="flow-message" data-tone="error" role="alert">{{ serviceIssue }}</p>
        <ElButton class="flow-button login-button" type="primary" @click="loadForm">{{ copy.retry }}</ElButton>
      </div>
      <a v-if="fields?.authenticated" class="flow-link" href="/account/connections">{{ copy.connections }}</a>
      <a v-if="fields && !fields.authenticated && !expired" class="flow-link recovery-link" href="/password/forgot">
        {{ recovery.forgot.link }}
      </a>
      <section
        v-if="fields && !fields.authenticated && !expired && (providers.length || providerListFailed)"
        class="provider-panel"
        aria-labelledby="providers-title"
      >
        <h2 id="providers-title">{{ copy.providers }}</h2>
        <ul v-if="providers.length" class="provider-list">
          <li v-for="provider in providers" :key="provider.id">
            <a :href="'/oauth2/authorization/' + encodeURIComponent(provider.id) + (remember ? '?remember=true' : '')" class="provider-link">
              {{ formatProviderName(copy.providerSignIn, provider.name) }}
              <span v-if="isGenericProviderId(provider.id)" class="provider-protocol-mark" aria-hidden="true">OIDC</span>
            </a>
          </li>
        </ul>
        <template v-else>
          <p class="flow-message" data-tone="error" role="status">{{ copy.providerListFailed }}</p>
          <ElButton class="flow-button secondary-button" :disabled="loadingProviders" @click="loadProviders">
            {{ messages.auth.retry }}
          </ElButton>
        </template>
      </section>
      <a v-if="fields && !fields.authenticated && !expired && showSignup" class="flow-link signup-link" href="/register">
        {{ messages.auth.registration.link }}
      </a>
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

input:not([type=hidden], [type=checkbox]) {
  width: 100%;
  min-height: var(--control-height);
  padding: var(--space-2xs) var(--space-xs);
  color: var(--color-text);
  background: var(--color-surface);
  border: 1px solid var(--color-control-border);
  border-radius: var(--radius-control);
  font: inherit;
}

input:not([type=hidden], [type=checkbox]) + label:not(.remember-login) {
  margin-block-start: var(--space-xs);
}

.remember-login {
  align-items: center;
  justify-self: start;
  margin-block-start: var(--space-2xs);
}

.login-button {
  width: 100%;
  margin-block-start: var(--space-md);
}

.signup-link,
.recovery-link {
  margin-block-start: var(--space-sm);
}

.provider-panel {
  margin-block-start: var(--space-lg);
  padding-block-start: var(--space-sm);
  border-block-start: 1px solid var(--color-border);
}

.provider-panel h2 {
  margin: 0 0 var(--space-xs);
  color: var(--color-muted);
  font-size: 0.9rem;
  font-weight: 600;
}

.provider-list {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 9rem), 1fr));
  gap: var(--space-xs);
  margin: 0;
  padding: 0;
  list-style: none;
}

.provider-link {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: var(--control-height);
  padding: var(--space-2xs) var(--space-xs);
  border: 1px solid var(--color-control-border);
  border-radius: var(--radius-control);
  color: var(--color-action);
  text-decoration: none;
  text-align: center;
  overflow-wrap: anywhere;
}

.provider-link:hover {
  background: var(--color-muted-surface);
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
