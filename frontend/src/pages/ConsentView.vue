<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElButton } from 'element-plus/es/components/button/index.mjs'
import { getConsentRequest, getCsrfFields, type ConsentRequest, type CsrfFields } from '../api/authorization'
import { messages } from '../locales/messages'

const copy = messages.auth.consent
const queryStates = new URLSearchParams(window.location.search).getAll('state')
const state = queryStates.length === 1 ? queryStates[0] : undefined
const consent = ref<ConsentRequest>()
const fields = ref<CsrfFields>()
const selected = ref<string[]>([])
const failure = ref<'expired' | 'unauthorized' | 'unreachable' | 'empty'>()
const loading = ref(false)
const decision = ref<'approve' | 'deny'>()
const canApprove = computed(() => consent.value?.scopes.some(scope => scope.required || selected.value.includes(scope.id)))
const hasPreviousGrant = computed(() => consent.value?.scopes.some(scope => scope.previouslyGranted))

async function loadConsent() {
  if (loading.value) return
  if (!state || state.length > 1024) {
    failure.value = 'expired'
    return
  }
  loading.value = true
  failure.value = undefined
  const request = await getConsentRequest(state)
  if (!request.ok) {
    failure.value = request.issue
  } else if (request.data.state !== state) {
    failure.value = 'expired'
  } else if (!request.data.scopes.length) {
    failure.value = 'empty'
  } else {
    const csrf = await getCsrfFields()
    if (csrf.ok && csrf.data.authenticated) {
      consent.value = request.data
      selected.value = request.data.scopes.filter(scope => !scope.required).map(scope => scope.id)
      fields.value = csrf.data
    } else {
      failure.value = csrf.ok ? 'unauthorized' : csrf.issue
    }
  }
  loading.value = false
}

function submitDecision(event: SubmitEvent, action: 'approve' | 'deny') {
  if (!fields.value || decision.value || (action === 'approve' && !canApprove.value)) {
    event.preventDefault()
    return
  }
  decision.value = action
}

onMounted(loadConsent)
</script>

<template>
  <section class="consent-panel" aria-labelledby="consent-title">
    <h1 id="consent-title" class="flow-title">{{ copy.title }}</h1>

    <template v-if="consent && fields">
      <p class="app-description">
        <strong class="app-name">{{ consent.clientName }}</strong>{{ copy.requestSuffix }}
      </p>

      <form method="post" action="/oauth2/authorize" @submit="submitDecision($event, 'approve')">
        <input type="hidden" name="client_id" :value="consent.clientId">
        <input type="hidden" name="state" :value="consent.state">
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
        <fieldset class="scope-list">
          <legend>{{ copy.permissionList }}</legend>
          <div v-for="scope in consent.scopes" :key="scope.id" class="scope-row">
            <input v-if="scope.required" type="hidden" name="scope" :value="scope.id">
            <label class="scope-label">
              <input
                v-if="scope.required"
                type="checkbox"
                checked
                disabled
                :aria-label="scope.label"
              >
              <input v-else v-model="selected" type="checkbox" name="scope" :value="scope.id">
              <span class="scope-copy">
                <strong>{{ scope.label }}</strong>
                <span class="scope-description">{{ scope.description }}</span>
              </span>
              <span class="scope-state">
                <span v-if="scope.required">{{ copy.required }}</span>
                <span v-if="scope.previouslyGranted">{{ copy.previouslyGranted }}</span>
                <span v-else-if="hasPreviousGrant">{{ copy.newPermission }}</span>
              </span>
            </label>
          </div>
        </fieldset>

        <p class="decision-note">{{ copy.selectionNote }}</p>
        <div class="decision-buttons">
          <ElButton class="flow-button secondary-button" form="deny-consent" native-type="submit" :aria-disabled="!!decision">
            {{ decision === 'deny' ? copy.sending : copy.deny }}
          </ElButton>
          <ElButton class="flow-button" type="primary" native-type="submit" :aria-disabled="!canApprove || !!decision">
            {{ decision === 'approve' ? copy.sending : copy.approve }}
          </ElButton>
        </div>
      </form>

      <form id="deny-consent" method="post" action="/oauth2/authorize" @submit="submitDecision($event, 'deny')">
        <input type="hidden" name="client_id" :value="consent.clientId">
        <input type="hidden" name="state" :value="consent.state">
        <input type="hidden" :name="fields.parameterName" :value="fields.token">
      </form>
    </template>
    <p v-else-if="loading" class="flow-message" role="status">{{ copy.loading }}</p>
    <div v-else-if="failure">
      <p class="flow-message" data-tone="error" role="alert">{{ copy.errors[failure] }}</p>
      <ElButton v-if="failure === 'unreachable'" class="flow-button" type="primary" @click="loadConsent">
        {{ copy.retry }}
      </ElButton>
    </div>
  </section>
</template>

<style scoped>
.consent-panel {
  width: min(100%, var(--consent-width));
  margin-inline: auto;
  padding: var(--space-xl);
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-panel);
  box-shadow: var(--shadow-panel);
}

.app-description {
  margin: var(--space-xs) 0 var(--space-md);
  color: var(--color-muted);
}

.app-name {
  margin-inline-end: var(--space-2xs);
  color: var(--color-text);
  overflow-wrap: anywhere;
}

.scope-list {
  display: grid;
  min-inline-size: 0;
  margin: 0;
  padding: 0;
  border: none;
}

legend {
  margin-block-end: var(--space-2xs);
  padding: 0;
  font-weight: 600;
}

.scope-row {
  border-top: 1px solid var(--color-border);
}

.scope-row:last-child {
  border-bottom: 1px solid var(--color-border);
}

.scope-label {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: start;
  gap: var(--space-xs);
  min-height: var(--control-height);
  padding-block: var(--space-xs);
  cursor: pointer;
}

.scope-label input {
  width: 1rem;
  height: 1rem;
  margin: var(--space-2xs) 0 0;
  accent-color: var(--color-action);
}

.scope-copy,
.scope-state {
  display: grid;
  overflow-wrap: anywhere;
}

.scope-description,
.scope-state,
.decision-note {
  color: var(--color-muted);
  font-size: 0.875rem;
}

.scope-state {
  text-align: end;
}

.decision-note {
  margin: var(--space-md) 0;
}

.decision-buttons {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--space-xs);
}

.decision-buttons .flow-button {
  margin-left: 0;
}

.secondary-button {
  color: var(--color-text);
}

@media (max-width: 440px) {
  .scope-label {
    grid-template-columns: auto minmax(0, 1fr);
  }

  .scope-state {
    grid-column: 2;
    text-align: start;
  }

  .decision-buttons {
    display: grid;
    grid-template-columns: 1fr 1fr;
  }
}
</style>
