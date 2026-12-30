<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import type { Money as MoneyValue } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import Money from '@/components/Money.vue'
import DateInput from '@/components/form/DateInput.vue'
import FormField from '@/components/form/FormField.vue'
import { t, tn } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatDecimal, formatMoney, formatPercent, todayIso, toNumber } from '@/lib/format'
import { vatTreatment } from '@/lib/labels'

/** A partner's figures over a period (design §8, §9.2): counted by issue date; a figure without data shows "—", never 0. */
const props = defineProps<{ partnerId: string }>()

type Preset = 'thisYear' | 'last12' | 'lastYear' | 'custom'
const PRESETS: Preset[] = ['thisYear', 'last12', 'lastYear', 'custom']

const today = todayIso()
const year = Number(today.slice(0, 4))

function rangeOf(preset: Exclude<Preset, 'custom'>): { from: string; to: string } {
  if (preset === 'thisYear') return { from: `${year}-01-01`, to: today }
  if (preset === 'lastYear') return { from: `${year - 1}-01-01`, to: `${year - 1}-12-31` }
  const d = new Date(`${today}T00:00:00`)
  d.setFullYear(d.getFullYear() - 1)
  d.setDate(d.getDate() + 1)
  return { from: todayIso(d), to: today }
}

const preset = ref<Preset>('thisYear')
const range = ref(rangeOf('thisYear'))
const customFrom = ref(range.value.from)
const customTo = ref(range.value.to)
const rangeError = ref<string | null>(null)
const ids = { from: useId(), to: useId(), group: useId() }

function choose(p: Preset) {
  preset.value = p
  if (p !== 'custom') range.value = rangeOf(p)
}

function applyCustom() {
  rangeError.value = customFrom.value && customTo.value && customFrom.value <= customTo.value ? null : t('partners.period.invalid')
  if (!rangeError.value) range.value = { from: customFrom.value, to: customTo.value }
}

/** Months for up to two years, then quarters, then years, so the chart stays readable. */
const granularity = computed(() => {
  const days = (Date.parse(range.value.to) - Date.parse(range.value.from)) / 86_400_000
  return days <= 731 ? 'MONTH' : days <= 1830 ? 'QUARTER' : 'YEAR'
})

const figures = useResource(() =>
  unwrap(
    api.GET('/api/v1/partners/{id}/analytics', {
      params: { path: { id: props.partnerId }, query: { from: range.value.from, to: range.value.to, granularity: granularity.value } },
    }),
  ),
)
watch([range, () => props.partnerId], () => void figures.reload())

const data = computed(() => figures.data.value)
const NONE = '—'
const percent = (v: string | null | undefined) => (v == null ? NONE : formatPercent(v))

/** "1 day", "2.5 days": the noun follows the number. */
const days = (value: string) => tn('partners.kpi.days', Number(value), { days: formatDecimal(value) })

const lateness = computed(() => {
  const p = data.value?.sales.payments
  if (!p || p.averageDaysLate == null) return null
  return {
    value: days(p.averageDaysLate),
    info: t('partners.kpi.daysLateInfo', {
      median: p.medianDaysLate == null ? NONE : days(p.medianDaysLate),
      share: percent(p.onTimeShare),
      without: p.withoutDueDate,
    }),
  }
})

const openAmount = computed(() => {
  const d = data.value
  if (!d) return null
  const open = d.sales.payments.open + d.purchases.payments.open
  const overdue = d.sales.payments.overdue + d.purchases.payments.overdue
  return { open, overdue, overdueAmount: d.sales.payments.overdueAmount ?? d.purchases.payments.overdueAmount, openAmount: d.sales.payments.openAmount ?? d.purchases.payments.openAmount }
})

const series = computed(() => data.value?.series ?? [])
const maxBar = computed(() => Math.max(1, ...series.value.flatMap((p) => [toNumber(p.salesNet) ?? 0, toNumber(p.purchasesNet) ?? 0])))
const barHeight = (m: MoneyValue) => `${Math.round(((toNumber(m) ?? 0) / maxBar.value) * 100)}%`
const hasSeries = computed(() => series.value.some((p) => p.invoiceCount > 0))

