<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getManagedAccounts, type ManagedAccount } from '../api/accountLifecycle'
import { getAdminCatalog } from '../api/admin'
import { getProviderDirectory, type ManagedProvider } from '../api/providerAdmin'
import { getSecurityAudit, type AuditEntry } from '../api/securityAudit'
import PortalIcon from '../components/PortalIcon.vue'
import { formatAccountDate } from '../locales/accountLifecycle'
import { adminMessages } from '../locales/admin'
import { adminOverviewMessages } from '../locales/adminOverview'
import { messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import { auditMessages } from '../locales/securityAudit'
import '../styles/admin-overview.css'

const copy = adminOverviewMessages['zh-CN']
const providerCopy = providerMessages['zh-CN']
const auditCopy = auditMessages['zh-CN']
const eventNames: Readonly<Record<string, string>> = auditCopy.events
const loading = ref(true)
const accessIssue = ref<'login' | 'forbidden'>()
const accounts = ref<ManagedAccount[]>()
const apiCount = ref<number>()
const providers = ref<ManagedProvider[]>()
const audit = ref<AuditEntry[]>()
const pending = computed(() => accounts.value?.filter(account =>
  account.deletionState === 'REQUESTED' || account.deletionState === 'PROCESSING'))
const pendingPreview = computed(() => pending.value?.slice(0, 3))
const incomplete = computed(() => !accounts.value || apiCount.value === undefined || !providers.value || !audit.value)
const providerCount = computed(() => {
  const current = providers.value
  return current && current.filter(provider => provider.enabled).length + ' / ' + current.length
})
const lookupLimit = 50

function boundedCount(size: number): string {
  // 账号检索最多返回五十条，达到上限时不能当成精确总数。
  return size >= lookupLimit ? size + '+' : String(size)
}

function eventLabel(eventType: string): string {
  return Object.hasOwn(eventNames, eventType) ? eventNames[eventType] : eventType
}

async function load() {
  loading.value = true
  accessIssue.value = undefined
  const [accountResult, catalogResult, providerResult, auditResult] = await Promise.all([
    getManagedAccounts(''),
    getAdminCatalog(),
    getProviderDirectory(),
    getSecurityAudit({ eventType: '', actorAccountId: '', targetAccountId: '' }),
  ])
  for (const result of [accountResult, catalogResult, providerResult, auditResult]) {
    if (!result.ok && (result.issue === 'login' || result.issue === 'forbidden')) {
      accessIssue.value = result.issue
      loading.value = false
      return
    }
  }
  accounts.value = accountResult.ok ? accountResult.data : undefined
  apiCount.value = catalogResult.ok ? catalogResult.data.resources.length : undefined
  providers.value = providerResult.ok ? providerResult.data.providers : undefined
  audit.value = auditResult.ok ? auditResult.data.entries.slice(0, 4) : undefined
  loading.value = false
}

onMounted(load)
</script>

<template>
  <section class="admin-overview" aria-labelledby="admin-overview-title">
    <header>
      <h1 id="admin-overview-title" class="flow-title">{{ copy.title }}</h1>
      <p class="flow-intro">{{ copy.intro }}</p>
    </header>
    <p v-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="accessIssue" class="flow-message" data-tone="error" role="alert">
      {{ adminMessages['zh-CN'].errors[accessIssue] }}
      <a v-if="accessIssue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
    </div>
    <template v-else>
      <div v-if="incomplete" class="flow-message overview-retry" role="status">
        {{ copy.partial }}
        <ElButton class="flow-button secondary-button" @click="load">{{ copy.retry }}</ElButton>
      </div>
      <ul class="overview-metrics" :aria-label="copy.metrics">
        <li>
          <a href="/admin/accounts">
            <span class="overview-mark"><PortalIcon name="users" /></span>
            <span>{{ copy.accounts }}<strong>{{ accounts ? boundedCount(accounts.length) : '—' }}</strong></span>
            <PortalIcon name="chevron-right" />
          </a>
        </li>
        <li>
          <a href="/admin/catalog">
            <span class="overview-mark"><PortalIcon name="apps" /></span>
            <span>{{ copy.resources }}<strong>{{ apiCount ?? '—' }}</strong></span>
            <PortalIcon name="chevron-right" />
          </a>
        </li>
        <li>
          <a href="/admin/providers">
            <span class="overview-mark"><PortalIcon name="network" /></span>
            <span>{{ copy.activeProviders }}<strong>{{ providerCount ?? '—' }}</strong></span>
            <PortalIcon name="chevron-right" />
          </a>
        </li>
      </ul>

      <div class="overview-columns">
        <section class="overview-section" aria-labelledby="overview-tasks-heading">
          <header>
            <h2 id="overview-tasks-heading">
              {{ copy.tasks }}<span v-if="pending" class="overview-count">{{ boundedCount(pending.length) }}</span>
            </h2>
          </header>
          <p v-if="pending && !pending.length" class="overview-empty">{{ copy.tasksEmpty }}</p>
          <ul v-if="pendingPreview?.length" class="overview-rows">
            <li v-for="account in pendingPreview" :key="account.id">
              <a href="/admin/accounts" class="overview-row">
                <span class="overview-mark overview-task-mark"><PortalIcon name="users" /></span>
                <span>
                  <strong>{{ account.deletionState === 'PROCESSING' ? copy.inProgress : copy.pending }}</strong>
                  <small>{{ account.username ?? account.id }}</small>
                </span>
                <span class="overview-row-action">{{ copy.openTasks }} <PortalIcon name="chevron-right" /></span>
              </a>
            </li>
          </ul>
        </section>
        <section class="overview-section" aria-labelledby="overview-providers-heading">
          <header>
            <h2 id="overview-providers-heading">{{ copy.providerHeading }}</h2>
            <a class="overview-more" href="/admin/providers">{{ copy.openProviders }}</a>
          </header>
          <p v-if="providers && !providers.length" class="overview-empty">{{ providerCopy.empty }}</p>
          <ul v-if="providers?.length" class="overview-rows">
            <li v-for="provider in providers.slice(0, 3)" :key="provider.id" class="overview-row">
              <span class="overview-mark"><PortalIcon :name="provider.kind === 'oidc' ? 'network' : 'globe'" /></span>
              <span>
                <strong>{{ provider.displayName }}</strong>
                <small>{{ providerCopy[provider.source] }}</small>
              </span>
              <span class="overview-pill" :data-enabled="provider.enabled && provider.available !== false">
                {{ provider.enabled ? (provider.available === false ? providerCopy.temporarilyUnavailable : providerCopy.enabled) : providerCopy.disabled }}
              </span>
            </li>
          </ul>
        </section>
      </div>

      <section class="overview-section overview-audit" aria-labelledby="overview-audit-heading">
        <header>
          <h2 id="overview-audit-heading">{{ copy.auditHeading }}</h2>
          <a class="overview-more" href="/admin/audit">{{ copy.openAudit }}</a>
        </header>
        <p v-if="audit && !audit.length" class="overview-empty">{{ auditCopy.empty }}</p>
        <ul v-if="audit?.length" class="overview-rows">
          <li v-for="event in audit" :key="event.eventId" class="overview-row">
            <span class="overview-mark"><PortalIcon name="activity" /></span>
            <span>
              <strong>{{ eventLabel(event.eventType) }}</strong>
              <small v-if="event.providerId">{{ providers?.find(provider => provider.id === event.providerId)?.displayName ?? event.providerId }}</small>
            </span>
            <time :datetime="event.occurredAt">{{ formatAccountDate(event.occurredAt) }}</time>
          </li>
        </ul>
      </section>
    </template>
  </section>
</template>
