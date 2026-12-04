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
import PortalIcon from '../components/PortalIcon.vue'
import { messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import ProviderConfigForm, { type ProviderDraft } from './ProviderConfigForm.vue'
import ProviderEntry from './ProviderEntry.vue'
import '../styles/developer.css'
import '../styles/providers.css'

const copy = providerMessages['zh-CN']
const platformIssuers = { github: 'https://github.com', google: 'https://accounts.google.com' }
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
const expanded = ref<ProviderId>()
const previewing = ref(false)
const search = ref('')
const sourceFilter = ref<'' | 'database' | 'deployment' | 'disabled'>('')
const busy = ref(false)
const notice = ref('')
let formTrigger: HTMLElement | undefined
const previewProviders = computed(() => providers.value.filter(provider => provider.enabled && provider.available !== false))
const visibleProviders = computed(() => {
  const query = search.value.trim().toLowerCase()
  const source = sourceFilter.value
  return providers.value.filter(provider => {
    const matchesQuery = !query || [
      provider.displayName, provider.id, providerIssuer(provider),
    ].some(value => value?.toLowerCase().includes(query))
    const matchesSource = !source || (source === 'disabled' ? !provider.enabled : provider.source === source)
    return matchesQuery && matchesSource
  })
})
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
  previewing.value = false
  editing.value = provider ?? 'new'
}

async function closeForm() {
  editing.value = undefined
  formIssue.value = undefined
  await nextTick()
  const target = formTrigger?.isConnected ? formTrigger
    : document.getElementById(providers.value.length ? 'provider-add' : 'provider-add-empty')
  target?.focus()
  formTrigger = undefined
}

function setRow(provider: ManagedProvider) {
  const exists = providers.value.some(row => row.id === provider.id)
  providers.value = exists
    ? providers.value.map(row => row.id === provider.id ? provider : row)
    : [...providers.value, provider]
}

function providerIssuer(provider: ManagedProvider): string | undefined {
  return provider.issuer || (provider.kind === 'oidc' ? undefined : platformIssuers[provider.kind])
}

function toggleDetails(id: ProviderId) {
  expanded.value = expanded.value === id ? undefined : id
}

function resetFilters() {
  search.value = ''
  sourceFilter.value = ''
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
    if (draft.type === 'create') resetFilters()
    expanded.value = result.data.id
    await closeForm()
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

onMounted(load)
</script>

<template>
  <section class="developer-workspace provider-workspace" aria-labelledby="provider-admin-title">
    <p v-if="notice && !loading && !loadIssue" class="flow-message provider-notice" role="status">
      <PortalIcon name="check" />{{ notice }}
    </p>
    <header class="provider-heading">
      <div>
        <h1 id="provider-admin-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
      <div v-if="!loading && !loadIssue && !editing && providers.length" class="provider-heading-actions">
        <ElButton
          class="flow-button secondary-button" :aria-expanded="previewing" aria-controls="provider-preview"
          @click="previewing = !previewing"
        >{{ copy.preview }}</ElButton>
        <ElButton id="provider-add" class="flow-button" type="primary" :disabled="busy" @click="openForm()">
          {{ copy.add }}
        </ElButton>
      </div>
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
      <ProviderConfigForm
        v-if="editing" :provider="editing === 'new' ? undefined : editing" :allowed-issuers="allowedIssuers"
        :occupied-kinds="occupiedKinds" :saving="busy" :issue="formIssue"
        @cancel="closeForm" @save="save"
      />
      <section
        id="provider-preview" v-show="!editing && previewing" class="provider-preview"
        aria-labelledby="provider-preview-title"
      >
        <h2 id="provider-preview-title">{{ copy.preview }}</h2>
        <ul v-if="previewProviders.length" class="provider-preview-list">
          <li v-for="provider in previewProviders" :key="provider.id">
            <PortalIcon :name="provider.kind === 'oidc' ? 'network' : 'globe'" />
            {{ copy.previewChoice.replace('{name}', provider.displayName) }}
          </li>
        </ul>
        <p v-else>{{ copy.previewEmpty }}</p>
      </section>
      <section v-show="!editing" class="provider-directory" aria-labelledby="provider-list-title">
        <h2 id="provider-list-title">
          {{ copy.list }}
          <span
            v-if="providers.length" class="provider-count" role="status"
            :aria-label="copy.matchCount.replace('{count}', String(visibleProviders.length))"
          >{{ visibleProviders.length }}</span>
        </h2>
        <div v-if="providers.length" class="provider-filters">
          <div class="provider-search">
            <PortalIcon name="search" />
            <input v-model="search" type="search" :placeholder="copy.search" :aria-label="copy.search">
          </div>
          <select v-model="sourceFilter" :aria-label="copy.filter">
            <option value="">{{ copy.allSources }}</option>
            <option value="database">{{ copy.database }}</option>
            <option value="deployment">{{ copy.deployment }}</option>
            <option value="disabled">{{ copy.disabled }}</option>
          </select>
          <ElButton class="flow-button secondary-button" :disabled="busy" @click="load">{{ copy.refresh }}</ElButton>
        </div>
        <div v-if="!providers.length" class="provider-empty">
          <span class="provider-mark"><PortalIcon name="globe" /></span>
          <div>
            <h3>{{ copy.empty }}</h3>
            <p>{{ copy.emptyHint }}</p>
            <ElButton
              id="provider-add-empty" class="flow-button" type="primary" :disabled="busy" @click="openForm()"
            >{{ copy.add }}</ElButton>
          </div>
        </div>
        <div v-else-if="!visibleProviders.length" class="provider-empty">
          <span class="provider-mark"><PortalIcon name="search" /></span>
          <div>
            <h3>{{ copy.noMatches }}</h3>
            <ElButton class="flow-button secondary-button" @click="resetFilters">{{ copy.resetFilters }}</ElButton>
          </div>
        </div>
        <ProviderEntry
          v-for="provider in visibleProviders" :key="provider.id"
          :provider="provider" :issuer="providerIssuer(provider)" :expanded="expanded === provider.id" :busy="busy"
          @expand="toggleDetails(provider.id)" @edit="openForm(provider)" @toggle-enabled="confirmToggle(provider)"
        />
      </section>
    </template>
    <PortalActionDialog
      :state="dialog" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? copy.errors[actionIssue] : undefined"
      @confirm="toggle" @dismiss="cancelToggle"
    />
  </section>
</template>
