<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  getAccountProviders,
  getCsrfFields,
  isGenericProviderId,
  isProviderId,
  type AccountProvider,
  type AccountProviders,
  type CsrfFields,
  type ProviderId,
} from '../api/authorization'
import { getDeveloperContext } from '../api/developer'
import { adminMessages } from '../locales/admin'
import { accountLifecycleMessages } from '../locales/accountLifecycle'
import { developerMessages } from '../locales/developer'
import { formatProviderName, messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import { recoveryMessages } from '../locales/recovery'
import { auditMessages } from '../locales/securityAudit'
import { signupPolicyCopy } from '../locales/signupPolicy'
import ConfirmAccountAction from './ConfirmAccountAction.vue'
import MfaSettingsPanel from './MfaSettingsPanel.vue'
import PortalReloginButton from './PortalReloginButton.vue'

const copy = messages.auth.connections
const recovery = recoveryMessages['zh-CN']
const sessionsCopy = messages.auth.grants.sessions
const query = new URLSearchParams(window.location.search)
const error = query.get('error')
const initialError = error === 'password' || error === 'unavailable' || error === 'conflict' || error === 'expired'
  ? copy.errors[error] : error === 'last_method' ? recovery.connections.lastMethod
    : error === 'reauth' ? recovery.connections.stale : undefined
const bound = query.get('bound')
const sessionError = query.get('session')
const sessionNotice = sessionError === 'unavailable' || sessionError === 'expired'
  ? sessionsCopy.errors[sessionError] : undefined
const account = ref<AccountProviders>()
const fields = ref<CsrfFields>()
const loading = ref(false)
const issue = ref<'unauthorized' | 'unreachable'>()
const selected = ref<ProviderId>()
const password = ref<HTMLInputElement>()
const bindHeading = ref<HTMLElement>()
const submitting = ref<'bind' | 'logout'>()
const confirmAllDevices = ref(false)
const unlinkProvider = ref<AccountProvider>()
const developerAccess = ref(false)
const adminAccess = ref(false)
const chosenProvider = computed(() => account.value?.providers.find(provider => provider.id === selected.value))
const newlyLinked = computed(() => account.value?.providers.find(provider =>
  isProviderId(bound) && provider.id === bound && provider.bound,
))
const linkedOidc = computed(() => bound === 'oidc' && account.value?.providers.some(provider =>
  isGenericProviderId(provider.id) && provider.bound,
))

async function loadConnections() {
  if (loading.value) return
  loading.value = true
  issue.value = undefined
  developerAccess.value = false
  adminAccess.value = false
  const [connections, csrf] = await Promise.all([getAccountProviders(), getCsrfFields()])
  const unreachable = (!connections.ok && connections.issue === 'unreachable')
    || (!csrf.ok && csrf.issue === 'unreachable')
  if (connections.ok && csrf.ok && csrf.data.authenticated) {
    account.value = connections.data
    fields.value = csrf.data
    void getDeveloperContext().then(result => {
      developerAccess.value = result.ok && result.data.canManage
      adminAccess.value = result.ok && result.data.admin
    })
  } else {
    issue.value = unreachable ? 'unreachable' : 'unauthorized'
  }
  loading.value = false
}

async function chooseProvider(id: ProviderId) {
  selected.value = id
  await nextTick()
  const target = password.value ?? bindHeading.value
  target?.focus()
}

async function cancelBinding() {
  const id = selected.value
  selected.value = undefined
  await nextTick()
  if (id) document.getElementById('bind-' + id)?.focus()
}

function submit(event: SubmitEvent) {
  if (!fields.value || !chosenProvider.value || submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = 'bind'
}

function submitLogout(event: SubmitEvent) {
  if (!fields.value || submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = 'logout'
}

onMounted(loadConnections)
</script>

<template>
  <section class="flow-card" aria-labelledby="connections-title">
    <h1 id="connections-title" class="flow-title">{{ copy.title }}</h1>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadConnections">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>

    <template v-else-if="account && fields">
      <nav class="portal-links" :aria-label="adminMessages['zh-CN'].account">
        <a class="flow-link" href="/account/apps">{{ messages.auth.grants.applications.title }}</a>
        <a class="flow-link" href="/account/security">{{ recovery.password.title }}</a>
      </nav>
      <p class="flow-intro">{{ copy.description }}</p>
      <div v-if="initialError" class="flow-message" data-tone="error" role="alert">
        {{ initialError }}
        <PortalReloginButton v-if="error === 'reauth'" />
      </div>
      <p v-else-if="newlyLinked" class="flow-message" role="status">
        {{ formatProviderName(copy.success, newlyLinked.name) }}
      </p>
      <p v-else-if="linkedOidc" class="flow-message" role="status">{{ copy.genericSuccess }}</p>
      <p v-if="!account.providers.length" class="flow-message" role="status">{{ copy.empty }}</p>
      <ul v-else class="connection-list">
        <li v-for="provider in account.providers" :key="provider.id" class="connection-item">
          <div class="provider-info">
            <strong>
              {{ provider.name }}
              <span v-if="isGenericProviderId(provider.id)" class="provider-protocol-mark" aria-hidden="true">OIDC</span>
            </strong>
            <span class="provider-status">
              {{ provider.bound ? copy.bound : copy.available }}
              <span v-if="!provider.enabled">{{ copy.disabled }}</span>
            </span>
          </div>
          <ElButton
            v-if="provider.bound" class="flow-button secondary-button" aria-haspopup="dialog"
            :aria-label="formatProviderName(recovery.connections.heading, provider.name)"
            :disabled="!!submitting" @click="unlinkProvider = provider"
          >{{ recovery.connections.remove }}</ElButton>
          <ElButton
            v-if="provider.enabled && !provider.bound"
            :id="'bind-' + provider.id"
            class="flow-button secondary-button"
            :aria-expanded="selected === provider.id"
            :aria-controls="selected === provider.id ? 'bind-form' : undefined"
            :aria-label="formatProviderName(copy.bindHeading, provider.name)"
            :disabled="!!submitting"
            @click="chooseProvider(provider.id)"
          >
            {{ copy.startBinding }}
          </ElButton>
        </li>
      </ul>

      <form
        v-if="chosenProvider"
        id="bind-form"
        :key="chosenProvider.id"
        class="flow-form bind-form"
        method="post"
        :action="'/api/account/upstream/' + encodeURIComponent(chosenProvider.id) + '/bind'"
        aria-labelledby="bind-title"
        @submit="submit"
      >
        <h2 id="bind-title" ref="bindHeading" tabindex="-1">{{ formatProviderName(copy.bindHeading, chosenProvider.name) }}</h2>
        <p class="flow-help">
          {{ formatProviderName(account.canConfirmWithPassword ? copy.confirmHint : recovery.connections.recentProof, chosenProvider.name) }}
        </p>
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <template v-if="account.canConfirmWithPassword">
          <label class="flow-label" for="bind-password">{{ copy.password }}</label>
          <input
            id="bind-password" ref="password" class="flow-input" type="password" name="password"
            autocomplete="current-password" maxlength="256" required
          >
        </template>
        <div class="flow-actions">
          <ElButton class="flow-button secondary-button" :disabled="!!submitting" @click="cancelBinding">{{ copy.cancel }}</ElButton>
          <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!!submitting">
            {{ submitting === 'bind' ? copy.submitting : copy.confirmBinding }}
          </ElButton>
        </div>
      </form>

      <MfaSettingsPanel :csrf="fields" />
      <nav v-if="developerAccess || adminAccess" class="portal-links" :aria-label="recovery.connections.management">
        <a v-if="developerAccess" class="flow-link" href="/developer/apps">{{ developerMessages['zh-CN'].home }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/catalog">{{ adminMessages['zh-CN'].title }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/providers">{{ providerMessages['zh-CN'].title }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/settings">{{ signupPolicyCopy.title }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/recovery">{{ recovery.admin.title }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/accounts">{{ accountLifecycleMessages['zh-CN'].admin.title }}</a>
        <a v-if="adminAccess" class="flow-link" href="/admin/audit">{{ auditMessages['zh-CN'].title }}</a>
      </nav>
      <section class="connection-session" aria-labelledby="sessions-title">
        <h2 id="sessions-title">{{ sessionsCopy.title }}</h2>
        <p v-if="sessionNotice" class="flow-message" data-tone="error" role="alert">{{ sessionNotice }}</p>
        <div class="flow-actions session-actions">
          <form method="post" action="/api/session/logout" @submit="submitLogout">
            <input type="hidden" :name="fields.parameterName" :value="fields.token">
            <ElButton class="flow-button secondary-button" native-type="submit" :aria-disabled="!!submitting">
              {{ submitting === 'logout' ? copy.signingOut : copy.logout }}
            </ElButton>
          </form>
          <ElButton
            class="flow-button secondary-button"
            aria-haspopup="dialog"
            :disabled="!!submitting"
            @click="confirmAllDevices = true"
          >
            {{ sessionsCopy.everywhere }}
          </ElButton>
        </div>
      </section>
      <ConfirmAccountAction
        v-if="unlinkProvider"
        :title="formatProviderName(recovery.connections.heading, unlinkProvider.name)"
        :impact="recovery.connections.impact"
        :csrf="fields"
        :action="`/api/account/upstream/${unlinkProvider.id}/unbind`"
        :confirm-label="recovery.connections.remove"
        :pending-label="recovery.connections.working"
        @close="unlinkProvider = undefined"
      />
      <ConfirmAccountAction
        v-if="confirmAllDevices"
        :title="sessionsCopy.confirmTitle"
        :impact="sessionsCopy.impact"
        :csrf="fields"
        action="/api/account/sessions/revoke-all"
        :confirm-label="sessionsCopy.everywhere"
        :pending-label="sessionsCopy.signingOut"
        @close="confirmAllDevices = false"
      />
    </template>
  </section>
</template>

<style scoped>
.portal-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-xs);
}

.connection-list {
  margin: var(--space-md) 0;
  padding: 0;
  list-style: none;
}

.connection-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-xs);
  padding-block: var(--space-sm);
  border-block-start: 1px solid var(--color-border);
}

.connection-item:last-child {
  border-block-end: 1px solid var(--color-border);
}

.provider-info {
  display: grid;
  gap: var(--space-2xs);
  min-width: 0;
  overflow-wrap: anywhere;
}

.provider-status {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2xs);
  color: var(--color-muted);
  font-size: 0.9rem;
}

.bind-form {
  padding: var(--space-sm);
  border-radius: var(--radius-control);
  background: var(--color-muted-surface);
}

.bind-form h2 {
  margin: 0;
  font-size: 1.125rem;
}

.connection-session {
  margin-block-start: var(--space-md);
  padding-block-start: var(--space-sm);
  border-block-start: 1px solid var(--color-border);
}

.connection-session h2 {
  margin: 0;
  font-size: 1.125rem;
}

.session-actions {
  justify-content: flex-start;
}
</style>
