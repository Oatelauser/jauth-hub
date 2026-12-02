<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { ProviderId } from '../api/authorization'
import { getDeveloperContext } from '../api/developer'
import {
  getProviderDirectory,
  registerProvider,
  setProviderEnabled,
  updateProvider,
  type ManagedProvider,
} from '../api/providerAdmin'
import type { PortalIssue } from '../api/portal'
import { messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import ProviderConfigForm, { type ProviderDraft } from './ProviderConfigForm.vue'
import '../styles/developer.css'
import '../styles/providers.css'

const copy = providerMessages['zh-CN']
const providers = ref<ManagedProvider[]>([])
const allowedIssuers = ref<string[]>([])
const occupiedKinds = computed(() =>
  providers.value.filter(provider => provider.kind !== 'oidc').map(provider => provider.kind))
const loading = ref(true)
const loadIssue = ref<PortalIssue>()
const formIssue = ref<PortalIssue>()
const actionIssue = ref<PortalIssue>()
const editing = ref<'new' | ManagedProvider>()
const toggling = ref<ManagedProvider>()
const busy = ref(false)
const notice = ref('')
const clipboard = ref<{ id: ProviderId; status: 'copied' | 'copyFailed' }>()
let formTrigger: HTMLElement | undefined
const dialog = computed<PortalDialogState | undefined>(() => {
  const provider = toggling.value
  if (!provider) return undefined
  return {
    type: 'confirm',
    name: provider.displayName,
    ...(provider.enabled ? copy.disableAction : copy.enableAction),
    danger: provider.enabled,
  }
})

async function load() {
  if (busy.value) return
  loading.value = true
  loadIssue.value = undefined
  notice.value = ''
  clipboard.value = undefined
  const context = await getDeveloperContext()
  if (!context.ok) {
    loadIssue.value = context.issue
  } else if (!context.data.admin) {
    loadIssue.value = 'forbidden'
  } else {
    const result = await getProviderDirectory()
    if (result.ok) {
      providers.value = result.data.providers
      allowedIssuers.value = result.data.allowedIssuers
    } else {
      loadIssue.value = result.issue
    }
  }
  loading.value = false
}

function openForm(provider?: ManagedProvider) {
  if (busy.value || provider?.source === 'deployment') return
  formTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
  formIssue.value = undefined
  notice.value = ''
  editing.value = provider ?? 'new'
}

async function closeForm() {
  editing.value = undefined
  formIssue.value = undefined
  await nextTick()
  const target = formTrigger?.isConnected ? formTrigger : document.getElementById('provider-add')
  target?.focus()
  formTrigger = undefined
}

function setRow(provider: ManagedProvider) {
  const exists = providers.value.some(row => row.id === provider.id)
  providers.value = exists
    ? providers.value.map(row => row.id === provider.id ? provider : row)
    : [...providers.value, provider]
}

function providerStatus(provider: ManagedProvider): string {
  if (!provider.enabled) return copy.disabled
  return provider.available === false ? copy.temporarilyUnavailable : copy.enabled
}

async function save(draft: ProviderDraft) {
  if (busy.value || !editing.value) return
  busy.value = true
  formIssue.value = undefined
  const result = draft.type === 'create'
    ? await registerProvider(draft.input)
    : await updateProvider(draft.id, draft.input)
  if (result.ok) {
    setRow(result.data)
    notice.value = draft.type === 'create' ? copy.created : copy.saved
    await closeForm()
    const details = document.getElementById('upstream-details-' + result.data.id)
    if (details instanceof HTMLDetailsElement) details.open = true
  } else {
    formIssue.value = result.issue
  }
  busy.value = false
}

function confirmToggle(provider: ManagedProvider) {
  if (busy.value || provider.source === 'deployment') return
  actionIssue.value = undefined
  notice.value = ''
  toggling.value = provider
}

function cancelToggle() {
  toggling.value = undefined
  actionIssue.value = undefined
}

async function toggle() {
  const current = toggling.value
  if (busy.value || !current) return
  busy.value = true
  actionIssue.value = undefined
  const result = await setProviderEnabled(current, !current.enabled)
  if (result.ok) {
    setRow(result.data)
    notice.value = (result.data.enabled ? copy.enableAction : copy.disableAction).done
    cancelToggle()
  } else {
    actionIssue.value = result.issue
  }
  busy.value = false
}

async function copyCallback(provider: ManagedProvider) {
  try {
    await navigator.clipboard.writeText(provider.callbackUri)
    clipboard.value = { id: provider.id, status: 'copied' }
  } catch {
    const input = document.getElementById('provider-callback-' + provider.id)
    if (input instanceof HTMLInputElement) {
      input.focus()
      input.select()
    }
    clipboard.value = { id: provider.id, status: 'copyFailed' }
  }
}

onMounted(load)
</script>

<template>
  <section class="developer-workspace" aria-labelledby="provider-admin-title">
    <a class="flow-link developer-back" href="/admin/catalog">{{ copy.catalog }}</a>
    <header class="developer-header">
      <div>
        <h1 id="provider-admin-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
      <ElButton
        v-if="!loading && !loadIssue && !editing" id="provider-add" class="flow-button" type="primary"
        :disabled="busy" @click="openForm()"
      >{{ copy.add }}</ElButton>
    </header>
    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="loadIssue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[loadIssue] }}</p>
      <a v-if="loadIssue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="loadIssue !== 'forbidden'" class="flow-button secondary-button" @click="load">
        {{ messages.auth.retry }}
      </ElButton>
    </div>
    <template v-else>
      <p v-if="notice" class="flow-message" role="status">{{ notice }}</p>
      <ProviderConfigForm
        v-if="editing" :provider="editing === 'new' ? undefined : editing" :allowed-issuers="allowedIssuers"
        :occupied-kinds="occupiedKinds" :saving="busy" :issue="formIssue"
        @cancel="closeForm" @save="save"
      />
      <section v-show="!editing" class="developer-list" aria-labelledby="provider-list-title">
        <div class="developer-list-heading">
          <h2 id="provider-list-title">{{ copy.list }}</h2>
          <ElButton class="flow-button secondary-button" :disabled="busy" @click="load">{{ copy.refresh }}</ElButton>
        </div>
        <div v-if="!providers.length" class="developer-empty">
          <h3>{{ copy.empty }}</h3>
          <p>{{ copy.emptyHint }}</p>
        </div>
        <details
          v-for="provider in providers" :id="'upstream-details-' + provider.id" :key="provider.id"
          class="developer-record"
        >
          <summary class="developer-row">
            <span class="developer-app-identity">
              <strong>{{ provider.displayName }}</strong>
              <code>{{ provider.id }}</code>
            </span>
            <span class="developer-app-profile">{{ copy[provider.source] }}</span>
            <span class="developer-app-status" :data-active="provider.enabled && provider.available !== false">
              {{ providerStatus(provider) }}
            </span>
            <span class="developer-row-control">
              <span class="developer-show-detail">{{ copy.open }}</span>
              <span class="developer-hide-detail">{{ copy.close }}</span>
            </span>
          </summary>
          <div class="developer-record-content">
            <dl class="developer-record-fields">
              <div>
                <dt>{{ copy.providerKind }}</dt>
                <dd>{{ copy.names[provider.kind] }}</dd>
              </div>
              <div v-if="provider.issuer">
                <dt>{{ copy.issuer }}</dt>
                <dd><code>{{ provider.issuer }}</code></dd>
              </div>
              <div>
                <dt>{{ copy.clientId }}</dt>
                <dd><code>{{ provider.clientId }}</code></dd>
              </div>
              <div>
                <dt>{{ copy.secret }}</dt>
                <dd>{{ provider.hasSecret ? copy.secretPresent : copy.secretMissing }}</dd>
              </div>
            </dl>
            <p v-if="provider.kind !== 'github'" class="developer-hint provider-trust-note">
              {{ provider.trustVerifiedEmail ? copy.trustEnabled : copy.trustDisabled }}
            </p>
            <div class="provider-callback">
              <label :for="'provider-callback-' + provider.id" class="developer-label">{{ copy.callback }}</label>
              <div class="developer-secret">
                <input :id="'provider-callback-' + provider.id" :value="provider.callbackUri" readonly spellcheck="false">
                <ElButton class="flow-button secondary-button" @click="copyCallback(provider)">{{ copy.copyCallback }}</ElButton>
              </div>
              <p class="developer-hint">{{ copy.callbackHint }}</p>
              <p v-if="clipboard?.id === provider.id" class="developer-copy-note" role="status">{{ copy[clipboard.status] }}</p>
            </div>
            <p v-if="provider.source === 'deployment'" class="developer-hint provider-readonly-note">{{ copy.deploymentHint }}</p>
            <div v-else class="developer-actions developer-record-actions">
              <ElButton class="flow-button secondary-button" :disabled="busy" @click="openForm(provider)">{{ copy.edit }}</ElButton>
              <ElButton
                class="flow-button secondary-button" :class="{ 'developer-danger-text': provider.enabled }"
                :disabled="busy" @click="confirmToggle(provider)"
              >{{ provider.enabled ? copy.disable : copy.enable }}</ElButton>
            </div>
          </div>
        </details>
      </section>
    </template>
    <PortalActionDialog
      :state="dialog" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? copy.errors[actionIssue] : undefined"
      @confirm="toggle" @dismiss="cancelToggle"
    />
  </section>
</template>
