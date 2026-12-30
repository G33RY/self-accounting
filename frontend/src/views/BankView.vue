<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { CircleAlert, CircleCheck, Landmark, Upload } from '@lucide/vue'
import { api, postForm, unwrap } from '@/api/client'
import type { BankImport, BankTransaction } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EmptyState from '@/components/EmptyState.vue'
import InfoTip from '@/components/InfoTip.vue'
import IssueList from '@/components/IssueList.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import TransactionEditor from '@/components/bank/TransactionEditor.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import VerificationBadge from '@/components/invoice/VerificationBadge.vue'
import { t, tn } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { allPages, MAX_PAGE_SIZE } from '@/api/paging'
import { listInvoices } from '@/api/review'
import { fileNameParts, formatDate, formatDateTime, formatMoney, formatShortDate, serverText, toNumber } from '@/lib/format'
import { bankAccountName, bankCategory, classificationStatus } from '@/lib/labels'
import { refreshInbox } from '@/lib/inbox'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const route = useRoute()
const router = useRouter()

const accounts = useResource(() => unwrap(api.GET('/api/v1/bank-accounts')))
const imports = useResource(() => unwrap(api.GET('/api/v1/bank-imports')))
const invoices = useResource(() => listInvoices())
/** Linked invoices read by AI and not checked yet: their payment is marked too. */
const unverifiedInvoiceIds = computed(() => new Set((invoices.data.value ?? []).filter((i) => i.verification === 'AI_UNVERIFIED').map((i) => i.id)))

const accountFilter = ref<string>(typeof route.query.account === 'string' ? route.query.account : '')
const onlyOpen = ref(route.query.filter === 'open')

// The open filter and its count work on the whole list, so every page is read.
const transactions = useResource(() =>
  allPages((cursor) =>
    unwrap(api.GET('/api/v1/bank-transactions', { params: { query: { accountId: accountFilter.value || undefined, cursor, size: MAX_PAGE_SIZE } } })),
  ),
)

watch([accountFilter, onlyOpen], ([account, open]) => {
  void router.replace({ query: { ...(account ? { account } : {}), ...(open ? { filter: 'open' } : {}) } })
})
watch(accountFilter, () => void transactions.reload())

const visible = computed(() =>
  (transactions.data.value ?? []).filter((row) => !onlyOpen.value || row.classificationStatus === 'UNCLASSIFIED' || row.classificationStatus === 'NEEDS_REVIEW'),
)
const openCount = computed(
  () => (transactions.data.value ?? []).filter((row) => row.classificationStatus === 'UNCLASSIFIED' || row.classificationStatus === 'NEEDS_REVIEW').length,
)

/** Bank fees are categorised as they are imported, so the count above leaves them out: say so while some are listed. */
const autoCategorisedFees = computed(() =>
  (transactions.data.value ?? []).some((row) => row.category === 'BANK_FEE' && row.classificationStatus === 'CLASSIFIED'),
)

const accountName = (id: string) => {
  const account = accounts.data.value?.find((a) => a.id === id)
  return account ? bankAccountName(account) : '–'
}
/** The days an import covers: the period its export names (BinX), else its first and last booking (Revolut). */
const periodOf = (imp: BankImport) =>
  imp.periodStart
    ? `${formatShortDate(imp.periodStart)} – ${formatShortDate(imp.periodEnd)}`
    : imp.firstBookedAt
      ? `${formatShortDate(imp.firstBookedAt)} – ${formatShortDate(imp.lastBookedAt)}`
      : null
const importAccountOptions = computed(() =>
  (accounts.data.value ?? []).map((a) => ({ value: String(a.id), label: bankAccountName(a) })),
)
const filterOptions = computed(() => [
  { value: '', label: t('bank.transactions.allAccounts') },
  ...(accounts.data.value ?? []).map((a) => ({ value: String(a.id), label: bankAccountName(a) })),
])
/** The server can give the same reason twice (one per rule that matched); once is enough here. */
const reasonsOf = (tx: BankTransaction) => [...new Set(tx.classificationReasons.map((r) => serverText(r.message)))].join(' · ')

