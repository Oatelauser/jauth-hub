<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  getAuthorizedApplications,
  getCsrfFields,
  type AuthorizedApplication,
  type CsrfFields,
} from '../api/authorization'
import PortalIcon from '../components/PortalIcon.vue'
import { messages } from '../locales/messages'
import ConfirmAccountAction from './ConfirmAccountAction.vue'
import '../styles/account-workspace.css'

type ApplicationsView =
  | { kind: 'loading' | 'unauthorized' | 'unreachable' }
  | { kind: 'ready'; applications: AuthorizedApplication[]; csrf: CsrfFields }

const copy = messages.auth.grants.applications
const query = new URLSearchParams(window.location.search)
const error = query.get('error')
const postError = error === 'expired' || error === 'unavailable' ? copy.errors[error] : undefined
const revoked = query.has('revoked')
const view = ref<ApplicationsView>({ kind: 'loading' })
const selectedApplication = ref<AuthorizedApplication>()
const dateFormat = new Intl.DateTimeFormat(document.documentElement.lang || undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
})

async function loadApplications() {
  view.value = { kind: 'loading' }
  const [applications, csrf] = await Promise.all([getAuthorizedApplications(), getCsrfFields()])
  if (applications.ok && csrf.ok && csrf.data.authenticated) {
    view.value = { kind: 'ready', applications: applications.data.applications, csrf: csrf.data }
    const anchor = window.location.hash.slice(1)
    if (anchor.startsWith('grant-')) {
      await nextTick()
      const row = document.getElementById(anchor)
      row?.focus({ preventScroll: true })
      row?.scrollIntoView({ block: 'start' })
    }
    return
  }
  const signedOut = (!applications.ok && applications.issue === 'unauthorized')
    || (csrf.ok ? !csrf.data.authenticated : csrf.issue === 'unauthorized')
  view.value = { kind: signedOut ? 'unauthorized' : 'unreachable' }
}

function revokeTitle(application: AuthorizedApplication) {
  return copy.revokeTitle.replace('{app}', () => application.name)
}

onMounted(loadApplications)
</script>

<template>
  <section class="account-workspace" aria-labelledby="applications-title">
    <header class="account-page-heading">
      <h1 id="applications-title" class="flow-title">{{ copy.title }}</h1>
      <p v-if="view.kind === 'ready'" class="flow-intro">{{ copy.description }}</p>
    </header>
    <p v-if="view.kind === 'loading'" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="view.kind === 'unauthorized' || view.kind === 'unreachable'">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[view.kind] }}</p>
      <ElButton v-if="view.kind === 'unreachable'" class="flow-button secondary-button" @click="loadApplications">
        {{ messages.auth.retry }}
      </ElButton>
      <a v-else class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </div>
    <section v-else-if="view.kind === 'ready'" class="account-panel applications-panel">
      <p v-if="postError" class="flow-message" data-tone="error" role="alert">{{ postError }}</p>
      <p v-else-if="revoked" class="flow-message" role="status">{{ copy.revoked }}</p>
      <p v-if="!view.applications.length" class="flow-message" role="status">{{ copy.empty }}</p>
      <ul v-else class="application-list">
        <li v-for="app in view.applications" :id="'grant-' + encodeURIComponent(app.id)" :key="app.id" class="application-row" tabindex="-1">
          <div class="application-heading">
            <span class="account-summary-icon"><PortalIcon name="layers" /></span>
            <div class="application-identity">
              <h2>{{ app.name }}</h2>
              <span class="application-meta">{{ copy.clientId }} <code>{{ app.clientId }}</code></span>
            </div>
            <ElButton
              class="flow-button secondary-button"
              aria-haspopup="dialog"
              :aria-label="revokeTitle(app)"
              @click="selectedApplication = app"
            >
              {{ copy.revoke }}
            </ElButton>
          </div>
          <p class="application-meta">
            {{ copy.lastUsed }}
            <time v-if="app.lastUsedAt" :datetime="app.lastUsedAt">{{ dateFormat.format(new Date(app.lastUsedAt)) }}</time>
            <span v-else>{{ copy.noUsage }}</span>
          </p>
          <ul v-if="app.scopes.length" class="scope-list" :aria-label="copy.permissions">
            <li v-for="(scope, index) in app.scopes" :key="index"><code>{{ scope }}</code></li>
          </ul>
          <p v-else class="flow-help">{{ copy.noPermissions }}</p>
        </li>
      </ul>

      <ConfirmAccountAction
        v-if="selectedApplication"
        :title="revokeTitle(selectedApplication)"
        :impact="copy.revokeImpact"
        :csrf="view.csrf"
        :application-id="selectedApplication.id"
        action="/api/account/authorizations/revoke"
        :confirm-label="copy.revokeConfirm"
        :pending-label="copy.revoking"
        @close="selectedApplication = undefined"
      />
    </section>
  </section>
</template>

<style scoped>
.applications-panel {
  width: min(100%, var(--content-width));
}

.application-list,
.scope-list {
  padding: 0;
  list-style: none;
}

.application-list {
  margin: 0;
}

.application-row {
  display: grid;
  gap: var(--space-2xs);
  padding-block: var(--space-sm);
  scroll-margin-block-start: calc(var(--control-height) + var(--space-lg));
}

.application-row + .application-row {
  border-block-start: 1px solid var(--color-border);
}

.application-heading {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  column-gap: var(--space-xs);
  row-gap: var(--space-2xs);
}

.application-identity {
  min-width: 0;
  overflow-wrap: anywhere;
}

.application-identity h2 {
  margin: 0;
  font-size: 1.125rem;
}

.application-meta {
  display: flex;
  flex-wrap: wrap;
  column-gap: var(--space-2xs);
  margin: 0;
  color: var(--color-muted);
  font-size: 0.9rem;
  overflow-wrap: anywhere;
}

.scope-list {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2xs);
  margin: 0;
}

.scope-list li {
  min-width: 0;
  padding-inline: var(--space-2xs);
  border-radius: var(--radius-control);
  background: var(--color-muted-surface);
  color: var(--color-text);
  overflow-wrap: anywhere;
}

@media (max-width: 500px) {
  .application-heading {
    grid-template-columns: auto minmax(0, 1fr);
  }

  .application-heading > .flow-button {
    grid-column: 2;
    justify-self: start;
  }
}
</style>
