<script setup lang="ts">
import { computed } from 'vue'
import { Link2 } from '@lucide/vue'
import type { ChainInvoice, InvoiceChain } from '@/api/types'
import { t } from '@/i18n'
import { formatDate, formatMoney, formatPeriod } from '@/lib/format'
import { paths } from '@/lib/paths'

/**
 * Where an invoice stands in a NAV storno or modification chain: the original names the storno that
 * cancels it, a storno or modification links back to its original and says where its VAT counts.
 */
const props = defineProps<{ chain: InvoiceChain; currency: string | null; modificationIndex: number | null; invoiceId: string }>()

const number = (ref: ChainInvoice | null | undefined, fallback: string) => ref?.number ?? fallback

const heading = computed(() => {
  const c = props.chain
  if (c.role === 'ORIGINAL' && c.cancelledBy) {
    // Cancelled only once the storno is confirmed; until then it waits for the owner's review.
    const key = c.cancelledBy.status === 'CONFIRMED' ? 'invoice.chain.cancelledBy' : 'invoice.chain.stornoWaiting'
    return t(key, { number: number(c.cancelledBy, '–'), date: formatDate(c.cancelledBy.issueDate) })
  }
  if (c.role === 'STORNO') return t('invoice.chain.stornoOf', { number: c.baseNumber })
  return null
})

/** What the original's VAT return does now; an inexact storno corrects it by the storno's own figures, after the owner's review. */
const stillCounts = computed(() => {
  const c = props.chain
  if (c.reversesExactly !== false) return 'invoice.chain.stillCounts'
  return c.cancelledBy?.status === 'CONFIRMED' ? 'invoice.chain.stillCountsNotExactConfirmed' : 'invoice.chain.stillCountsNotExact'
})

const differences = computed(() =>
  props.chain.differences.map((d) =>
    t('invoice.chain.difference', {
      rate: d.rate,
      field: t(`invoice.chain.field.${d.field}`),
      actual: formatMoney(d.actual, d.field.endsWith('_HUF') ? 'HUF' : props.currency),
      expected: formatMoney(d.expected, d.field.endsWith('_HUF') ? 'HUF' : props.currency),
    }),
  ),
)

const correction = computed(() => {
  const c = props.chain.correction
  if (!c) return null
  // A storno still waiting for the owner's review says where it will count, not where it counts.
  const confirmed = ownEntry.value?.status === 'CONFIRMED'
  return t(`invoice.chain.${confirmed ? 'countsIn' : 'willCountIn'}.${c.placement}`, { period: formatPeriod(c.periodStart, c.periodEnd), row: c.row ?? '' })
})

/** This page's invoice as its chain lists it, with its review status. */
const ownEntry = computed(() => props.chain.members.find((m) => m.invoiceId === props.invoiceId))

/** A modification's own review state, as its chain lists it: it waits for the owner until confirmed. */
const modificationStatus = computed(() => {
  const own = ownEntry.value
  if (!own) return null
  return t(`invoice.chain.modificationStatus.${own.status}`)
})

function memberLabel(m: ChainInvoice): string {
  return m.operation === 'STORNO' ? t('invoice.chain.memberStorno', { number: m.number ?? '–' }) : t('invoice.chain.memberModification', { index: m.modificationIndex ?? '–', number: m.number ?? '–' })
}
</script>

<template>
  <section class="notice notice-info chain" aria-labelledby="chain-title" data-testid="invoice-chain">
    <Link2 :size="18" aria-hidden="true" />
    <div class="stack-sm">
      <h2 id="chain-title" class="chain-title">{{ t('invoice.chain.title') }}</h2>

      <template v-if="chain.role === 'ORIGINAL'">
        <template v-if="chain.cancelledBy">
          <p>
            <RouterLink :to="paths.invoice(chain.cancelledBy.invoiceId)">{{ heading }}</RouterLink>
          </p>
          <p v-if="chain.reversesExactly === false" class="strong">{{ t('invoice.chain.stornoNotExact') }}</p>
          <p class="small">{{ t(stillCounts) }}</p>
        </template>
        <div v-if="chain.members.length">
          <p class="strong">{{ t('invoice.chain.members') }}</p>
          <ul class="plain-list">
            <li v-for="m in chain.members" :key="m.invoiceId">
              <RouterLink :to="paths.invoice(m.invoiceId)">{{ memberLabel(m) }}</RouterLink>
              <span v-if="m.issueDate" class="small"> · {{ formatDate(m.issueDate) }}</span>
            </li>
          </ul>
        </div>
      </template>

      <template v-else>
        <p v-if="!chain.base" class="strong">{{ t('invoice.chain.baseMissing', { number: chain.baseNumber }) }}</p>
        <p v-else-if="chain.role === 'STORNO'">
          <RouterLink :to="paths.invoice(chain.base.invoiceId)">{{ heading }}</RouterLink>
        </p>
        <template v-else>
          <p>
            <RouterLink :to="paths.invoice(chain.base.invoiceId)">{{ t('invoice.chain.modificationOf', { index: props.modificationIndex ?? '–', number: chain.baseNumber }) }}</RouterLink>
          </p>
          <p>{{ t('invoice.chain.modificationChanges') }}</p>
          <p v-if="modificationStatus">{{ modificationStatus }}</p>
        </template>
        <p v-if="chain.reversesExactly === true">{{ t('invoice.chain.reversesExactly') }}</p>
        <div v-if="chain.reversesExactly === false">
          <p class="strong">{{ t('invoice.chain.notExact') }}</p>
          <ul class="plain-list">
            <li v-for="(d, n) in differences" :key="n">{{ d }}</li>
          </ul>
        </div>
        <p v-if="correction">
          {{ correction }}
          <span v-if="chain.correction?.provisional" class="small"> {{ t('invoice.chain.provisional', { year: chain.correction.periodStart.slice(0, 4) }) }}</span>
        </p>
        <div v-if="chain.members.length > 1">
          <p class="strong">{{ t('invoice.chain.members') }}</p>
          <ul class="plain-list">
            <li v-for="m in chain.members" :key="m.invoiceId">
              <RouterLink :to="paths.invoice(m.invoiceId)">{{ memberLabel(m) }}</RouterLink>
            </li>
          </ul>
        </div>
      </template>
    </div>
  </section>
</template>

<style scoped>
.chain {
  display: flex;
  gap: var(--s-2);
  align-items: flex-start;
}

.chain-title {
  font-size: var(--t-md);
  margin: 0;
}
</style>