/** Short enough for twenty bars on a phone ("07", "Q3"); the year shows under January, Q1 and the first bar. */
function shortPeriod(period: string): { label: string; year?: string } {
  const part = /^(\d{4})-(\d{2}|Q\d)$/.exec(period)
  if (!part) return { label: period }
  const [, year = '', label = ''] = part
  const first = label === '01' || label === 'Q1' || period === series.value[0]?.period
  return first ? { label, year } : { label }
}
</script>

<template>
  <section class="stack" aria-labelledby="figures-title">
    <h2 id="figures-title" class="sr-only">{{ t('partners.chart.title') }}</h2>
    <div class="period stack-sm">
      <div :id="ids.group" class="small strong">{{ t('partners.period.label') }}</div>
      <div class="segmented pairs" role="group" :aria-labelledby="ids.group">
        <button v-for="p in PRESETS" :key="p" type="button" class="seg" :class="{ on: preset === p }" :aria-pressed="preset === p" @click="choose(p)">
          {{ t(`partners.period.${p}`) }}
        </button>
      </div>
      <form v-if="preset === 'custom'" class="custom" @submit.prevent="applyCustom">
        <FormField :id="ids.from" :label="t('partners.period.from')" size="short">
          <template #default="f"><DateInput :id="f.id" v-model="customFrom" :describedby="f.describedby" :invalid="!!rangeError" /></template>
        </FormField>
        <FormField :id="ids.to" :label="t('partners.period.to')" size="short">
          <template #default="f"><DateInput :id="f.id" v-model="customTo" :describedby="f.describedby" :invalid="!!rangeError" /></template>
        </FormField>
        <button type="submit" class="btn btn-sm">{{ t('partners.period.apply') }}</button>
        <p v-if="rangeError" class="field-error" role="alert">{{ rangeError }}</p>
      </form>
      <p class="xs muted">{{ t('partners.period.basis') }}</p>
    </div>

    <AsyncState :loading="figures.loading.value && !data" :error="figures.error.value" :has-data="!!data" :skeleton-rows="3" @retry="figures.reload">
      <div v-if="data" class="stack">
        <dl class="tiles" :aria-busy="figures.loading.value || undefined">
          <div class="tile">
            <dt>{{ t('partners.kpi.salesNet') }}</dt>
            <dd><Money v-if="data.sales.net" :value="data.sales.net" /><template v-else>{{ NONE }}</template></dd>
            <dd v-if="data.sales.shareOfAll != null" class="xs muted">{{ t('partners.kpi.shareOfAll', { share: percent(data.sales.shareOfAll) }) }}</dd>
          </div>
          <div class="tile">
            <dt>{{ t('partners.kpi.purchasesGross') }}</dt>
            <dd><Money v-if="data.purchases.gross" :value="data.purchases.gross" /><template v-else>{{ NONE }}</template></dd>
            <dd v-if="data.purchases.shareOfAll != null" class="xs muted">{{ t('partners.kpi.shareOfAll', { share: percent(data.purchases.shareOfAll) }) }}</dd>
          </div>
          <div class="tile">
            <dt>{{ t('partners.kpi.deductibleVat') }}</dt>
            <dd><Money v-if="data.purchases.deductibleVat" :value="data.purchases.deductibleVat" /><template v-else>{{ NONE }}</template></dd>
          </div>
          <div class="tile">
            <dt>{{ t('partners.kpi.reverseChargeShare') }}</dt>
            <dd>{{ percent(data.purchases.reverseChargeShare) }}</dd>
          </div>
          <div class="tile">
            <dt>{{ t('partners.kpi.open') }}</dt>
            <dd>
              <template v-if="openAmount && openAmount.open">{{ t('partners.kpi.openValue', { count: openAmount.open }) }}</template>
              <template v-else>{{ NONE }}</template>
            </dd>
            <dd v-if="openAmount?.openAmount" class="xs muted"><Money :value="openAmount.openAmount" /></dd>
          </div>
          <div class="tile">
            <dt>{{ t('partners.kpi.overdue') }}</dt>
            <dd>
              <template v-if="openAmount && openAmount.overdue">{{ t('partners.kpi.overdueValue', { count: openAmount.overdue }) }}</template>
              <template v-else>{{ NONE }}</template>
            </dd>
            <dd v-if="openAmount?.overdueAmount" class="xs muted"><Money :value="openAmount.overdueAmount" /></dd>
          </div>
          <div class="tile">
            <dt class="row">
              {{ t('partners.kpi.daysLate') }}
              <InfoTip v-if="lateness" :text="lateness.info" :label="t('common.moreInfo', { label: t('partners.kpi.daysLate') })" />
            </dt>
            <dd>{{ lateness?.value ?? NONE }}</dd>
          </div>
        </dl>

        <p v-if="data.excluded.unconverted" class="notice notice-warning small" role="status">{{ tn('partners.kpi.unconverted', data.excluded.unconverted) }}</p>
        <p v-if="data.quality.unverified" class="small muted">{{ t('partners.kpi.unverified', { count: tn('partners.kpi.quality', data.quality.unverified) }) }}</p>

        <section class="panel panel-pad stack-sm" aria-labelledby="chart-title">
          <h3 id="chart-title" class="small strong">{{ t('partners.chart.title') }}</h3>
          <p v-if="!hasSeries" class="small muted">{{ t('partners.chart.empty') }}</p>
          <template v-else>
            <ul class="legend xs" aria-hidden="true">
              <li><span class="swatch sales" />{{ t('partners.chart.sales') }}</li>
              <li><span class="swatch purchases" />{{ t('partners.chart.purchases') }}</li>
            </ul>
            <div class="chart" aria-hidden="true">
              <div v-for="p in series" :key="p.period" class="bar-group" :title="`${p.period}: ${formatMoney(p.salesNet)} / ${formatMoney(p.purchasesNet)}`">
                <div class="bars">
                  <span class="bar sales" :style="{ height: barHeight(p.salesNet) }" />
                  <span class="bar purchases" :style="{ height: barHeight(p.purchasesNet) }" />
                </div>
                <span class="bar-label xs muted">{{ shortPeriod(p.period).label }}<span v-if="shortPeriod(p.period).year" class="bar-year">{{ shortPeriod(p.period).year }}</span></span>
              </div>
            </div>
            <div class="sr-only">
              <table>
                <caption>{{ t('partners.chart.title') }}</caption>
                <thead>
                  <tr>
                    <th scope="col">{{ t('partners.chart.period') }}</th>
                    <th scope="col">{{ t('partners.chart.sales') }}</th>
                    <th scope="col">{{ t('partners.chart.purchases') }}</th>
                    <th scope="col">{{ t('partners.chart.invoices') }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="p in series" :key="p.period">
                    <th scope="row">{{ p.period }}</th>
                    <td>{{ formatMoney(p.salesNet) }}</td>
                    <td>{{ formatMoney(p.purchasesNet) }}</td>
                    <td>{{ p.invoiceCount }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>
        </section>

        <div class="breakdowns">
          <section v-for="dir in (['sales', 'purchases'] as const)" :key="dir" class="panel panel-pad stack-sm">
            <h3 class="small strong">{{ t(`partners.breakdown.${dir}`) }}</h3>
            <p v-if="!data[dir].invoiceCount" class="small muted">{{ t(dir === 'sales' ? 'partners.breakdown.emptySales' : 'partners.breakdown.emptyPurchases') }}</p>
            <template v-else>
              <div class="table-wrap">
                <table class="table small">
                  <caption class="sr-only">{{ t('partners.breakdown.byCurrency') }}</caption>
                  <thead>
                    <tr>
                      <th scope="col">{{ t('partners.breakdown.currency') }}</th>
                      <th scope="col" class="n">{{ t('partners.breakdown.invoices') }}</th>
                      <th scope="col" class="n">{{ t('partners.breakdown.gross') }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="c in data[dir].byCurrency" :key="c.currency">
                      <th scope="row">{{ c.currency }}</th>
                      <td class="n">{{ c.invoiceCount }}</td>
                      <td class="n"><Money :value="c.gross" /></td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <div class="table-wrap">
                <table class="table small">
                  <caption class="sr-only">{{ t('partners.breakdown.byTreatment') }}</caption>
                  <thead>
                    <tr>
                      <th scope="col">{{ t('partners.breakdown.treatment') }}</th>
                      <th scope="col" class="n">{{ t('partners.breakdown.net') }}</th>
                      <th scope="col" class="n">{{ t('partners.breakdown.vat') }}</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="(row, i) in data[dir].byTreatment" :key="row.vatTreatment ?? `none-${i}`">
                      <th scope="row">{{ row.vatTreatment ? vatTreatment[row.vatTreatment].label : t('partners.breakdown.notClassified') }}</th>
                      <td class="n"><Money :value="row.net" /></td>
                      <td class="n"><Money :value="row.vat" /></td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </template>
          </section>
          <section class="panel panel-pad stack-sm">
            <h3 class="small strong">{{ t('common.nav.bank') }}</h3>
            <dl class="kv small">
              <dt>{{ t('partners.breakdown.bankIn') }}</dt>
              <dd>
                <template v-if="data.bank.moneyIn.length"><span v-for="(m, i) in data.bank.moneyIn" :key="i" class="block"><Money :value="m" /></span></template>
                <template v-else>{{ NONE }}</template>
              </dd>
              <dt>{{ t('partners.breakdown.bankOut') }}</dt>
              <dd>
                <template v-if="data.bank.moneyOut.length"><span v-for="(m, i) in data.bank.moneyOut" :key="i" class="block"><Money :value="m" /></span></template>
                <template v-else>{{ NONE }}</template>
              </dd>
            </dl>
            <p v-if="data.bank.rowsWithoutInvoice" class="xs muted">{{ tn('partners.breakdown.rowsWithoutInvoice', data.bank.rowsWithoutInvoice) }}</p>
          </section>
        </div>
      </div>
    </AsyncState>
  </section>
</template>

<style scoped>
.period .segmented {
  flex-wrap: wrap;
}

.period .seg {
  white-space: nowrap;
}

.custom {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: var(--s-3);
}

.tiles {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(9.5rem, 100%), 1fr));
  gap: var(--s-3);
  margin: 0;
}

.tile {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding: var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface);
}

