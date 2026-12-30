<script setup lang="ts">
import { computed, nextTick, ref, useId } from 'vue'
import { Banknote, Trash2 } from '@lucide/vue'
import { api, ApiError, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { InvoiceDetail } from '@/api/types'
import DateInput from '@/components/form/DateInput.vue'
import CashAdvanceConfirm from '@/components/invoice/CashAdvanceConfirm.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import Money from '@/components/Money.vue'
import { locale, t } from '@/i18n'
import { useAction } from '@/lib/async'
import { parseDateInput } from '@/lib/date-input'
import { amountInput, formatDate, formatMoney, parseAmount, serverText, todayIso, toNumber } from '@/lib/format'
import { toast } from '@/lib/toast'

/**
 * How an invoice is paid. A sale: by bank credits and in cash; the owner records money received in
 * cash (revenue on its day, like a credit) and removes it again; the server refuses more than is
 * still unpaid. A paid date no bank credit covers asks one question, answered with one button.
 * A purchase: what the bank rows linked to it pay (one row, several card charges), and what is left.
 */
const props = defineProps<{
  invoice: InvoiceDetail
  /** Unsaved edits on the invoice form: a payment would move the invoice's version under them. */
  dirty: boolean
}>()
const emit = defineEmits<{ applied: [result: InvoiceDetail] }>()

const cash = computed(() => props.invoice.cashPayments)
/** A purchase's payment as the invoice list counts it; null on a sale or when nothing can be counted. */
const purchasePayment = computed(() => (props.invoice.direction === 'INBOUND' ? (props.invoice.payment ?? null) : null))
const figures = computed(() => {
  if (cash.value) return { byBank: cash.value.paidByBank, inCash: cash.value.paidInCash, open: cash.value.open }
  const paid = purchasePayment.value
  return paid ? { byBank: paid.byBank, inCash: null, open: paid.unpaid } : null
})
const currency = computed(() => props.invoice.currency ?? 'HUF')
const openAmount = computed(() => toNumber(figures.value?.open) ?? 0)
const countable = computed(() => figures.value?.open != null)
const suggestion = computed(() => cash.value?.suggestion ?? null)

const adding = ref(false)
const date = ref('')
const amount = ref('')
const errors = ref<{ date?: string; amount?: string }>({})
const ids = { date: useId(), amount: useId() }
const recordButton = ref<HTMLButtonElement>()

async function openForm() {
  date.value = props.invoice.paidDate ?? todayIso()
  amount.value = amountInput(cash.value?.open ?? null, locale.value)
  errors.value = {}
  record.error.value = null
  adding.value = true
  await nextTick()
  document.getElementById(ids.date)?.focus()
}

function closeForm() {
  adding.value = false
  void nextTick(() => recordButton.value?.focus())
}

async function post(day: string, value: string, beforeIssueConfirmed = false) {
  const result = await unwrap(
    api.POST('/api/v1/invoices/{id}/cash-payments', {
      params: { path: { id: props.invoice.id }, header: ifMatch(props.invoice.version) },
      body: { date: day, amount: { amount: value, currency: currency.value }, beforeIssueConfirmed },
    }),
  )
  emit('applied', result)
  toast(t('invoice.cash.recorded'))
}

/** Refusals that belong to what the owner typed: shown at its field, the input kept. */
const AT_FIELD: Record<string, 'date' | 'amount'> = { 'error.invoice.cashAboveOpen': 'amount', 'error.invoice.cashDateFuture': 'date' }
const BEFORE_ISSUE = 'error.invoice.cashBeforeIssue'

/** A day before the issue date waits for the owner's yes (an advance payment) before it is sent again. */
const advance = ref<{ date: string; amount: string; from: 'form' | 'question' } | null>(null)
const advanceText = computed(() =>
  advance.value ? t('invoice.cash.beforeIssue', { date: formatDate(advance.value.date), issue: formatDate(props.invoice.issueDate) }) : '',
)

/** Records the payment; false when the server asks for something first (a field to fix, a day to confirm). */
async function attempt(day: string, value: string, from: 'form' | 'question'): Promise<boolean> {
  try {
    await post(day, value)
    return true
  } catch (e) {
    if (!(e instanceof ApiError) || !e.code) throw e
    if (e.code === BEFORE_ISSUE) {
      advance.value = { date: day, amount: value, from }
      return false
    }
    const field = AT_FIELD[e.code]
    if (!field || from !== 'form') throw e
    errors.value = { [field]: e.message }
    document.getElementById(ids[field])?.focus()
    return false
  }
}

const record = useAction(async () => {
  if (props.dirty) throw new Error(t('invoice.cash.saveFirst'))
  advance.value = null
  const day = parseDateInput(date.value) ?? (/^\d{4}-\d{2}-\d{2}$/.test(date.value) ? date.value : null)
  const parsed = parseAmount(amount.value)
  const next: { date?: string; amount?: string } = {}
  if (!day) next.date = t('invoice.cash.needsDate')
  if (parsed === null || Number.isNaN(parsed) || parsed <= 0) next.amount = t('invoice.cash.needsAmount', { example: formatMoney(openAmount.value || 1000, currency.value) })
  errors.value = next
  if (next.date || next.amount || !day || parsed === null) {
    document.getElementById(next.date ? ids.date : ids.amount)?.focus()
    return
  }
  if (await attempt(day, String(parsed), 'form')) adding.value = false
})

const answer = useAction(async () => {
  const s = suggestion.value
  if (!s) return
  if (props.dirty) throw new Error(t('invoice.cash.saveFirst'))
  advance.value = null
  await attempt(s.date, s.amount.amount, 'question')
})

const confirmAdvance = useAction(async () => {
  const a = advance.value
  if (!a) return
  if (props.dirty) throw new Error(t('invoice.cash.saveFirst'))
  await post(a.date, a.amount, true)
  advance.value = null
  adding.value = false
})

/** The owner meant another day: back to the form with what was sent, its date focused. */
async function changeAdvanceDate() {
  const a = advance.value
  advance.value = null
  confirmAdvance.error.value = null
  if (a?.from === 'question') {
    date.value = a.date
    amount.value = amountInput(a.amount, locale.value)
    errors.value = {}
    adding.value = true
  }
  await nextTick()
  document.getElementById(ids.date)?.focus()
}

const remove = useAction(async (paymentId: string) => {
  if (props.dirty) throw new Error(t('invoice.cash.saveFirst'))
  const result = await unwrap(
    api.POST('/api/v1/invoices/{id}/cash-payments/{paymentId}/remove', {
      params: { path: { id: props.invoice.id, paymentId }, header: ifMatch(props.invoice.version) },
    }),
  )
  emit('applied', result)
  toast(t('invoice.cash.removed'))
})

const busy = computed(() => record.pending.value || answer.pending.value || remove.pending.value || confirmAdvance.pending.value)
</script>

<template>
  <section v-if="figures" class="panel panel-pad stack" aria-labelledby="cash-title" data-cash-payments>
    <h2 id="cash-title">{{ t('invoice.cash.title') }}</h2>

    <div v-if="suggestion" class="notice notice-warning stack-sm" data-cash-question>
      <p>{{ serverText(suggestion.message) }}</p>
      <p v-if="answer.error.value" class="field-error" role="alert">{{ answer.error.value }}</p>
      <div class="row">
        <button type="button" class="btn btn-primary btn-sm" :disabled="busy" data-cash-answer @click="answer.run()">
          {{ answer.pending.value ? t('common.saving') : t('invoice.cash.recordSuggested', { amount: formatMoney(suggestion.amount, currency, 'exact'), date: formatDate(suggestion.date) }) }}
        </button>
      </div>
      <CashAdvanceConfirm
        v-if="advance?.from === 'question'"
        :text="advanceText"
        :busy="busy"
        :pending="confirmAdvance.pending.value"
        :error="confirmAdvance.error.value"
        @confirm="confirmAdvance.run()"
        @change="changeAdvanceDate"
      />
    </div>

    <dl v-if="countable" class="cash-figures">
      <div>
        <dt>{{ t('invoice.cash.byBank') }}</dt>
        <dd><Money :value="figures.byBank" :currency="currency" exact /></dd>
      </div>
      <div v-if="figures.inCash">
        <dt>{{ t('invoice.cash.inCash') }}</dt>
        <dd><Money :value="figures.inCash" :currency="currency" exact /></dd>
      </div>
      <div>
        <dt>{{ t('invoice.cash.open') }}</dt>
        <dd><Money :value="figures.open" :currency="currency" exact :class="{ strong: openAmount > 0 }" /></dd>
      </div>
    </dl>
    <p v-if="countable && openAmount <= 0" class="success-text" data-cash-paid-in-full>{{ t('invoice.cash.paidInFull') }}</p>
    <p v-if="!countable" class="muted">{{ t('invoice.cash.notCountable') }}</p>

    <ul v-if="cash?.payments.length" class="rows cash-list">
      <li v-for="p in cash.payments" :key="p.id" class="cash-row">
        <Banknote :size="18" class="muted" aria-hidden="true" />
        <span class="cash-date">{{ formatDate(p.date) }}</span>
        <Money :value="p.amount" :currency="p.amount.currency" exact class="num" />
        <button
          type="button"
          class="btn btn-ghost btn-sm"
          :disabled="busy"
          :aria-label="t('invoice.cash.removeLabel', { amount: formatMoney(p.amount, p.amount.currency, 'exact'), date: formatDate(p.date) })"
          @click="remove.run(p.id)"
        >
          <Trash2 :size="16" aria-hidden="true" />
          {{ t('invoice.cash.remove') }}
        </button>
      </li>
    </ul>
    <p v-if="remove.error.value" class="field-error" role="alert">{{ remove.error.value }}</p>

    <form v-if="adding" class="stack-sm" novalidate data-cash-form @submit.prevent="record.run()">
      <div class="form-grid">
        <FormField :id="ids.date" v-slot="f" :label="t('invoice.cash.date')" :error="errors.date" size="short">
          <DateInput :id="f.id" v-model="date" :describedby="f.describedby" :invalid="f.invalid" />
        </FormField>
        <FormField :id="ids.amount" v-slot="f" :label="t('invoice.cash.amount')" :error="errors.amount" :hint="errors.amount ? undefined : t('invoice.cash.amountHint', { amount: formatMoney(figures.open, currency, 'exact') })" size="short">
          <AmountInput :id="f.id" v-model="amount" :suffix="currency" :describedby="f.describedby" :invalid="f.invalid" />
        </FormField>
      </div>
      <p class="small muted">{{ t('invoice.cash.revenueNote') }}</p>
      <p v-if="record.error.value" class="field-error" role="alert">{{ record.error.value }}</p>
      <CashAdvanceConfirm
        v-if="advance?.from === 'form'"
        :text="advanceText"
        :busy="busy"
        :pending="confirmAdvance.pending.value"
        :error="confirmAdvance.error.value"
        @confirm="confirmAdvance.run()"
        @change="changeAdvanceDate"
      />
      <div v-if="advance?.from !== 'form'" class="row">
        <button type="submit" class="btn btn-primary btn-sm" :disabled="busy">{{ record.pending.value ? t('common.saving') : t('invoice.cash.save') }}</button>
        <button type="button" class="btn btn-ghost btn-sm" :disabled="record.pending.value" @click="closeForm">{{ t('common.cancel') }}</button>
      </div>
    </form>
    <div v-else-if="cash && countable && openAmount > 0" class="row">
      <button ref="recordButton" type="button" class="btn btn-sm" :disabled="busy" data-cash-record @click="openForm">{{ t('invoice.cash.record') }}</button>
    </div>
  </section>
</template>

<style scoped>
.cash-figures {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(10rem, 1fr));
  gap: var(--space-3, 0.75rem);
  margin: 0;
}
.cash-figures dt {
  color: var(--text-muted, inherit);
  font-size: 0.875rem;
}
.cash-figures dd {
  margin: 0;
}
.cash-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.cash-row {
  display: flex;
  align-items: center;
  gap: var(--space-2, 0.5rem);
  flex-wrap: wrap;
  min-height: 44px;
}
.cash-date {
  flex: 1 1 auto;
}
</style>
