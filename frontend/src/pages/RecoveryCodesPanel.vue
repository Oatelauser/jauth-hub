<script setup lang="ts">
import { ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { CsrfFields } from '../api/authorization'
import { messages } from '../locales/messages'

const props = defineProps<{ codes: string[]; csrf: CsrfFields; interactionId: string }>()
const copy = messages.auth.mfa
const status = ref('')
const saved = ref(false)
const submitting = ref(false)

async function copyAll() {
  try {
    await navigator.clipboard.writeText(props.codes.join('\n'))
    status.value = copy.copied
  } catch {
    status.value = copy.copyFailed
  }
}

function download() {
  const file = new Blob([props.codes.join('\n') + '\n'], { type: 'text/plain;charset=UTF-8' })
  const url = URL.createObjectURL(file)
  const link = document.createElement('a')
  link.href = url
  link.download = copy.downloadFile
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1_000)
}

function complete(event: SubmitEvent) {
  if (submitting.value || (props.codes.length > 0 && !saved.value)) {
    event.preventDefault()
    return
  }
  submitting.value = true
}
</script>

<template>
  <p class="flow-intro">{{ codes.length ? copy.recoveryNote : copy.recoveryGone }}</p>
  <template v-if="codes.length">
    <ul class="recovery-codes">
      <li v-for="value in codes" :key="value"><code>{{ value }}</code></li>
    </ul>
    <div class="flow-actions recovery-actions">
      <ElButton class="flow-button secondary-button" @click="copyAll">{{ copy.copyCodes }}</ElButton>
      <ElButton class="flow-button secondary-button" @click="download">{{ copy.downloadCodes }}</ElButton>
    </div>
    <p v-if="status" class="flow-help" role="status">{{ status }}</p>
  </template>
  <form class="flow-form completion-form" method="post" action="/api/session/mfa/complete" @submit="complete">
    <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
    <input type="hidden" name="interactionId" :value="interactionId">
    <label v-if="codes.length" class="flow-check">
      <input v-model="saved" type="checkbox" required>
      <span>{{ copy.savedCodes }}</span>
    </label>
    <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="submitting">
      {{ submitting ? copy.submitting : copy.finish }}
    </ElButton>
  </form>
</template>

<style scoped>
.recovery-codes {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 10rem), 1fr));
  gap: var(--space-2xs) var(--space-sm);
  margin: 0;
  padding: var(--space-sm);
  list-style: none;
  background: var(--color-muted-surface);
  border-radius: var(--radius-control);
  overflow-wrap: anywhere;
}

.recovery-actions {
  justify-content: flex-start;
}

.completion-form {
  margin-block-start: var(--space-md);
}
</style>