.tile dt {
  color: var(--ink-2);
  font-size: var(--t-sm);
}

.tile dd {
  margin: 0;
  font-size: var(--t-lg);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

@media (max-width: 30rem) {
  .tile dd {
    font-size: var(--t-base);
  }
}

.tile dd.xs {
  font-size: var(--t-xs);
  font-weight: 400;
}

.legend {
  display: flex;
  gap: var(--s-4);
  margin: 0;
  padding: 0;
  list-style: none;
}

.legend li {
  display: flex;
  align-items: center;
  gap: var(--s-1);
}

.swatch {
  display: inline-block;
  width: 0.75rem;
  height: 0.75rem;
  border-radius: 2px;
}

.sales {
  background: var(--accent);
}

.purchases {
  background: var(--ink-3);
}

.chart {
  display: flex;
  align-items: flex-end;
  gap: 2px;
  height: 10rem;
  overflow-x: auto;
  padding-bottom: var(--s-1);
}

.bar-group {
  display: flex;
  flex: 1 1 0;
  min-width: 0;
  flex-direction: column;
  align-items: center;
  height: 100%;
  gap: var(--s-1);
}

.bars {
  display: flex;
  flex: 1;
  align-items: flex-end;
  gap: 2px;
  width: 100%;
  justify-content: center;
}

.bar {
  width: 40%;
  min-height: 1px;
  border-radius: 2px 2px 0 0;
}

.bar-label {
  display: flex;
  flex-direction: column;
  align-items: center;
  height: 2.2em;
  white-space: nowrap;
}

.bar-year {
  font-size: 0.85em;
}

.breakdowns {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(22rem, 100%), 1fr));
  gap: var(--s-3);
}

.block {
  display: block;
}
</style>
