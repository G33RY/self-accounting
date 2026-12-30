<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { formatHuf, formatPeriod } from '@/lib/format'

/**
 * The VAT claim a return carries to the next one (row 86): with nothing to pay, this is what the
 * period left the owner, so it is said beside the payment rather than only as a row of the form.
 */
const props = defineProps<{
  result: Record<string, unknown>
  /** The return's last day; the claim goes to the return that starts the day after. */
  periodEnd: string
}>()

/** Row 86 is in thousand forints, as the '65 form is filed. */
const carriedHuf = computed(() => {
  const vat = props.result.vat as { carryForward?: unknown } | undefined
  const thousands = typeof vat?.carryForward === 'number' ? vat.carryForward : 0
  return thousands > 0 ? thousands * 1000 : 0
})

/** The calendar month the next return starts with, e.g. "December 2026". */
const nextMonth = computed(() => {
  const [year, month] = props.periodEnd.split('-').map(Number) as [number, number]
  const start = new Date(Date.UTC(year, month, 1))
  const end = new Date(Date.UTC(year, month + 1, 0))
  return formatPeriod(start.toISOString().slice(0, 10), end.toISOString().slice(0, 10))
})
</script>

<template>
  <p v-if="carriedHuf" class="notice notice-info">
    <span
      ><strong>{{ formatHuf(carriedHuf) }}</strong> {{ t('filings.detail.payment.carriedForward', { month: nextMonth }) }}</span
    >
  </p>
</template>
