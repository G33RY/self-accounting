<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Plus, Search, Users } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import type { PartnerSummary } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import LoadMore from '@/components/LoadMore.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import PartnerCreateForm from '@/components/partner/PartnerCreateForm.vue'
import { t, tn } from '@/i18n'
import { usePagedList, useResource } from '@/lib/async'
import { formatShortDate } from '@/lib/format'
import { partnerName } from '@/lib/partners'
import { paths } from '@/lib/paths'

type Role = 'SALE' | 'PURCHASE'

const route = useRoute()
const router = useRouter()

/** The search and the filter live in the address, so back and a reload keep them. */
const role = computed<Role | undefined>(() => (route.query.role === 'SALE' || route.query.role === 'PURCHASE' ? route.query.role : undefined))
const query = computed(() => (typeof route.query.q === 'string' ? route.query.q : ''))
const typed = ref(query.value)
watch(query, (q) => (typed.value = q))

const SEARCH_DELAY_MS = 300
let timer: ReturnType<typeof setTimeout> | undefined
/** True from the first key typed until the search is sent, so the list shows it is being updated. */
const searchPending = ref(false)
function onSearch() {
  clearTimeout(timer)
  searchPending.value = true
  timer = setTimeout(() => {
    searchPending.value = false
    void router.replace({ query: { ...route.query, q: typed.value.trim() || undefined } })
  }, SEARCH_DELAY_MS)
}

const partners = usePagedList((cursor) =>
  unwrap(api.GET('/api/v1/partners', { params: { query: { q: query.value || undefined, role: role.value, cursor } } })),
)
watch([query, role], () => void partners.reload())

const year = new Date().getFullYear()
const top = useResource(async () => {
  const [suppliers, customers] = await Promise.all([
    unwrap(api.GET('/api/v1/partners/top', { params: { query: { year, direction: 'PURCHASE', limit: 5 } } })),
    unwrap(api.GET('/api/v1/partners/top', { params: { query: { year, direction: 'SALE', limit: 5 } } })),
  ])
  return { suppliers, customers }
})

const updating = computed(() => searchPending.value || (partners.loading.value && partners.loaded.value))

const filters = computed(() => [
  { value: undefined, label: t('partners.list.all') },
  { value: 'PURCHASE' as const, label: t('partners.list.suppliers') },
  { value: 'SALE' as const, label: t('partners.list.customers') },
])

const creating = ref(false)
const searchId = useId()

function ytd(p: PartnerSummary) {
  return p.roles.includes('SALE') ? p.yearToDate.salesNet : p.yearToDate.purchasesGross
}

/** The year's invoices left out of [ytd]: their forint amount is not known yet, so they are not counted as 0. */
function ytdUnconverted(p: PartnerSummary) {
  return p.roles.includes('SALE') ? p.yearToDate.salesUnconverted : p.yearToDate.purchasesUnconverted
}

function onCreated(id: string) {
  creating.value = false
  void router.push(paths.partner(id))
}
</script>

