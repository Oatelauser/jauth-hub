<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  createCatalogResource,
  createCatalogScope,
  getAdminCatalog,
  setCatalogScopeEnabled,
  setDeveloperEnabled,
  type CatalogResource,
  type CatalogScope,
  type DeveloperAccount,
} from '../api/admin'
import { getDeveloperContext } from '../api/developer'
import type { PortalIssue } from '../api/portal'
import { adminMessages } from '../locales/admin'
import { accountLifecycleMessages } from '../locales/accountLifecycle'
import { messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import { recoveryMessages } from '../locales/recovery'
import { auditMessages } from '../locales/securityAudit'
import { signupPolicyCopy } from '../locales/signupPolicy'
import AdminCatalogForm, { type CatalogDraft } from './AdminCatalogForm.vue'
import AdminDeveloperPanel from './AdminDeveloperPanel.vue'
import PortalActionDialog, { type PortalDialogState } from './PortalActionDialog.vue'
import '../styles/developer.css'
import '../styles/admin.css'

const copy = adminMessages['zh-CN']
type Operation = keyof typeof copy.operations
type CatalogAction = { type: 'confirm'; id: string; name: string; operation: Operation; enabled: boolean }
const resources = ref<CatalogResource[]>([])
const scopes = ref<CatalogScope[]>([])
const scopeResources = computed(() => resources.value.filter(resource => resource.enabled && resource.introspectionClientId))
const loading = ref(true)
const issue = ref<PortalIssue>()
const busy = ref(false)
const notice = ref('')
const creating = ref<CatalogDraft['kind']>()
const formIssue = ref<PortalIssue>()
const action = ref<CatalogAction | Extract<PortalDialogState, { type: 'secret' }>>()
const actionIssue = ref<PortalIssue>()
const developerChange = ref<{ id: string; enabled: boolean }>()
const dialogContent = computed<PortalDialogState | undefined>(() => {
  const current = action.value
  if (current?.type !== 'confirm') return current
  return {
    type: 'confirm',
    name: current.name,
    ...copy.operations[current.operation],
    danger: !current.enabled,
  }
})
let formTrigger: HTMLElement | undefined

async function load() {
  loading.value = true
  issue.value = undefined
  const context = await getDeveloperContext()
  if (!context.ok) {
    issue.value = context.issue
  } else if (!context.data.admin) {
    issue.value = 'forbidden'
  } else {
    const result = await getAdminCatalog()
    if (result.ok) {
      resources.value = result.data.resources
      scopes.value = result.data.scopes
    } else {
      issue.value = result.issue
    }
  }
  loading.value = false
}

function startCreate(kind: CatalogDraft['kind']) {
  if (busy.value) return
  formTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
  creating.value = kind
  formIssue.value = undefined
  notice.value = ''
}

async function closeCreate() {
  creating.value = undefined
  formIssue.value = undefined
  await nextTick()
  formTrigger?.focus()
  formTrigger = undefined
}

async function save(draft: CatalogDraft) {
  if (busy.value) return
  busy.value = true
  formIssue.value = undefined
  if (draft.kind === 'resource') {
    const result = await createCatalogResource(draft.input)
    if (result.ok) {
      const { resource, clientSecret } = result.data
      resources.value = [...resources.value, resource]
      notice.value = copy.savedResource
      await closeCreate()
      action.value = {
        type: 'secret', name: resource.name, value: clientSecret,
        identifier: resource.introspectionClientId ?? undefined,
      }
    } else {
      formIssue.value = result.issue
    }
  } else {
    const result = await createCatalogScope(draft.input)
    if (result.ok) {
      scopes.value = [...scopes.value, result.data]
      notice.value = copy.savedScope
      await closeCreate()
    } else {
      formIssue.value = result.issue
    }
  }
  busy.value = false
}

function confirmScope(scope: CatalogScope) {
  showConfirmation(scope.id, scope.name, scope.enabled ? 'disableScope' : 'enableScope', !scope.enabled)
}

function confirmDeveloper(account: DeveloperAccount) {
  showConfirmation(account.id, account.username, account.developer ? 'revokeDeveloper' : 'grantDeveloper', !account.developer)
}

function showConfirmation(id: string, name: string, operation: Operation, enabled: boolean) {
  if (busy.value) return
  notice.value = ''
  actionIssue.value = undefined
  action.value = { type: 'confirm', id, name, operation, enabled }
}

function closeAction() {
  action.value = undefined
  actionIssue.value = undefined
}

async function execute() {
  const pending = action.value
  if (busy.value || pending?.type !== 'confirm') return
  busy.value = true
  actionIssue.value = undefined
  const isScope = pending.operation === 'disableScope' || pending.operation === 'enableScope'
  const result = await (isScope ? setCatalogScopeEnabled : setDeveloperEnabled)(pending.id, pending.enabled)
  if (result.ok) {
    if (isScope) {
      scopes.value = scopes.value.map(scope => scope.id === pending.id ? { ...scope, enabled: result.data.enabled } : scope)
    } else {
      developerChange.value = { id: pending.id, enabled: result.data.enabled }
    }
    notice.value = copy.operations[pending.operation].done
    closeAction()
  } else {
    actionIssue.value = result.issue
  }
  busy.value = false
}

function resourceName(id: string | null) {
  if (id === null) return copy.globalScope
  return resources.value.find(resource => resource.id === id)?.name ?? id
}

function clearSecret() {
  if (action.value?.type === 'secret') closeAction()
}

onMounted(() => {
  window.addEventListener('pagehide', clearSecret)
  void load()
})
onBeforeUnmount(() => window.removeEventListener('pagehide', clearSecret))
</script>

<template>
  <section class="developer-workspace" aria-labelledby="admin-catalog-title">
    <div class="admin-nav developer-back">
      <a class="flow-link" href="/account/connections">{{ copy.account }}</a>
      <a v-if="!loading && !issue" class="flow-link" href="/admin/providers">{{ providerMessages['zh-CN'].title }}</a>
      <a v-if="!loading && !issue" class="flow-link" href="/admin/settings">{{ signupPolicyCopy.title }}</a>
      <a v-if="!loading && !issue" class="flow-link" href="/admin/recovery">{{ recoveryMessages['zh-CN'].admin.title }}</a>
      <a v-if="!loading && !issue" class="flow-link" href="/admin/accounts">{{ accountLifecycleMessages['zh-CN'].admin.title }}</a>
      <a v-if="!loading && !issue" class="flow-link" href="/admin/audit">{{ auditMessages['zh-CN'].title }}</a>
    </div>
    <header class="developer-header">
      <div>
        <h1 id="admin-catalog-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
    </header>
    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="issue">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[issue] }}</p>
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      <ElButton v-else-if="issue !== 'forbidden'" class="flow-button secondary-button" @click="load">{{ messages.auth.retry }}</ElButton>
    </div>
    <template v-else>
      <p v-if="notice" class="flow-message" role="status">{{ notice }}</p>
      <section id="admin-resources" class="admin-section" aria-labelledby="resources-title">
        <div class="admin-section-header">
          <h2 id="resources-title">{{ copy.resources }}</h2>
          <ElButton class="flow-button" type="primary" :disabled="busy" @click="startCreate('resource')">
            {{ copy.createResource }}
          </ElButton>
        </div>
        <AdminCatalogForm
          v-if="creating === 'resource'" kind="resource" :resources="scopeResources" :busy="busy"
          :issue="formIssue" @save="save" @cancel="closeCreate"
        />
        <p v-if="!resources.length" class="flow-message" role="status">{{ copy.emptyResources }}</p>
        <ul v-else class="admin-records">
          <li v-for="resource in resources" :key="resource.id" class="admin-record">
            <div class="admin-record-identity">
              <strong>{{ resource.name }}</strong>
              <code>{{ resource.id }}</code>
              <small v-if="resource.introspectionClientId">{{ copy.clientId }} <code>{{ resource.introspectionClientId }}</code></small>
              <small v-else>{{ copy.systemResource }}</small>
            </div>
            <span class="developer-app-status" :data-active="resource.enabled">
              {{ resource.enabled ? copy.enabled : copy.disabled }}
            </span>
          </li>
        </ul>
      </section>

      <section id="admin-scopes" class="admin-section" aria-labelledby="scopes-title">
        <div class="admin-section-header">
          <h2 id="scopes-title">{{ copy.scopes }}</h2>
          <ElButton class="flow-button secondary-button" :disabled="busy || !scopeResources.length" @click="startCreate('scope')">
            {{ copy.createScope }}
          </ElButton>
        </div>
        <p v-if="!scopeResources.length" class="developer-hint">{{ copy.resourceNeeded }}</p>
        <AdminCatalogForm
          v-if="creating === 'scope'" kind="scope" :resources="scopeResources" :busy="busy"
          :issue="formIssue" @save="save" @cancel="closeCreate"
        />
        <p v-if="!scopes.length" class="flow-message" role="status">{{ copy.emptyScopes }}</p>
        <ul v-else class="admin-records">
          <li v-for="scope in scopes" :key="scope.id" class="admin-record">
            <div class="admin-record-identity">
              <strong>{{ scope.name }}</strong>
              <code>{{ scope.id }}</code>
              <small>{{ resourceName(scope.resourceId) }}</small>
            </div>
            <span class="developer-app-status" :data-active="scope.enabled">
              {{ scope.enabled ? copy.enabled : copy.disabled }}
            </span>
            <ElButton
              class="flow-button secondary-button" :class="{ 'developer-danger-text': scope.enabled }" :disabled="busy"
              @click="confirmScope(scope)"
            >{{ scope.enabled ? copy.disableScope : copy.enableScope }}</ElButton>
          </li>
        </ul>
      </section>

      <AdminDeveloperPanel :change="developerChange" :busy="busy" @toggle="confirmDeveloper" />
    </template>
    <PortalActionDialog
      :state="dialogContent" :busy="busy" :issue="actionIssue" :issue-text="actionIssue ? copy.errors[actionIssue] : undefined"
      @confirm="execute" @dismiss="closeAction"
    />
  </section>
</template>
