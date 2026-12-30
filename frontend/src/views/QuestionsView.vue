<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ArrowRight, CircleCheck } from '@lucide/vue'
import { api, errorMessage, unwrap } from '@/api/client'
import type { CreditPayment, Question } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import PageHeader from '@/components/PageHeader.vue'
import { t, tn } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatDateTime, serverText } from '@/lib/format'
import { refreshInbox } from '@/lib/inbox'
import { paths } from '@/lib/paths'
import { subjectLink } from '@/lib/subjects'
import { toast } from '@/lib/toast'

const open = useResource(() => unwrap(api.GET('/api/v1/questions', { params: { query: { status: 'OPEN' } } })))
const answered = useResource(() => unwrap(api.GET('/api/v1/questions', { params: { query: { status: 'ANSWERED' } } })), { immediate: false })

/** Per question: the option being sent, and the error of the last attempt. */
const sending = ref<Record<string, string | undefined>>({})
const errors = ref<Record<string, string | undefined>>({})
const list = ref<HTMLElement>()

const questions = computed(() => open.data.value ?? [])

/**
 * What the last "Revenue" answer on a bank credit came to: the invoices it pays, or that it still
 * needs linking. `payment` stays null when it could not be read in time; the Bank page then says.
 */
const revenueOutcome = ref<{ row: string; payment: CreditPayment | null } | null>(null)

/** The bank applies the answer just after it is saved: read again a few times, waiting longer each time. */
const OUTCOME_WAITS_MS = [0, 150, 300, 600, 1200, 2400]

async function readRevenueOutcome(row: string) {
  revenueOutcome.value = null
  let payment: CreditPayment | null = null
  for (const wait of OUTCOME_WAITS_MS) {
    if (wait) await new Promise((resolve) => window.setTimeout(resolve, wait))
    try {
      payment = await unwrap(api.GET('/api/v1/bank-transactions/{id}/paid-invoices', { params: { path: { id: row } } }))
    } catch {
      payment = null
      break
    }
    if (payment.state !== 'AWAITS_ANSWER') break
  }
  if (answeredLast !== row) return
  revenueOutcome.value = { row, payment: payment?.state === 'AWAITS_ANSWER' ? null : payment }
}

/** The bank row of the last answer, so an older answer's late outcome does not replace a newer one. */
let answeredLast: string | null = null

async function answer(q: Question, value: string, label: string) {
  if (sending.value[q.id]) return
  sending.value = { ...sending.value, [q.id]: value }
  errors.value = { ...errors.value, [q.id]: undefined }
  const index = questions.value.findIndex((x) => x.id === q.id)
  try {
    await unwrap(api.POST('/api/v1/questions/{id}/answer', { params: { path: { id: q.id } }, body: { answer: value } }))
    open.data.value = questions.value.filter((x) => x.id !== q.id)
    toast(t('questions.saved', { answer: label }))
    answeredLast = q.subjectId ?? null
    revenueOutcome.value = null
    if (q.kind === 'BANK_CATEGORY' && value === 'REVENUE' && q.subjectType === 'bank_transaction' && q.subjectId) void readRevenueOutcome(q.subjectId)
    void refreshInbox()
    // Keep keyboard users in place: focus the next question, or the heading when none is left.
    await nextTick()
    const cards = list.value?.querySelectorAll<HTMLElement>('[data-question-title]') ?? []
    const next = cards[Math.min(index, cards.length - 1)]
    if (next) next.focus()
    else document.querySelector<HTMLElement>('[data-page-title]')?.focus()
  } catch (e) {
    errors.value = { ...errors.value, [q.id]: errorMessage(e) }
  } finally {
    sending.value = { ...sending.value, [q.id]: undefined }
  }
}

