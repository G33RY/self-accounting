<script setup lang="ts">
import { computed } from 'vue'
import Money from '@/components/Money.vue'
import { t } from '@/i18n'
import { formatNumberHuf } from '@/lib/format'
import { vatRowLabel } from '@/lib/labels'

interface Row {
  code: string
  base: number
  tax: number
}
interface A60Line {
  sheet: string
  euVatNumber: string
  netHuf: number
}
interface VatResult {
  rows?: Record<string, Row>
  a60?: A60Line[]
  returnRequired?: boolean
  a60Required?: boolean
  exemptStatusBox?: boolean
  carryForward?: number
  payable?: number
}

const props = defineProps<{ result: Record<string, unknown> }>()

const vat = computed(() => (props.result.vat ?? {}) as VatResult)
const form = computed(() => (typeof props.result.form === 'string' ? props.result.form : null))
const a60Form = computed(() => (typeof props.result.a60Form === 'string' ? props.result.a60Form : null))
const rows = computed(() => Object.values(vat.value.rows ?? {}).sort((a, b) => a.code.localeCompare(b.code)))
const TOTALS = new Set(['36', '76', '83', '84', '86'])
function sheetLabel(sheet: string): string {
  if (sheet === 'GOODS_ACQUIRED') return t('filings.vat.sheets.GOODS_ACQUIRED')
  if (sheet === 'SERVICES_SUPPLIED') return t('filings.vat.sheets.SERVICES_SUPPLIED')
  if (sheet === 'SERVICES_RECEIVED') return t('filings.vat.sheets.SERVICES_RECEIVED')
  return sheet
}
</script>

<template>
  <div class="stack vat">
    <p v-if="vat.exemptStatusBox" class="small secondary">{{ t('filings.vat.exemptBox') }}</p>
    <div class="table-wrap">
      <table class="table stacks lines">
        <caption class="small secondary">{{ form ? t('filings.vat.introWithForm', { form }) : t('filings.vat.intro') }}</caption>
        <thead>
          <tr>
            <th scope="col">{{ t('filings.vat.line') }}</th>
            <th scope="col">{{ t('filings.vat.description') }}</th>
            <th scope="col" class="n">{{ t('filings.vat.base') }}</th>
            <th scope="col" class="n">{{ t('filings.vat.tax') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in rows" :key="r.code" :class="{ total: TOTALS.has(r.code) }">
            <th scope="row" class="num code">{{ r.code }}</th>
            <td class="wide">{{ vatRowLabel[r.code] ?? '–' }}</td>
            <td class="n">
              <template v-if="!TOTALS.has(r.code) || r.base">
                <span class="cell-label">{{ t('filings.vat.base') }}</span>
                <span class="num">{{ formatNumberHuf(r.base) }}</span>
              </template>
            </td>
            <td class="n">
              <span class="cell-label">{{ t('filings.vat.tax') }}</span>
              <span class="num">{{ formatNumberHuf(r.tax) }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <section v-if="vat.a60Required || (vat.a60 ?? []).length" aria-labelledby="a60-title" class="stack-sm">
      <h3 id="a60-title">{{ t('filings.vat.a60Title', { form: a60Form ?? 'A60' }) }}</h3>
      <div class="table-wrap">
        <table class="table stacks a60">
          <caption class="small secondary">{{ t('filings.vat.a60Unit') }}</caption>
          <thead>
            <tr>
              <th scope="col">{{ t('filings.vat.sheet') }}</th>
              <th scope="col">{{ t('filings.vat.euVatNumber') }}</th>
              <th scope="col" class="n">{{ t('filings.vat.net') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="l in vat.a60" :key="`${l.sheet}-${l.euVatNumber}`">
              <td class="wide">{{ sheetLabel(l.sheet) }}</td>
              <td>
                <span class="cell-label">{{ t('filings.vat.euVatNumber') }}</span>
                <span class="mono">{{ l.euVatNumber }}</span>
              </td>
              <td class="n">
                <span class="cell-label">{{ t('filings.vat.net') }}</span>
                <Money :value="l.netHuf" />
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
/* The tables' phone layout follows the panel's own width, not the screen's. */
.vat {
  container-type: inline-size;
}

.code {
  font-weight: 600;
  width: 3.5rem;
  color: var(--ink-2);
}

/* The caption names the figures' unit once, for every line under it. */
caption {
  caption-side: top;
  padding-bottom: var(--s-2);
  text-align: left;
}

/* Each figure's own column name, shown only once the column headers are off screen. */
.cell-label {
  display: none;
}

/*
 * Narrow: four columns do not fit a phone, so each line stacks into its own block: the line and its
 * description on top, every figure under it with its column's name. Nothing scrolls sideways.
 */
@container (max-width: 32rem) {
  .stacks,
  .stacks tbody {
    display: block;
  }

  .stacks caption {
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
    gap: var(--s-1) var(--s-3);
    padding: var(--s-3) 0;
    border-bottom: 1px solid var(--line);
  }

  .stacks tbody tr:last-child {
    border-bottom: 0;
  }

  .stacks tr > * {
    padding: 0;
    border: 0;
  }

  /* Over the line above's own border, so a total starts under one stronger rule, not two. */
  .stacks tr.total {
    margin-top: -1px;
    border-top: 1px solid var(--line-strong);
  }

  .stacks tr.total td {
    border-top: 0;
  }

  .lines tr {
    grid-template-columns: 2.5rem minmax(0, 1fr) minmax(0, 1fr);
  }

  .lines .code {
    width: auto;
  }

  .lines .wide {
    grid-column: 2 / -1;
  }

  .lines td.n:nth-child(3) {
    grid-column: 2;
  }

  .a60 tr {
    grid-template-columns: minmax(0, 1fr) auto;
  }

  .a60 .wide {
    grid-column: 1 / -1;
  }

  .cell-label {
    display: block;
    font-size: var(--t-xs);
    font-weight: 600;
    letter-spacing: 0.04em;
    text-transform: uppercase;
    color: var(--ink-3);
  }
}
</style>
