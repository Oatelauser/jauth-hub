<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { PortalIssue } from '../api/portal'
import { developerMessages } from '../locales/developer'
import { messages } from '../locales/messages'
import PortalReloginButton from './PortalReloginButton.vue'

export type PortalDialogState =
  | { type: 'confirm'; name: string; title: string; detail: string; confirm: string; danger: boolean }
  | {
    type: 'secret'; name: string; value: string; previousValidUntil?: string | null; identifier?: string
    labels?: { title: string; note: string; label: string; acknowledge: string }
  }

const props = defineProps<{ state?: PortalDialogState; busy: boolean; issue?: PortalIssue; issueText?: string }>()
const emit = defineEmits<{ dismiss: []; confirm: [] }>()
const copy = developerMessages['zh-CN']
const dialog = ref<HTMLDialogElement>()
const secretInput = ref<HTMLInputElement>()
const copyStatus = ref<'copied' | 'copyFailed'>()
const confirmDescription = computed(() => {
  if (props.state?.type !== 'confirm') return undefined
  return props.state.name ? 'portal-dialog-app portal-dialog-detail' : 'portal-dialog-detail'
})
let returnFocus: HTMLElement | undefined
let returnSummary: HTMLElement | null | undefined

watch(() => props.state, async state => {
  copyStatus.value = undefined
  if (!state) {
    dialog.value?.close()
    const target = returnFocus?.isConnected ? returnFocus : returnSummary
    target?.focus()
    returnFocus = undefined
    returnSummary = undefined
    return
  }
  if (dialog.value && !dialog.value.open) {
    returnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
    returnSummary = returnFocus?.closest('details')?.querySelector('summary')
    dialog.value.showModal()
  }
  await nextTick()
  dialog.value?.querySelector<HTMLButtonElement>('[data-initial-focus]')?.focus()
}, { flush: 'post' })

function dismiss() {
  if (!props.busy) emit('dismiss')
}

async function copySecret() {
  if (props.state?.type !== 'secret') return
  try {
    await navigator.clipboard.writeText(props.state.value)
    copyStatus.value = 'copied'
  } catch {
    secretInput.value?.focus()
    secretInput.value?.select()
    copyStatus.value = 'copyFailed'
  }
}
</script>

<template>
  <dialog ref="dialog" class="developer-dialog" aria-labelledby="portal-dialog-title"
    :aria-describedby="confirmDescription" @cancel.prevent="dismiss">
    <template v-if="state?.type === 'confirm'">
      <h2 id="portal-dialog-title">{{ state.title }}</h2>
      <p v-if="state.name" id="portal-dialog-app" class="developer-dialog-app">{{ state.name }}</p>
      <p id="portal-dialog-detail">{{ state.detail }}</p>
      <div v-if="issue" class="flow-message" data-tone="error" role="alert">
        {{ issueText ?? copy.errors[issue] }}
        <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
        <PortalReloginButton v-if="issue === 'reauth'" />
      </div>
      <div class="developer-actions">
        <ElButton class="flow-button secondary-button" data-initial-focus :disabled="busy" @click="dismiss">
          {{ copy.cancel }}
        </ElButton>
        <ElButton
          class="flow-button"
          :class="{ 'developer-danger': state.danger }"
          type="primary" :disabled="busy || (issue !== undefined && issue !== 'invalid')" @click="emit('confirm')"
        >
          {{ busy ? copy.saving : state.confirm }}
        </ElButton>
      </div>
    </template>
    <template v-else-if="state?.type === 'secret'">
      <h2 id="portal-dialog-title">{{ (state.labels ?? copy.secret).title }}</h2>
      <p class="developer-dialog-app">{{ state.name }}</p>
      <p>{{ (state.labels ?? copy.secret).note }}</p>
      <p v-if="state.identifier">{{ copy.clientId }} <code>{{ state.identifier }}</code></p>
      <p v-if="state.previousValidUntil">
        {{ copy.secret.previousValidUntil }}
        <time :datetime="state.previousValidUntil">{{ new Date(state.previousValidUntil).toLocaleString('zh-CN') }}</time>
      </p>
      <label class="developer-label" for="developer-secret-value">{{ (state.labels ?? copy.secret).label }}</label>
      <div class="developer-secret">
        <input id="developer-secret-value" ref="secretInput" :value="state.value" readonly autocomplete="off" spellcheck="false">
        <ElButton class="flow-button secondary-button" data-initial-focus @click="copySecret">{{ copy.copy }}</ElButton>
      </div>
      <p v-if="copyStatus" class="developer-copy-note" role="status">{{ copy[copyStatus] }}</p>
      <div class="developer-actions">
        <ElButton class="flow-button" type="primary" @click="dismiss">
          {{ (state.labels ?? copy.secret).acknowledge }}
        </ElButton>
      </div>
    </template>
  </dialog>
</template>
