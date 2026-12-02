<script setup lang="ts">
import { onBeforeUnmount, onMounted } from 'vue'
import ConsentView from './pages/ConsentView.vue'
import LoginView from './pages/LoginView.vue'
import { messages } from './locales/messages'

const isConsent = window.location.pathname === '/oauth/consent'
const title = isConsent ? messages.auth.consent.title : messages.auth.login.title
document.title = title + ' · JAuth Hub'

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
    <ConsentView v-if="isConsent" />
    <LoginView v-else />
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
