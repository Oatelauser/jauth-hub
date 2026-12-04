<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { getDeveloperContext } from '../api/developer'
import { shellMessages } from '../locales/shell'
import PortalIcon from './PortalIcon.vue'

type Area = 'account' | 'developer' | 'admin'
type PageLabel = keyof typeof shellMessages['zh-CN']['nav']

interface Destination {
  label: PageLabel
  href: string
  aliases?: string[]
  secondary?: boolean
}

const props = defineProps<{ name: string; logoPath: string | null; path: string; area?: Area }>()
const emit = defineEmits<{ logoError: [] }>()
const copy = shellMessages['zh-CN']
const destinations: Record<Area, Destination[]> = {
  account: [
    { label: 'accountHome', href: '/account' },
    { label: 'security', href: '/account/security', aliases: ['/account/deletion'] },
    { label: 'grants', href: '/account/apps', aliases: ['/account/applications'] },
    { label: 'connections', href: '/account/connections' },
    { label: 'sessions', href: '/account/connections#sessions-title' },
  ],
  developer: [
    { label: 'developerApps', href: '/developer/apps' },
    { label: 'developerNew', href: '/developer/apps/new' },
  ],
  admin: [
    { label: 'adminHome', href: '/admin' },
    { label: 'adminAccounts', href: '/admin/accounts' },
    { label: 'adminCatalog', href: '/admin/catalog' },
    { label: 'adminProviders', href: '/admin/providers' },
    { label: 'adminAudit', href: '/admin/audit' },
    { label: 'adminSettings', href: '/admin/settings', secondary: true },
    { label: 'adminRecovery', href: '/admin/recovery', secondary: true },
  ],
}

const areas = ref<Area[]>([])
const area = computed(() => props.area && areas.value.includes(props.area) ? props.area : undefined)
const pages = computed(() => area.value ? destinations[area.value] : [])
const topPages = computed(() => pages.value.filter(page => !page.secondary))
const secondaryPages = computed(() => pages.value.some(page => page.secondary))
const locationHash = ref(window.location.hash)
const current = computed(() => {
  const linked = pages.value.find(page => page.href === props.path + locationHash.value)
  return linked ?? pages.value.find(page => page.href === props.path || page.aliases?.includes(props.path))
})
const header = ref<HTMLElement>()
const search = ref<HTMLDialogElement>()
const searchInput = ref<HTMLInputElement>()
const query = ref('')
const searchResults = computed(() => {
  const needle = query.value.trim().toLocaleLowerCase()
  return areas.value.flatMap(section => destinations[section].map(page => ({ section, ...page })))
    .filter(page => (copy.sections[page.section] + ' ' + copy.nav[page.label] + ' ' + page.href)
      .toLocaleLowerCase().includes(needle))
})

async function loadAreas() {
  if (!props.area) return
  const context = await getDeveloperContext()
  if (!context.ok) return
  areas.value = ['account']
  if (context.data.canManage) areas.value.push('developer')
  if (context.data.admin) areas.value.push('admin')
}

function closeDisclosures(restoreFocus = false) {
  header.value?.querySelectorAll<HTMLDetailsElement>('details[open]').forEach(disclosure => {
    disclosure.open = false
    if (restoreFocus) disclosure.querySelector('summary')?.focus()
  })
}

function closeOutside(event: MouseEvent) {
  if (event.target instanceof Element && !event.target.closest('details')) closeDisclosures()
}

function updateHash() {
  locationHash.value = window.location.hash
  closeDisclosures()
}

function openSearch() {
  if (!search.value || search.value.open) return
  closeDisclosures()
  query.value = ''
  search.value.showModal()
  searchInput.value?.focus()
}

function openFirstResult() {
  const result = searchResults.value[0]
  if (result) window.location.assign(result.href)
  search.value?.close()
}

