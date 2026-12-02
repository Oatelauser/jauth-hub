<script setup lang="ts">
import { recoveryMessages } from '../locales/recovery'

const copy = recoveryMessages['zh-CN'].password
</script>

<template>
  <label class="flow-label" for="new-password">{{ copy.next }}</label>
  <input
    id="new-password" class="flow-input" type="password" name="newPassword" autocomplete="new-password"
    aria-describedby="new-password-rule" minlength="12" maxlength="72" required
  >
  <p id="new-password-rule" class="flow-help">{{ copy.rule }}</p>
  <label class="flow-label password-repeat" for="repeat-password">{{ copy.repeat }}</label>
  <input
    id="repeat-password" class="flow-input" type="password" name="repeatPassword" autocomplete="new-password"
    minlength="12" maxlength="72" required
  >
</template>

<style scoped>
.password-repeat {
  margin-block-start: var(--space-xs);
}
</style>
