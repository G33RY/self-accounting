<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { ifMatch } from '@/api/etag'
import { computed, nextTick, ref, watch } from 'vue'
import { CircleCheck, Clock, FileUp, PencilLine, SearchX, TriangleAlert } from '@lucide/vue'
import { api, postForm, unwrap } from '@/api/client'
import type { PaymentSignal, ShadowComparison } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import StatusChip from '@/components/StatusChip.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect, { type SelectOption } from '@/components/form/FormSelect.vue'
import VerificationBadge from '@/components/invoice/VerificationBadge.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { amountInput, formatDate, formatDateTime, formatHuf, formatNumberHuf, serverText } from '@/lib/format'
import { refreshInbox } from '@/lib/inbox'
import { shadowStatus, taxType, vatRowLabel } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { comparisonRows, compareKeys, entryItems, entryKeys, figureHint, figureShort, isNotable, readEntry, unitLabel, vatRowKeys, type EntryErrors } from '@/lib/shadow'
import { toast } from '@/lib/toast'

/**
 * An accountant's return (EXTERNAL filing) next to the app's own figures for the period, and the two
 * ways to record the accountant's: upload their return for Claude to read, or type the figures.
 */
const props = defineProps<{ filingId: string }>()

const comparison = useResource(() => unwrap(api.GET('/api/v1/filings/{id}/shadow', { params: { path: { id: props.filingId } } })))
watch(
  () => props.filingId,
  () => {
    editing.value = false
    lastReading.value = null
    void comparison.reload()
  },
)
const c = computed(() => comparison.data.value)

// ---- the table -----------------------------------------------------------------------------------

const showAll = ref(false)
const rows = computed(() => (c.value ? comparisonRows(c.value) : []))
const notable = computed(() => rows.value.filter(isNotable))
const shownRows = computed(() => (showAll.value ? rows.value : notable.value))
const unit = computed(() => (c.value ? unitLabel(c.value.unit) : ''))

function signed(n: number): string {
  if (n === 0) return ''
  return `${n > 0 ? '+' : '−'}${formatNumberHuf(Math.abs(n))}`
}

// ---- the accountant's recording ------------------------------------------------------------------

/** A document that yielded no figures (a wrong period, a receipt) leaves nothing recorded to compare. */
const recorded = computed(() => {
  const a = c.value?.accountant
  return a && Object.keys(a.figures).length ? a : null
})
const aiRead = computed(() => recorded.value?.verification === 'AI_UNVERIFIED')
/** The reading of the document just uploaded here; a stored unchecked reading's problems show too. */
const lastReading = ref<NonNullable<ShadowComparison['accountant']>['reading'] | null>(null)
const reading = computed(() => lastReading.value ?? (aiRead.value ? (c.value?.accountant?.reading ?? null) : null))

function paymentText(p: PaymentSignal): string {
  return t(`filings.shadow.payment.${p.status}`, {
    tax: taxType[p.taxType],
    paid: formatHuf(p.paid ?? 0),
    payable: formatHuf(p.shadowPayable),
    date: formatDate(p.paidOn ?? p.dueDate),
  })
}
const paymentIcon = { MATCH: CircleCheck, DIFFERENCE: TriangleAlert, NOT_FOUND: SearchX, NOT_DUE: Clock } as const

function changed(next: ShadowComparison) {
  comparison.data.value = next
  void refreshInbox()
}

// ---- upload --------------------------------------------------------------------------------------

const picker = ref<HTMLInputElement>()
const upload = useAction(async (file: File) => {
  const form = new FormData()
  form.append('file', file, file.name)
  const next = await postForm<ShadowComparison>(`/api/v1/filings/${props.filingId}/accountant-figures/document`, form)
  lastReading.value = next.accountant?.reading ?? null
  editing.value = false
  changed(next)
  if (lastReading.value?.applied) toast(t('filings.shadow.read'))
})

function picked(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) void upload.run(file)
}

// ---- typing the accountant's figures -------------------------------------------------------------

