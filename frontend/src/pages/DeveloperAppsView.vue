<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  actOnDeveloperApplication,
  createDeveloperApplication,
  getDeveloperApps,
  updateDeveloperApplication,
  type ApplicationAction,
  type ClientDraft,
  type DeveloperApplication,
  type DeveloperIssue,
  type DeveloperResource,
} from '../api/developer'
import { developerMessages } from '../locales/developer'
import { messages } from '../locales/messages'
import PortalIcon from '../components/PortalIcon.vue'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import DeveloperApplicationForm from './DeveloperApplicationForm.vue'
import '../styles/developer.css'
import '../styles/developer-apps.css'

const copy = developerMessages['zh-CN']
type DeveloperDialogState =
  | { type: 'confirm'; action: ApplicationAction; name: string; id: string }
  | Extract<PortalDialogState, { type: 'secret' }>
const applications = ref<DeveloperApplication[]>([])
const resources = ref<DeveloperResource[]>([])
const loading = ref(true)
const loadIssue = ref<DeveloperIssue>()
const editor = ref<'new' | DeveloperApplication>()
const dialog = ref<DeveloperDialogState>()
const editorIssue = ref<DeveloperIssue>()
const dialogIssue = ref<DeveloperIssue>()
const saving = ref(false)
const notice = ref('')
const search = ref('')
const filter = ref<'all' | 'public' | 'confidential' | 'enabled' | 'disabled'>('all')
const visibleApplications = computed(() => {
  const query = search.value.trim().toLocaleLowerCase()
  return applications.value.filter(application => {
    if (filter.value === 'enabled' && !application.enabled) return false
    if (filter.value === 'disabled' && application.enabled) return false
    if ((filter.value === 'public' || filter.value === 'confidential') && application.profile !== filter.value) return false
    return !query || [application.name, application.clientId, application.resourceId, resourceName(application.resourceId)]
      .some(value => value.toLocaleLowerCase().includes(query))
  })
})
let editorTrigger: HTMLElement | undefined
const dialogContent = computed<PortalDialogState | undefined>(() => {
  const current = dialog.value
  if (current?.type !== 'confirm') return current
  return {
    type: 'confirm',
    name: current.name,
    ...copy.actions[current.action],
    danger: current.action === 'disable' || current.action === 'replace-secret',
  }
})

async function load() {
  loading.value = true
  loadIssue.value = undefined
  notice.value = ''
  const result = await getDeveloperApps()
  if (result.ok) {
    applications.value = result.data.applications
    resources.value = result.data.resources
  } else {
    loadIssue.value = result.issue
  }
  loading.value = false
}

function openEditor(application?: DeveloperApplication) {
  if (saving.value || (!application && !resources.value.length)) return
  editorTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
  notice.value = ''
  editorIssue.value = undefined
  editor.value = application ?? 'new'
}

async function closeEditor() {
  editor.value = undefined
  editorIssue.value = undefined
  await nextTick()
  const target = editorTrigger?.isConnected ? editorTrigger : document.getElementById('developer-create')
  target?.focus()
  editorTrigger = undefined
}

function updateRow(application: DeveloperApplication) {
  if (applications.value.some(row => row.id === application.id)) {
    applications.value = applications.value.map(row => row.id === application.id ? application : row)
  } else {
    applications.value = [...applications.value, application]
  }
}

async function save(draft: ClientDraft) {
  const current = editor.value
  if (!current || saving.value) return
  saving.value = true
  editorIssue.value = undefined
  if (current === 'new') {
    const result = await createDeveloperApplication(draft)
    if (!result.ok) {
      editorIssue.value = result.issue
    } else if ((draft.profile === 'confidential') !== Boolean(result.data.clientSecret)) {
      editorIssue.value = 'unavailable'
    } else {
      updateRow(result.data.application)
      notice.value = copy.created
      await closeEditor()
      if (result.data.clientSecret) {
        dialog.value = { type: 'secret', name: result.data.application.name, value: result.data.clientSecret }
      }
    }
  } else {
    const { name, redirectUris, scopes } = draft
    const result = await updateDeveloperApplication(current.id, { name, redirectUris, scopes })
    if (result.ok) {
      updateRow(result.data)
      notice.value = copy.saved
      await closeEditor()
    } else {
      editorIssue.value = result.issue
    }
  }
  saving.value = false
}

function availableActions(application: DeveloperApplication): ApplicationAction[] {
  if (application.profile === 'public') return application.enabled ? ['disable'] : ['enable']
  return application.enabled ? ['rotate', 'disable'] : ['replace-secret', 'enable']
}

function openAction(action: ApplicationAction, application: DeveloperApplication) {
  notice.value = ''
  dialogIssue.value = undefined
  dialog.value = { type: 'confirm', action, id: application.id, name: application.name }
}

function closeDialog() {
  dialog.value = undefined
  dialogIssue.value = undefined
}

async function executeAction() {
  const pending = dialog.value
  if (pending?.type !== 'confirm' || saving.value) return
  saving.value = true
  dialogIssue.value = undefined
  const result = await actOnDeveloperApplication(pending.id, pending.action)
  if (!result.ok) {
    dialogIssue.value = result.issue
  } else if ((pending.action === 'rotate' || pending.action === 'replace-secret') && !result.data.clientSecret) {
    dialogIssue.value = 'unavailable'
  } else {
    updateRow(result.data.application)
    notice.value = copy.actions[pending.action].done
    dialog.value = result.data.clientSecret
      ? {
          type: 'secret',
          name: result.data.application.name,
          value: result.data.clientSecret,
          previousValidUntil: result.data.previousValidUntil,
        }
      : undefined
  }
  saving.value = false
}

