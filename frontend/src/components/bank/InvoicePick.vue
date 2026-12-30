<script setup lang="ts">
import { computed, ref } from 'vue'
import { ExternalLink } from '@lucide/vue'
import type { BankTransaction, Invoice } from '@/api/types'
import FormCombobox, { type ComboOption } from '@/components/form/FormCombobox.vue'
import { t } from '@/i18n'
import { formatDate, formatMoney, moneyParts, toNumber } from '@/lib/format'
import { invoiceParty, rankInvoices } from '@/lib/invoiceFit'
import { invoiceStatus } from '@/lib/labels'
import { paths } from '@/lib/paths'

/**
 * The invoice a bank row pays: a search on FormCombobox over the invoices of [direction] that are
 * not paid in full (all of them on request), the likeliest first and the best fit marked Suggested
 * (rankInvoices). The model is the invoice's id, `''` for none; the linked one is summed up below.
 */
const props = defineProps<{
  id: string
  modelValue: string
  tx: BankTransaction
  invoices: Invoice[]
  direction: Invoice['direction']
  describedby?: string
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const showPaid = ref(false)

/** Invoices of the direction, not cancelled, and unpaid unless asked; the linked one always stays choosable. */
const candidates = computed(() =>
  props.invoices.filter(
    (i) =>
      i.direction === props.direction &&
      (i.id === props.modelValue || (i.status !== 'CANCELLED' && (showPaid.value || i.payment?.status !== 'PAID'))),
  ),
)
const ranking = computed(() => rankInvoices(props.tx, candidates.value))

const partyOf = (i: Invoice) => invoiceParty(i) ?? t('bank.invoicePick.unknownParty')
const numberOf = (i: Invoice) => i.invoiceNumber ?? '–'

function paymentText(i: Invoice): string | null {
  const payment = i.payment
  if (!payment) return null
  if (payment.status === 'PAID') return t('bank.invoicePick.paid')
  return payment.unpaid ? t('bank.invoicePick.unpaid', { amount: formatMoney(payment.unpaid, null, 'exact') }) : null
}

/**
 * How a paid invoice was paid last (by bank or in cash, and the day), so the owner sees which payment
 * it already has. An invoice nothing pays that prints a paid date says so, as no payment was found; a
 * part-paid one says only what is left.
 */
function howPaidText(i: Invoice): string | null {
  const payment = i.payment
  if (!payment || payment.status === 'PART_PAID') return null
  if (payment.status === 'UNPAID') return i.paidDate ? t('bank.invoicePick.markedPaid', { date: formatDate(i.paidDate) }) : null
  const last = payment.lastPayment
  if (!last) return null
  return t(last.via === 'CASH' ? 'bank.invoicePick.paidInCash' : 'bank.invoicePick.paidBy', { date: formatDate(last.date) })
}

/** An amount as a search finds it: plain digits and as the app writes it ("254000", "254 000"). */
function searchable(value: Parameters<typeof toNumber>[0], currency?: string | null): string {
  const n = toNumber(value)
  if (n === null) return ''
  return `${Math.abs(n)} ${moneyParts(value, currency)?.num ?? ''}`.replace(/[\u00A0\u202F]/g, ' ')
}

const options = computed<ComboOption[]>(() => {
  const { ranked, suggested } = ranking.value
  return ranked.map(({ invoice: i }) => ({
    value: i.id,
    label: t('bank.invoicePick.option', { number: numberOf(i), party: partyOf(i) }),
    hint: [formatDate(i.issueDate), formatMoney(i.grossAmount, i.currency, 'exact'), paymentText(i), invoiceStatus[i.status].label, howPaidText(i)].filter(Boolean).join(' · '),
    keywords: `${searchable(i.grossAmount, i.currency)} ${searchable(i.payment?.unpaid)}`,
    group: suggested ? (suggested.invoice.id === i.id ? t('bank.invoicePick.suggested') : t('bank.invoicePick.others')) : undefined,
  }))
})

const linked = computed(() => props.invoices.find((i) => i.id === props.modelValue))
const model = computed({ get: () => props.modelValue, set: (value: string) => emit('update:modelValue', value) })
</script>

<template>
  <div class="invoice-pick">
    <!-- Above the search: the open list hangs below it (open-below), never over this box or the category. -->
    <label class="checkbox small">
      <input v-model="showPaid" type="checkbox" />
      {{ t('bank.invoicePick.showPaid') }}
    </label>
    <FormCombobox
      :id="props.id"
      v-model="model"
      :options="options"
      :placeholder="t('bank.invoicePick.placeholder')"
      :no-match-text="showPaid ? t('bank.invoicePick.noMatchAll') : t('bank.invoicePick.noMatch')"
      :describedby="props.describedby"
      open-below
    />
    <p v-if="linked" class="linked-invoice small">
      <span>{{ t('bank.invoicePick.summary', { number: numberOf(linked), party: partyOf(linked), amount: formatMoney(linked.grossAmount, linked.currency, 'exact'), date: formatDate(linked.issueDate) }) }}</span>
      <!-- A new tab: the editor keeps what the owner typed while they look at the invoice. -->
      <RouterLink :to="paths.invoice(linked.id)" target="_blank" rel="noopener noreferrer" class="open-invoice"
        >{{ t('bank.invoicePick.open') }}<ExternalLink :size="14" aria-hidden="true" /><span class="sr-only">{{ ` ${t('common.opensInNewTab')}` }}</span></RouterLink
      >
    </p>
  </div>
</template>

<style scoped>
.invoice-pick {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.open-invoice {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
}

.linked-invoice {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1) var(--s-3);
  overflow-wrap: anywhere;
}
</style>