// ---------- Import ----------
const importAccount = ref('')
/** Where the chosen account's bank offers the file the import reads. */
const fileHint = computed(() => {
  const bank = accounts.data.value?.find((a) => String(a.id) === importAccount.value)?.bank
  if (bank === 'Revolut') return t('bank.import.fileHint.revolut')
  if (bank === 'BinX') return t('bank.import.fileHint.binx')
  return undefined
})
const importFile = ref<File | null>(null)
const fileInput = ref<HTMLInputElement>()
const lastImport = ref<BankImport | null>(null)
const resultHeading = ref<HTMLElement>()

watch(
  () => accounts.data.value,
  (list) => {
    if (list?.length === 1 && !importAccount.value) importAccount.value = String(list[0]!.id)
  },
)

function onFileChosen(event: Event) {
  importFile.value = (event.target as HTMLInputElement).files?.[0] ?? null
  if (importFile.value) fileError.value = null
}

/** Shown at the file field, which gets the focus, so every press without a file visibly answers. */
const fileError = ref<string | null>(null)

function submitImport() {
  if (importAccount.value && !importFile.value) {
    fileError.value = t('bank.import.needFile')
    fileInput.value?.focus()
    return
  }
  void runImport.run()
}

const runImport = useAction(async () => {
  if (!importAccount.value) throw new Error(t('bank.import.needAccount'))
  if (!importFile.value) throw new Error(t('bank.import.needFile'))
  const form = new FormData()
  form.append('file', importFile.value, importFile.value.name)
  const result = await postForm<BankImport>(`/api/v1/bank-imports?accountId=${encodeURIComponent(importAccount.value)}`, form)
  lastImport.value = result
  importFile.value = null
  if (fileInput.value) fileInput.value.value = ''
  void imports.reload()
  void transactions.reload()
  void refreshInbox()
  if (result.status === 'IMPORTED') toast(tn('bank.import.toast', result.rowsNew))
  await nextTick()
  resultHeading.value?.focus()
})

// ---------- Categorise ----------
const editing = ref<string | null>(null)

/** A link to one row (`paths.bankTransaction`, e.g. to link a credit to its invoice) opens its editor once the rows are read. */
const linkedRow = typeof route.query.tx === 'string' ? route.query.tx : null
if (linkedRow) {
  const stop = watch(
    () => transactions.data.value,
    async (rows) => {
      if (!rows?.some((row) => row.id === linkedRow)) return
      stop()
      editing.value = linkedRow
      await nextTick()
      document.getElementById(`tx-${linkedRow}-btn`)?.scrollIntoView({ block: 'center' })
    },
  )
}

/** The row as the list names it: its counterparty, else its description. */
const rowName = (tx: BankTransaction) => tx.counterparty ?? tx.description

/** The note after a save names the row and says what the save changed. */
function savedNote(before: BankTransaction | undefined, tx: BankTransaction): string {
  const name = rowName(tx)
  const category = tx.category && tx.category !== before?.category ? bankCategory[tx.category] : null
  const linked = tx.invoiceId && tx.invoiceId !== before?.invoiceId ? (invoices.data.value ?? []).find((i) => i.id === tx.invoiceId) : undefined
  const number = linked ? (linked.invoiceNumber ?? '–') : null
  if (category && number) return t('bank.transactions.savedNote.both', { name, category, number })
  if (category) return t('bank.transactions.savedNote.categorised', { name, category })
  if (number) return t('bank.transactions.savedNote.linked', { name, number })
  if (before?.invoiceId && !tx.invoiceId) return t('bank.transactions.savedNote.unlinked', { name })
  return t('bank.transactions.savedNote.saved', { name })
}

/** "Change: Example Cafe, 9 Nov, −HUF 1,800": the button's own word first, then which row it opens. */
const rowButtonLabel = (tx: BankTransaction) =>
  t('bank.transactions.rowButton', {
    action: tx.category ? t('bank.transactions.change') : t('bank.transactions.categorise'),
    name: rowName(tx),
    date: formatShortDate(tx.bookedAt),
    amount: formatMoney(tx.amount, null, 'exact'),
  })

