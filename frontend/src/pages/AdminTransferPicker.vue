<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getManagedAccounts, type ManagedAccount, type OwnedApplication } from '../api/accountLifecycle'
import type { PortalIssue } from '../api/portal'
import { accountLifecycleMessages } from '../locales/accountLifecycle'

const props = defineProps<{ app: OwnedApplication; ownerId: string }>()
const emit = defineEmits<{ cancel: []; select: [account: ManagedAccount] }>()
const { common, admin: copy } = accountLifecycleMessages['zh-CN']
const issue = ref<PortalIssue>()
const accounts = ref<ManagedAccount[]>()
const query = ref('')
const searchField = ref<HTMLInputElement>()
const loading = ref(false)

function clearResults() {
  accounts.value = undefined
  issue.value = undefined
}

async function lookup() {
  const search = query.value.trim()
  if (!search || loading.value) return
  loading.value = true
  clearResults()
  const result = await getManagedAccounts(search)
  loading.value = false
  if (query.value.trim() !== search) return
  if (result.ok) {
    accounts.value = result.data.filter(account => account.id !== props.ownerId && account.enabled
      && account.deletionState === 'NONE' && account.username)
  } else issue.value = result.issue
}

onMounted(() => searchField.value?.focus())
</script>

<template>
  <section class="account-transfer" aria-labelledby="account-transfer-title">
    <h3 id="account-transfer-title">{{ copy.operations.transfer.title }}</h3>
    <p class="flow-help transfer-app">{{ app.name }}</p>
    <p class="flow-help" id="transfer-recipient-help">{{ copy.recipientHelp }}</p>
    <form class="account-search" method="post" @submit.prevent="lookup">
      <div>
        <label class="flow-label" for="transfer-recipient">{{ copy.recipient }}</label>
        <input
          id="transfer-recipient" v-model="query" ref="searchField" class="flow-input" maxlength="96"
          spellcheck="false" autocapitalize="none" autocomplete="off" aria-describedby="transfer-recipient-help"
          required @input="clearResults"
        >
      </div>
      <ElButton class="flow-button" type="primary" native-type="submit" :disabled="loading">
        {{ loading ? common.searching : common.search }}
      </ElButton>
      <ElButton class="flow-button secondary-button" @click="emit('cancel')">{{ common.cancel }}</ElButton>
    </form>
    <p v-if="issue" class="flow-message" data-tone="error" role="alert">{{ common.errors[issue] }}</p>
    <p v-if="accounts && !accounts.length" class="flow-help" role="status">{{ copy.noRecipients }}</p>
    <ul v-if="accounts?.length" class="account-lines">
      <li v-for="account in accounts" :key="account.id" class="account-operation-row">
        <strong>{{ account.username }}</strong>
        <ElButton class="flow-button secondary-button" aria-haspopup="dialog" @click="emit('select', account)">
          {{ copy.transferTo.replace('{recipient}', () => account.username ?? account.id) }}
        </ElButton>
      </li>
    </ul>
  </section>
</template>
