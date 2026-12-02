<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { PortalIssue } from '../api/portal'
import { getSecurityAudit, type AuditEntry, type AuditFilter } from '../api/securityAudit'
import { accountLifecycleMessages, formatAccountDate } from '../locales/accountLifecycle'
import { adminMessages } from '../locales/admin'
import { messages } from '../locales/messages'
import { auditMessages } from '../locales/securityAudit'
import '../styles/developer.css'
import '../styles/account-lifecycle.css'

const copy = auditMessages['zh-CN']
const lifecycle = accountLifecycleMessages['zh-CN']
const eventNames: Readonly<Record<string, string>> = copy.events
const filters = [
  { name: 'eventType', maxLength: 96 },
  { name: 'actorAccountId', maxLength: 36 },
  { name: 'targetAccountId', maxLength: 36 },
] as const
const metadataFields = ['eventId', 'eventType', 'actorAccountId', 'targetAccountId', 'registeredClientId', 'providerId', 'peerIp', 'userAgent'] as const
const emptyFilter = (): AuditFilter => ({ eventType: '', actorAccountId: '', targetAccountId: '' })
const query = ref(emptyFilter())
const applied = ref(emptyFilter())
const entries = ref<AuditEntry[]>([])
const nextCursor = ref<string | null>(null)
const issue = ref<PortalIssue>()
const loaded = ref(false)
const loading = ref(false)
const moreFailed = ref(false)
const results = ref<HTMLElement>()

function eventLabel(eventType: string): string {
  return Object.hasOwn(eventNames, eventType) ? eventNames[eventType] : eventType
}

async function load(append = false) {
  if (loading.value || (append && !nextCursor.value)) return
  loading.value = true
  issue.value = undefined
  moreFailed.value = false
  if (!append) {
    nextCursor.value = null
    entries.value = []
  }
  const result = await getSecurityAudit(applied.value, nextCursor.value)
  if (result.ok) {
    loaded.value = true
    nextCursor.value = result.data.nextCursor
    const firstNew = entries.value.length
    const known = new Set(entries.value.map(entry => entry.eventId))
    entries.value = entries.value.concat(result.data.entries.filter(entry => !known.has(entry.eventId)))
    if (append && entries.value.length > firstNew) {
      await nextTick()
      results.value?.children[firstNew]?.querySelector('summary')?.focus()
    }
  } else {
    issue.value = result.issue
    moreFailed.value = append
    if (result.issue === 'login' || result.issue === 'forbidden') {
      entries.value = []
      nextCursor.value = null
      loaded.value = false
      moreFailed.value = false
    }
  }
  loading.value = false
}

function applyFilters() {
  if (loading.value) return
  applied.value = { ...query.value }
  void load()
}

function clearFilters() {
  query.value = emptyFilter()
  applyFilters()
}

onMounted(() => load())
</script>

<template>
  <section class="developer-workspace" aria-labelledby="security-audit-title">
    <nav class="account-nav developer-back" :aria-label="copy.title">
      <a class="flow-link" href="/account/connections">{{ adminMessages['zh-CN'].account }}</a>
      <a v-if="loaded" class="flow-link" href="/admin/accounts">{{ lifecycle.admin.title }}</a>
    </nav>
    <header class="developer-header">
      <div>
        <h1 id="security-audit-title" class="flow-title">{{ copy.title }}</h1>
        <p class="flow-intro">{{ copy.intro }}</p>
      </div>
    </header>
    <form v-if="loaded" class="account-search" method="post" @submit.prevent="applyFilters">
      <div v-for="field in filters" :key="field.name">
        <label class="flow-label" :for="`audit-${field.name}`">{{ copy[field.name] }}</label>
        <input
          :id="`audit-${field.name}`" v-model="query[field.name]" class="flow-input"
          :maxlength="field.maxLength" :list="field.name === 'eventType' ? 'audit-known-events' : undefined"
          autocomplete="off" autocapitalize="none" spellcheck="false"
        >
      </div>
      <datalist id="audit-known-events">
        <option v-for="(title, eventType) in copy.events" :key="eventType" :value="eventType" :label="title" />
      </datalist>
      <ElButton class="flow-button" native-type="submit" type="primary" :disabled="loading">{{ copy.filter }}</ElButton>
      <ElButton class="flow-button secondary-button" :disabled="loading" @click="clearFilters">{{ copy.resetFilter }}</ElButton>
    </form>
    <div v-if="issue" class="flow-message" data-tone="error" role="alert">
      {{ issue === 'forbidden' ? copy.roleDenied : issue === 'invalid' ? copy.invalid : lifecycle.common.errors[issue] }}
      <a v-if="issue === 'login'" href="/login" class="flow-link">{{ messages.auth.returnToLogin }}</a>
      <ElButton
        v-else-if="issue !== 'forbidden' && issue !== 'invalid' && !moreFailed"
        class="flow-button secondary-button" @click="load()"
      >{{ lifecycle.common.retry }}</ElButton>
    </div>
    <p v-if="loading" class="flow-help" role="status">{{ copy.loading }}</p>
    <p v-else-if="loaded && !entries.length && !issue" class="flow-message" role="status">{{ copy.empty }}</p>
    <ul v-if="entries.length" ref="results" class="account-lines audit-records" :aria-label="copy.results">
      <li v-for="entry in entries" :key="entry.eventId">
        <details class="audit-record">
          <summary class="audit-event">
            <strong>{{ eventLabel(entry.eventType) }}</strong>
            <time :datetime="entry.occurredAt">{{ formatAccountDate(entry.occurredAt) }}</time>
          </summary>
          <dl class="developer-record-fields audit-context">
            <template v-for="field in metadataFields" :key="field">
              <div v-if="entry[field] !== null">
                <dt>{{ copy[field] }}</dt>
                <dd><code>{{ entry[field] }}</code></dd>
              </div>
            </template>
          </dl>
        </details>
      </li>
    </ul>
    <div v-if="nextCursor" class="flow-actions audit-more">
      <ElButton class="flow-button secondary-button" :disabled="loading" @click="load(true)">
        {{ moreFailed ? lifecycle.common.retry : copy.more }}
      </ElButton>
    </div>
  </section>
</template>

<style scoped>
.audit-records {
  margin-block-start: var(--space-md);
}

.audit-record {
  border-block-start: 1px solid var(--color-border);
}

.audit-event {
  min-height: var(--control-height);
  padding: var(--space-sm) var(--space-xs);
  cursor: pointer;
  overflow-wrap: anywhere;
}

.audit-event time {
  margin-inline-start: var(--space-xs);
  color: var(--color-muted);
  font-size: 0.9rem;
}

.audit-record[open],
.audit-event:hover {
  background: var(--color-muted-surface);
}

.audit-context {
  padding: var(--space-xs) var(--space-sm) var(--space-sm);
}

.audit-more {
  justify-content: flex-start;
}
</style>
