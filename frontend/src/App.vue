<script setup lang="ts">
import { defineAsyncComponent, onBeforeUnmount, onMounted, ref } from 'vue'
import { getBranding } from './api/branding'
import PortalHeader from './components/PortalHeader.vue'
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
import { adminOverviewMessages } from './locales/adminOverview'
import { accountLifecycleMessages } from './locales/accountLifecycle'
import { accountOverviewCopy } from './locales/accountOverview'
import { developerMessages } from './locales/developer'
import { messages } from './locales/messages'
import { providerMessages } from './locales/providers'
import { recoveryMessages } from './locales/recovery'
import { auditMessages } from './locales/securityAudit'
import { signupPolicyCopy } from './locales/signupPolicy'

const developerTitle = developerMessages['zh-CN'].title
const recovery = recoveryMessages['zh-CN']
const accountLifecycle = accountLifecycleMessages['zh-CN']
const AccountOverviewView = defineAsyncComponent(() => import('./pages/AccountOverviewView.vue'))
const DeveloperAppsView = defineAsyncComponent(() => import('./pages/DeveloperAppsView.vue'))
const AdminOverviewView = defineAsyncComponent(() => import('./pages/AdminOverviewView.vue'))
const AdminCatalogView = defineAsyncComponent(() => import('./pages/AdminCatalogView.vue'))
const AdminProvidersView = defineAsyncComponent(() => import('./pages/AdminProvidersView.vue'))
const AdminRecoveryView = defineAsyncComponent(() => import('./pages/AdminRecoveryView.vue'))
const AccountSecurityView = defineAsyncComponent(() => import('./pages/AccountSecurityView.vue'))
const AccountDeletionView = defineAsyncComponent(() => import('./pages/AccountDeletionView.vue'))
const AdminAccountsView = defineAsyncComponent(() => import('./pages/AdminAccountsView.vue'))
const AdminAuditView = defineAsyncComponent(() => import('./pages/AdminAuditView.vue'))
const AdminSignupPolicyView = defineAsyncComponent(() => import('./pages/AdminSignupPolicyView.vue'))

const pages = [
  { path: '/oauth/consent', title: messages.auth.consent.title, component: ConsentView },
  { path: '/register/external', title: messages.auth.externalSignup.title, component: ExternalSignupView },
  { path: '/register', title: messages.auth.registration.title, component: LocalSignupView },
  { path: '/register/verify', title: messages.auth.registration.verifyTitle, component: VerifyRegistrationView },
  { path: '/password/forgot', title: recovery.forgot.title, component: ForgotPasswordView },
  { path: '/password/reset', title: recovery.reset.title, component: ResetPasswordView },
  { path: '/account', title: accountOverviewCopy['zh-CN'].title, component: AccountOverviewView },
  { path: '/account/connections', title: messages.auth.connections.title, component: AccountConnectionsView },
  { path: '/account/security', title: recovery.password.title, component: AccountSecurityView },
  { path: '/account/deletion', title: accountLifecycle.self.title, component: AccountDeletionView },
  { path: '/account/apps', title: messages.auth.grants.applications.title, component: AuthorizedApplicationsView },
  { path: '/account/applications', title: messages.auth.grants.applications.title, component: AuthorizedApplicationsView },
  { path: '/auth/mfa', title: messages.auth.mfa.challengeTitle, component: MfaChallengeView },
  { path: '/auth/mfa/setup', title: messages.auth.mfa.setupTitle, component: MfaSetupView },
  { path: '/developer/apps', title: developerTitle, component: DeveloperAppsView },
  { path: '/developer/apps/new', title: developerTitle, component: DeveloperAppsView },
  { path: '/admin', title: adminOverviewMessages['zh-CN'].title, component: AdminOverviewView },
  { path: '/admin/catalog', title: adminMessages['zh-CN'].title, component: AdminCatalogView },
  { path: '/admin/providers', title: providerMessages['zh-CN'].title, component: AdminProvidersView },
  { path: '/admin/settings', title: signupPolicyCopy.title, component: AdminSignupPolicyView },
  { path: '/admin/recovery', title: recovery.admin.title, component: AdminRecoveryView },
  { path: '/admin/accounts', title: accountLifecycle.admin.title, component: AdminAccountsView },
  { path: '/admin/audit', title: auditMessages['zh-CN'].title, component: AdminAuditView },
]
const path = window.location.pathname
const matched = pages.find(page => page.path === path)
const page = matched ?? { title: messages.auth.login.title, component: LoginView }
const segment = matched?.path.split('/')[1]
const area = segment === 'account' || segment === 'developer' || segment === 'admin' ? segment : undefined
const name = ref('JAuth Hub')
const logoPath = ref<string | null>(null)
document.title = page.title + ' · ' + name.value

function linearChannel(channel: number): number {
  const signal = channel / 255
  return signal <= 0.04045 ? signal / 12.92 : ((signal + 0.055) / 1.055) ** 2.4
}

function actionColor(hex: string): string {
  const red = Number.parseInt(hex.slice(1, 3), 16)
  const green = Number.parseInt(hex.slice(3, 5), 16)
  const blue = Number.parseInt(hex.slice(5, 7), 16)
  let scale = 1
  // Keep links and white button text readable against the light theme when the chosen color is pale.
  while (0.2126 * linearChannel(red * scale) + 0.7152 * linearChannel(green * scale)
    + 0.0722 * linearChannel(blue * scale) > 0.16) {
    scale *= 0.9
  }
  return `rgb(${Math.floor(red * scale)} ${Math.floor(green * scale)} ${Math.floor(blue * scale)})`
}

async function loadBranding() {
  const result = await getBranding()
  if (!result.ok) return

  name.value = result.data.name
  logoPath.value = result.data.logoPath
  document.title = page.title + ' · ' + name.value

  if (result.data.accent) {
    const color = actionColor(result.data.accent)
    const root = document.documentElement.style
    root.setProperty('--color-action', color)
    root.setProperty('--color-action-hover', `color-mix(in srgb, ${color} 85%, black)`)
    root.setProperty('--color-focus', color)
  }
}

function refreshRestoredForm(event: PageTransitionEvent) {
  // 浏览器恢复旧页面时重新读取表单凭据及授权状态，避免复用已消费的交互。
  if (event.persisted) window.location.reload()
}

onMounted(() => {
  window.addEventListener('pageshow', refreshRestoredForm)
  void loadBranding()
})
onBeforeUnmount(() => window.removeEventListener('pageshow', refreshRestoredForm))
</script>

<template>
  <div class="app-shell">
    <PortalHeader :name="name" :logo-path="logoPath" :path="path" :area="area" @logo-error="logoPath = null" />
    <main id="main-content" class="app-main" tabindex="-1">
      <component :is="page.component" />
    </main>
    <footer class="portal-footer">{{ name }}</footer>
  </div>
</template>
