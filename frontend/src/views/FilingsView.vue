<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ChevronRight, FileText, Landmark, RefreshCw } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import { startJob } from '@/lib/jobs'
import type { Filing, FilingKind, ShadowStatus } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t, tn } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { formatPeriod, formatShortDate, todayIso } from '@/lib/format'
import { filingKindShort, filingState, filingTitle, isExternal, shadowStatus, showsPayable } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { businessRanIn, currentProfile } from '@/lib/profile'
import { toast } from '@/lib/toast'

const route = useRoute()
const router = useRouter()

type KindFilter = 'all' | FilingKind
const kind = ref<KindFilter>(route.query.kind === 'vat' ? 'VAT_RETURN' : route.query.kind === '2658' ? 'CONTRIBUTIONS_2658' : 'all')
const includeSuperseded = ref(route.query.superseded === '1')

const filings = useResource(() =>
  unwrap(
    api.GET('/api/v1/filings', {
      params: { query: { kind: kind.value === 'all' ? undefined : kind.value, includeSuperseded: includeSuperseded.value } },
    }),
  ),
)

/**
 * The accountant's returns in the shadow phase, compared with the app's: their row shows how they
 * compare. Without it (an older server, a failure) the rows keep "Filed by the accountant".
 */
const shadow = useResource(() => unwrap(api.GET('/api/v1/filings/shadow')))
const compared = computed(() => new Map<string, ShadowStatus>((shadow.data.value?.comparisons ?? []).map((c) => [c.filingId, c.status])))
function chipOf(f: Filing) {
  const status = compared.value.get(f.id)
  return status ? shadowStatus[status] : filingState[f.state]
}

watch([kind, includeSuperseded], () => {
  void router.replace({
    query: {
      ...(kind.value !== 'all' ? { kind: kind.value === 'VAT_RETURN' ? 'vat' : '2658' } : {}),
      ...(includeSuperseded.value ? { superseded: '1' } : {}),
    },
  })
  void filings.reload()
})

const byYear = computed(() => {
  const groups = new Map<number, Filing[]>()
  // The accountant's filings from before the app took over come after the app's own.
  const sorted = [...(filings.data.value ?? [])].sort(
    (a, b) =>
      Number(isExternal(a.state)) - Number(isExternal(b.state)) ||
      b.periodStart.localeCompare(a.periodStart) ||
      a.kind.localeCompare(b.kind) ||
      b.version - a.version,
  )
  for (const f of sorted) {
    const year = Number(f.periodEnd.slice(0, 4))
    groups.set(year, [...(groups.get(year) ?? []), f])
  }
  return [...groups.entries()]
})

/** What a row says under its title: the deadline, then whichever of the version and the notes apply. */
function rowDetails(f: Filing): string[] {
  return [
    f.deadline ? t('filings.deadline', { date: formatShortDate(f.deadline) }) : null,
    f.version > 1 ? t('filings.version', { version: f.version }) : null,
    f.required ? null : t('filings.list.notRequired'),
    f.provisionalInputs.length ? t('filings.list.provisional') : null,
    compared.value.has(f.id) ? t('filings.list.byAccountant') : null,
  ].filter((part) => part !== null)
}

/** Every version's id, superseded ones included, so a refresh can say how many versions it added. */
async function allVersionIds(): Promise<Set<string>> {
  const all = await unwrap(api.GET('/api/v1/filings', { params: { query: { includeSuperseded: true } } }))
  return new Set(all.map((f) => f.id))
}

const refresh = useAction(async () => {
  const before = await allVersionIds()
  await startJob(api.POST('/api/v1/filings/refresh'))
  const created = [...(await allVersionIds())].filter((id) => !before.has(id)).length
  await Promise.all([filings.reload(), shadow.reload()])
  toast(created ? tn('filings.list.recalculated', created) : t('filings.list.noChange'))
})

const profile = useResource(currentProfile)

/**
 * The SZJA return is filed in the spring for the year before; the guide is offered only when the
 * business ran in that year, so never for the year before it started.
 */
const annualYear = computed(() => {
  const p = profile.data.value?.profile
  const year = Number(todayIso().slice(0, 4)) - 1
  return p && businessRanIn(p, year) ? year : null
})

