<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import {
  getAccountProviders,
  getAuthorizedApplications,
  getMfaAccount,
  type AuthorizedApplication,
} from '../api/authorization'
import atrium from '../assets/atrium.webp'
import PortalIcon from '../components/PortalIcon.vue'
import { accountOverviewCopy } from '../locales/accountOverview'
import { messages } from '../locales/messages'
import '../styles/account-workspace.css'

type Overview =
  | { kind: 'loading' | 'unauthorized' | 'unreachable' }
  | { kind: 'ready'; mfa?: boolean; applications?: AuthorizedApplication[]; methods?: string[] }

const copy = accountOverviewCopy['zh-CN']
const { applications: grants, sessions } = messages.auth.grants
const locale = document.documentElement.lang || 'zh-CN'
const dateFormat = new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' })
const listFormat = new Intl.ListFormat(locale)
const overview = ref<Overview>({ kind: 'loading' })

async function loadOverview() {
  overview.value = { kind: 'loading' }
  const [mfa, grants, connections] = await Promise.all([
    getMfaAccount(),
    getAuthorizedApplications(),
    getAccountProviders(),
  ])
  if ([mfa, grants, connections].some(result => !result.ok && result.issue === 'unauthorized')) {
    overview.value = { kind: 'unauthorized' }
    return
  }
  if (!mfa.ok && !grants.ok && !connections.ok) {
    overview.value = { kind: 'unreachable' }
    return
  }
  const methods = connections.ok
    ? connections.data.providers.filter(provider => provider.bound && provider.enabled).map(provider => provider.name)
    : undefined
  if (connections.ok && connections.data.canConfirmWithPassword) methods?.unshift(messages.auth.login.password)
  overview.value = {
    kind: 'ready',
    mfa: mfa.ok ? mfa.data.enrolled : undefined,
    applications: grants.ok ? grants.data.applications : undefined,
    methods,
  }
}

function displayLastUse(date: string) {
  return dateFormat.format(new Date(date))
}

onMounted(loadOverview)
</script>

<template>
  <section class="account-overview" aria-labelledby="account-overview-title">
    <template v-if="overview.kind === 'ready'">
      <header class="account-hero">
        <img :src="atrium" alt="" width="1600" height="900" fetchpriority="high">
        <div class="account-hero-content">
          <h1 id="account-overview-title">{{ copy.title }}</h1>
          <p class="account-hero-status">
            <PortalIcon name="shield" />
            {{ overview.mfa === undefined ? copy.mfaUnavailable : overview.mfa ? copy.mfaEnabled : copy.mfaDisabled }}
          </p>
          <p v-if="overview.mfa !== undefined" class="account-hero-hint">
            {{ overview.mfa ? copy.mfaEnabledHint : copy.mfaDisabledHint }}
          </p>
          <a class="account-hero-action" :href="overview.mfa === false ? '/account/connections#mfa-settings-title' : '/account/security'">
            {{ overview.mfa === false ? messages.auth.mfa.start : copy.securitySettings }}
            <PortalIcon name="chevron-right" />
          </a>
        </div>
      </header>

      <div class="account-overview-grid">
        <section class="account-panel" aria-labelledby="account-overview-apps">
          <div class="account-panel-heading">
            <h2 id="account-overview-apps">
              {{ grants.title }}
              <span v-if="overview.applications?.length" class="account-panel-count">{{ overview.applications.length }}</span>
            </h2>
            <a class="account-panel-link" href="/account/apps">
              {{ copy.viewAll }} <PortalIcon name="chevron-right" />
            </a>
          </div>
          <ul v-if="overview.applications?.length" class="account-summary-list">
            <li v-for="app in overview.applications.slice(0, 3)" :key="app.id">
              <a class="account-summary-row" :href="'/account/apps#grant-' + encodeURIComponent(app.id)">
                <span class="account-summary-icon">
                  <PortalIcon name="layers" />
                </span>
                <span class="account-summary-copy">
                  <strong>{{ app.name }}</strong>
                  <span v-if="app.lastUsedAt">
                    {{ grants.lastUsed }} <time :datetime="app.lastUsedAt">{{ displayLastUse(app.lastUsedAt) }}</time>
                  </span>
                  <span v-else>{{ grants.noUsage }}</span>
                </span>
                <PortalIcon name="chevron-right" />
              </a>
            </li>
          </ul>
          <div v-else class="account-panel-empty">
            <span class="account-summary-icon"><PortalIcon name="layers" /></span>
            <p class="account-panel-message">
              {{ overview.applications ? grants.empty : grants.errors.unreachable }}
            </p>
          </div>
        </section>

        <section class="account-panel" aria-labelledby="account-overview-security">
          <div class="account-panel-heading">
            <h2 id="account-overview-security">{{ copy.signInAndSecurity }}</h2>
          </div>
          <ul class="account-summary-list">
            <li>
              <a class="account-summary-row" href="/account/connections">
                <span class="account-summary-icon"><PortalIcon name="key" /></span>
                <span class="account-summary-copy">
                  <strong>{{ copy.signInMethods }}</strong>
                  <span>
                    {{ overview.methods?.length
                      ? listFormat.format(overview.methods)
                      : overview.methods ? copy.noSignInMethod : copy.methodsUnavailable }}
                  </span>
                </span>
                <span v-if="overview.methods?.length" class="account-summary-count">
                  {{ copy.methodCount.replace('{count}', String(overview.methods.length)) }}
                </span>
                <PortalIcon name="chevron-right" />
              </a>
            </li>
            <li>
              <a class="account-summary-row" href="/account/connections#sessions-title">
                <span class="account-summary-icon"><PortalIcon name="devices" /></span>
                <span class="account-summary-copy">
                  <strong>{{ sessions.title }}</strong>
                  <span>{{ copy.sessionActions }}</span>
                </span>
                <PortalIcon name="chevron-right" />
              </a>
            </li>
          </ul>
        </section>
      </div>
    </template>
    <section v-else class="account-panel account-overview-state">
      <h1 id="account-overview-title" class="flow-title">{{ copy.title }}</h1>
      <p v-if="overview.kind === 'loading'" class="account-panel-message" role="status">{{ copy.loading }}</p>
      <template v-else>
        <p class="account-panel-message" role="alert">
          {{ overview.kind === 'unauthorized' ? copy.unauthorized : copy.unavailable }}
        </p>
        <a v-if="overview.kind === 'unauthorized'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
        <ElButton v-else class="flow-button secondary-button" @click="loadOverview">{{ copy.refresh }}</ElButton>
      </template>
    </section>
  </section>
</template>