const editing = ref(false)
const keys = ref<string[]>([])
const values = ref<Record<string, string>>({})
const submissionRef = ref('')
const errors = ref<EntryErrors>({})
const addRow = ref('')

function openEntry() {
  const current = c.value
  if (!current) return
  const filed = current.accountant?.figures ?? {}
  keys.value = entryKeys(current)
  values.value = Object.fromEntries(keys.value.map((k) => [k, filed[k] === undefined ? '' : amountInput(filed[k])]))
  submissionRef.value = current.accountant?.submissionRef ?? ''
  errors.value = {}
  save.error.value = null
  editing.value = true
  void nextTick(() => document.getElementById(`shadow-${keys.value[0]}`)?.focus())
}

/** VAT rows 01–86 not in the form yet, named where the app knows the row. */
const rowOptions = computed<SelectOption[]>(() => {
  const taken = new Set(keys.value.map((k) => k.split('.')[0]))
  const names = vatRowLabel as Record<string, string | undefined>
  return Array.from({ length: 86 }, (_, i) => String(i + 1).padStart(2, '0'))
    .filter((row) => !taken.has(row))
    .map((row) => ({ value: row, label: names[row] ? `${row} · ${names[row]}` : row }))
})

watch(addRow, (row) => {
  if (!row) return
  const added = vatRowKeys(row)
  keys.value = [...keys.value, ...added].sort(compareKeys)
  for (const k of added) values.value[k] = ''
  addRow.value = ''
  void nextTick(() => document.getElementById(`shadow-${added[0]}`)?.focus())
})

function setValue(key: string, value: string) {
  values.value[key] = value
   
  delete errors.value[key]
}

const save = useAction(async () => {
  const current = c.value
  if (!current) return
  const entry = readEntry(values.value, current.requiredFigures, current.kind)
  errors.value = entry.errors
  const firstError = keys.value.find((k) => entry.errors[k])
  if (firstError) {
    document.getElementById(`shadow-${firstError}`)?.focus()
    return
  }
  const next = await unwrap(
    api.PUT('/api/v1/filings/{id}/accountant-figures', {
      params: { path: { id: props.filingId }, header: ifMatch(c.value?.accountantFiguresVersion ?? 0) },
      body: { figures: entry.figures, submissionRef: submissionRef.value.trim() || null },
    }),
  )
  editing.value = false
  lastReading.value = null
  changed(next)
  toast(t('filings.shadow.entry.saved'))
})
</script>

