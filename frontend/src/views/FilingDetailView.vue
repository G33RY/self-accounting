<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { ifMatch } from '@/api/etag'
import { computed, nextTick, ref, useId, watch } from 'vue'
import { useRouter } from 'vue-router'
import { CircleCheck, FileText, Send, TriangleAlert, Wallet, X } from '@lucide/vue'
import { api, postForm, unwrap } from '@/api/client'
import type { Filing, FilingDetail, FilingState } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import CopyField from '@/components/CopyField.vue'
import InfoTip from '@/components/InfoTip.vue'
import IssueList from '@/components/IssueList.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import ApprovePanel from '@/components/filing/ApprovePanel.vue'
import CapitalAssetPanel from '@/components/filing/CapitalAssetPanel.vue'
import ContributionsResult from '@/components/filing/ContributionsResult.vue'
import FilingGuide from '@/components/filing/FilingGuide.vue'
import HipaAdvancePanel from '@/components/filing/HipaAdvancePanel.vue'
import HipaResult from '@/components/filing/HipaResult.vue'
import NavSubmissionPanel from '@/components/filing/NavSubmissionPanel.vue'
import ShadowCompare from '@/components/filing/ShadowCompare.vue'
import VatCarryForward from '@/components/filing/VatCarryForward.vue'
import VatReturnResult from '@/components/filing/VatReturnResult.vue'
import VerificationBadge from '@/components/invoice/VerificationBadge.vue'
import { t, tn } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { amountInput, daysUntil, formatDate, formatDateTime, formatDeadlineDay, formatHuf, formatPeriod, formatRelativeDay, hufMoney, parseAmount, serverText, todayIso, toNumber } from '@/lib/format'
import { explainProvisional, filingState, filingTitle, isExternal, showsPayable } from '@/lib/labels'
import { refreshInbox } from '@/lib/inbox'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const props = defineProps<{ id: string }>()

/** The server's own limit on the receipt number (FilingService.MAX_SUBMISSION_REF). */
const SUBMISSION_REF_MAX = 64
/** The guide is answered only once the return is approved (FilingGuides.GUIDED on the server). */
const GUIDED: readonly FilingState[] = ['APPROVED', 'SUBMITTED', 'ACCEPTED']
/** Longer lists of input invoices fold away, except the unchecked ones. */
const INVOICES_SHOWN = 8

const filing = useResource(() => unwrap(api.GET('/api/v1/filings/{id}', { params: { path: { id: props.id } } })))
const versions = useResource(() => unwrap(api.GET('/api/v1/filings/{id}/versions', { params: { path: { id: props.id } } })))
const guide = useResource(() => unwrap(api.GET('/api/v1/filings/{id}/guide', { params: { path: { id: props.id } } })), { immediate: false })

watch(
  () => props.id,
  () => {
    void filing.reload()
    void versions.reload()
  },
)

const f = computed(() => filing.data.value)
/** The NAV panel reports whether NAV filed the return (null: not yet known); then nothing is left to file by hand. */
const navFiled = ref<boolean | null>(null)
const guided = computed(() => !!f.value && GUIDED.includes(f.value.state))

watch(
  () => (guided.value ? `${f.value?.id}-${f.value?.state}` : null),
  (key) => {
    guide.data.value = undefined
    if (key) void guide.reload()
  },
  { immediate: true },
)

const inputs = computed(() => {
  const all = f.value?.inputInvoices ?? []
  const unverifiedIds = new Set(f.value?.unverifiedInvoiceIds ?? [])
  const unverified = all.filter((i) => unverifiedIds.has(i.id))
  const rest = all.filter((i) => !unverifiedIds.has(i.id))
  const collapse = all.length > INVOICES_SHOWN
  return { all, unverified, rest, collapse, shown: collapse ? unverified : [...unverified, ...rest] }
})

/**
 * "Invoice {number}" / "{number} számla" split around the number, so the number can be kept on one
 * line: an invoice number broken at a hyphen reads as two.
 */