const kinds = computed<{ value: KindFilter; label: string }[]>(() => [
  { value: 'all', label: t('filings.list.all') },
  { value: 'VAT_RETURN', label: filingKindShort.VAT_RETURN },
  { value: 'CONTRIBUTIONS_2658', label: filingKindShort.CONTRIBUTIONS_2658 },
])
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.filings')">
      <template #actions>
        <button type="button" class="btn" :disabled="refresh.pending.value" @click="refresh.run()">
          <RefreshCw :size="16" aria-hidden="true" :class="{ spin: refresh.pending.value }" />
          {{ refresh.pending.value ? t('filings.list.recalculating') : t('filings.list.recalculate') }}
        </button>
      </template>
    </PageHeader>

    <p v-if="refresh.error.value" class="notice notice-danger bottom-gap" role="alert">{{ refresh.error.value }}</p>

    <RouterLink v-if="annualYear" :to="paths.annualIncomeTaxGuide(annualYear)" class="panel row-link annual" data-annual-guide>
      <Landmark :size="20" aria-hidden="true" class="annual-icon" />
      <div class="row-main">
        <div class="row-title">{{ t('filings.list.annualTitle') }}</div>
        <div class="row-meta">{{ t('filings.list.annualBody', { year: annualYear }) }}</div>
      </div>
      <ChevronRight :size="18" aria-hidden="true" class="annual-icon" />
    </RouterLink>

    <div class="filters">
      <fieldset class="segmented">
        <legend class="sr-only">{{ t('filings.list.kindLegend') }}</legend>
        <label v-for="k in kinds" :key="k.value" class="seg" :class="{ on: kind === k.value }">
          <input v-model="kind" type="radio" name="kind" :value="k.value" class="sr-only" />
          {{ k.label }}
        </label>
      </fieldset>
      <label class="checkbox small">
        <input v-model="includeSuperseded" type="checkbox" />
        {{ t('filings.list.includeSuperseded') }}
      </label>
    </div>

    <AsyncState
      :loading="filings.loading.value"
      :error="filings.error.value"
      :has-data="!!filings.data.value"
      :empty="byYear.length === 0"
      :skeleton-rows="5"
      @retry="filings.reload"
    >
      <template #empty>
        <div class="panel">
          <EmptyState :title="t('filings.list.emptyTitle')" :icon="FileText">
            {{ t('filings.list.emptyBody') }}
            <template #action><RouterLink :to="paths.settings" class="btn btn-sm">{{ t('filings.list.emptyAction') }}</RouterLink></template>
          </EmptyState>
        </div>
      </template>

      <div class="stack-lg">
        <section v-for="[year, items] in byYear" :key="year" :aria-labelledby="`y-${year}`">
          <h2 :id="`y-${year}`" class="year">{{ year }}</h2>
          <ul class="panel rows">
            <li v-for="f in items" :key="f.id">
              <RouterLink :to="paths.filing(f.id)" class="row-link" :class="{ external: isExternal(f.state) }">
                <div class="row-main">
                  <div class="row-title">
                    {{ formatPeriod(f.periodStart, f.periodEnd) }}
                    <span class="muted small">
                      <template v-for="(word, i) in filingTitle(f).split(' ')" :key="i">{{ i ? ' ' : '' }}<span class="word">{{ i ? '' : '·\u00A0' }}{{ word }}</span></template>
                    </span>
                  </div>
                  <div class="row-meta">{{ rowDetails(f).join(' · ') }}</div>
                </div>
                <div class="row-end end-stack">
                  <StatusChip v-bind="chipOf(f)" />
                  <Money v-if="f.payableHuf !== null && f.payableHuf !== undefined && showsPayable(f.state)" :value="f.payableHuf" class="small" />
                </div>
              </RouterLink>
            </li>
          </ul>
        </section>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  flex-wrap: wrap;
  margin-bottom: var(--s-4);
}

.year {
  font-size: var(--t-sm);
  color: var(--ink-3);
  margin-bottom: var(--s-2);
  font-variant-numeric: tabular-nums;
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}

.bottom-gap {
  margin-bottom: var(--s-4);
}

.annual {
  margin-bottom: var(--s-4);
}

.annual-icon {
  flex-shrink: 0;
  color: var(--ink-3);
}

/* A return's name wraps between its words only, never inside one ("ÁFA-bevallás" stays whole), and the "·" before it stays with its first word. */
.word {
  white-space: nowrap;
}

.external {
  color: var(--ink-3);
}

.external .row-title {
  font-weight: 400;
}

</style>
