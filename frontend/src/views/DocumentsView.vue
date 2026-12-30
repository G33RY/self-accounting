<script setup lang="ts">
import LoadMore from '@/components/LoadMore.vue'
import { isId } from '@/lib/ids'
import { computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { CircleAlert, FileStack, FileUp, PenLine, ReceiptText, RefreshCw } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import { startJob } from '@/lib/jobs'
import { listInvoices, needsFix } from '@/api/review'
import type { Invoice } from '@/api/types'
import PaymentState from '@/components/invoice/PaymentState.vue'
import VerificationBadge from '@/components/invoice/VerificationBadge.vue'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { cancellationChip } from '@/lib/invoice-chain'
import { paymentState } from '@/lib/invoicePayment'
import { t, tn, type MessageKey } from '@/i18n'
import { useAction, usePagedList, useResource } from '@/lib/async'
import { formatBytes, formatDateTime, formatShortDate, serverText } from '@/lib/format'
import { classificationStatus, directionLabel, documentSource, documentStatus, invoiceStatus } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const route = useRoute()
const router = useRouter()

const view = computed(() => (route.query.view === 'files' ? 'documents' : 'invoices'))

/**
 * The invoice filters, most urgent first: AI-read invoices nobody checked, invoices with failed
 * automatic checks, and everything still waiting for review. Each shows how many it holds.
 */
const FILTERS = ['ai-unverified', 'needs-fix', 'review'] as const
type Filter = (typeof FILTERS)[number] | 'all'
const filter = computed<Filter>(() => (FILTERS as readonly string[]).includes(String(route.query.filter)) ? (route.query.filter as Filter) : 'all')

/** `?ids=` takes at most this many invoices; each one past the full list is a request of its own. */
const MAX_IDS = 100

/**
 * `?ids=<id>,<id>`: just these invoices, e.g. the ones an issue on the Overview names. Anything
 * other than a well-formed id is dropped; with none left the filter is off.
 */
const idFilter = computed<string[] | null>(() => {
  const raw = route.query.ids
  if (typeof raw !== 'string') return null
  const ids = raw
    .split(',')
    .map((part) => part.trim())
    .filter(isId)
  const unique = [...new Set(ids)].slice(0, MAX_IDS)
  return unique.length ? unique : null
})

const invoices = useResource(() => listInvoices(), { immediate: false })
/** Filtered on the server, so the list is complete even past the full list's limit. */
const aiInvoices = useResource(() => listInvoices({ aiUnverified: true }), { immediate: false })
/** The invoices the Overview counts as to check, by the server's one rule for both. */
const toCheckInvoices = useResource(() => listInvoices({ toCheck: true }), { immediate: false })
const documents = usePagedList((cursor) => unwrap(api.GET('/api/v1/documents', { params: { query: { cursor } } })), { immediate: false })

/**
 * The `?ids=` invoices the full list does not hold (it stops at its limit), fetched one by one. One
 * that fails to load (deleted since, say) does not hide the others; the page says how many failed.
 */
const extraInvoices = useResource(
  async () => {
    const known = new Set((invoices.data.value ?? []).map((inv) => inv.id))
    const missing = (idFilter.value ?? []).filter((id) => !known.has(id))
    const results = await Promise.allSettled(missing.map((id) => unwrap(api.GET('/api/v1/invoices/{id}', { params: { path: { id } } }))))
    return {
      found: results.flatMap((r): Invoice[] => (r.status === 'fulfilled' ? [r.value] : [])),
      failed: results.filter((r) => r.status === 'rejected').length,
    }
  },
  { immediate: false },
)

watch([idFilter, () => invoices.data.value], ([ids, all]) => {
  if (ids && all) void extraInvoices.reload()
})

function reloadInvoices() {
  void invoices.reload()
  void aiInvoices.reload()
  void toCheckInvoices.reload()
}

watch(
  view,
  () => {
    if (view.value === 'invoices') reloadInvoices()
    else void documents.reload()
  },
  { immediate: true },
)

/** The filters worked out on the server, each with its own list. */
const serverLists = { 'ai-unverified': aiInvoices, review: toCheckInvoices } as const
const isServerFilter = (f: Filter): f is keyof typeof serverLists => f in serverLists

const shown = computed(() => {
  const all = invoices.data.value
  if (idFilter.value) {
    if (!all || !extraInvoices.data.value) return undefined
    const wanted = new Set(idFilter.value)
    return [...all.filter((inv) => wanted.has(inv.id)), ...extraInvoices.data.value.found.filter((inv) => wanted.has(inv.id))]
  }
  if (isServerFilter(filter.value)) return serverLists[filter.value].data.value
  return filter.value === 'needs-fix' && all ? all.filter(needsFix) : all
})
const shownState = computed(() => {
  if (idFilter.value) {
    return { loading: invoices.loading.value || extraInvoices.loading.value, error: invoices.error.value ?? extraInvoices.error.value }
  }
  const source = isServerFilter(filter.value) ? serverLists[filter.value] : invoices
  return { loading: source.loading.value, error: source.error.value }
})

const counts = computed(() => ({
  'ai-unverified': aiInvoices.data.value?.length ?? null,
  'needs-fix': invoices.data.value?.filter(needsFix).length ?? null,
  review: toCheckInvoices.data.value?.length ?? null,
}))

const chips = computed(() => [
  ...FILTERS.map((f) => ({ value: f, label: t(`documents.filters.${f}` as MessageKey), count: counts.value[f] })),
  { value: 'all', label: t('documents.filters.all'), count: null },
])

function setFilter(next: Filter) {
  void router.replace({ query: { ...route.query, filter: next === 'all' ? undefined : next } })
}

/** What the source reported as wrong (the list has no check results); blocking ones need a fix to be used. */
const problems = (inv: Invoice) => (inv.status === 'CANCELLED' ? [] : inv.sourceIssues)

function partner(inv: Invoice): string {
  const name = inv.direction === 'INBOUND' ? inv.supplierName : inv.customerName
  return name ?? t('documents.unknownPartner')
}

const sync = useAction(async () => {
  await startJob(api.POST('/api/v1/sync/nav'))
  toast(t('documents.sync.done'))
  await invoices.reload()
})
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.documents')">
      <template #actions>
        <button type="button" class="btn" :disabled="sync.pending.value" @click="sync.run()">
          <RefreshCw :size="16" aria-hidden="true" :class="{ spin: sync.pending.value }" />
          {{ sync.pending.value ? t('documents.sync.running') : t('documents.sync.action') }}
        </button>
        <RouterLink :to="paths.byHand" class="btn">
          <PenLine :size="16" aria-hidden="true" />
          {{ t('documents.byHand.action') }}
        </RouterLink>
        <RouterLink :to="paths.upload" class="btn btn-primary">
          <FileUp :size="18" aria-hidden="true" />
          {{ t('documents.upload') }}
        </RouterLink>
      </template>
    </PageHeader>

    <p v-if="sync.error.value" class="notice notice-danger gap" role="alert">{{ sync.error.value }}</p>

    <div class="toolbar">
      <nav class="segmented" :aria-label="t('documents.viewLabel')">
        <RouterLink
          :to="{ query: { ...route.query, view: undefined } }"
          class="seg"
          :class="{ on: view === 'invoices' }"
          :aria-current="view === 'invoices' ? 'page' : undefined"
        >
          {{ t('documents.views.invoices') }}
        </RouterLink>
        <RouterLink
          :to="{ query: { ...route.query, view: 'files', filter: undefined, ids: undefined } }"
          class="seg"
          :class="{ on: view === 'documents' }"
          :aria-current="view === 'documents' ? 'page' : undefined"
        >
          {{ t('documents.views.files') }}
        </RouterLink>
      </nav>
    </div>

    <p v-if="view === 'invoices' && idFilter" class="picked small" data-picked>
      <span>{{ tn('documents.picked.count', shown?.length ?? idFilter.length) }}</span>
      <span aria-hidden="true">·</span>
      <RouterLink :to="{ query: { ...route.query, ids: undefined } }">{{ t('documents.picked.showAll') }}</RouterLink>
    </p>
    <p v-if="view === 'invoices' && idFilter && extraInvoices.data.value?.failed" class="notice notice-warning gap" role="status">
      {{ tn('documents.picked.failed', extraInvoices.data.value.failed) }}
    </p>

    <nav v-if="view === 'invoices' && !idFilter" class="chips" :aria-label="t('documents.filters.label')">
      <RouterLink
        v-for="c in chips"
        :key="c.value"
        :to="{ query: { ...route.query, filter: c.value === 'all' ? undefined : c.value } }"
        replace
        class="chip-link"
        :class="{ on: filter === c.value, urgent: c.value === 'ai-unverified' && !!c.count }"
        :aria-current="filter === c.value ? 'true' : undefined"
      >
        {{ c.label }}
        <span v-if="c.count !== null" class="chip-count num" :aria-label="tn('documents.filters.count', c.count)">{{ c.count }}</span>
      </RouterLink>
    </nav>

    <AsyncState
      v-if="view === 'invoices'"
      :loading="shownState.loading"
      :error="shownState.error"
      :has-data="!!shown"
      :empty="(shown ?? []).length === 0"
      :skeleton-rows="6"
      @retry="reloadInvoices"
    >
      <template #empty>
        <div class="panel">
          <EmptyState v-if="idFilter" :title="t('documents.picked.none')" :icon="ReceiptText">
            <template #action>
              <RouterLink :to="{ query: { ...route.query, ids: undefined } }" class="btn btn-sm">{{ t('documents.empty.allInvoices') }}</RouterLink>
            </template>
          </EmptyState>
          <EmptyState v-else :title="filter === 'all' ? t('documents.empty.none') : t(`documents.empty.${filter}`)" :icon="ReceiptText">
            <template v-if="filter === 'all'">{{ t('documents.empty.noneBody') }}</template>
            <template #action>
              <RouterLink v-if="filter === 'all'" :to="paths.upload" class="btn btn-sm">{{ t('documents.upload') }}</RouterLink>
              <button v-else type="button" class="btn btn-sm" @click="setFilter('all')">{{ t('documents.empty.allInvoices') }}</button>
            </template>
          </EmptyState>
        </div>
      </template>
      <ul class="panel rows">
        <li v-for="inv in shown" :key="inv.id">
          <RouterLink :to="paths.invoice(inv.id)" class="row-link">
            <div class="row-main">
              <div class="row-title">{{ partner(inv) }}</div>
              <div class="row-meta">
                {{ directionLabel[inv.direction] }}
                <template v-if="inv.invoiceNumber"> · {{ inv.invoiceNumber }}</template>
                <template v-if="inv.issueDate"> · {{ formatShortDate(inv.issueDate) }}</template>
              </div>
              <!-- Under the number, not beside the amount: a long "Part paid" chip would squeeze the name on a phone. -->
              <div v-if="paymentState(inv)" class="badges"><PaymentState :invoice="inv" /></div>
              <div v-if="inv.verification !== 'MANUAL' || problems(inv).length" class="badges">
                <VerificationBadge :invoice="inv" />
                <span v-if="problems(inv).length" class="checks-badge" :class="{ blocking: problems(inv).some((c) => c.blocking) }" :title="problems(inv).map((c) => serverText(c.message)).join('\n')">
                  <CircleAlert :size="14" aria-hidden="true" />
                  {{ tn('documents.checksFailed', problems(inv).length) }}
                </span>
              </div>
            </div>
            <div class="row-end end-stack">
              <Money :value="inv.grossAmount" :currency="inv.currency" exact class="strong" />
              <StatusChip v-if="cancellationChip(inv.cancelledBy)" v-bind="cancellationChip(inv.cancelledBy)!" />
              <StatusChip v-if="inv.status === 'CONFIRMED'" v-bind="classificationStatus[inv.classificationStatus]" />
              <!-- The "read by AI, not checked" badge already says it waits for review. -->
              <StatusChip v-else-if="!(inv.status === 'NEEDS_REVIEW' && inv.verification === 'AI_UNVERIFIED')" v-bind="invoiceStatus[inv.status]" />
            </div>
          </RouterLink>
        </li>
      </ul>
    </AsyncState>

    <AsyncState
      v-else
      :loading="documents.loading.value"
      :error="documents.error.value"
      :has-data="documents.loaded.value"
      :empty="documents.items.value.length === 0"
      :skeleton-rows="6"
      @retry="documents.retry"
    >
      <template #empty>
        <div class="panel">
          <EmptyState :title="t('documents.empty.files')" :icon="FileStack">
            {{ t('documents.empty.filesBody') }}
          </EmptyState>
        </div>
      </template>
      <ul class="panel rows">
        <li v-for="doc in documents.items.value" :key="doc.id">
          <RouterLink :to="paths.document(doc.id)" class="row-link">
            <div class="row-main">
              <div class="row-title break">{{ doc.fileName ?? t('documents.fileNumber') }}</div>
              <div class="row-meta">
                {{ documentSource[doc.source] ?? doc.source }} · {{ formatDateTime(doc.receivedAt) }} · {{ formatBytes(doc.sizeBytes) }}
              </div>
            </div>
            <div class="row-end">
              <StatusChip v-bind="documentStatus[doc.status]" />
            </div>
          </RouterLink>
        </li>
      </ul>
      <LoadMore :list="documents" />
    </AsyncState>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  flex-wrap: wrap;
  margin-bottom: var(--s-4);
}