/** Another row the save re-matched: the app's own match of a purchase follows the owner's decisions. */
function relinkNote(row: BankTransaction): string {
  const date = formatDate(row.bookedAt.slice(0, 10))
  const number = row.invoiceId ? ((invoices.data.value ?? []).find((i) => i.id === row.invoiceId)?.invoiceNumber ?? '–') : null
  return number ? t('bank.transactions.savedNote.relinked', { date, number }) : t('bank.transactions.savedNote.unlinkedOther', { date })
}

/**
 * The other rows a ticked remember box gave the saved row's category, oldest first, named by name and
 * day so the owner can find them; the sentence ends once, as a Hungarian date brings its own full stop.
 */
function sameCategoryNote(rows: BankTransaction[]): string {
  const oldestFirst = [...rows].sort((a, b) => a.bookedAt.localeCompare(b.bookedAt))
  const named = oldestFirst.map((row) => t('bank.transactions.savedNote.sameCategoryRow', { name: rowName(row), date: formatDate(row.bookedAt.slice(0, 10)) })).join('; ')
  const text = tn('bank.transactions.savedNote.sameCategory', rows.length, { rows: named })
  return text.endsWith('.') ? text : `${text}.`
}

/** A note that names other rows stays up long enough to read them. */
const LONG_NOTE_MS = 10_000

async function onSaved(tx: BankTransaction) {
  const before = transactions.data.value?.find((row) => row.id === tx.id)
  const linksBefore = new Map((transactions.data.value ?? []).map((row) => [row.id, row.invoiceId ?? null]))
  const categoriesBefore = new Map((transactions.data.value ?? []).map((row) => [row.id, row.category ?? null]))
  const index = visible.value.findIndex((row) => row.id === tx.id)
  transactions.data.value = (transactions.data.value ?? []).map((row) => (row.id === tx.id ? tx : row))
  editing.value = null
  void refreshInbox()
  void nextTick(() => {
    // Under the "only open" filter the saved row disappears: continue with the row that took its place.
    const own = document.getElementById(`tx-${tx.id}-btn`)
    const next = visible.value[Math.min(index, visible.value.length - 1)]
    const target = own ?? (next ? document.getElementById(`tx-${next.id}-btn`) : document.getElementById('tx-title'))
    target?.focus()
  })
  // A remembered decision re-sorts the other open rows, and a linked invoice is paid now: read both
  // again, so the next row is saved over its current version and its picker shows what is left.
  await Promise.all([transactions.reload(), invoices.reload()])
  const relinked = (transactions.data.value ?? []).filter((row) => row.id !== tx.id && linksBefore.has(row.id) && linksBefore.get(row.id) !== (row.invoiceId ?? null))
  const recategorised = (transactions.data.value ?? []).filter(
    (row) => row.id !== tx.id && categoriesBefore.has(row.id) && !!tx.category && row.category === tx.category && categoriesBefore.get(row.id) !== tx.category,
  )
  const others = [...relinked.map(relinkNote), ...(recategorised.length ? [sameCategoryNote(recategorised)] : [])]
  const note = savedNote(before, tx)
  if (others.length) toast(`${note}. ${others.join(' ')}`, 'success', LONG_NOTE_MS)
  else toast(note)
}