<template>
  <div class="stack">
    <PageHeader :title="t('common.nav.partners')">
      <template #actions>
        <button type="button" class="btn btn-primary btn-sm" :aria-expanded="creating" @click="creating = !creating">
          <Plus :size="16" aria-hidden="true" />
          <span>{{ t('partners.list.add') }}</span>
          <span class="sr-only">{{ t('partners.list.addLabel') }}</span>
        </button>
      </template>
    </PageHeader>

    <PartnerCreateForm v-if="creating" @created="onCreated" @cancel="creating = false" />

    <section class="panel panel-pad stack-sm" aria-labelledby="top-title">
      <h2 id="top-title" class="section-title">{{ t('partners.list.thisYear') }}</h2>
      <AsyncState :loading="top.loading.value" :error="top.error.value" :has-data="!!top.data.value" :skeleton-rows="2" @retry="top.reload">
        <div v-if="top.data.value" class="top">
          <div v-for="side in (['suppliers', 'customers'] as const)" :key="side" class="stack-sm">
            <h3 class="small strong">{{ side === 'suppliers' ? t('partners.list.topSuppliers') : t('partners.list.topCustomers') }}</h3>
            <ol v-if="top.data.value[side].partners.length" class="top-list">
              <li v-for="p in top.data.value[side].partners" :key="p.id">
                <RouterLink :to="paths.partner(p.id)" class="top-name">{{ partnerName(p) }}</RouterLink>
                <Money :value="side === 'suppliers' ? p.yearToDate.purchasesGross : p.yearToDate.salesNet" class="num" />
              </li>
            </ol>
            <p v-else class="small muted">{{ t('partners.list.topEmpty') }}</p>
            <p v-if="top.data.value[side].unconverted" class="xs muted top-unconverted">
              {{ tn('partners.list.topUnconverted', top.data.value[side].unconverted) }}
            </p>
          </div>
        </div>
      </AsyncState>
    </section>

    <div class="toolbar">
      <div class="search">
        <label :for="searchId" class="sr-only">{{ t('partners.list.search') }}</label>
        <Search :size="16" class="search-icon" aria-hidden="true" />
        <input
          :id="searchId"
          v-model="typed"
          type="search"
          class="input search-input"
          :placeholder="t('partners.list.searchPlaceholder')"
          autocomplete="off"
          enterkeyhint="search"
          @input="onSearch"
        />
      </div>
      <nav class="segmented" :aria-label="t('partners.list.filter')">
        <RouterLink
          v-for="f in filters"
          :key="f.label"
          :to="{ query: { ...route.query, role: f.value } }"
          replace
          class="seg"
          :class="{ on: role === f.value }"
          :aria-current="role === f.value ? 'page' : undefined"
        >
          {{ f.label }}
        </RouterLink>
      </nav>
    </div>

    <AsyncState
      :loading="partners.loading.value && !partners.loaded.value"
      :error="partners.error.value"
      :has-data="partners.loaded.value"
      :empty="partners.items.value.length === 0"
      :skeleton-rows="6"
      @retry="partners.retry"
    >
      <template #empty>
        <div class="panel">
          <EmptyState v-if="query || role" :title="t('partners.list.noMatchTitle')" :icon="Users">{{ t('partners.list.noMatchBody') }}</EmptyState>
          <EmptyState v-else :title="t('partners.list.emptyTitle')" :icon="Users">{{ t('partners.list.emptyBody') }}</EmptyState>
        </div>
      </template>
      <ul class="panel rows" :class="{ updating }" :aria-busy="updating || undefined">
        <li v-for="p in partners.items.value" :key="p.id">
          <RouterLink :to="paths.partner(p.id)" class="row-link">
            <div class="row-main">
              <div class="row-title">{{ partnerName(p) }}</div>
              <div class="row-meta">
                <span v-if="p.country">{{ p.country }} · </span>
                <span v-if="p.taxNumber || p.euVatNumber" class="mono">{{ p.taxNumber ?? p.euVatNumber }}</span>
                <span v-else>{{ t('partners.list.noTaxNumber') }}</span>
                <span> · {{ tn('partners.list.invoices', p.invoiceCount) }}</span>
                <span v-if="p.lastInvoiceDate"> · {{ t('partners.list.lastInvoice', { date: formatShortDate(p.lastInvoiceDate) }) }}</span>
              </div>
              <div v-if="p.provisional || p.mergeSuggestions" class="badges">
                <StatusChip v-if="p.provisional" :label="t('partners.chips.new')" tone="info" />
                <StatusChip v-if="p.mergeSuggestions" :label="t('partners.chips.duplicate')" tone="warning" />
              </div>
            </div>
            <div class="row-end end-stack">
              <Money v-if="ytd(p)" :value="ytd(p)" class="strong" />
              <span v-if="ytd(p)" class="xs muted">{{ p.roles.includes('SALE') ? t('partners.list.ytdSales') : t('partners.list.ytdPurchases') }}</span>
              <span v-if="ytdUnconverted(p)" class="xs muted row-unconverted">{{ tn('partners.list.ytdUnconverted', ytdUnconverted(p)) }}</span>
            </div>
          </RouterLink>
        </li>
      </ul>
      <LoadMore :list="partners" />
    </AsyncState>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--s-3);
}

.search {
  position: relative;
  flex: 1 1 16rem;
}

.search-icon {
  position: absolute;
  top: 50%;
  left: var(--s-3);
  transform: translateY(-50%);
  color: var(--ink-3);
  pointer-events: none;
}

.search-input {
  width: 100%;
  padding-left: calc(var(--s-3) + 1.5rem);
}

.top {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(16rem, 1fr));
  gap: var(--s-4);
}

.top-list {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  margin: 0;
  padding: 0;
  list-style: none;
}

.top-list li {
  display: flex;
  justify-content: space-between;
  gap: var(--s-3);
  min-height: 2rem;
  align-items: center;
}

.top-name {
  overflow-wrap: anywhere;
}

.badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1);
  margin-top: var(--s-1);
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}
.updating {
  opacity: 0.55;
  transition: opacity 0.15s;
}
</style>
