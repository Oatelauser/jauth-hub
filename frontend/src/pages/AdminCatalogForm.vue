<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { ElInput } from 'element-plus/es/components/input/index.mjs'
import 'element-plus/es/components/input/style/css'
import type { CatalogResource, NewResource, NewScope } from '../api/admin'
import type { PortalIssue } from '../api/portal'
import { adminMessages } from '../locales/admin'
import { messages } from '../locales/messages'
import PortalReloginButton from './PortalReloginButton.vue'

export type CatalogDraft = { kind: 'resource'; input: NewResource } | { kind: 'scope'; input: NewScope }

const props = defineProps<{
  kind: CatalogDraft['kind']
  resources: CatalogResource[]
  busy: boolean
  issue?: PortalIssue
}>()
const emit = defineEmits<{ save: [draft: CatalogDraft]; cancel: [] }>()
const copy = adminMessages['zh-CN']
const id = ref('')
const name = ref('')
const resourceId = ref('')
const description = ref('')
const identifierInput = ref<InstanceType<typeof ElInput>>()
const invalid = ref(false)
const identifier = /^[A-Za-z0-9][A-Za-z0-9._:/-]{0,99}$/

function save() {
  if (props.busy || (props.issue && props.issue !== 'invalid')) return
  const input = { id: id.value.trim(), name: name.value.trim() }
  if (!identifier.test(input.id) || !input.name ||
    (props.kind === 'scope' && (!resourceId.value || !description.value.trim()))) {
    invalid.value = true
    void nextTick(() => document.getElementById('catalog-form-error')?.focus())
    return
  }
  emit('save', props.kind === 'resource'
    ? { kind: 'resource', input }
    : { kind: 'scope', input: { ...input, resourceId: resourceId.value, description: description.value.trim() } })
}

onMounted(() => void nextTick(() => identifierInput.value?.focus()))
</script>

<template>
  <section class="developer-editor admin-editor" aria-labelledby="catalog-form-title">
    <h3 id="catalog-form-title">{{ kind === 'resource' ? copy.createResource : copy.createScope }}</h3>
    <p v-if="invalid || issue" id="catalog-form-error" class="flow-message" data-tone="error" role="alert" tabindex="-1">
      {{ copy.errors[invalid ? 'invalid' : (issue ?? 'invalid')] }}
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </p>
    <PortalReloginButton v-if="issue === 'reauth'" />
    <form class="developer-form" novalidate @submit.prevent="save" @input="invalid = false">
      <label class="developer-label" for="catalog-identifier">{{ kind === 'resource' ? copy.resourceId : copy.scopeId }}</label>
      <ElInput
        id="catalog-identifier" ref="identifierInput" v-model="id" maxlength="100" :disabled="busy"
        aria-describedby="catalog-id-hint" autocomplete="off" spellcheck="false"
      />
      <p id="catalog-id-hint" class="developer-hint">{{ copy.identifierHint }}</p>
      <label class="developer-label" for="catalog-name">{{ kind === 'resource' ? copy.resourceName : copy.scopeName }}</label>
      <ElInput id="catalog-name" v-model="name" maxlength="120" :disabled="busy" />
      <template v-if="kind === 'scope'">
        <label class="developer-label" for="catalog-resource">{{ copy.scopeResource }}</label>
        <select id="catalog-resource" v-model="resourceId" :disabled="busy">
          <option value="">{{ copy.resourcePlaceholder }}</option>
          <option v-for="resource in resources" :key="resource.id" :value="resource.id">{{ resource.name }}</option>
        </select>
        <label class="developer-label" for="catalog-description">{{ copy.description }}</label>
        <ElInput id="catalog-description" v-model="description" type="textarea" :rows="3" maxlength="500" :disabled="busy" />
      </template>
      <div class="developer-actions">
        <ElButton class="flow-button secondary-button" :disabled="busy" @click="emit('cancel')">{{ copy.cancel }}</ElButton>
        <ElButton
          class="flow-button" type="primary" native-type="submit"
          :disabled="busy || (issue !== undefined && issue !== 'invalid')"
        >{{ busy ? copy.saving : copy.save }}</ElButton>
      </div>
    </form>
  </section>
</template>
