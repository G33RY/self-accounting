<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { GitMerge, Pencil, RotateCw, Scissors } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { PartnerDetail } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import LoadMore from '@/components/LoadMore.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import StatusChip from '@/components/StatusChip.vue'
import PartnerDecisionsPanel from '@/components/partner/PartnerDecisionsPanel.vue'
import PartnerEditForm from '@/components/partner/PartnerEditForm.vue'
import PartnerFigures from '@/components/partner/PartnerFigures.vue'
import PartnerKnownAs from '@/components/partner/PartnerKnownAs.vue'
import PartnerMergeForm from '@/components/partner/PartnerMergeForm.vue'
import PartnerSplitForm from '@/components/partner/PartnerSplitForm.vue'
import { t } from '@/i18n'
import { useAction, usePagedList, useResource } from '@/lib/async'
import { formatShortDate } from '@/lib/format'
import { bankCategory, directionLabel } from '@/lib/labels'
import { partnerName } from '@/lib/partners'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const props = defineProps<{ id: string }>()
const router = useRouter()

const partner = useResource(() => unwrap(api.GET('/api/v1/partners/{id}', { params: { path: { id: props.id } } })))
const p = computed(() => partner.data.value)

const invoices = usePagedList((cursor) => unwrap(api.GET('/api/v1/invoices', { params: { query: { partnerId: props.id, cursor } } })))
const bankRows = usePagedList((cursor) => unwrap(api.GET('/api/v1/bank-transactions', { params: { query: { partnerId: props.id, cursor } } })))
watch(
  () => props.id,
  () => {
    mode.value = null
    void partner.reload()
    void invoices.reload()
    void bankRows.reload()
  },
)

type Mode = 'edit' | 'merge' | 'split'
const mode = ref<Mode | null>(null)
type Tab = 'invoices' | 'bank' | 'knownAs' | 'decisions'
const TABS: Tab[] = ['invoices', 'bank', 'knownAs', 'decisions']
const tab = ref<Tab>('invoices')

function onSaved(updated: PartnerDetail) {
  partner.data.value = updated
  mode.value = null
}

function onMerged(updated: PartnerDetail) {
  onSaved(updated)
  void invoices.reload()
  void bankRows.reload()
}

function onSplit(created: PartnerDetail) {
  mode.value = null
  void router.push(paths.partner(created.id))
}

/** A lookup that gave up goes back in line for the minute sweep; the answer shows it pending. */
const lookUpAgain = useAction(async (current: PartnerDetail) => {
  partner.data.value = await unwrap(
    api.POST('/api/v1/partners/{id}/taxpayer-lookup', { params: { path: { id: current.id }, header: ifMatch(current.version) } }),
  )
  toast(t('partners.lookupAgain.started'))
})

const address = computed(() => {
  const a = p.value?.address
  if (!a) return null
  return [a.postalCode, a.city, a.street].filter(Boolean).join(' ') || null
})

const addressSource = computed(() => {
  const v = p.value
  if (!v?.addressSource) return null
  const source = t(`partners.source.${v.addressSource}`)
  return v.addressAsOf ? t('partners.detail.addressAsOf', { source, date: formatShortDate(v.addressAsOf) }) : source
})

const strongIdentifiers = computed(() => (p.value?.identifiers ?? []).filter((i) => i.kind !== 'NAME'))

function onTabKey(event: KeyboardEvent) {
  const i = TABS.indexOf(tab.value)
  const next = event.key === 'ArrowRight' ? (i + 1) % TABS.length : event.key === 'ArrowLeft' ? (i + TABS.length - 1) % TABS.length : -1
  if (next < 0) return
  event.preventDefault()
  tab.value = TABS[next] as Tab
  document.getElementById(`partner-tab-${tab.value}`)?.focus()
}
</script>

