<script setup lang="ts">
import { computed } from 'vue'
import Money from '@/components/Money.vue'
import { t } from '@/i18n'
import { formatMonthName } from '@/lib/format'

interface Month {
  month: string
  actualBase: number
  minimumBase: number
  base: number
  socialSecurity: number
  socialContributionTax: number
}
interface Quarter {
  revenueCumulative?: number
  incomeCumulative?: number
  taxableCumulative?: number
  quarterTaxable?: number
  personalIncomeTaxAdvance?: number
  socialSecurity?: number
  socialContributionTax?: number
  months?: Month[]
}
interface Year {
  revenueCap?: number
  revenueTotal?: number
  revenueLeftTaxFree?: number
}

const props = defineProps<{ result: Record<string, unknown> }>()

/** The result map is untyped JSON from the engine; these are the shapes AtalanyEngine writes. */
function field<T>(value: unknown): T | null {
  return (value ?? null) as T | null
}

const quarter = computed(() => field<Quarter>(props.result.quarter))
const year = computed(() => field<Year>(props.result.year))
const form = computed(() => (typeof props.result.form === 'string' ? props.result.form : '2658'))

function sum(key: keyof Month): number {
  return (quarter.value?.months ?? []).reduce((acc, m) => acc + (Number(m[key]) || 0), 0)
}
</script>

<template>
  <div class="stack contributions">
    <p v-if="!quarter" class="notice notice-warning">{{ t('filings.contributions.noQuarter') }}</p>
    <template v-else>
      <p class="small secondary">{{ t('filings.contributions.intro', { form }) }}</p>
      <div class="table-wrap">
        <table class="table stacks">
          <caption class="sr-only">{{ t('filings.contributions.caption') }}</caption>
          <thead>
            <tr>
              <th scope="col">{{ t('filings.contributions.month') }}</th>
              <th scope="col" class="n">{{ t('filings.contributions.actualBase') }}</th>
              <th scope="col" class="n">{{ t('filings.contributions.minimumBase') }}</th>
              <th scope="col" class="n">{{ t('filings.contributions.base') }}</th>
              <th scope="col" class="n">{{ t('filings.contributions.socialSecurity') }}</th>
              <th scope="col" class="n">{{ t('filings.contributions.socialContributionTax') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="m in quarter.months" :key="m.month">
              <th scope="row">{{ formatMonthName(m.month) }}</th>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.actualBase') }}</span><Money :value="m.actualBase" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.minimumBase') }}</span><Money :value="m.minimumBase" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.base') }}</span><Money :value="m.base" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.socialSecurity') }}</span><Money :value="m.socialSecurity" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.socialContributionTax') }}</span><Money :value="m.socialContributionTax" /></td>
            </tr>
          </tbody>
          <tfoot>
            <tr>
              <th scope="row">{{ t('filings.contributions.quarter') }}</th>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.actualBase') }}</span><Money :value="sum('actualBase')" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.minimumBase') }}</span><Money :value="sum('minimumBase')" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.base') }}</span><Money :value="sum('base')" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.socialSecurity') }}</span><Money :value="quarter.socialSecurity ?? sum('socialSecurity')" /></td>
              <td class="n"><span class="cell-label">{{ t('filings.contributions.socialContributionTax') }}</span><Money :value="quarter.socialContributionTax ?? sum('socialContributionTax')" /></td>
            </tr>
          </tfoot>
        </table>
      </div>

      <dl class="kv">
        <dt>{{ t('filings.contributions.incomeTaxAdvance') }}</dt>
        <dd class="strong"><Money :value="quarter.personalIncomeTaxAdvance" /></dd>
        <dt>{{ t('filings.contributions.quarterTaxable') }}</dt>
        <dd><Money :value="quarter.quarterTaxable" /></dd>
        <dt>{{ t('filings.contributions.revenueCumulative') }}</dt>
        <dd><Money :value="quarter.revenueCumulative" /></dd>
        <dt>{{ t('filings.contributions.incomeCumulative') }}</dt>
        <dd><Money :value="quarter.incomeCumulative" /></dd>
        <dt>{{ t('filings.contributions.taxableCumulative') }}</dt>
        <dd><Money :value="quarter.taxableCumulative" /></dd>
        <template v-if="year">
          <dt>{{ t('filings.contributions.revenueCap') }}</dt>
          <dd><Money :value="year.revenueCap" /></dd>
          <dt>{{ t('filings.contributions.revenueLeftTaxFree') }}</dt>
          <dd><Money :value="year.revenueLeftTaxFree" /></dd>
        </template>
      </dl>
    </template>
  </div>
</template>

<style scoped>
/* The table's phone layout follows the panel's own width, not the screen's. */
.contributions {
  container-type: inline-size;
}

/* Each figure's own column name, shown only once the column headers are off screen. */
.cell-label {
  display: none;
}

/*
 * Narrow: six columns do not fit a phone, so each month stacks into its own block: the month on top,
 * every figure under it with its column's name, two to a row. Nothing scrolls sideways.
 */
@container (max-width: 32rem) {
  .stacks,
  .stacks tbody,
  .stacks tfoot {
    display: block;
  }

  .stacks thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }

  .stacks tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    gap: var(--s-2) var(--s-3);
    padding: var(--s-3) 0;
    border-bottom: 1px solid var(--line);
  }

  .stacks tfoot tr {
    border-top: 1px solid var(--line-strong);
    border-bottom: 0;
  }

  .stacks tr > * {
    padding: 0;
    border: 0;
    text-align: left;
  }

  .stacks tr > th {
    grid-column: 1 / -1;
  }

  .cell-label {
    display: block;
    font-size: var(--t-xs);
    font-weight: 600;
    color: var(--ink-3);
    overflow-wrap: break-word;
  }
}
</style>
