<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import type { AccountDetail, LifecycleAction, ManagedAccount, OwnedApplication } from '../api/accountLifecycle'
import { accountLifecycleMessages, formatAccountDate } from '../locales/accountLifecycle'
import AdminTransferPicker from './AdminTransferPicker.vue'

const props = defineProps<{ detail: AccountDetail; busy: boolean }>()
const emit = defineEmits<{ action: [action: LifecycleAction] }>()
const { common, admin: copy } = accountLifecycleMessages['zh-CN']
const account = computed(() => props.detail.account)
const processing = computed(() => account.value.deletionState === 'PROCESSING')
const deleted = computed(() => account.value.deletionState === 'COMPLETED')
const transfer = ref<OwnedApplication>()
let trigger: HTMLElement | undefined

watch(() => props.detail, () => { transfer.value = undefined })

function selectApplication(app: OwnedApplication) {
  if (props.busy) return
  trigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
  transfer.value = app
}

async function cancelTransfer() {
  transfer.value = undefined
  await nextTick()
  trigger?.focus()
}

function transferTo(recipient: ManagedAccount) {
  if (transfer.value) emit('action', { operation: 'transfer', app: transfer.value, recipient })
}
</script>

<template>
  <section class="account-detail" aria-labelledby="account-detail-heading">
    <header class="account-detail-header">
      <h2 id="account-detail-heading" tabindex="-1">{{ account.username ?? copy.deletedAccount }}</h2>
      <p class="flow-help">
        {{ account.deletionState === 'NONE' ? (account.enabled ? copy.enabled : copy.disabled) : common.states[account.deletionState] }}
      </p>
    </header>
    <dl class="developer-record-fields account-detail-fields">
      <div>
        <dt>{{ copy.accountId }}</dt>
        <dd><code>{{ account.id }}</code></dd>
      </div>
      <template v-if="!deleted">
        <div><dt>{{ copy.email }}</dt><dd>{{ account.verifiedEmail ?? copy.unknown }}</dd></div>
        <div><dt>{{ copy.role }}</dt><dd>{{ account.admin ? copy.adminRole : account.developer ? copy.developerRole : copy.memberRole }}</dd></div>
        <div><dt>{{ copy.localPassword }}</dt><dd>{{ account.localPassword ? copy.setUp : copy.unset }}</dd></div>
        <div><dt>{{ copy.mfa }}</dt><dd>{{ account.mfaEnrolled ? copy.setUp : copy.unset }}</dd></div>
      </template>
      <div v-if="account.deletionRequestedAt">
        <dt>{{ copy.requestedAt }}</dt>
        <dd><time :datetime="account.deletionRequestedAt">{{ formatAccountDate(account.deletionRequestedAt) }}</time></dd>
      </div>
      <div v-if="account.deletionStartedAt">
        <dt>{{ copy.startedAt }}</dt>
        <dd><time :datetime="account.deletionStartedAt">{{ formatAccountDate(account.deletionStartedAt) }}</time></dd>
      </div>
      <div v-if="account.deletedAt">
        <dt>{{ copy.deletedAt }}</dt>
        <dd><time :datetime="account.deletedAt">{{ formatAccountDate(account.deletedAt) }}</time></dd>
      </div>
    </dl>

    <div v-if="!deleted && !processing" class="flow-actions account-detail-actions">
      <ElButton
        class="flow-button secondary-button" aria-haspopup="dialog" :disabled="busy"
        @click="emit('action', { operation: account.enabled ? 'disable' : 'enable' })"
      >{{ account.enabled ? copy.operations.disable.title : copy.operations.enable.title }}</ElButton>
      <ElButton
        v-if="account.deletionState === 'REQUESTED'" class="flow-button" type="primary" aria-haspopup="dialog"
        :disabled="busy" @click="emit('action', { operation: 'beginDeletion' })"
      >{{ copy.operations.beginDeletion.title }}</ElButton>
    </div>

    <section v-if="!deleted" class="account-applications" aria-labelledby="owned-applications-title">
      <h3 id="owned-applications-title">{{ copy.applications }}</h3>
      <p v-if="!detail.applications.length" class="flow-help">{{ copy.noApplications }}</p>
      <p v-else-if="processing" class="flow-help">{{ copy.settleApplications }}</p>
      <ul v-if="detail.applications.length" class="account-lines">
        <li v-for="app in detail.applications" :key="app.id" class="account-app-row">
          <strong>{{ app.name }}</strong>
          <p class="flow-help">{{ copy[app.kind] }} · {{ app.enabled ? copy.applicationEnabled : copy.applicationDisabled }}</p>
          <p class="flow-help">{{ copy.applicationClient }} <code>{{ app.clientId }}</code></p>
          <div v-if="processing" class="flow-actions account-detail-actions">
            <ElButton
              class="flow-button secondary-button" :aria-expanded="transfer?.id === app.id" :disabled="busy"
              @click="selectApplication(app)"
            >{{ copy.operations.transfer.title }}</ElButton>
            <ElButton
              class="flow-button secondary-button" aria-haspopup="dialog" :disabled="busy"
              @click="emit('action', { operation: 'dispose', app })"
            >{{ copy.operations.dispose.title }}</ElButton>
          </div>
          <AdminTransferPicker
            v-if="transfer?.id === app.id" :key="app.id" :app="app" :owner-id="account.id"
            @select="transferTo" @cancel="cancelTransfer"
          />
        </li>
      </ul>
      <div v-if="processing && !detail.applications.length" class="flow-actions account-detail-actions">
        <ElButton
          class="flow-button developer-danger" type="primary" aria-haspopup="dialog" :disabled="busy"
          @click="emit('action', { operation: 'completeDeletion' })"
        >{{ copy.operations.completeDeletion.title }}</ElButton>
      </div>
    </section>
  </section>
</template>