const invoiceRef = computed(() => {
  const mark = '\u0000'
  const [before = '', after = ''] = t('common.invoiceRef', { number: mark }).split(mark)
  return { before, after }
})
const title = computed(() =>
  f.value
    ? t('filings.detail.title', { kind: filingTitle(f.value), period: formatPeriod(f.value.periodStart, f.value.periodEnd) })
    : t('common.routes.filing'),
)
const blockingCount = computed(() => f.value?.issues.filter((i) => i.blocking).length ?? 0)
/** A blocking issue leaves the return without figures (also an accountant's period the app cannot compute): none is shown. */
const uncomputed = computed(() => !!f.value && (!showsPayable(f.value.state) || blockingCount.value > 0))
// Nothing to mark as paid when the filing has no payable amount.
const canPay = computed(
  () => !!f.value && ['APPROVED', 'SUBMITTED', 'ACCEPTED'].includes(f.value.state) && !f.value.paidAt && (toNumber(f.value.payableHuf) ?? 0) > 0,
)
/** NAV submission starts at approval, for the VAT return of the app's own periods; a replaced version has nothing more to send. */
const NAV_STATES: readonly FilingState[] = ['APPROVED', 'SUBMITTED', 'ACCEPTED', 'REJECTED']
const showNav = computed(() => !!f.value && f.value.kind === 'VAT_RETURN' && NAV_STATES.includes(f.value.state))
/** Filing by hand applies: no NAV panel, or it said NAV did not file the return. Unknown shows neither path. */
const byHand = computed(() => !showNav.value || navFiled.value === false)

/** What to do now about a return whose deadline has passed and that is not filed yet; null when there is nothing to say. */
const overdueStep = computed(() => {
  const current = f.value
  if (!current?.deadline || current.submittedAt || navFiled.value || daysUntil(current.deadline) >= 0) return null
  const late = t('filings.detail.overdue.late')
  switch (current.state) {
    case 'BLOCKED':
      return t('filings.detail.overdue.blocked', { late })
    case 'DRAFT':
    case 'AWAITING_APPROVAL':
      return t('filings.detail.overdue.approve', { late })
    case 'APPROVED':
      return t('filings.detail.overdue.file', { late })
    default:
      return null
  }
})
/** The deadline passed and the return is neither filed nor the accountant's: shown red, and said to be overdue. */
const deadlineMissed = computed(() => !!f.value?.deadline && daysUntil(f.value.deadline) < 0 && !f.value.submittedAt && !isExternal(f.value.state))
// A shadow's payments were the accountant's to instruct.
const showPayments = computed(() => !!f.value && f.value.payments.length > 0 && f.value.state !== 'SUPERSEDED' && f.value.state !== 'EXTERNAL')

function update(next: Filing, message: string) {
  const current = filing.data.value
  // Approving, submitting or paying answers the plain filing; a version's input invoices never change.
  filing.data.value = {
    ...next,
    inputInvoices: current?.inputInvoices ?? [],
    unverifiedInvoiceIds: current?.unverifiedInvoiceIds ?? [],
  } satisfies FilingDetail
  void versions.reload()
  void refreshInbox()
  toast(message)
}

async function onApproved(next: Filing) {
  update(next, t('filings.detail.approved'))
  await nextTick()
  document.getElementById('payment-title')?.focus()
}

const submissionRef = ref('')
const refInput = ref<HTMLInputElement | null>(null)
const refError = ref<string | null>(null)
const refId = useId()
const refHelp = useId()
const refErrorId = useId()

const receipt = ref<File | null>(null)
const receiptInput = ref<HTMLInputElement | null>(null)
const receiptError = ref<string | null>(null)
const receiptId = useId()
const receiptHelp = useId()
const receiptErrorId = useId()

// Some systems give a PDF no type; its name is the only clue then. The server checks it again.
function isPdf(file: File): boolean {
  return file.type === 'application/pdf' || (file.type === '' && file.name.toLowerCase().endsWith('.pdf'))
}