.seg {
  text-decoration: none;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-2);
  margin-bottom: var(--s-4);
}

.chip-link {
  display: inline-flex;
  align-items: center;
  gap: var(--s-2);
  min-height: 2.25rem;
  padding: 0 var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--t-sm);
  font-weight: 500;
  text-decoration: none;
}

.chip-link:hover {
  border-color: var(--line-strong);
  color: var(--ink);
}

.chip-link.urgent {
  border-color: color-mix(in srgb, var(--warning-soft-ink) 40%, var(--line));
}

.chip-link.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
  font-weight: 600;
}

.chip-count {
  min-width: 1.5rem;
  padding: 0 var(--s-1);
  border-radius: var(--r-pill);
  background: var(--surface-2);
  font-size: var(--t-xs);
  font-weight: 700;
  line-height: 1.5rem;
  text-align: center;
}

.urgent .chip-count {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
}

.badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1) var(--s-2);
  margin-top: var(--s-1);
}

.checks-badge {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  padding: 0.125rem var(--s-2);
  border-radius: var(--r-pill);
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
  font-size: var(--t-xs);
  font-weight: 600;
}

.checks-badge.blocking {
  background: var(--danger-soft);
  color: var(--danger-soft-ink);
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}

.gap {
  margin-bottom: var(--s-4);
}

.picked {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--s-2);
  min-height: 2.25rem;
  margin-bottom: var(--s-4);
  color: var(--ink-2);
}
</style>
