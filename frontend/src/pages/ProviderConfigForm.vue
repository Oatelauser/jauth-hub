<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { ElInput } from 'element-plus/es/components/input/index.mjs'
import 'element-plus/es/components/input/style/css'
import { isGenericProviderId, type ProviderId } from '../api/authorization'
import {
  providerKinds,
  type ManagedProvider,
  type NewProvider,
  type ProviderKind,
  type ProviderUpdate,
} from '../api/providerAdmin'
import type { PortalIssue } from '../api/portal'
import { messages } from '../locales/messages'
import { providerMessages } from '../locales/providers'
import PortalReloginButton from './PortalReloginButton.vue'

export type ProviderDraft = { type: 'create'; input: NewProvider }
  | { type: 'edit'; id: ProviderId; input: ProviderUpdate }

const props = defineProps<{
  provider?: ManagedProvider
  allowedIssuers: string[]
  occupiedKinds: ProviderKind[]
  saving: boolean
  issue?: PortalIssue
}>()
const emit = defineEmits<{ save: [draft: ProviderDraft]; cancel: [] }>()
const copy = providerMessages['zh-CN']
const kind = ref<ProviderKind>(props.provider?.kind ?? providerKinds.find(option => !props.occupiedKinds.includes(option)) ?? 'oidc')
const genericId = ref('')
const issuer = ref('')
const displayName = ref(props.provider?.displayName ?? defaultName(kind.value))
const clientId = ref(props.provider?.clientId ?? '')
const secret = ref('')
const enabled = ref(props.provider?.enabled ?? true)
const trusted = ref(props.provider?.trustVerifiedEmail ?? false)
const nameInput = ref<InstanceType<typeof ElInput>>()
const localIssue = ref<'invalid' | 'secretRequired'>()
const feedback = computed(() => localIssue.value ?? props.issue)
const blocked = computed(() => props.issue !== undefined && props.issue !== 'invalid')
const claimsVerifiedEmail = computed(() => kind.value !== 'github')
const noIssuer = computed(() => !props.provider && kind.value === 'oidc' && props.allowedIssuers.length === 0)
const secretRequired = computed(() =>
  !props.provider?.hasSecret || clientId.value.trim() !== props.provider?.clientId)

function defaultName(option: ProviderKind): string {
  return option === 'oidc' ? '' : copy.names[option]
}

function changeKind(event: Event) {
  if (!(event.target instanceof HTMLSelectElement)) return
  const value = event.target.value
  const chosen = providerKinds.find(option => option === value)
  if (!chosen) return
  kind.value = chosen
  displayName.value = defaultName(chosen)
  clientId.value = ''
  secret.value = ''
  genericId.value = ''
  issuer.value = ''
  trusted.value = false
}

function save() {
  if (props.saving || blocked.value || noIssuer.value) return
  localIssue.value = undefined
  const name = displayName.value.trim()
  const client = clientId.value.trim()
  if (!name || !client) {
    showError('invalid')
    return
  }
  if (secretRequired.value && !secret.value.trim()) {
    showError('secretRequired')
    return
  }
  const settings = {
    displayName: name,
    clientId: client,
    enabled: enabled.value,
    trustVerifiedEmail: claimsVerifiedEmail.value && trusted.value,
  }
  if (props.provider) {
    emit('save', {
      type: 'edit',
      id: props.provider.id,
      input: { ...settings, expectedVersion: props.provider.version, clientSecret: secret.value || undefined },
    })
  } else {
    let id: ProviderId
    if (kind.value === 'oidc') {
      const checkedId = genericId.value.trim()
      if (!isGenericProviderId(checkedId) || !props.allowedIssuers.includes(issuer.value)) {
        showError('invalid')
        return
      }
      id = checkedId
    } else {
      id = kind.value
    }
    emit('save', {
      type: 'create',
      input: { ...settings, id, kind: kind.value, issuer: kind.value === 'oidc' ? issuer.value : undefined, clientSecret: secret.value },
    })
  }
  secret.value = ''
}

function showError(issue: 'invalid' | 'secretRequired') {
  localIssue.value = issue
  void nextTick(() => document.getElementById('provider-form-error')?.focus())
}

function clearSecret() {
  secret.value = ''
}

onMounted(() => {
  window.addEventListener('pagehide', clearSecret)
  void nextTick(() => nameInput.value?.focus())
})
onBeforeUnmount(() => window.removeEventListener('pagehide', clearSecret))
</script>

