<script setup lang="ts">
import { computed } from 'vue'
import Money from '@/components/Money.vue'
import { t } from '@/i18n'
import { formatPercent } from '@/lib/format'

interface Share {
  municipality?: { name?: string; hipaRate?: number }
  tax?: number
}
interface Hipa {
  liableDays?: number
  base?: number
  shares?: Share[]
  tax?: number
  advancePaid?: number
  payable?: number
  refund?: number
  nextYearAdvance?: number | null
}

const props = defineProps<{ result: Record<string, unknown> }>()

/** The result map is untyped JSON from the engine; `hipa` is the shape FilingSnapshot.HipaSnapshot writes. */
function field<T>(value: unknown): T | null {
  return (value ?? null) as T | null
}

const hipa = computed(() => field<Hipa>(props.result.hipa))
const revenueTotal = computed(() => (typeof props.result.revenueTotal === 'number' ? props.result.revenueTotal : null))
const form = computed(() => (typeof props.result.form === 'string' ? props.result.form : null))
</script>

<template>
  <div class="stack">
    <p v-if="!hipa" class="notice notice-warning">{{ t('filings.hipa.noFigures') }}</p>
    <template v-else>
      <p v-if="form" class="small secondary">{{ t('filings.hipa.intro', { form }) }}</p>
      <dl class="kv">
        <dt>{{ t('filings.hipa.revenueTotal') }}</dt>
        <dd><Money :value="revenueTotal" /></dd>
        <dt>{{ t('filings.hipa.liableDays') }}</dt>
        <dd class="num">{{ hipa.liableDays ?? '–' }}</dd>
        <dt>{{ t('filings.hipa.base') }}</dt>
        <dd><Money :value="hipa.base" /></dd>
        <template v-for="(share, i) in hipa.shares ?? []" :key="i">
          <dt>{{ t('filings.hipa.share', { municipality: share.municipality?.name ?? '–', rate: formatPercent(share.municipality?.hipaRate ?? null) }) }}</dt>
          <dd><Money :value="share.tax" /></dd>
        </template>
        <dt>{{ t('filings.hipa.tax') }}</dt>
        <dd class="strong"><Money :value="hipa.tax" /></dd>
        <dt>{{ t('filings.hipa.advancePaid') }}</dt>
        <dd><Money :value="hipa.advancePaid" /></dd>
        <template v-if="(hipa.refund ?? 0) > 0">
          <dt>{{ t('filings.hipa.refund') }}</dt>
          <dd class="strong"><Money :value="hipa.refund" /></dd>
        </template>
        <template v-else>
          <dt>{{ t('filings.hipa.payable') }}</dt>
          <dd class="strong"><Money :value="hipa.payable" /></dd>
        </template>
        <template v-if="hipa.nextYearAdvance != null">
          <dt>{{ t('filings.hipa.nextYearAdvance') }}</dt>
          <dd><Money :value="hipa.nextYearAdvance" /></dd>
        </template>
      </dl>
    </template>
  </div>
</template>