function cancelEdit(id: string) {
  editing.value = null
  void nextTick(() => document.getElementById(`tx-${id}-btn`)?.focus())
}
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.bank')" />

    <div class="layout">
      <div class="side stack-lg">
        <section class="panel panel-pad stack" aria-labelledby="import-title">
          <h2 id="import-title">{{ t('bank.import.title') }}</h2>
          <AsyncState :loading="accounts.loading.value" :error="accounts.error.value" :has-data="!!accounts.data.value" :skeleton-rows="1" @retry="accounts.reload">
            <form class="stack" novalidate @submit.prevent="submitImport">
              <div class="form-grid">
                <FormField id="import-account" :label="t('bank.import.account')" size="full">
                  <template #default="f">
                    <FormSelect :id="f.id" v-model="importAccount" :options="importAccountOptions" :placeholder="t('bank.choose')" :describedby="f.describedby" />
                  </template>
                </FormField>
                <FormField id="import-file" :label="t('bank.import.file')" :hint="fileHint" :error="fileError ?? undefined" size="full">
                  <template #badge>
                    <InfoTip :text="t('bank.import.fileInfo')" :label="t('common.moreInfo', { label: t('bank.import.file') })" />
                  </template>
                  <template #default="f">
                    <!-- The native picker stays the focusable control (it announces the chosen file); the frame only looks like an input. -->
                    <div class="input filepick" :aria-invalid="f.invalid || undefined" @click="fileInput?.click()">
                      <input
                        :id="f.id"
                        ref="fileInput"
                        type="file"
                        accept=".csv,text/csv"
                        class="sr-only"
                        :aria-invalid="f.invalid || undefined"
                        :aria-describedby="f.describedby"
                        @click.stop
                        @change="onFileChosen"
                      />
                      <span class="filepick-name" :class="{ muted: !importFile }" aria-hidden="true">{{ importFile?.name ?? t('bank.import.noFile') }}</span>
                      <span class="filepick-btn" aria-hidden="true">{{ t('bank.import.pick') }}</span>
                    </div>
                  </template>
                </FormField>
              </div>
              <p v-if="runImport.error.value" class="notice notice-danger" role="alert">{{ runImport.error.value }}</p>
              <div>
                <button type="submit" class="btn btn-primary" :disabled="runImport.pending.value">
                  <Upload :size="18" aria-hidden="true" />
                  {{ runImport.pending.value ? t('bank.import.pending') : t('bank.import.submit') }}
                </button>
              </div>
            </form>
          </AsyncState>

          <div v-if="lastImport" class="result stack-sm" aria-live="polite">
            <h3 ref="resultHeading" tabindex="-1" class="result-title">
              <CircleCheck v-if="lastImport.status === 'IMPORTED'" :size="18" class="ok" aria-hidden="true" />
              <CircleAlert v-else :size="18" class="bad" aria-hidden="true" />
              <span>{{ lastImport.status === 'IMPORTED' ? t('bank.import.done') : t('bank.import.failed') }}</span>
            </h3>
            <dl class="kv small">
              <dt>{{ t('bank.import.fileLabel') }}</dt>
              <dd>
                <template v-for="(part, i) in fileNameParts(lastImport.fileName ?? '–')" :key="i"><span class="file-part">{{ part }}</span><wbr /></template>
              </dd>
              <dt>{{ t('bank.import.rowsNew') }}</dt>
              <dd class="num">{{ lastImport.rowsNew }}</dd>
              <dt>{{ t('bank.import.rowsDuplicate') }}</dt>
              <dd class="num">{{ lastImport.rowsDuplicate }}</dd>
              <template v-if="periodOf(lastImport)">
                <dt>{{ t('bank.import.period') }}</dt>
                <dd>{{ periodOf(lastImport) }}</dd>
              </template>
            </dl>
            <IssueList v-if="lastImport.issues.length" :issues="lastImport.issues" />
            <details v-if="lastImport.skipped.length">
              <summary class="small">{{ tn('bank.import.skipped', lastImport.skipped.length) }}</summary>
              <ul class="skipped small">
                <li v-for="(s, i) in lastImport.skipped" :key="i" class="break">{{ s }}</li>
              </ul>
            </details>
          </div>
        </section>

        <section class="panel" aria-labelledby="history-title">
          <h2 id="history-title" class="panel-pad pad-bottom-0">{{ t('bank.history.title') }}</h2>
          <AsyncState
            :loading="imports.loading.value"
            :error="imports.error.value"
            :has-data="!!imports.data.value"
            :empty="(imports.data.value ?? []).length === 0"
            :skeleton-rows="2"
            @retry="imports.reload"
          >
            <template #empty><p class="panel-pad small muted">{{ t('bank.history.empty') }}</p></template>
            <ul class="rows">
              <li v-for="imp in (imports.data.value ?? []).slice(0, 8)" :key="imp.id" class="imp">
                <div class="row-main">
                  <div v-if="imp.fileName" class="row-title small">
                    <template v-for="(part, i) in fileNameParts(imp.fileName)" :key="i"><span class="file-part">{{ part }}</span><wbr /></template>
                  </div>
                  <div v-else class="row-title small">{{ t('bank.history.fallbackName') }}</div>
                  <div class="row-meta">
                    {{ t('bank.history.meta', { account: accountName(imp.bankAccountId), time: formatDateTime(imp.importedAt), count: imp.rowsNew }) }}
                  </div>
                  <div v-if="imp.periodStart" class="row-meta">{{ t('bank.history.period', { period: periodOf(imp) }) }}</div>
                </div>
                <StatusChip :label="imp.status === 'IMPORTED' ? t('bank.history.imported') : t('bank.history.failed')" :tone="imp.status === 'IMPORTED' ? 'success' : 'danger'" />
              </li>
            </ul>
          </AsyncState>
        </section>
      </div>

      <section class="main stack" aria-labelledby="tx-title">
        <div class="row-between">
          <h2 id="tx-title" tabindex="-1">{{ t('bank.transactions.title') }}</h2>
          <span v-if="openCount" class="small muted num">{{ t('bank.transactions.openCount', { count: openCount }) }}</span>
        </div>
        <p v-if="openCount && autoCategorisedFees" class="hint">{{ t('bank.transactions.feesNotCounted') }}</p>
        <div class="filters">
          <div class="field">
            <label for="tx-account">{{ t('bank.transactions.account') }}</label>
            <FormSelect id="tx-account" v-model="accountFilter" :options="filterOptions" />
          </div>
          <label class="checkbox small">
            <input v-model="onlyOpen" type="checkbox" />
            {{ t('bank.transactions.onlyOpen') }}
          </label>
        </div>

        <AsyncState
          :loading="transactions.loading.value"
          :error="transactions.error.value"
          :has-data="!!transactions.data.value"
          :empty="visible.length === 0"
          :skeleton-rows="6"
          @retry="transactions.reload"
        >
          <template #empty>
            <div class="panel">
              <EmptyState v-if="onlyOpen" :title="t('bank.transactions.allDone')" :icon="Landmark" />
              <EmptyState v-else-if="accountFilter" :title="t('bank.transactions.noneOnAccount', { account: accountName(accountFilter) })" :icon="Landmark">
                <template #action>
                  <button type="button" class="btn btn-sm" @click="accountFilter = ''">{{ t('bank.transactions.showAllAccounts') }}</button>
                </template>
              </EmptyState>
              <EmptyState v-else :title="t('bank.transactions.none')" :icon="Landmark">{{ t('bank.transactions.noneHint') }}</EmptyState>
            </div>
          </template>
          <ul class="panel rows">
            <li v-for="tx in visible" :key="tx.id">
              <div class="tx">
                <div class="row-main">
                  <div class="row-title">{{ rowName(tx) }}</div>
                  <div class="row-meta break">
                    {{ formatShortDate(tx.bookedAt) }}
                    <template v-if="tx.counterparty && tx.description !== tx.counterparty"> · {{ tx.description }}</template>
                    <template v-if="tx.invoiceId">
                      · <RouterLink :to="paths.invoice(tx.invoiceId)">{{ t('bank.transactions.linkedInvoice') }}</RouterLink>
                    </template>
                    <template v-if="tx.note"> · <span class="break">{{ tx.note }}</span></template>
                  </div>
                  <div class="row tx-tags">
                    <VerificationBadge v-if="tx.invoiceId && unverifiedInvoiceIds.has(tx.invoiceId)" verification="AI_UNVERIFIED" />
                    <StatusChip v-if="tx.category && tx.classificationStatus !== 'NEEDS_REVIEW'" :label="bankCategory[tx.category]" tone="neutral" />
                    <StatusChip v-if="tx.classificationStatus !== 'CONFIRMED' && tx.classificationStatus !== 'CLASSIFIED'" v-bind="classificationStatus[tx.classificationStatus]" />
                    <InfoTip
                      v-if="tx.classificationReasons.length && tx.classificationStatus === 'NEEDS_REVIEW'"
                      :text="reasonsOf(tx)"
                      :label="t('common.moreInfo', { label: classificationStatus[tx.classificationStatus].label })"
                    />
                  </div>
                </div>
                <div class="row-end tx-end">
                  <Money :value="tx.amount" exact class="strong" :class="(toNumber(tx.amount) ?? 0) > 0 ? 'credit' : ''" />
                  <button
                    :id="`tx-${tx.id}-btn`"
                    type="button"
                    class="btn btn-sm"
                    :aria-label="rowButtonLabel(tx)"
                    :aria-expanded="editing === tx.id"
                    :aria-controls="`tx-${tx.id}-editor`"
                    @click="editing = editing === tx.id ? null : tx.id"
                  >
                    {{ tx.category ? t('bank.transactions.change') : t('bank.transactions.categorise') }}
                  </button>
                </div>
              </div>
              <div :id="`tx-${tx.id}-editor`">
                <TransactionEditor v-if="editing === tx.id" :tx="tx" :invoices="invoices.data.value ?? []" :rows="transactions.data.value ?? []" @saved="onSaved" @cancel="cancelEdit(tx.id)" @reload="transactions.reload" />
              </div>
            </li>
          </ul>
        </AsyncState>
      </section>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  gap: var(--s-6);
}