<template>
  <div class="stack">
    <PageHeader :title="p ? partnerName(p) : t('common.routes.partner')" :back="paths.partners" :back-label="t('partners.detail.back')">
      <template v-if="p && !p.mergedInto" #actions>
        <div class="row actions" role="group" :aria-label="t('partners.detail.actions')">
          <button type="button" class="btn btn-sm" :aria-pressed="mode === 'edit'" @click="mode = mode === 'edit' ? null : 'edit'">
            <Pencil :size="16" aria-hidden="true" />{{ t('partners.detail.edit') }}
          </button>
          <button type="button" class="btn btn-sm" :aria-pressed="mode === 'merge'" @click="mode = mode === 'merge' ? null : 'merge'">
            <GitMerge :size="16" aria-hidden="true" />{{ t('partners.detail.merge') }}
          </button>
          <button type="button" class="btn btn-sm" :aria-pressed="mode === 'split'" @click="mode = mode === 'split' ? null : 'split'">
            <Scissors :size="16" aria-hidden="true" />{{ t('partners.detail.split') }}
          </button>
        </div>
      </template>
    </PageHeader>

    <AsyncState :loading="partner.loading.value && !p" :error="partner.error.value" :has-data="!!p" :skeleton-rows="4" @retry="partner.reload">
      <div v-if="p" class="stack">
        <p v-if="p.mergedInto" class="notice notice-info" role="status">
          {{ t('partners.detail.mergedInto') }}
          <RouterLink :to="paths.partner(p.mergedInto)">{{ t('partners.detail.openSurvivor') }}</RouterLink>
        </p>

        <section v-for="s in p.mergeSuggestions" :key="s.questionId" class="notice notice-warning stack-sm" role="status">
          <strong>{{ t('partners.detail.duplicateTitle', { name: partnerName(s.partner) }) }}</strong>
          <span class="small">{{ t('partners.detail.duplicateBody') }}</span>
          <span class="row">
            <RouterLink :to="`${paths.questions}#q-${s.questionId}`" class="btn btn-sm">{{ t('partners.detail.openQuestion') }}</RouterLink>
            <RouterLink :to="paths.partner(s.partner.id)" class="btn btn-sm btn-ghost">{{ partnerName(s.partner) }}</RouterLink>
          </span>
        </section>

        <section class="panel panel-pad stack-sm" aria-labelledby="partner-facts">
          <h2 id="partner-facts" class="sr-only">{{ t('common.routes.partner') }}</h2>
          <div class="chips-row">
            <StatusChip :label="t(`partners.kind.${p.kind}`)" />
            <StatusChip v-if="p.provisional" :label="t('partners.chips.new')" tone="info" />
            <StatusChip v-if="p.taxpayerLookup" wrap :label="t(`partners.lookup.${p.taxpayerLookup}`)" :tone="p.taxpayerLookup === 'FOUND' ? 'success' : p.taxpayerLookup === 'PENDING' || p.taxpayerLookup === 'NAV_NOT_SET_UP' ? 'neutral' : 'warning'" />
          </div>
          <div v-if="p.taxpayerLookup === 'GAVE_UP'" class="stack-sm">
            <div class="row">
              <button type="button" class="btn btn-sm" :disabled="lookUpAgain.pending.value" @click="lookUpAgain.run(p)">
                <RotateCw :size="16" aria-hidden="true" />{{ lookUpAgain.pending.value ? t('partners.lookupAgain.pending') : t('partners.lookupAgain.action') }}
              </button>
            </div>
            <p v-if="lookUpAgain.error.value" class="field-error" role="alert">{{ lookUpAgain.error.value }}</p>
            <ReloadLatest v-if="lookUpAgain.stale.value" @reload="partner.reload" />
          </div>
          <dl class="kv small">
            <template v-if="strongIdentifiers.length">
              <dt>{{ t('partners.detail.taxNumbers') }}</dt>
              <dd><span v-for="i in strongIdentifiers" :key="i.id" class="mono ident">{{ i.value }}</span></dd>
            </template>
            <dt>{{ t('partners.detail.country') }}</dt>
            <dd>{{ p.country ?? '—' }}</dd>
            <dt>{{ t('partners.detail.address') }}</dt>
            <dd>
              <template v-if="address">{{ address }}<span v-if="addressSource" class="muted xs block">{{ addressSource }}</span></template>
              <span v-else class="muted">{{ t('partners.detail.noAddress') }}</span>
            </dd>
            <template v-if="p.note">
              <dt>{{ t('partners.detail.note') }}</dt>
              <dd>{{ p.note }}</dd>
            </template>
          </dl>
          <p class="xs muted">{{ t('partners.detail.nameFrom', { source: t(`partners.source.${p.nameSource}`) }) }}</p>
        </section>

        <PartnerEditForm v-if="mode === 'edit'" :partner="p" @saved="onSaved" @cancel="mode = null" @reload="partner.reload" />
        <PartnerMergeForm v-if="mode === 'merge'" :partner="p" @merged="onMerged" @cancel="mode = null" @reload="partner.reload" />
        <PartnerSplitForm v-if="mode === 'split'" :partner="p" :invoices="invoices.items.value" @split="onSplit" @cancel="mode = null" @reload="partner.reload" />

        <PartnerFigures :partner-id="p.id" />

        <section class="stack-sm">
          <div class="segmented pairs tabs" role="tablist" :aria-label="t('partners.tabs.label')" @keydown="onTabKey">
            <button
              v-for="name in TABS"
              :id="`partner-tab-${name}`"
              :key="name"
              type="button"
              role="tab"
              class="seg"
              :class="{ on: tab === name }"
              :aria-selected="tab === name"
              :aria-controls="`partner-panel-${name}`"
              :tabindex="tab === name ? 0 : -1"
              @click="tab = name"
            >
              {{ t(`partners.tabs.${name}`) }}
            </button>
          </div>
          <p class="xs muted">{{ t('partners.tabs.allPeriods') }}</p>

          <div :id="`partner-panel-${tab}`" role="tabpanel" :aria-labelledby="`partner-tab-${tab}`">
            <template v-if="tab === 'invoices'">
              <AsyncState :loading="invoices.loading.value && !invoices.loaded.value" :error="invoices.error.value" :has-data="invoices.loaded.value" :empty="!invoices.items.value.length" @retry="invoices.retry">
                <template #empty><div class="panel"><EmptyState :title="t('partners.invoices.empty')" /></div></template>
                <ul class="panel rows">
                  <li v-for="i in invoices.items.value" :key="i.id">
                    <RouterLink :to="paths.invoice(i.id)" class="row-link">
                      <div class="row-main">
                        <div class="row-title">{{ i.invoiceNumber ?? t('partners.invoices.unknownNumber') }}</div>
                        <div class="row-meta">
                          {{ directionLabel[i.direction] }}<template v-if="i.issueDate"> · {{ formatShortDate(i.issueDate) }}</template>
                        </div>
                      </div>
                      <div class="row-end"><Money :value="i.grossAmount" :currency="i.currency" class="strong" /></div>
                    </RouterLink>
                  </li>
                </ul>
                <LoadMore :list="invoices" />
              </AsyncState>
            </template>

            <template v-else-if="tab === 'bank'">
              <AsyncState :loading="bankRows.loading.value && !bankRows.loaded.value" :error="bankRows.error.value" :has-data="bankRows.loaded.value" :empty="!bankRows.items.value.length" @retry="bankRows.retry">
                <template #empty><div class="panel"><EmptyState :title="t('partners.bank.empty')" /></div></template>
                <ul class="panel rows">
                  <li v-for="r in bankRows.items.value" :key="r.id" class="bank-row">
                    <div class="row-main">
                      <div class="row-title">{{ r.counterparty ?? r.description }}</div>
                      <div class="row-meta">
                        {{ formatShortDate(r.bookedAt.slice(0, 10)) }}<template v-if="r.category"> · {{ bankCategory[r.category] }}</template>
                      </div>
                    </div>
                    <div class="row-end"><Money :value="r.amount" class="strong" /></div>
                  </li>
                </ul>
                <LoadMore :list="bankRows" />
              </AsyncState>
            </template>

            <div v-else-if="tab === 'knownAs'" class="panel panel-pad">
              <PartnerKnownAs :partner="p" @saved="(u) => (partner.data.value = u)" @reload="partner.reload" />
            </div>

            <div v-else class="panel panel-pad">
              <PartnerDecisionsPanel :partner="p" @saved="(u) => (partner.data.value = u)" @reload="partner.reload" />
            </div>
          </div>
        </section>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.actions {
  flex-wrap: wrap;
}

/*
 * A phone: the three actions with their icons are wider than the screen, and the last one would
 * sit alone on a second row. The labels say what each does, so the icons go and the three share
 * the row.
 */
@media (max-width: 30rem) {
  .actions {
    flex-wrap: nowrap;
  }

  .actions .btn {
    flex: 1;
    white-space: nowrap;
  }

  .actions .btn svg {
    display: none;
  }
}

.chips-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1);
}

.ident {
  display: block;
  white-space: nowrap;
}

.block {
  display: block;
}

.tabs {
  overflow-x: auto;
  max-width: 100%;
}

.tabs .seg {
  white-space: nowrap;
}

.bank-row {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
}
</style>
