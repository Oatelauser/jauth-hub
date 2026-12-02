<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { ElInput } from 'element-plus/es/components/input/index.mjs'
import 'element-plus/es/components/input/style/css'
import type { ClientDraft, ClientProfile, DeveloperApplication, DeveloperIssue, DeveloperResource } from '../api/developer'
import { developerMessages } from '../locales/developer'
import { messages } from '../locales/messages'
import PortalReloginButton from './PortalReloginButton.vue'

const props = defineProps<{
  application?: DeveloperApplication
  resources: DeveloperResource[]
  saving: boolean
  issue?: DeveloperIssue
}>()
const emit = defineEmits<{ save: [draft: ClientDraft]; cancel: [] }>()
const copy = developerMessages['zh-CN']
const profiles = ['confidential', 'public'] as const
const loopbackHosts = ['localhost', '127.0.0.1', '[::1]']
const name = ref(props.application?.name ?? '')
const nameInput = ref<InstanceType<typeof ElInput>>()
const profile = ref<ClientProfile>(props.application?.profile ?? 'confidential')
const selectedApi = ref(props.application?.resourceId ?? '')
const redirects = ref(props.application?.redirectUris.join('\n') ?? '')
const scopes = ref([...(props.application?.scopes ?? [])])
const target = computed(() => props.resources.find(resource => resource.id === selectedApi.value))
const fieldIssue = ref<'name' | 'resource' | 'redirect' | 'scopes'>()
const feedback = computed(() => fieldIssue.value ?? props.issue)
const blocked = computed(() => props.issue !== undefined && props.issue !== 'invalid')

function switchApi(event: Event) {
  if (!(event.target instanceof HTMLSelectElement)) return
  selectedApi.value = event.target.value
  scopes.value = []
}

function exactRedirect(address: string): boolean {
  if (!/^https?:\/\/[^\s]+$/i.test(address) || /[*#\\]/.test(address)) return false
  try {
    const uri = new URL(address)
    return !uri.username && !uri.password && uri.port !== '0'
      && (uri.protocol === 'https:' || (uri.protocol === 'http:' && loopbackHosts.includes(uri.hostname)))
  } catch {
    return false
  }
}

function save() {
  if (props.saving || blocked.value) return
  fieldIssue.value = undefined
  const redirectUris = redirects.value.split(/\r?\n/).map(uri => uri.trim()).filter(Boolean)
  const selectedScopes = scopes.value.filter(id => target.value?.scopes.some(scope => scope.id === id))
  if (!name.value.trim()) fieldIssue.value = 'name'
  else if (!target.value) fieldIssue.value = 'resource'
  else if (!redirectUris.length || new Set(redirectUris).size !== redirectUris.length
    || !redirectUris.every(exactRedirect)) fieldIssue.value = 'redirect'
  else if (!selectedScopes.length) fieldIssue.value = 'scopes'
  if (fieldIssue.value) {
    void nextTick(() => document.getElementById('developer-form-error')?.focus())
    return
  }
  emit('save', {
    profile: profile.value,
    name: name.value.trim(),
    resourceId: selectedApi.value,
    redirectUris,
    scopes: selectedScopes,
  })
}

onMounted(() => void nextTick(() => nameInput.value?.focus()))
</script>

<template>
  <section class="developer-editor" aria-labelledby="developer-editor-title">
    <h2 id="developer-editor-title">{{ application ? copy.edit : copy.create }}</h2>
    <form class="developer-form" novalidate @submit.prevent="save" @input="fieldIssue = undefined">
      <p v-if="feedback" id="developer-form-error" class="flow-message" data-tone="error" role="alert" tabindex="-1">
        {{ copy.errors[feedback] }}
        <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
      </p>

      <label class="developer-label" for="developer-app-name">{{ copy.applicationName }}</label>
      <ElInput id="developer-app-name" ref="nameInput" v-model="name" maxlength="128" :disabled="saving" autocomplete="off" />

      <fieldset v-if="!application" class="developer-choices" :disabled="saving">
        <legend>{{ copy.profile }}</legend>
        <label v-for="option in profiles" :key="option">
          <input v-model="profile" type="radio" name="client-profile" :value="option">
          <span><strong>{{ copy[option] }}</strong><small>{{ copy[option + 'Hint' as 'publicHint' | 'confidentialHint'] }}</small></span>
        </label>
      </fieldset>
      <p v-else class="developer-fixed-value"><strong>{{ copy.profile }}</strong> {{ copy[profile] }}</p>

      <label v-if="!application" class="developer-label" for="developer-api">{{ copy.resource }}</label>
      <select v-if="!application" id="developer-api" :value="selectedApi" :disabled="saving" @change="switchApi">
        <option value="">{{ copy.resourcePlaceholder }}</option>
        <option v-for="resource in resources" :key="resource.id" :value="resource.id">{{ resource.name }}</option>
      </select>
      <p v-else class="developer-fixed-value"><strong>{{ copy.resource }}</strong> {{ target?.name ?? selectedApi }}</p>

      <fieldset class="developer-choices" :disabled="saving">
        <legend>{{ copy.scopes }}</legend>
        <p v-if="!target">{{ copy.resourcePending }}</p>
        <p v-else-if="!target.scopes.length">{{ copy.noScopes }}</p>
        <label v-for="scope in target?.scopes" :key="scope.id">
          <input v-model="scopes" type="checkbox" name="scope" :value="scope.id">
          <span><strong>{{ scope.label }}</strong> <code>{{ scope.id }}</code><small>{{ scope.description }}</small></span>
        </label>
      </fieldset>

      <label class="developer-label" for="developer-redirects">{{ copy.redirectUris }}</label>
      <p id="developer-redirect-hint" class="developer-hint">{{ copy.redirectHint }}</p>
      <ElInput
        id="developer-redirects" v-model="redirects" type="textarea" :rows="3" aria-describedby="developer-redirect-hint"
        :placeholder="copy.redirectPlaceholder" :disabled="saving" spellcheck="false"
      />

      <div class="developer-actions">
        <ElButton class="flow-button secondary-button" :disabled="saving" @click="emit('cancel')">{{ copy.cancel }}</ElButton>
        <ElButton
          class="flow-button" type="primary" native-type="submit"
          :disabled="saving || blocked"
        >
          {{ saving ? copy.saving : copy.save }}
        </ElButton>
      </div>
    </form>
    <PortalReloginButton v-if="issue === 'reauth'" />
  </section>
</template>