<template>
  <section class="panel panel-pad stack shadow" aria-labelledby="shadow-title" data-shadow>
    <div class="head">
      <h2 id="shadow-title" class="with-tip">
        {{ t('filings.shadow.title') }}
        <InfoTip :text="t('filings.shadow.info')" :label="t('common.moreInfo', { label: t('filings.shadow.title') })" />
      </h2>
      <StatusChip v-if="c" v-bind="shadowStatus[c.status]" data-shadow-status />
    </div>

    <AsyncState :loading="comparison.loading.value" :error="comparison.error.value" :has-data="!!c" :skeleton-rows="3" @retry="comparison.reload">
      <div v-if="c" class="stack">
        <p v-if="c.status === 'CANNOT_COMPUTE'" class="small secondary">{{ t('filings.shadow.cannotCompute') }}</p>

        <div class="source small">
          <template v-if="recorded">
            <VerificationBadge v-if="aiRead" verification="AI_UNVERIFIED" />
            <span class="secondary">{{ aiRead ? t('filings.shadow.readFrom') : t('filings.shadow.typed') }} · {{ formatDateTime(recorded.recordedAt) }}</span>
          </template>
          <span v-else class="secondary">{{ t('filings.shadow.nothingYet') }}</span>
          <RouterLink v-if="c.accountant?.documentId != null" :to="paths.document(c.accountant.documentId)">{{ t('filings.shadow.document') }}</RouterLink>
        </div>

        <div v-if="recorded && rows.length" class="stack-sm">
          <div class="table-wrap">
            <table class="table compare">
              <caption class="sr-only">{{ t('filings.shadow.caption', { unit }) }}</caption>
              <thead>
                <tr>
                  <th scope="col">{{ t('filings.shadow.figure') }}</th>
                  <th scope="col" class="n">{{ t('filings.shadow.app') }}</th>
                  <th scope="col" class="n">{{ t('filings.shadow.accountant') }}</th>
                  <th scope="col" class="n diff-col">{{ t('filings.shadow.difference') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in shownRows" :key="r.key" :class="{ differs: !!r.difference, missing: r.missing }" :data-figure="r.key">
                  <th scope="row" class="fig">
                    <abbr v-if="figureHint(r.key, c.kind)" :title="figureHint(r.key, c.kind) ?? undefined">{{ figureShort(r.key, c.kind) }}</abbr>
                    <template v-else>{{ figureShort(r.key, c.kind) }}</template>
                  </th>
                  <td class="n num">{{ formatNumberHuf(r.app) }}</td>
                  <td class="n num">
                    <span v-if="r.accountant === null" class="muted xs">{{ t('filings.shadow.notRecorded') }}</span>
                    <template v-else>{{ formatNumberHuf(r.accountant) }}</template>
                    <span v-if="r.difference" class="diff inline-diff">{{ signed(r.difference) }}</span>
                  </td>
                  <td class="n num diff diff-col">{{ r.difference ? signed(r.difference) : '' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="table-foot xs muted">
            <span>{{ t('filings.shadow.inUnit', { unit }) }}</span>
            <button v-if="rows.length > notable.length" type="button" class="link-button" :aria-expanded="showAll" @click="showAll = !showAll">
              {{ showAll ? t('filings.shadow.showLess') : t('filings.shadow.showAll', { count: rows.length }) }}
            </button>
          </div>
        </div>

        <ul v-if="c.payments.length" class="payments small">
          <li v-for="p in c.payments" :key="p.taxType" :class="`pay-${p.status}`">
            <component :is="paymentIcon[p.status]" :size="16" aria-hidden="true" />
            <span>{{ paymentText(p) }}</span>
          </li>
        </ul>

        <div v-if="reading && reading.problems.length" class="notice notice-warning" role="status" data-reading-problems>
          <TriangleAlert :size="18" aria-hidden="true" />
          <div>
            <p class="strong">{{ reading.applied ? t('filings.shadow.gaps') : t('filings.shadow.notApplied') }}</p>
            <ul class="problems small">
              <li v-for="(p, i) in reading.problems" :key="i">{{ serverText(p.message) }}</li>
            </ul>
          </div>
        </div>
        <p v-if="upload.error.value" class="field-error" role="alert">{{ upload.error.value }}</p>

        <form v-if="editing" class="entry stack" novalidate @submit.prevent="save.run()">
          <h3 class="with-tip">
            {{ t('filings.shadow.entry.title') }}
            <InfoTip :text="t('filings.shadow.entry.info', { unit })" :label="t('common.moreInfo', { label: t('filings.shadow.entry.title') })" />
          </h3>
          <div class="form-grid">
            <template v-for="item in entryItems(keys, c.kind)" :key="item.key">
              <p v-if="item.heading" class="row-heading small" aria-hidden="true">{{ item.heading }}</p>
              <FormField :id="`shadow-${item.key}`" :label="item.label" :label-prefix="item.labelPrefix" size="half" :error="errors[item.key]">
                <template #default="f">
                  <AmountInput
                    :id="f.id"
                    :model-value="values[item.key] ?? ''"
                    :suffix="unit"
                    :invalid="f.invalid"
                    :describedby="f.describedby"
                    @update:model-value="setValue(item.key, $event)"
                  />
                </template>
              </FormField>
            </template>
            <FormField v-if="c.kind === 'VAT_RETURN'" id="shadow-add-row" :label="t('filings.shadow.entry.addRow')" size="short">
              <template #default="f">
                <FormSelect :id="f.id" v-model="addRow" :options="rowOptions" :placeholder="t('filings.shadow.entry.addRowChoose')" :describedby="f.describedby" />
              </template>
            </FormField>
            <FormField id="shadow-ref" :label="t('filings.shadow.entry.submissionRef')" size="short">
              <template #default="f">
                <input :id="f.id" v-model="submissionRef" class="input mono" autocomplete="off" spellcheck="false" maxlength="64" :aria-describedby="f.describedby" />
              </template>
            </FormField>
          </div>
          <p v-if="save.error.value" class="field-error" role="alert">{{ save.error.value }}</p>
          <ReloadLatest v-if="save.stale.value" @reload="comparison.reload" />
          <div class="row">
            <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">
              {{ save.pending.value ? t('common.saving') : t('filings.shadow.entry.save') }}
            </button>
            <button type="button" class="btn btn-ghost btn-sm" @click="editing = false">{{ t('common.cancel') }}</button>
          </div>
        </form>

        <div v-else class="row actions">
          <button type="button" class="btn btn-sm" :disabled="upload.pending.value" @click="picker?.click()">
            <FileUp :size="16" aria-hidden="true" />
            {{ upload.pending.value ? t('filings.shadow.uploading') : t('filings.shadow.upload') }}
          </button>
          <InfoTip :text="t('filings.shadow.uploadInfo')" :label="t('common.moreInfo', { label: t('filings.shadow.upload') })" />
          <button type="button" class="btn btn-sm" :class="{ 'btn-primary': aiRead }" :disabled="upload.pending.value" @click="openEntry">
            <PencilLine :size="16" aria-hidden="true" />
            {{ aiRead ? t('filings.shadow.check') : t('filings.shadow.type') }}
          </button>
          <input ref="picker" type="file" class="sr-only" tabindex="-1" aria-hidden="true" accept="application/pdf,.pdf,image/*" @change="picked" />
        </div>
      </div>
    </AsyncState>
  </section>
</template>

<style scoped>
/* The table's narrow layout follows the section's own width. */
.shadow {
  container-type: inline-size;
}

.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-2);
  flex-wrap: wrap;
}

.with-tip {
  display: flex;
  align-items: center;
  gap: var(--s-1);
}

h3.with-tip {
  font-size: var(--t-base);
}

.source {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--s-1) var(--s-2);
}

.compare .fig {
  min-width: 9rem;
  font-weight: 500;
}

.compare tr.differs th,
.compare tr.differs td {
  background: var(--danger-soft);
}

.compare tr.differs .diff {
  color: var(--danger);
  font-weight: 600;
}

.compare abbr {
  text-decoration: none;
}

/* Narrow: the difference moves under the accountant's figure instead of a column of its own. */
.inline-diff {
  display: none;
}

@container (max-width: 26rem) {
  .compare .diff-col {
    display: none;
  }

  .inline-diff {
    display: block;
    font-size: var(--t-xs);
  }

  .compare th,
  .compare td {
    padding-inline: var(--s-2);
  }
}

.table-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-2);
}

.payments {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  margin: 0;
  padding: 0;
  list-style: none;
}

.payments li {
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
  color: var(--ink-2);
}

.payments svg {
  flex-shrink: 0;
  margin-top: 0.125rem;
}

.pay-MATCH svg {
  color: var(--success);
}

.payments li.pay-DIFFERENCE {
  color: var(--danger);
}

.pay-NOT_FOUND svg,
.pay-NOT_DUE svg {
  color: var(--ink-3);
}

.problems {
  margin: var(--s-1) 0 0;
  padding-left: var(--s-4);
}

.row-heading {
  margin-top: var(--s-2);
  margin-bottom: calc(-1 * var(--s-2));
  color: var(--ink-2);
  font-weight: 600;
}

.entry {
  padding-top: var(--s-4);
  border-top: 1px solid var(--line);
}

.actions {
  gap: var(--s-2);
}
</style>
