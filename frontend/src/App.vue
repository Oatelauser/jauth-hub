<script setup lang="ts">
import { defineAsyncComponent, onBeforeUnmount, onMounted } from 'vue'
import AccountConnectionsView from './pages/AccountConnectionsView.vue'
import AuthorizedApplicationsView from './pages/AuthorizedApplicationsView.vue'
import ConsentView from './pages/ConsentView.vue'
import ExternalSignupView from './pages/ExternalSignupView.vue'
import ForgotPasswordView from './pages/ForgotPasswordView.vue'
import LocalSignupView from './pages/LocalSignupView.vue'
import LoginView from './pages/LoginView.vue'
import MfaChallengeView from './pages/MfaChallengeView.vue'
import MfaSetupView from './pages/MfaSetupView.vue'
import ResetPasswordView from './pages/ResetPasswordView.vue'
import VerifyRegistrationView from './pages/VerifyRegistrationView.vue'
import { adminMessages } from './locales/admin'
import { accountLifecycleMessages } from './locales/accountLifecycle'
import { developerMessages } from './locales/developer'
import { messages } from './locales/messages'
import { providerMessages } from './locales/providers'
import { recoveryMessages } from './locales/recovery'
import { auditMessages } from './locales/securityAudit'

const developerTitle = developerMessages['zh-CN'].title
const recovery = recoveryMessages['zh-CN']
const accountLifecycle = accountLifecycleMessages['zh-CN']
const DeveloperAppsView = defineAsyncComponent(() => import('./pages/DeveloperAppsView.vue'))
const AdminCatalogView = defineAsyncComponent(() => import('./pages/AdminCatalogView.vue'))
const AdminProvidersView = defineAsyncComponent(() => import('./pages/AdminProvidersView.vue'))
const AdminRecoveryView = defineAsyncComponent(() => import('./pages/AdminRecoveryView.vue'))
const AccountSecurityView = defineAsyncComponent(() => import('./pages/AccountSecurityView.vue'))
const AccountDeletionView = defineAsyncComponent(() => import('./pages/AccountDeletionView.vue'))
const AdminAccountsView = defineAsyncComponent(() => import('./pages/AdminAccountsView.vue'))
const AdminAuditView = defineAsyncComponent(() => import('./pages/AdminAuditView.vue'))

const pages = [
  { path: '/oauth/consent', title: messages.auth.consent.title, component: ConsentView },
  { path: '/register/external', title: messages.auth.externalSignup.title, component: ExternalSignupView },
  { path: '/register', title: messages.auth.registration.title, component: LocalSignupView },
  { path: '/register/verify', title: messages.auth.registration.verifyTitle, component: VerifyRegistrationView },
  { path: '/password/forgot', title: recovery.forgot.title, component: ForgotPasswordView },
  { path: '/password/reset', title: recovery.reset.title, component: ResetPasswordView },
  { path: '/account/connections', title: messages.auth.connections.title, component: AccountConnectionsView },
  { path: '/account/security', title: recovery.password.title, component: AccountSecurityView },
  { path: '/account/deletion', title: accountLifecycle.self.title, component: AccountDeletionView },
  { path: '/account/apps', title: messages.auth.grants.applications.title, component: AuthorizedApplicationsView },
  { path: '/account/applications', title: messages.auth.grants.applications.title, component: AuthorizedApplicationsView },
  { path: '/auth/mfa', title: messages.auth.mfa.challengeTitle, component: MfaChallengeView },
  { path: '/auth/mfa/setup', title: messages.auth.mfa.setupTitle, component: MfaSetupView },
  { path: '/developer/apps', title: developerTitle, component: DeveloperAppsView },
  { path: '/developer/apps/new', title: developerTitle, component: DeveloperAppsView },
  { path: '/admin/catalog', title: adminMessages['zh-CN'].title, component: AdminCatalogView },
  { path: '/admin/providers', title: providerMessages['zh-CN'].title, component: AdminProvidersView },
  { path: '/admin/recovery', title: recovery.admin.title, component: AdminRecoveryView },
  { path: '/admin/accounts', title: accountLifecycle.admin.title, component: AdminAccountsView },
  { path: '/admin/audit', title: auditMessages['zh-CN'].title, component: AdminAuditView },
]
const page = pages.find(({ path }) => path === window.location.pathname)
  ?? { title: messages.auth.login.title, component: LoginView }
document.title = page.title + ' · JAuth Hub'

function refreshRestoredForm(event: PageTransitionEvent) {
  // 浏览器恢复旧页面时重新读取表单凭据及授权状态，避免复用已消费的交互。
  if (event.persisted) window.location.reload()
}

onMounted(() => window.addEventListener('pageshow', refreshRestoredForm))
onBeforeUnmount(() => window.removeEventListener('pageshow', refreshRestoredForm))
</script>

<template>
  <header class="site-header">
    <div class="site-width">
      <span class="brand">JAuth Hub</span>
    </div>
  </header>

  <main class="site-width main-content">
    <component :is="page.component" />
  </main>
</template>

<style scoped>
.site-width {
  width: min(var(--page-width), calc(100% - 2 * var(--viewport-gutter)));
  margin-inline: auto;
}

.site-header {
  border-block-end: 1px solid var(--color-border);
  padding-block: var(--space-xs);
}

.brand {
  color: var(--color-action);
  font: 500 1.875rem/1.35 Georgia, "Times New Roman", serif;
  letter-spacing: -0.055em;
}

.main-content {
  margin-block: var(--space-xl);
}
</style>
