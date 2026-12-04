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
import PortalIcon from '../components/PortalIcon.vue'
import { accountOverviewCopy } from '../locales/accountOverview'
import { formatProviderName, messages } from '../locales/messages'
import { recoveryMessages } from '../locales/recovery'
import ConfirmAccountAction from './ConfirmAccountAction.vue'
import MfaSettingsPanel from './MfaSettingsPanel.vue'
import PortalReloginButton from './PortalReloginButton.vue'
import '../styles/account-workspace.css'

const copy = messages.auth.connections
const overview = accountOverviewCopy['zh-CN']
const recovery = recoveryMessages['zh-CN']
const sessionsCopy = messages.auth.grants.sessions
const query = new URLSearchParams(window.location.search)
const error = query.get('error')
const initialError = error === 'password' || error === 'unavailable' || error === 'conflict' || error === 'expired'
  ? copy.errors[error] : error === 'last_method' ? recovery.connections.lastMethod
    : error === 'host_password' ? recovery.connections.hostPasswordRequired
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
const unlinkNeedsHostPassword = computed(() =>
  account.value?.hostManagedPassword && unlinkProvider.value
    && !account.value.providers.some(provider =>
      provider.id !== unlinkProvider.value?.id && provider.bound && provider.enabled,
    ),
)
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
  const [connections, csrf] = await Promise.all([getAccountProviders(), getCsrfFields()])
  const unreachable = (!connections.ok && connections.issue === 'unreachable')
    || (!csrf.ok && csrf.issue === 'unreachable')
  if (connections.ok && csrf.ok && csrf.data.authenticated) {
    account.value = connections.data
    fields.value = csrf.data
  } else {
    issue.value = unreachable ? 'unreachable' : 'unauthorized'
  }
  loading.value = false
  const anchor = window.location.hash.slice(1)
  if (!issue.value && (anchor === 'sessions-title' || anchor === 'mfa-settings-title')) {
    await nextTick()
    document.getElementById(anchor)?.scrollIntoView({ block: 'start' })
  }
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
  <section class="account-workspace" aria-labelledby="connections-title">
    <header class="account-page-heading">
      <h1 id="connections-title" class="flow-title">{{ copy.title }}</h1>
      <p v-if="account && fields" class="flow-intro">{{ copy.description }}</p>
    </header>

    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <ElButton v-if="issue === 'unreachable'" class="flow-button secondary-button" @click="loadConnections">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>

    <template v-else-if="account && fields">
      <div v-if="initialError" class="flow-message" data-tone="error" role="alert">
        {{ initialError }}
        <PortalReloginButton v-if="error === 'reauth'" />
      </div>
      <p v-else-if="newlyLinked" class="flow-message" role="status">
        {{ formatProviderName(copy.success, newlyLinked.name) }}
      </p>
      <p v-else-if="linkedOidc" class="flow-message" role="status">{{ copy.genericSuccess }}</p>
      <div class="account-connections-grid">
        <section class="account-panel" aria-labelledby="identity-bindings-title">
          <h2 id="identity-bindings-title" class="account-section-title">{{ overview.identityBindings }}</h2>
          <p v-if="!account.providers.length" class="account-panel-message" role="status">{{ copy.empty }}</p>
          <ul v-else class="connection-list">
            <li v-for="provider in account.providers" :key="provider.id" class="connection-item">
              <span class="account-summary-icon"><PortalIcon name="key" /></span>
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
        </section>
        <aside class="account-panel account-session-panel">
          <MfaSettingsPanel :csrf="fields" />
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
        </aside>
      </div>
      <ConfirmAccountAction
        v-if="unlinkProvider"
        :title="formatProviderName(recovery.connections.heading, unlinkProvider.name)"
        :impact="recovery.connections.impact"
        :csrf="fields"
        :action="`/api/account/upstream/${unlinkProvider.id}/unbind`"
        :confirm-label="recovery.connections.remove"
        :pending-label="recovery.connections.working"
        @close="unlinkProvider = undefined"
      >
        <template #fields>
          <div v-if="unlinkNeedsHostPassword" class="flow-form">
            <label class="flow-label" for="unlink-password">{{ recovery.connections.hostPassword }}</label>
            <input
              id="unlink-password" class="flow-input" type="password" name="password"
              autocomplete="current-password" maxlength="256" required
            >
          </div>
        </template>
      </ConfirmAccountAction>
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
.connection-list {
  margin: var(--space-xs) 0;
  padding: 0;
  list-style: none;
}

.connection-item {
  display: flex;
  align-items: center;
  gap: var(--space-xs);
  padding-block: var(--space-sm);
  border-block-start: 1px solid var(--color-border);
}

.connection-item:last-child {
  border-block-end: 1px solid var(--color-border);
}

.provider-info {
  display: grid;
  flex: 1;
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

.account-session-panel > .mfa-settings {
  margin-block-start: 0;
  padding-block-start: 0;
  border-block-start: 0;
}

.connection-session {
  margin-block-start: var(--space-md);
  padding-block-start: var(--space-sm);
}

.connection-session h2 {
  margin: 0;
  font-size: 1.125rem;
}

#sessions-title,
:deep(#mfa-settings-title) {
  scroll-margin-block-start: calc(var(--control-height) + var(--space-lg));
}

.session-actions {
  justify-content: flex-start;
}

@media (width <= 29rem) {
  .connection-item {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr);
  }

  .connection-item > .flow-button {
    grid-column: 2;
    justify-self: start;
  }
}
</style>