function toggleAnswered(event: Event) {
  if ((event.target as HTMLDetailsElement).open && !answered.data.value) void answered.reload()
}
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.questions')" />

    <div v-if="revenueOutcome" class="notice notice-info outcome" role="status" data-answer-outcome>
      <template v-if="revenueOutcome.payment?.state === 'PAYS_INVOICES'">
        <p>
          {{
            tn('questions.revenue.pays', revenueOutcome.payment.invoices.length, {
              invoices: revenueOutcome.payment.invoices.map((i) => (i.partnerName ? `${i.invoiceNumber ?? '–'} (${i.partnerName})` : (i.invoiceNumber ?? '–'))).join(', '),
            })
          }}
        </p>
        <p class="outcome-links">
          <RouterLink v-for="i in revenueOutcome.payment.invoices" :key="i.id" :to="paths.invoice(i.id)">
            {{ t('questions.revenue.openInvoice', { number: i.invoiceNumber ?? '–' }) }}
          </RouterLink>
        </p>
      </template>
      <template v-else-if="revenueOutcome.payment?.state === 'NOT_LINKED'">
        <p>{{ t('questions.revenue.notLinked', { field: t('bank.editor.linkedInvoice') }) }}</p>
        <p class="outcome-links"><RouterLink :to="paths.bankTransaction(revenueOutcome.row)">{{ t('questions.revenue.link') }}</RouterLink></p>
      </template>
      <template v-else-if="revenueOutcome.payment?.state !== 'NOT_REVENUE'">
        <p>{{ t('questions.revenue.unknown') }}</p>
        <p class="outcome-links"><RouterLink :to="paths.bankTransaction(revenueOutcome.row)">{{ t('questions.revenue.openRow') }}</RouterLink></p>
      </template>
    </div>

    <AsyncState
      :loading="open.loading.value"
      :error="open.error.value"
      :has-data="!!open.data.value"
      :empty="questions.length === 0"
      :skeleton-rows="3"
      @retry="open.reload"
    >
      <template #empty>
        <div class="panel">
          <EmptyState :title="t('questions.emptyTitle')" :icon="CircleCheck">
            {{ t('questions.emptyBody') }}
          </EmptyState>
        </div>
      </template>

      <div ref="list">
      <TransitionGroup tag="ul" name="card" class="cards">
        <li v-for="q in questions" :key="q.id" class="panel card">
          <div class="card-body">
            <p class="muted xs">{{ formatDateTime(q.createdAt) }}</p>
            <h2 :id="`q-${q.id}`" tabindex="-1" data-question-title class="q-text">{{ serverText(q.text.message) }}</h2>
            <ul v-if="q.details.length" class="details small secondary">
              <li v-for="(d, i) in q.details" :key="i">{{ serverText(d.message) }}</li>
            </ul>
            <RouterLink v-if="subjectLink(q.subjectType, q.subjectId)" :to="subjectLink(q.subjectType, q.subjectId)!.to" class="subject small">
              {{ subjectLink(q.subjectType, q.subjectId)!.label }}
              <ArrowRight :size="14" aria-hidden="true" />
            </RouterLink>
          </div>
          <div class="options" role="group" :aria-labelledby="`q-${q.id}`">
            <button
              v-for="opt in q.options"
              :key="opt.value"
              type="button"
              class="btn option"
              :disabled="!!sending[q.id]"
              :aria-busy="sending[q.id] === opt.value"
              @click="answer(q, opt.value, opt.label.message)"
            >
              {{ sending[q.id] === opt.value ? t('common.saving') : serverText(opt.label.message) }}
            </button>
          </div>
          <p v-if="!q.options.length" class="notice small">{{ t('questions.noOptions') }}</p>
          <p v-if="errors[q.id]" class="field-error" role="alert">{{ errors[q.id] }}</p>
        </li>
      </TransitionGroup>
      </div>
    </AsyncState>

    <details class="answered" @toggle="toggleAnswered">
      <summary>{{ t('questions.answeredTitle') }}</summary>
      <AsyncState
        :loading="answered.loading.value"
        :error="answered.error.value"
        :has-data="!!answered.data.value"
        :empty="(answered.data.value ?? []).length === 0"
        @retry="answered.reload"
      >
        <template #empty><p class="muted small pad">{{ t('questions.answeredEmpty') }}</p></template>
        <ul class="rows panel">
          <li v-for="q in answered.data.value" :key="q.id" class="answered-row">
            <p>{{ serverText(q.text.message) }}</p>
            <p class="small secondary">
              {{ t('questions.answer') }} <strong>{{ serverText(q.options.find((o) => o.value === q.answer)?.label.message ?? q.answer ?? '') }}</strong>
              · {{ formatDateTime(q.answeredAt) }}<template v-if="q.answeredVia"> · {{ q.answeredVia === 'WEB' ? t('questions.via.WEB') : q.answeredVia === 'TELEGRAM' ? t('questions.via.TELEGRAM') : q.answeredVia }}</template>
            </p>
          </li>
        </ul>
      </AsyncState>
    </details>
  </div>
</template>

<style scoped>
.outcome {
  margin-bottom: var(--s-4);
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.outcome-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-3);
}

.cards {
  display: flex;
  flex-direction: column;
  gap: var(--s-4);
}

.card {
  list-style: none;
  padding: var(--s-4);
  display: flex;
  flex-direction: column;
  gap: var(--s-4);
}

.card-body {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.q-text {
  font-size: var(--t-md);
  font-weight: 550;
  line-height: 1.4;
}

.q-text:focus {
  outline: none;
}

.q-text:focus-visible {
  outline: 2px solid var(--focus);
  outline-offset: 4px;
}

.details {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding-left: var(--s-4);
  list-style: disc;
}

.subject {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  align-self: flex-start;
}

.options {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(10rem, 1fr));
  gap: var(--s-2);
}

.option {
  min-height: 3.25rem;
  justify-content: center;
  text-align: center;
  white-space: normal;
}

.card-enter-active,
.card-leave-active {
  transition:
    opacity 220ms var(--ease-out),
    transform 220ms var(--ease-out);
}

.card-leave-active {
  position: absolute;
  width: calc(100% - 2rem);
  max-width: calc(var(--content) - 3rem);
}

.card-leave-to {
  opacity: 0;
  transform: translateX(24px);
}

.card-move {
  transition: transform 220ms var(--ease-out);
}

.answered {
  margin-top: var(--s-6);
}

.answered summary {
  cursor: pointer;
  min-height: var(--touch);
  display: flex;
  align-items: center;
  font-weight: 500;
  color: var(--ink-2);
}

.answered-row {
  padding: var(--s-3) var(--s-4);
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
}

.pad {
  padding: var(--s-3) 0;
}
</style>