<template>
  <section class="developer-editor" aria-labelledby="provider-config-title">
    <h2 id="provider-config-title">{{ provider ? copy.edit : copy.add }}</h2>
    <p v-if="feedback" id="provider-form-error" class="flow-message" data-tone="error" role="alert" tabindex="-1">
      {{ copy.errors[feedback] }}
      <a v-if="issue === 'login'" class="flow-link" href="/login">{{ messages.auth.returnToLogin }}</a>
    </p>
    <PortalReloginButton v-if="issue === 'reauth'" />
    <form class="developer-form provider-config-form" novalidate @submit.prevent="save" @input="localIssue = undefined">
      <template v-if="provider">
        <p class="developer-fixed-value"><strong>{{ copy.providerKind }}</strong> {{ copy.names[provider.kind] }}</p>
        <p class="developer-fixed-value"><strong>{{ copy.providerId }}</strong> <code>{{ provider.id }}</code></p>
        <p v-if="provider.issuer" class="developer-fixed-value"><strong>{{ copy.issuer }}</strong> <code>{{ provider.issuer }}</code></p>
      </template>
      <template v-else>
        <label class="developer-label" for="provider-kind">{{ copy.providerKind }}</label>
        <select id="provider-kind" :value="kind" :disabled="saving" @change="changeKind">
          <option v-for="option in providerKinds" :key="option" :value="option" :disabled="occupiedKinds.includes(option)">
            {{ copy.names[option] }}
          </option>
        </select>
        <template v-if="kind === 'oidc'">
          <label class="developer-label" for="provider-identifier">{{ copy.providerId }}</label>
          <ElInput
            id="provider-identifier" v-model="genericId" maxlength="64" placeholder="oidc-"
            :disabled="saving" aria-describedby="provider-id-hint" spellcheck="false"
          />
          <p id="provider-id-hint" class="developer-hint">{{ copy.identifierHint }}</p>
          <label class="developer-label" for="provider-issuer">{{ copy.issuer }}</label>
          <select id="provider-issuer" v-model="issuer" :disabled="saving || noIssuer" aria-describedby="provider-issuer-hint">
            <option value="">{{ copy.selectIssuer }}</option>
            <option v-for="option in allowedIssuers" :key="option" :value="option">{{ option }}</option>
          </select>
          <p id="provider-issuer-hint" class="developer-hint">{{ noIssuer ? copy.noIssuer : copy.issuerHint }}</p>
        </template>
      </template>

      <label class="developer-label" for="provider-display-name">{{ copy.displayName }}</label>
      <ElInput id="provider-display-name" ref="nameInput" v-model="displayName" maxlength="120" :disabled="saving" />
      <label class="developer-label" for="provider-client-id">{{ copy.clientId }}</label>
      <ElInput id="provider-client-id" v-model="clientId" maxlength="512" :disabled="saving" autocomplete="off" spellcheck="false" />
      <label class="developer-label" for="provider-client-secret">{{ provider?.hasSecret ? copy.newSecret : copy.secret }}</label>
      <ElInput
        id="provider-client-secret" v-model="secret" type="password" :disabled="saving"
        autocomplete="new-password" spellcheck="false" :aria-describedby="provider?.hasSecret ? 'provider-secret-hint' : undefined"
      />
      <p v-if="provider?.hasSecret" id="provider-secret-hint" class="developer-hint">{{ copy.secretHint }}</p>

      <label class="flow-check">
        <input v-model="enabled" type="checkbox" :disabled="saving">
        <span>{{ copy.enable }}</span>
      </label>
      <template v-if="claimsVerifiedEmail">
        <label class="flow-check">
          <input v-model="trusted" type="checkbox" :disabled="saving" aria-describedby="provider-trust-hint">
          <span>{{ copy.trusted }}</span>
        </label>
        <p id="provider-trust-hint" class="developer-hint">{{ copy.trustDescription }}</p>
      </template>

      <div class="developer-actions">
        <ElButton class="flow-button secondary-button" :disabled="saving" @click="emit('cancel')">{{ copy.cancel }}</ElButton>
        <ElButton class="flow-button" type="primary" native-type="submit" :disabled="saving || blocked || noIssuer">
          {{ saving ? copy.saving : copy.save }}
        </ElButton>
      </div>
    </form>
  </section>
</template>