function resourceName(id: string) {
  return resources.value.find(resource => resource.id === id)?.name ?? id
}

function clearSecret() {
  if (dialog.value?.type === 'secret') closeDialog()
}

onMounted(async () => {
  window.addEventListener('pagehide', clearSecret)
  await load()
  if (!loadIssue.value && window.location.pathname === '/developer/apps/new') openEditor()
})
onBeforeUnmount(() => window.removeEventListener('pagehide', clearSecret))
</script>

<template>
  <section class="developer-workspace developer-apps" aria-labelledby="developer-title">
    <header class="developer-header">
      <div>
        <h1 id="developer-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
      <ElButton
        v-if="!loading && !loadIssue && !editor && applications.length" id="developer-create" class="flow-button developer-create" type="primary"
        :disabled="!resources.length" @click="openEditor()"
      >
        <PortalIcon name="plus" />{{ copy.create }}
      </ElButton>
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
      <DeveloperApplicationForm
        v-if="editor" :application="editor === 'new' ? undefined : editor" :resources="resources"
        :saving="saving" :issue="editorIssue" @save="save" @cancel="closeEditor"
      />
      <section v-show="!editor" class="developer-list" aria-labelledby="developer-list-title">
        <div class="developer-list-heading">
          <h2 id="developer-list-title">
            {{ copy.list }} <span class="developer-app-count">{{ applications.length }}</span>
          </h2>
          <button type="button" class="flow-link text-button developer-refresh" @click="load">{{ copy.reload }}</button>
        </div>
        <div v-if="applications.length" class="developer-app-filters">
          <label class="developer-search">
            <PortalIcon name="search" />
            <input v-model="search" type="search" :aria-label="copy.search" :placeholder="copy.search">
          </label>
          <select v-model="filter" class="flow-input" :aria-label="copy.filter">
            <option value="all">{{ copy.all }}</option>
            <option value="confidential">{{ copy.confidential }}</option>
            <option value="public">{{ copy.public }}</option>
            <option value="enabled">{{ copy.enabled }}</option>
            <option value="disabled">{{ copy.disabled }}</option>
          </select>
        </div>
        <div v-if="!applications.length" class="developer-empty developer-app-empty">
          <span class="developer-app-mark"><PortalIcon name="apps" /></span>
          <div>
            <h3>{{ copy.empty }}</h3>
            <p>{{ resources.length ? copy.emptyHint : copy.noResources }}</p>
          </div>
          <ElButton
            v-if="resources.length" id="developer-create" class="flow-button developer-create" type="primary"
            @click="openEditor()"
          >
            <PortalIcon name="plus" />{{ copy.create }}
          </ElButton>
        </div>
        <p v-else-if="!visibleApplications.length" class="flow-message" role="status">{{ copy.noMatches }}</p>
        <div v-else class="developer-app-grid">
          <article
            v-for="application in visibleApplications" :key="application.id" class="developer-app-card"
            :aria-labelledby="'application-title-' + application.id"
          >
            <header class="developer-app-mast">
              <span class="developer-app-mark" :data-profile="application.profile">
                <PortalIcon :name="application.profile === 'public' ? 'apps' : 'layers'" />
              </span>
              <span class="developer-app-pill" :data-active="application.enabled">
                {{ application.enabled ? copy.enabled : copy.disabled }}
              </span>
            </header>
            <h3 :id="'application-title-' + application.id">{{ application.name }}</h3>
            <code class="developer-app-id" :aria-label="copy.clientId + ' ' + application.clientId">{{ application.clientId }}</code>
            <dl class="developer-app-facts">
              <div>
                <dt>{{ copy.profile }}</dt><dd>{{ copy[application.profile] }}</dd>
              </div>
              <div>
                <dt>{{ copy.resource }}</dt><dd>{{ resourceName(application.resourceId) }}</dd>
              </div>
            </dl>
            <details class="developer-app-details">
              <summary>
                <span>{{ copy.manage }}</span>
                <PortalIcon name="chevron-right" />
              </summary>
              <dl class="developer-record-fields">
                <div>
                  <dt>{{ copy.scopes }}</dt>
                  <dd><code v-for="scope in application.scopes" :key="scope">{{ scope }}</code></dd>
                </div>
                <div class="developer-record-redirects">
                  <dt>{{ copy.redirectUris }}</dt>
                  <dd><code v-for="uri in application.redirectUris" :key="uri">{{ uri }}</code></dd>
                </div>
              </dl>
              <p v-if="application.profile === 'confidential' && application.activeCredentials !== undefined">
                {{ copy.activeCredentials.replace('{count}', String(application.activeCredentials)) }}
              </p>
              <div class="developer-actions developer-record-actions">
                <ElButton class="flow-button secondary-button" @click="openEditor(application)">{{ copy.edit }}</ElButton>
                <ElButton
                  v-for="action in availableActions(application)" :key="action" class="flow-button secondary-button"
                  :class="{ 'developer-danger-text': action === 'disable' || action === 'replace-secret' }"
                  @click="openAction(action, application)"
                >
                  {{ action === 'replace-secret' ? copy.replaceSecret : copy[action] }}
                </ElButton>
              </div>
            </details>
          </article>
        </div>
      </section>
    </template>
    <PortalActionDialog
      :state="dialogContent" :busy="saving" :issue="dialogIssue" @confirm="executeAction" @dismiss="closeDialog"
    />
  </section>
</template>
