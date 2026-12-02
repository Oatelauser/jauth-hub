<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getServiceReadiness, type ServiceReadiness } from './api/readiness'
import atrium from './assets/atrium.webp'
import { messages } from './locales/messages'

const copy = messages.auth.login
const readiness = ref<ServiceReadiness | 'checking'>('checking')

async function checkReadiness() {
  readiness.value = 'checking'
  readiness.value = await getServiceReadiness()
}

function retry() {
  if (readiness.value !== 'checking') {
    void checkReadiness()
  }
}

onMounted(checkReadiness)
</script>

<template>
  <header class="site-header">
    <div class="site-width">
      <span class="brand">JAuth Hub</span>
    </div>
  </header>

  <main class="site-width main-content">
    <section class="login-panel" aria-labelledby="login-title">
      <img class="atrium" :src="atrium" alt="" width="1600" height="900">

      <div class="login-content">
        <h1 id="login-title">{{ copy.title }}</h1>
        <p class="description">{{ copy.description }}</p>

        <section class="service" aria-labelledby="service-title">
          <h2 id="service-title">{{ copy.service }}</h2>
          <p class="service-status" :data-status="readiness" role="status">
            {{ copy.status[readiness] }}
          </p>
        </section>

        <ElButton
          class="retry"
          type="primary"
          native-type="button"
          :aria-disabled="readiness === 'checking'"
          @click="retry"
        >
          {{ copy.refresh }}
        </ElButton>
      </div>
    </section>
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

.login-panel {
  display: grid;
  grid-template-columns: minmax(0, 54fr) minmax(0, 46fr);
  max-width: var(--content-width);
  min-height: 32rem;
  overflow: hidden;
  margin-inline: auto;
  color: var(--color-text);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-panel);
  box-shadow: var(--shadow-panel);
}

.atrium {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
  object-position: 60% center;
}

.login-content {
  align-self: center;
  padding: var(--space-xl);
}

h1 {
  margin: 0;
  font-size: clamp(1.8rem, 3vw, 2.25rem);
  line-height: 1.25;
  font-weight: 650;
  letter-spacing: -0.045em;
}

.description {
  margin: var(--space-xs) 0 var(--space-lg);
  color: var(--color-muted);
}

.service {
  padding: var(--space-sm);
  background: var(--color-muted-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-control);
}

.service h2 {
  margin: 0 0 var(--space-2xs);
  font-size: 0.875rem;
  font-weight: 600;
}

.service-status {
  margin: 0;
  color: var(--color-muted);
}

.service-status[data-status='ready'] {
  color: var(--color-action);
}

.service-status[data-status='notReady'] {
  color: var(--color-warning);
}

.service-status[data-status='unreachable'] {
  color: var(--color-error);
}

.retry {
  width: 100%;
  min-height: 44px;
  margin-block-start: var(--space-md);
  font-weight: 600;
  border-radius: var(--radius-control);
  --el-button-bg-color: var(--color-action);
  --el-button-border-color: var(--color-action);
  --el-button-hover-bg-color: var(--color-action-hover);
  --el-button-hover-border-color: var(--color-action-hover);
  --el-button-active-bg-color: var(--color-action);
  --el-button-active-border-color: var(--color-action);
}

.retry:focus-visible {
  outline: 2px solid var(--color-focus);
  outline-offset: 3px;
}

.retry[aria-disabled='true'] {
  cursor: wait;
}

@media (max-width: 760px) {
  .login-panel {
    display: block;
    min-height: auto;
  }

  .atrium {
    display: none;
  }
}
</style>