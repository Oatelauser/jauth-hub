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
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import DeveloperApplicationForm from './DeveloperApplicationForm.vue'
import '../styles/developer.css'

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
  <section class="developer-workspace" aria-labelledby="developer-title">
    <a class="flow-link developer-back" href="/account/connections">{{ copy.account }}</a>
    <header class="developer-header">
      <div>
        <h1 id="developer-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
      <ElButton
        v-if="!loading && !loadIssue && !editor" id="developer-create" class="flow-button" type="primary"
        :disabled="!resources.length" @click="openEditor()"
      >
        {{ copy.create }}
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
          <h2 id="developer-list-title">{{ copy.list }}</h2>
          <ElButton class="flow-button secondary-button" @click="load">{{ copy.reload }}</ElButton>
        </div>
        <div v-if="applications.length === 0" class="developer-empty">
          <h3>{{ copy.empty }}</h3>
          <p>{{ resources.length ? copy.emptyHint : copy.noResources }}</p>
        </div>
        <details v-for="application in applications" :key="application.id" class="developer-record">
          <summary class="developer-row">
            <span class="developer-app-identity">
              <strong>{{ application.name }}</strong>
              <code :aria-label="copy.clientId + ' ' + application.clientId">{{ application.clientId }}</code>
            </span>
            <span class="developer-app-profile">{{ copy[application.profile] }}</span>
            <span class="developer-app-status" :data-active="application.enabled">
              {{ application.enabled ? copy.enabled : copy.disabled }}
            </span>
            <span class="developer-row-control">
              <span class="developer-show-detail">{{ copy.configuration }}</span>
              <span class="developer-hide-detail">{{ copy.hideConfiguration }}</span>
            </span>
          </summary>
          <div class="developer-record-content">
            <dl class="developer-record-fields">
              <div>
                <dt>{{ copy.resource }}</dt>
                <dd>{{ resourceName(application.resourceId) }}</dd>
              </div>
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
          </div>
        </details>
      </section>
    </template>
    <PortalActionDialog
      :state="dialogContent" :busy="saving" :issue="dialogIssue" @confirm="executeAction" @dismiss="closeDialog"
    />
  </section>
</template>
