<script setup lang="ts">
import sprite from '../assets/portal-icons.svg?no-inline'

defineProps<{ name:
  | 'activity' | 'apps' | 'arrow-right' | 'check' | 'chevron-down' | 'chevron-right'
  | 'devices' | 'git-fork' | 'globe' | 'key' | 'layers' | 'menu' | 'network'
  | 'plus' | 'search' | 'shield' | 'user' | 'users' | 'x'
}>()
</script>

<template>
  <svg
    class="portal-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor"
    stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"
  >
    <use :href="sprite + '#' + name" />
  </svg>
</template>

<style scoped>
.portal-icon { display: inline-block; flex: none; width: 1.125em; height: 1.125em; }
</style>