function pickReceipt(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] ?? null
  receiptError.value = null
  if (file && !isPdf(file)) {
    receiptError.value = t('filings.detail.submission.receiptNotPdf')
    receipt.value = null
    input.value = ''
    return
  }
  receipt.value = file
}

function clearReceipt() {
  receipt.value = null
  receiptError.value = null
  if (receiptInput.value) {
    receiptInput.value.value = ''
    receiptInput.value.focus()
  }
}

function validateRef(value: string): string | null {
  if (!value) return t('filings.detail.submission.submissionRefRequired')
  if (value.length > SUBMISSION_REF_MAX) return t('filings.detail.submission.submissionRefTooLong', { max: SUBMISSION_REF_MAX })
  return null
}

const submit = useAction(async () => {
  const value = submissionRef.value.trim()
  refError.value = validateRef(value)
  if (refError.value) {
    refInput.value?.focus()
    return
  }
  const form = new FormData()
  form.append('submissionRef', value)
  if (receipt.value) form.append('receipt', receipt.value, receipt.value.name)
  const next = await postForm<Filing>(`/api/v1/filings/${props.id}/mark-submitted`, form, { ifMatch: based().rowVersion })
  submissionRef.value = ''
  receipt.value = null
  update(next, t('filings.detail.markedSubmitted'))
  await nextTick()
  document.getElementById('status-title')?.focus()
})

const result = useAction(async (accepted: boolean) => {
  const next = await unwrap(api.POST('/api/v1/filings/{id}/mark-result', { params: { path: { id: props.id }, header: ifMatch(based().rowVersion) }, body: { accepted } }))
  update(next, accepted ? t('filings.detail.markedAccepted') : t('filings.detail.markedRejected'))
})

const paidAmount = ref('')
const paidId = useId()
const paidHelp = useId()
watch(
  f,
  (v) => {
    if (v && !paidAmount.value) paidAmount.value = v.payableHuf != null ? amountInput(Math.round(toNumber(v.payableHuf) ?? 0)) : ''
  },
  { immediate: true },
)
const paidValue = computed(() => {
  const n = parseAmount(paidAmount.value)
  if (n === null) return null
  return Number.isFinite(n) && n >= 0 ? n : NaN
})
const pay = useAction(async () => {
  if (Number.isNaN(paidValue.value)) throw new Error(t('filings.detail.invalidAmount'))
  const next = await unwrap(
    api.POST('/api/v1/filings/{id}/mark-paid', { params: { path: { id: props.id }, header: ifMatch(based().rowVersion) }, body: { amountHuf: paidValue.value === null ? null : hufMoney(paidValue.value) } }),
  )
  update(next, t('filings.detail.markedPaid'))
})

function approvedText(at: string, via: string | null | undefined) {
  const when = formatDateTime(at)
  if (via === 'WEB') return t('filings.detail.submission.viaWeb', { when })
  if (via === 'TELEGRAM') return t('filings.detail.submission.viaTelegram', { when })
  return via ? t('filings.detail.submission.viaOther', { when, via }) : when
}

/** The filing on screen, which a write is based on: the server refuses the write when it changed since (D6). */
function based(): Filing {
  const current = f.value
  if (!current) throw new Error(t('common.errors.unknown'))
  return current
}

function reload() {
  void filing.reload()
  void versions.reload()
}

const router = useRouter()
/** The HIPA advance is asked on the yearly HIPA return it belongs to, while that return can still change. */
const hipaYear = computed(() => (f.value?.kind === 'HIPA' && f.value.state !== 'SUPERSEDED' && f.value.state !== 'EXTERNAL' ? Number(f.value.periodStart.slice(0, 4)) : null))

/** The capital asset questions are asked on a VAT return while it can still change. */
const assetQuestions = computed(() => f.value?.kind === 'VAT_RETURN' && f.value.state !== 'SUPERSEDED' && f.value.state !== 'EXTERNAL')