@media (min-width: 72rem) {
  .layout {
    grid-template-columns: minmax(18rem, 1fr) minmax(0, 2fr);
    align-items: start;
  }
}

.filepick {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  padding-top: 0;
  padding-bottom: 0;
  cursor: pointer;
}

.filepick:focus-within {
  outline: 2px solid var(--focus);
  outline-offset: 0;
  border-color: var(--focus);
}

.filepick-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.filepick-btn {
  flex-shrink: 0;
  color: var(--accent);
  font-size: var(--t-sm);
  font-weight: 600;
}

/*
 * A file name breaks between its parts (fileNameParts): each part moves to the next line whole, and
 * breaks inside only when it alone is wider than the line.
 */
.file-part {
  display: inline-block;
  max-width: 100%;
  overflow-wrap: anywhere;
}

.result {
  padding-top: var(--s-4);
  border-top: 1px solid var(--line);
}

.result-title {
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
}

.result-title svg {
  flex-shrink: 0;
  margin-top: 0.15em;
}

.result-title:focus {
  outline: none;
}

.ok {
  color: var(--success);
}

.bad {
  color: var(--danger);
}

.skipped {
  margin-top: var(--s-2);
  padding-left: var(--s-4);
  color: var(--ink-2);
}

.skipped li {
  list-style: disc;
}

.pad-bottom-0 {
  padding-bottom: 0;
}

/* The file name takes the row's whole width; the status sits beside the lines under it. */
.imp {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  column-gap: var(--s-3);
  align-items: center;
  padding: var(--s-3) var(--s-4);
}

.imp .row-main {
  display: contents;
}

.imp .row-title {
  grid-column: 1 / -1;
}

.imp .row-meta {
  grid-column: 1;
}

.imp > :last-child {
  grid-column: 2;
  grid-row: 2 / span 2;
}

.filters {
  display: flex;
  align-items: flex-end;
  gap: var(--s-4);
  flex-wrap: wrap;
}

.filters .field {
  min-width: 14rem;
}

.tx {
  display: flex;
  align-items: flex-start;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
}

.tx-tags {
  gap: var(--s-1);
  margin-top: var(--s-1);
}

.tx-end {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-2);
}

.credit {
  color: var(--success);
}
</style>
