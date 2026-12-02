<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { ElInput } from 'element-plus/es/components/input/index.mjs'
import 'element-plus/es/components/input/style/css'
import { getAdminDevelopers, type DeveloperAccount } from '../api/admin'
import type { PortalIssue } from '../api/portal'
import { adminMessages } from '../locales/admin'
import { messages } from '../locales/messages'

const props = defineProps<{ change?: { id: string; enabled: boolean }; busy: boolean }>()
const emit = defineEmits<{ toggle: [account: DeveloperAccount] }>()
const copy = adminMessages['zh-CN']
const query = ref('')
const loading = ref(true)
const issue = ref<PortalIssue>()
const accounts = ref<DeveloperAccount[]>([])

async function search() {
  loading.value = true
  issue.value = undefined
  const result = await getAdminDevelopers(query.value.trim())
  if (result.ok) accounts.value = result.data.accounts
  else issue.value = result.issue
  loading.value = false
}

watch(() => props.change, change => {
  if (!change) return
  accounts.value = accounts.value.map(account =>
    account.id === change.id ? { ...account, developer: change.enabled } : account,
  )
})
onMounted(search)
</script>

<template>
  <section id="admin-developers" class="admin-section" aria-labelledby="developers-title">
    <h2 id="developers-title">{{ copy.developers }}</h2>
    <form class="admin-search" @submit.prevent="search">
      <div>
        <label for="developer-query" class="developer-label">{{ copy.accountQuery }}</label>
        <ElInput
          id="developer-query" v-model="query" maxlength="96" :disabled="loading || busy"
          aria-describedby="developer-search-hint" autocomplete="off"
        />
      </div>
      <ElButton class="flow-button secondary-button" native-type="submit" :disabled="loading || busy">
        {{ copy.search }}
      </ElButton>
    </form>
    <p id="developer-search-hint" class="developer-hint">{{ copy.searchHint }}</p>
    <p v-if="loading" class="flow-message" role="status">{{ copy.searching }}</p>
    <p v-else-if="issue" class="flow-message" data-tone="error" role="alert">
      {{ copy.errors[issue] }}
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </p>
    <p v-else-if="!accounts.length" class="flow-message" role="status">{{ copy.emptyAccounts }}</p>
    <ul v-else class="admin-records">
      <li v-for="account in accounts" :key="account.id" class="admin-record">
        <strong>{{ account.username }}</strong>
        <span class="developer-app-status" :data-active="account.enabled && (account.admin || account.developer)">
          <template v-if="!account.enabled">{{ copy.disabled }}</template>
          <template v-else-if="account.admin">{{ copy.admin }}</template>
          <template v-else>{{ account.developer ? copy.developer : copy.noDeveloper }}</template>
        </span>
        <ElButton
          v-if="!account.admin && (account.enabled || account.developer)"
          class="flow-button secondary-button" :class="{ 'developer-danger-text': account.developer }" :disabled="busy"
          @click="emit('toggle', account)"
        >{{ account.developer ? copy.revokeDeveloper : copy.grantDeveloper }}</ElButton>
      </li>
    </ul>
  </section>
</template>