/** A recorded advance or capital asset answer makes a new version of the return: open it, or reload when nothing changed. */
async function onRecalculated() {
  await versions.reload()
  const all = versions.data.value ?? []
  const newest = [...all].sort((a, b) => b.version - a.version)[0]
  if (newest && newest.id !== props.id) await router.replace(paths.filing(newest.id))
  else void filing.reload()
}
</script>

<template>
  <div>
    <PageHeader :title="title" :back="paths.filings" :back-label="t('common.nav.filings')">
      <div v-if="f" class="row meta">
        <StatusChip v-bind="filingState[f.state]" />
        <span>{{ t('filings.version', { version: f.version }) }}</span>
        <span v-if="f.deadline" :class="{ overdue: deadlineMissed }">
          <template v-if="f.submittedAt">{{ t('filings.detail.deadlineSubmitted', { date: formatDate(f.deadline), submitted: formatDate(todayIso(new Date(f.submittedAt))) }) }}</template>
          <template v-else-if="deadlineMissed">{{ formatDeadlineDay(f.deadline, todayIso(), { sentenceStart: true }) }}</template>
          <template v-else>{{ t('filings.detail.deadlineRelative', { date: formatDate(f.deadline), relative: formatRelativeDay(f.deadline) }) }}</template>
        </span>
      </div>
    </PageHeader>

    <AsyncState :loading="filing.loading.value" :error="filing.error.value" :has-data="!!f" :skeleton-rows="6" @retry="reload">
      <div v-if="f" class="layout" :class="{ blocked: f.state === 'BLOCKED' }">
        <div class="main stack-lg">
          <div v-if="overdueStep" class="notice notice-danger" data-overdue-next>
            <p>{{ overdueStep }}</p>
          </div>
          <div v-if="f.state === 'SUPERSEDED'" class="notice notice-info">
            <p>{{ t('filings.detail.superseded') }}</p>
          </div>
          <div v-if="f.state === 'EXTERNAL'" class="notice notice-info">
            <p>
              <strong>{{ t('filings.detail.externalTitle') }}</strong> {{ t('filings.detail.externalBody') }}
              <RouterLink :to="paths.settingsFilingStart">{{ t('filings.detail.externalLink') }}</RouterLink>
            </p>
          </div>
          <ShadowCompare v-if="f.state === 'EXTERNAL'" :filing-id="f.id" />
          <div v-if="f.revisesFilingId" class="notice notice-info">
            <p>
              <strong>{{ t('filings.detail.revisionTitle') }}</strong>
              <InfoTip :text="t('filings.detail.revisionBody')" :label="t('filings.detail.revisionLabel')" />
              <RouterLink :to="paths.filing(f.revisesFilingId)">{{ t('filings.detail.revisionLink') }}</RouterLink>
            </p>
          </div>
          <div v-if="!f.required" class="notice notice-info">
            <p>{{ t('filings.detail.notRequired') }}</p>
          </div>

          <section v-if="f.issues.length" id="issues" aria-labelledby="issues-title" class="stack-sm">
            <h2 id="issues-title" class="with-tip">
              <template v-if="blockingCount">
                {{ tn('filings.detail.blocked', blockingCount) }}
                <InfoTip :text="t('filings.detail.blockedHelp')" :label="t('filings.detail.blockedHelpLabel')" />
              </template>
              <template v-else>{{ t('filings.detail.warnings') }}</template>
            </h2>
            <IssueList :issues="f.issues" />
          </section>

          <HipaAdvancePanel v-if="hipaYear !== null" :key="hipaYear" :year="hipaYear" @recalculated="onRecalculated" />
          <CapitalAssetPanel v-if="assetQuestions" :key="f.id" :filing-id="f.id" @recalculated="onRecalculated" />

          <div v-if="f.provisionalInputs.length && f.state !== 'AWAITING_APPROVAL'" class="notice notice-warning">
            <TriangleAlert :size="18" aria-hidden="true" />
            <p><strong>{{ t('filings.provisionalLabel') }}</strong> {{ f.provisionalInputs.map(explainProvisional).join('; ') }}.</p>
          </div>

          <NavSubmissionPanel v-if="showNav" :filing="f" @changed="reload" @reload="reload" @filed="navFiled = $event" />

          <ApprovePanel v-if="f.state === 'AWAITING_APPROVAL'" :filing="f" @approved="onApproved" @reload="reload" />

          <section v-if="guided && byHand" id="guide" class="panel panel-pad stack" aria-labelledby="guide-title">
            <h2 id="guide-title" tabindex="-1">{{ t('filings.guide.title') }}</h2>
            <AsyncState :loading="guide.loading.value" :error="guide.error.value" :has-data="!!guide.data.value" :skeleton-rows="4" @retry="guide.reload">
              <FilingGuide v-if="guide.data.value" :guide="guide.data.value" :xml-file-name="`${guide.data.value.form}-${f.periodStart}-v${f.version}.xml`" />
            </AsyncState>
          </section>

          <section aria-labelledby="rows-title" class="panel panel-pad stack">
            <h2 id="rows-title">{{ t('filings.detail.rowsTitle') }}</h2>
            <p v-if="uncomputed" class="small secondary">{{ t('filings.detail.rowsBlocked') }}</p>
            <VatReturnResult v-else-if="f.kind === 'VAT_RETURN'" :result="f.result" />
            <ContributionsResult v-else-if="f.kind === 'CONTRIBUTIONS_2658'" :result="f.result" />
            <HipaResult v-else-if="f.kind === 'HIPA'" :result="f.result" />
          </section>

          <section v-if="inputs.all.length" class="panel" aria-labelledby="inputs-title" data-inputs>
            <div class="panel-pad stack-sm inputs-head">
              <h2 id="inputs-title">{{ t('filings.detail.inputs.title') }}</h2>
              <p v-if="inputs.unverified.length && !uncomputed" class="notice notice-warning" data-unverified-warning>
                <TriangleAlert :size="18" aria-hidden="true" />
                <span>{{ tn('filings.detail.inputs.unverified', inputs.unverified.length) }}</span>
              </p>
            </div>
            <ul v-if="inputs.shown.length" class="rows">
              <li v-for="inv in inputs.shown" :key="inv.id">
                <RouterLink :to="paths.invoice(inv.id)" class="row-link">
                  <div class="row-main">
                    <div class="row-title">
                      <template v-if="inv.invoiceNumber">{{ invoiceRef.before }}<span class="invoice-number">{{ inv.invoiceNumber }}</span>{{ invoiceRef.after }}</template>
                      <template v-else>{{ t('common.invoiceRefId') }}</template>
                    </div>
                    <div class="row-meta">{{ inv.supplierName ?? t('filings.detail.inputs.noPartner') }}</div>
                  </div>
                  <div class="row-end end-stack">
                    <Money :value="inv.grossAmount" :currency="inv.currency" class="small" />
                    <VerificationBadge :verification="inv.verification" />
                  </div>
                </RouterLink>
              </li>
            </ul>
            <details v-if="inputs.collapse" class="more">
              <summary class="small panel-pad">
                {{ inputs.unverified.length ? t('filings.detail.inputs.others', { count: inputs.rest.length }) : t('filings.detail.inputs.all', { count: inputs.rest.length }) }}
              </summary>
              <ul class="rows">
                <li v-for="inv in inputs.rest" :key="inv.id">
                  <RouterLink :to="paths.invoice(inv.id)" class="row-link">
                    <div class="row-main">
                      <div class="row-title">
                      <template v-if="inv.invoiceNumber">{{ invoiceRef.before }}<span class="invoice-number">{{ inv.invoiceNumber }}</span>{{ invoiceRef.after }}</template>
                      <template v-else>{{ t('common.invoiceRefId') }}</template>
                    </div>
                      <div class="row-meta">{{ inv.supplierName ?? t('filings.detail.inputs.noPartner') }}</div>
                    </div>
                    <div class="row-end end-stack">
                      <Money :value="inv.grossAmount" :currency="inv.currency" class="small" />
                      <VerificationBadge :verification="inv.verification" />
                    </div>
                  </RouterLink>
                </li>
              </ul>
            </details>
          </section>
        </div>

        <aside class="side stack-lg" :aria-label="t('filings.detail.sideLabel')">
          <section id="payment" class="panel panel-pad stack" aria-labelledby="payment-title">
            <h2 id="payment-title" tabindex="-1">{{ t('filings.detail.payment.title') }}</h2>
            <p v-if="uncomputed">{{ tn('filings.detail.payment.blocked', blockingCount) }}</p>
            <template v-else>
            <p class="payable"><Money :value="f.payableHuf" /></p>
            <p v-if="f.paidAt" class="notice notice-success">
              <CircleCheck :size="18" aria-hidden="true" />
              <span>{{ t('filings.detail.payment.paidOn', { when: formatDateTime(f.paidAt) }) }}<template v-if="f.paidHuf != null">: <Money :value="f.paidHuf" /></template></span>
            </p>
            <p v-else-if="!toNumber(f.payableHuf)" class="small secondary">{{ t('filings.detail.payment.nothingDue') }}</p>
            <VatCarryForward v-if="f.kind === 'VAT_RETURN'" :result="f.result" :period-end="f.periodEnd" />

            <template v-if="showPayments">
              <p v-if="f.state === 'AWAITING_APPROVAL' || f.state === 'DRAFT'" class="small secondary">
                {{ t('filings.detail.payment.afterApproval') }}
              </p>
              <div v-for="p in f.payments" :key="`${p.label.key}-${p.account}`" class="payment">
                <h3>{{ serverText(p.label.message) }}</h3>
                <CopyField :label="t('filings.detail.payment.amount')" :value="String(Math.round(p.amountHuf))" :display="formatHuf(p.amountHuf)" />
                <CopyField :label="t('filings.detail.payment.account')" :value="p.account.replace(/[\s-]/g, '')" :display="p.account" />
                <CopyField v-if="p.reference" :label="t('filings.detail.payment.reference')" :value="p.reference" />
                <p v-else class="notice notice-warning">{{ t('filings.detail.payment.referenceMissing') }}</p>
              </div>
            </template>
            </template>

            <form v-if="canPay" class="stack-sm" @submit.prevent="pay.run()">
              <div class="field">
                <label :for="paidId">{{ t('filings.detail.payment.paidAmount') }}</label>
                <input
                  :id="paidId"
                  v-model="paidAmount"
                  class="input num"
                  inputmode="numeric"
                  autocomplete="off"
                  :aria-describedby="paidHelp"
                  :aria-invalid="Number.isNaN(paidValue)"
                />
                <p :id="paidHelp" class="hint">{{ t('filings.detail.payment.paidAmountHint') }}</p>
              </div>
              <p v-if="pay.error.value" class="field-error" role="alert">{{ pay.error.value }}</p>
              <ReloadLatest v-if="pay.stale.value" @reload="reload" />
              <button type="submit" class="btn" :disabled="pay.pending.value">
                <Wallet :size="18" aria-hidden="true" />
                {{ pay.pending.value ? t('common.saving') : t('filings.detail.payment.markPaid') }}
              </button>
            </form>
          </section>

          <section class="panel panel-pad stack" aria-labelledby="status-title">
            <h2 id="status-title" tabindex="-1">{{ t('filings.detail.submission.title') }}</h2>
            <dl class="kv small">
              <dt>{{ t('filings.detail.submission.approvedAt') }}</dt>
              <dd>{{ f.approvedAt ? approvedText(f.approvedAt, f.approvedVia) : t('filings.detail.submission.notYet') }}</dd>
              <dt>{{ t('filings.detail.submission.submittedAt') }}</dt>
              <dd>{{ f.submittedAt ? formatDateTime(f.submittedAt) : t('filings.detail.submission.notYet') }}</dd>
              <template v-if="f.submissionRef && (navFiled || byHand)">
                <dt>{{ navFiled ? t('filings.nav.processingId') : t('filings.detail.submission.submissionRef') }}</dt>
                <dd class="token mono">{{ f.submissionRef }}</dd>
              </template>
              <!-- Once NAV filed it, the NAV panel above lists its receipt with the sent XML. -->
              <template v-if="f.receiptDocumentId != null && byHand">
                <dt>{{ t('filings.detail.submission.receiptDocument') }}</dt>
                <dd>
                  <RouterLink :to="paths.document(f.receiptDocumentId)">{{ t('filings.detail.submission.receiptLink') }}</RouterLink>
                </dd>
              </template>
              <dt>{{ t('filings.detail.submission.calculatedAt') }}</dt>
              <dd>{{ formatDateTime(f.createdAt) }}</dd>
            </dl>

            <form v-if="f.state === 'APPROVED' && byHand" class="stack-sm" novalidate @submit.prevent="submit.run()">
              <p class="small secondary">
                <a href="#guide">{{ t('filings.detail.submission.guideLink') }}</a>
              </p>
              <div class="field">
                <label :for="refId">{{ t('filings.detail.submission.submissionRef') }}</label>
                <input
                  :id="refId"
                  ref="refInput"
                  v-model="submissionRef"
                  class="input mono"
                  autocomplete="off"
                  spellcheck="false"
                  required
                  aria-required="true"
                  :aria-invalid="!!refError"
                  :aria-describedby="refError ? `${refErrorId} ${refHelp}` : refHelp"
                  @input="refError = null"
                />
                <p v-if="refError" :id="refErrorId" class="field-error" role="alert">{{ refError }}</p>
                <p :id="refHelp" class="hint">{{ t('filings.detail.submission.submissionRefHint') }}</p>
              </div>
              <div class="field">
                <label :for="receiptId">{{ t('filings.detail.submission.receipt') }}</label>
                <input
                  :id="receiptId"
                  ref="receiptInput"
                  type="file"
                  accept="application/pdf,.pdf"
                  class="input file"
                  :aria-invalid="!!receiptError"
                  :aria-describedby="receiptError ? `${receiptErrorId} ${receiptHelp}` : receiptHelp"
                  @change="pickReceipt"
                />
                <p v-if="receiptError" :id="receiptErrorId" class="field-error" role="alert">{{ receiptError }}</p>
                <p :id="receiptHelp" class="hint">{{ t('filings.detail.submission.receiptHint') }}</p>
                <div v-if="receipt" class="row chosen small">
                  <FileText :size="16" aria-hidden="true" />
                  <span class="break">{{ t('filings.detail.submission.receiptChosen', { name: receipt.name }) }}</span>
                  <button type="button" class="btn btn-ghost btn-sm" :aria-label="t('filings.detail.submission.receiptRemoveLabel')" @click="clearReceipt">
                    <X :size="16" aria-hidden="true" />
                    <span aria-hidden="true">{{ t('filings.detail.submission.receiptRemove') }}</span>
                  </button>
                </div>
              </div>
              <p v-if="submit.error.value" class="field-error" role="alert">{{ submit.error.value }}</p>
              <ReloadLatest v-if="submit.stale.value" @reload="reload" />
              <button type="submit" class="btn btn-primary" :disabled="submit.pending.value">
                <Send :size="18" aria-hidden="true" />
                {{ submit.pending.value ? t('common.saving') : t('filings.detail.submission.markSubmitted') }}
              </button>
            </form>

            <div v-if="f.state === 'SUBMITTED'" class="stack-sm">
              <p class="small secondary">{{ t('filings.detail.submission.navAnswer') }}</p>
              <p class="hint">{{ t('filings.detail.submission.navAnswerHint') }}</p>
              <div class="row">
                <button type="button" class="btn" :disabled="result.pending.value" @click="result.run(true)">{{ t('filings.detail.submission.accepted') }}</button>
                <button type="button" class="btn" :disabled="result.pending.value" @click="result.run(false)">{{ t('filings.detail.submission.rejected') }}</button>
              </div>
              <p v-if="result.error.value" class="field-error" role="alert">{{ result.error.value }}</p>
              <ReloadLatest v-if="result.stale.value" @reload="reload" />
            </div>
          </section>

          <section class="panel" aria-labelledby="versions-title">
            <h2 id="versions-title" class="panel-pad versions-title">{{ t('filings.detail.versions.title') }}</h2>
            <AsyncState :loading="versions.loading.value" :error="versions.error.value" :has-data="!!versions.data.value" :skeleton-rows="2" @retry="versions.reload">
              <ol class="rows">
                <li v-for="v in [...(versions.data.value ?? [])].sort((a, b) => b.version - a.version)" :key="v.id">
                  <component
                    :is="v.id === f.id ? 'div' : 'RouterLink'"
                    :to="v.id === f.id ? undefined : paths.filing(v.id)"
                    class="row-link version"
                    :aria-current="v.id === f.id ? 'page' : undefined"
                  >
                    <div class="row-main">
                      <div class="row-title">{{ t('filings.version', { version: v.version }) }}</div>
                      <div v-if="v.id === f.id" class="muted small">{{ t('filings.detail.versions.current') }}</div>
                      <div class="row-meta">{{ formatDateTime(v.createdAt) }}</div>
                    </div>
                    <div class="row-end end-stack">
                      <StatusChip v-bind="filingState[v.state]" />
                      <Money v-if="showsPayable(v.state)" :value="v.payableHuf" class="small" />
                    </div>
                  </component>
                </li>
              </ol>
            </AsyncState>
          </section>
        </aside>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.meta {
  font-size: var(--t-sm);
  color: var(--ink-2);
  gap: var(--s-2) var(--s-3);
}

