<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { CsrfFields, ProviderId } from '../api/authorization'
import { messages } from '../locales/messages'

defineProps<{
  title: string
  impact: string
  action: '/api/account/authorizations/revoke' | '/api/account/sessions/revoke-all' | `/api/account/upstream/${ProviderId}/unbind`
  csrf: CsrfFields
  applicationId?: string
  confirmLabel: string
  pendingLabel: string
}>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
const submitting = ref(false)

onMounted(() => dialog.value?.showModal())

function guardCancel(event: Event) {
  if (submitting.value) event.preventDefault()
}

function submit(event: SubmitEvent) {
  if (submitting.value) {
    event.preventDefault()
    return
  }
  submitting.value = true
}
</script>

<template>
  <dialog
    ref="dialog"
    class="confirm-action"
    aria-labelledby="confirm-account-action-title"
    aria-describedby="confirm-account-action-impact"
    @cancel="guardCancel"
    @close="emit('close')"
  >
    <h2 id="confirm-account-action-title">{{ title }}</h2>
    <p id="confirm-account-action-impact" class="flow-help">{{ impact }}</p>
    <form method="post" :action="action" @submit="submit">
      <input type="hidden" :name="csrf.parameterName" :value="csrf.token">
      <input v-if="applicationId" type="hidden" name="id" :value="applicationId">
      <slot name="fields" />
      <div class="flow-actions">
        <ElButton
          class="flow-button secondary-button"
          autofocus
          :disabled="submitting"
          @click="dialog?.close()"
        >
          {{ messages.auth.grants.cancel }}
        </ElButton>
        <ElButton class="flow-button" type="danger" native-type="submit" :aria-disabled="submitting">
          {{ submitting ? pendingLabel : confirmLabel }}
        </ElButton>
      </div>
    </form>
  </dialog>
</template>

<style scoped>
.confirm-action {
  width: min(var(--consent-width), calc(100% - 2 * var(--viewport-gutter)));
  max-height: calc(100% - 2 * var(--viewport-gutter));
  padding: var(--space-md);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-panel);
  background: var(--color-surface);
  color: var(--color-text);
  box-shadow: var(--shadow-panel);
}

.confirm-action::backdrop {
  background: color-mix(in srgb, var(--color-text) 40%, transparent);
}

.confirm-action h2 {
  margin: 0 0 var(--space-xs);
  font-size: 1.25rem;
  overflow-wrap: anywhere;
}

.confirm-action .el-button--danger {
  --el-button-bg-color: var(--color-error);
  --el-button-border-color: var(--color-error);
  --el-button-hover-bg-color: color-mix(in srgb, var(--color-error) 85%, var(--color-text));
  --el-button-hover-border-color: var(--el-button-hover-bg-color);
  --el-button-active-bg-color: var(--color-error);
  --el-button-active-border-color: var(--color-error);
}
</style>
