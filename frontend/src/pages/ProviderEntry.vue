<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { ManagedProvider } from '../api/providerAdmin'
import PortalIcon from '../components/PortalIcon.vue'
import { providerMessages } from '../locales/providers'

const props = defineProps<{
  provider: ManagedProvider
  issuer?: string
  expanded: boolean
  busy: boolean
}>()
const emit = defineEmits<{ expand: []; edit: []; toggleEnabled: [] }>()
const copy = providerMessages['zh-CN']
const callbackInput = ref<HTMLInputElement>()
const copyStatus = ref<'copied' | 'copyFailed'>()
const status = computed(() => {
  if (!props.provider.enabled) return 'disabled'
  return props.provider.available === false ? 'temporarilyUnavailable' : 'enabled'
})

async function copyCallback() {
  try {
    await navigator.clipboard.writeText(props.provider.callbackUri)
    copyStatus.value = 'copied'
  } catch {
    callbackInput.value?.focus()
    callbackInput.value?.select()
    copyStatus.value = 'copyFailed'
  }
}
</script>

<template>
  <article class="provider-entry">
    <div class="provider-row">
      <button
        type="button" class="provider-identity" :aria-expanded="expanded"
        :title="expanded ? copy.close : copy.open" :aria-controls="'upstream-details-' + provider.id"
        @click="emit('expand')"
      >
        <span class="provider-mark" :data-readonly="provider.source === 'deployment'">
          <PortalIcon :name="provider.kind === 'oidc' ? 'network' : 'globe'" />
        </span>
        <span class="provider-name">
          <strong>{{ provider.displayName }}</strong>
          <small v-if="issuer">{{ issuer }}</small>
        </span>
      </button>
      <span class="provider-source">{{ copy[provider.source] }}</span>
      <span class="provider-status" :data-status="status">{{ copy[status] }}</span>
      <button
        v-if="provider.source === 'deployment'" type="button" class="provider-row-action"
        :aria-expanded="expanded" :aria-controls="'upstream-details-' + provider.id"
        @click="emit('expand')"
      >
        {{ expanded ? copy.close : copy.open }}
        <PortalIcon name="chevron-right" />
      </button>
      <button v-else type="button" class="provider-row-action" :disabled="busy" @click="emit('edit')">
        {{ copy.edit }} <PortalIcon name="chevron-right" />
      </button>
    </div>
    <div v-show="expanded" :id="'upstream-details-' + provider.id" class="developer-record-content provider-details">
      <dl class="developer-record-fields">
        <div>
          <dt>{{ copy.providerKind }}</dt>
          <dd>{{ copy.names[provider.kind] }}</dd>
        </div>
        <div v-if="provider.issuer">
          <dt>{{ copy.issuer }}</dt>
          <dd><code>{{ provider.issuer }}</code></dd>
        </div>
        <div>
          <dt>{{ copy.clientId }}</dt>
          <dd><code>{{ provider.clientId }}</code></dd>
        </div>
        <div>
          <dt>{{ copy.secret }}</dt>
          <dd>{{ provider.hasSecret ? copy.secretPresent : copy.secretMissing }}</dd>
        </div>
      </dl>
      <p v-if="provider.kind !== 'github'" class="developer-hint provider-trust-note">
        {{ provider.trustVerifiedEmail ? copy.trustEnabled : copy.trustDisabled }}
      </p>
      <div class="provider-callback">
        <label :for="'provider-callback-' + provider.id" class="developer-label">{{ copy.callback }}</label>
        <div class="developer-secret">
          <input
            :id="'provider-callback-' + provider.id" ref="callbackInput" :value="provider.callbackUri"
            readonly spellcheck="false"
          >
          <ElButton class="flow-button secondary-button" @click="copyCallback">{{ copy.copyCallback }}</ElButton>
        </div>
        <p class="developer-hint">{{ copy.callbackHint }}</p>
        <p v-if="copyStatus" class="developer-copy-note" role="status">{{ copy[copyStatus] }}</p>
      </div>
      <p v-if="provider.source === 'deployment'" class="developer-hint provider-readonly-note">{{ copy.deploymentHint }}</p>
      <div v-else class="developer-actions developer-record-actions">
        <ElButton
          class="flow-button secondary-button" :class="{ 'developer-danger-text': provider.enabled }"
          :disabled="busy" @click="emit('toggleEnabled')"
        >{{ provider.enabled ? copy.disable : copy.enable }}</ElButton>
      </div>
    </div>
  </article>
</template>

<style scoped>
.provider-entry + .provider-entry {
  border-block-start: 1px solid var(--color-border);
}

.provider-row {
  display: grid;
  grid-template-columns: minmax(0, 1.6fr) minmax(7rem, 0.65fr) minmax(5rem, 0.4fr) auto;
  align-items: center;
  gap: var(--space-sm);
  padding-block: var(--space-sm);
}

.provider-identity,
.provider-row-action {
  display: flex;
  align-items: center;
  gap: var(--space-xs);
  padding: 0;
  border: 0;
  border-radius: var(--radius-control);
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: start;
  cursor: pointer;
}

.provider-identity {
  min-width: 0;
  justify-self: start;
}

.provider-name {
  display: grid;
  min-width: 0;
  overflow-wrap: anywhere;
}

.provider-name strong,
.provider-row-action {
  font-weight: 650;
}

.provider-name small,
.provider-source {
  color: var(--color-muted);
  font-size: 0.88rem;
  overflow-wrap: anywhere;
}

.provider-status {
  display: inline-flex;
  align-items: center;
  justify-self: start;
  gap: var(--space-2xs);
  padding-inline: var(--space-2xs);
  border-radius: var(--radius-panel);
  background: var(--color-muted-surface);
  color: var(--color-muted);
  font-size: 0.82rem;
  font-weight: 600;
  white-space: nowrap;
}

.provider-status::before {
  width: 0.3rem;
  height: 0.3rem;
  border-radius: 50%;
  background: currentColor;
  content: '';
}

.provider-status[data-status=enabled] {
  background: color-mix(in srgb, var(--color-focus) 13%, var(--color-surface));
  color: var(--color-action);
}

.provider-status[data-status=temporarilyUnavailable] {
  color: var(--color-warning);
}

.provider-row-action {
  min-height: var(--control-height);
  justify-self: end;
  gap: var(--space-2xs);
  color: var(--color-action);
  font-size: 0.9rem;
}

.provider-row-action svg {
  width: 1rem;
  height: 1rem;
}

.provider-row-action:hover,
.provider-identity:hover strong {
  text-decoration: underline;
  text-underline-offset: 0.2em;
}

.provider-row-action:disabled {
  color: var(--color-muted);
  cursor: default;
}

.provider-row-action[aria-expanded=true] svg {
  transform: rotate(90deg);
}

.provider-details {
  margin-block-end: var(--space-sm);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-control);
}

@media (width <= 36rem) {
  .provider-row {
    grid-template-columns: minmax(0, 1fr) auto auto;
    gap: var(--space-2xs) var(--space-xs);
  }

  .provider-identity {
    grid-column: 1 / -1;
  }
}
</style>