.overdue {
  color: var(--danger);
  font-weight: 500;
}

.layout {
  display: grid;
  gap: var(--s-6);
}

@media (min-width: 72rem) {
  .layout {
    grid-template-columns: minmax(0, 1.7fr) minmax(18rem, 1fr);
    align-items: start;
  }

  .side {
    position: sticky;
    top: var(--s-5);
  }
}

/*
 * In one column the payment summary comes first, before the lines of the return (after the
 * problems of a blocked return); the other side panels follow the main column. The side column's
 * sections, and a blocked return's main ones, join the page's own column for this.
 */
@media (max-width: 71.99rem) {
  .layout {
    display: flex;
    flex-direction: column;
  }

  .side {
    display: contents;
  }

  #payment {
    order: -1;
  }

  /* A blocked return's problems are the thing to act on, so they come before its payment. */
  .blocked .main {
    display: contents;
  }

  .blocked #issues {
    order: -2;
  }
}

.payable {
  font-size: var(--t-2xl);
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.1;
}

.invoice-number {
  white-space: nowrap;
}

.with-tip {
  display: flex;
  align-items: center;
  gap: var(--s-1);
}

#payment-title:focus,
#status-title:focus,
#guide-title:focus {
  outline: none;
}

.inputs-head {
  padding-bottom: var(--s-3);
}

.more summary {
  padding-top: var(--s-3);
  padding-bottom: var(--s-3);
}

.chosen {
  gap: var(--s-2);
  color: var(--ink-2);
}

.payment {
  display: flex;
  flex-direction: column;
  padding-top: var(--s-3);
  border-top: 1px solid var(--line);
}

.payment h3 {
  font-size: var(--t-sm);
  color: var(--ink-2);
}

.versions-title {
  padding-bottom: 0;
}

.version {
  min-height: 3.25rem;
}

.end-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--s-1);
}

details summary {
  cursor: pointer;
  color: var(--ink-3);
  min-height: 2rem;
  display: flex;
  align-items: center;
}
</style>