function handleKey(event: KeyboardEvent) {
  if (search.value?.open) return
  if (event.key === 'Escape') closeDisclosures(true)
  if (area.value && (event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    openSearch()
  }
}

onMounted(() => {
  if (!props.area) return
  window.addEventListener('hashchange', updateHash)
  document.addEventListener('click', closeOutside)
  document.addEventListener('keydown', handleKey)
  void loadAreas()
})
onBeforeUnmount(() => {
  window.removeEventListener('hashchange', updateHash)
  document.removeEventListener('click', closeOutside)
  document.removeEventListener('keydown', handleKey)
})
</script>

<template>
  <a class="portal-skip" href="#main-content">{{ copy.skipContent }}</a>
  <header ref="header" class="portal-top" :class="{ 'portal-top--auth': !props.area }">
    <div class="portal-mast">
      <component :is="area ? 'a' : 'span'" class="portal-brand" :href="area ? '/account' : undefined">
        <img v-if="logoPath" class="portal-brand-logo" :src="logoPath" alt="" @error="emit('logoError')">
        <span v-else class="portal-brand-mark" aria-hidden="true"><i></i><i></i></span>
        <span class="portal-wordmark">{{ name }}</span>
      </component>

      <template v-if="area">
        <details v-if="areas.length > 1" class="portal-disclosure area-disclosure" name="portal-header">
          <summary class="portal-workspace" :aria-label="copy.workspace">
            <span>{{ copy.sections[area] }}</span><PortalIcon name="chevron-down" />
          </summary>
          <nav class="portal-popover" :aria-label="copy.workspace">
            <a
              v-for="section in areas" :key="section" :href="destinations[section][0].href"
              :aria-current="section === area ? 'true' : undefined"
            >
              {{ copy.sections[section] }}
              <PortalIcon v-if="section === area" name="check" />
            </a>
          </nav>
        </details>
        <span v-else class="portal-workspace">{{ copy.sections[area] }}</span>

        <nav class="portal-top-links" :aria-label="copy.pages">
          <a
            v-for="page in topPages" :key="page.href" :href="page.href"
            :aria-current="current === page ? 'page' : undefined"
          >{{ copy.nav[page.label] }}</a>
        </nav>

        <div class="portal-tools">
          <details class="portal-disclosure pages-disclosure" :class="{ 'has-secondary-pages': secondaryPages }" name="portal-header">
            <summary class="portal-icon-button" :aria-label="copy.pages" :title="copy.pages">
              <PortalIcon name="menu" />
            </summary>
            <nav class="portal-popover portal-popover--right" :aria-label="copy.pages">
              <a v-for="page in pages" :key="page.href" :href="page.href" :aria-current="current === page ? 'page' : undefined">
                {{ copy.nav[page.label] }}
                <PortalIcon v-if="current === page" name="check" />
              </a>
            </nav>
          </details>
          <button type="button" class="portal-icon-button" :aria-label="copy.search" :title="copy.search" @click="openSearch">
            <PortalIcon name="search" />
          </button>
          <details class="portal-disclosure" name="portal-header">
            <summary class="portal-icon-button portal-avatar" :aria-label="copy.accountMenu" :title="copy.accountMenu">
              <PortalIcon name="user" />
            </summary>
            <nav class="portal-popover portal-popover--right" :aria-label="copy.accountMenu">
              <a href="/account">{{ copy.sections.account }}<PortalIcon name="chevron-right" /></a>
              <a href="/account/security">{{ copy.nav.security }}<PortalIcon name="chevron-right" /></a>
              <a href="/account/connections#sessions-title">{{ copy.nav.sessions }}<PortalIcon name="chevron-right" /></a>
            </nav>
          </details>
        </div>
      </template>
    </div>
  </header>

  <dialog v-if="area" ref="search" class="portal-search" aria-labelledby="portal-search-title">
    <div class="portal-search-heading">
      <h2 id="portal-search-title">{{ copy.search }}</h2>
      <form method="dialog">
        <button type="submit" class="portal-icon-button" :aria-label="copy.close" :title="copy.close">
          <PortalIcon name="x" />
        </button>
      </form>
    </div>
    <input
      ref="searchInput" v-model="query" class="flow-input" type="search"
      :placeholder="copy.searchPlaceholder" :aria-label="copy.search" @keydown.enter.prevent="openFirstResult"
    >
    <ul v-if="searchResults.length" class="portal-search-results">
      <li v-for="page in searchResults" :key="page.href">
        <a :href="page.href" @click="search?.close()">
          <span>{{ copy.nav[page.label] }}</span>
          <small>{{ copy.sections[page.section] }}</small>
          <PortalIcon name="chevron-right" />
        </a>
      </li>
    </ul>
    <p v-else role="status">{{ copy.searchEmpty }}</p>
  </dialog>
</template>

<style src="../styles/portal-shell.css"></style>
