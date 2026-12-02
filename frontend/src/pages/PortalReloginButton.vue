<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getCsrfFields, type CsrfFields } from '../api/authorization'
import { developerMessages } from '../locales/developer'

const copy = developerMessages['zh-CN']
const form = ref<HTMLFormElement>()
const csrf = ref<CsrfFields>()
const unavailable = ref(false)
const busy = ref(false)

async function relogin() {
  if (busy.value) return
  busy.value = true
  unavailable.value = false
  const result = await getCsrfFields()
  if ((result.ok && !result.data.authenticated) || (!result.ok && result.issue === 'unauthorized')) {
    window.location.assign('/login')
    return
  }
  if (!result.ok) {
    unavailable.value = true
    busy.value = false
    return
  }
  csrf.value = result.data
  await nextTick()
  form.value?.submit()
}
</script>

<template>
  <form ref="form" class="portal-relogin" method="post" action="/api/session/logout" @submit.prevent>
    <input v-if="csrf" type="hidden" :name="csrf.parameterName" :value="csrf.token">
    <ElButton class="flow-button secondary-button" :disabled="busy" @click="relogin">{{ copy.relogin }}</ElButton>
    <p v-if="unavailable" role="status">{{ copy.errors.unavailable }}</p>
  </form>
</template>
