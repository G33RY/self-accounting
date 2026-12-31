<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch, type Component } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { CircleAlert, CircleCheck, FileText, Plus, Save, ShieldAlert, Trash2, TriangleAlert } from '@lucide/vue'
import { api, ApiError, unwrap } from '@/api/client'
import { ifMatch, VERSION_MISMATCH } from '@/api/etag'
import { listAssets } from '@/api/assets'
import { confirmInvoice, markInvoiceLine, NAV_NEEDS_REASON, reviewOf, saveInvoice, type Check } from '@/api/review'
import type { AcceptedProposal, FilingImpact, InvoiceDetail } from '@/api/types'
import ActionMenu, { type MenuAction } from '@/components/ActionMenu.vue'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import DateInput from '@/components/form/DateInput.vue'
import FormCombobox from '@/components/form/FormCombobox.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect, { type SelectOption } from '@/components/form/FormSelect.vue'
import MoreToggle from '@/components/form/MoreToggle.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import PaymentState from '@/components/invoice/PaymentState.vue'
import StatusChip from '@/components/StatusChip.vue'
import CashPaymentsPanel from '@/components/invoice/CashPaymentsPanel.vue'
import LineAssetActions from '@/components/asset/LineAssetActions.vue'
import DocumentPreview from '@/components/invoice/DocumentPreview.vue'
import InvoiceChainNotice from '@/components/invoice/InvoiceChainNotice.vue'
import InvoiceHistory from '@/components/invoice/InvoiceHistory.vue'
import ReExtractPanel from '@/components/invoice/ReExtractPanel.vue'
import ReviewField, { type FieldReview } from '@/components/invoice/ReviewField.vue'
import VerificationBadge from '@/components/invoice/VerificationBadge.vue'
import PartnerPick from '@/components/partner/PartnerPick.vue'
import { locale, t, tn, type MessageKey } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { formatDate, formatHuf, formatMoney, serverText } from '@/lib/format'
import { refreshInbox } from '@/lib/inbox'
import { PARTNER_NEEDS_REASON, useInvoicePartner } from '@/lib/invoice-partner'
import { partnerName } from '@/lib/partners'
import {
  BILLING_KINDS,
  GOODS_OR_SERVICES,
  addLine,
  applyValue,
  arithmeticHints,
  buildPatch,
  displayValue,
  fieldLabel,
  formFromInvoice,
  formIsEmpty,
  formValue,
  invoiceIsEmpty,
  lineFieldOf,
  lineHuf,
  periodIgnored,
  relocalizeForm,
  sameValue,
  savedPath,
  type ArithmeticHint,
  type HeaderField,
  type InvoiceForm,
  type LineField,
  type LineForm,
  type LineLinks,
} from '@/lib/invoice-form'
import { classificationStatus, directionLabel, invoiceStatus, vatTreatment } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { countryOptions, currencyOptions, vatRateOptions } from '@/lib/reference'
import { toast } from '@/lib/toast'

const props = defineProps<{ id: string }>()

const invoice = useResource(() => unwrap(api.GET('/api/v1/invoices/{id}', { params: { path: { id: props.id } } })))
/** The lists the choice fields offer; the server owns them, as it checks against them. */
const reference = useResource(() => unwrap(api.GET('/api/v1/reference')))
const lists = computed(() => reference.data.value)
const loading = computed(() => invoice.loading.value || reference.loading.value)
const loadError = computed(() => invoice.error.value ?? reference.error.value)
function reloadAll() {
  if (invoice.error.value || !invoice.data.value) void invoice.reload()
  if (reference.error.value || !reference.data.value) void reference.reload()
}
watch(
  () => props.id,
  () => void invoice.reload(),
)

const inv = computed(() => invoice.data.value)
const review = computed(() => (inv.value ? reviewOf(inv.value) : null))
const form = reactive<InvoiceForm>({ header: {} as InvoiceForm['header'], lines: [] })
const errors = ref<Record<string, string>>({})
const impact = ref<FilingImpact[]>([])
const historyKey = ref(0)
const reExtractOpen = ref(false)
const overrideOpen = ref(false)
const overrideReason = ref('')
const overrideError = ref<string | null>(null)
/** The server refused a change of values NAV holds without a reason: the Reason field stays until a save goes through. */
const navReasonNeeded = ref(false)
const navReason = ref('')

const partner = useInvoicePartner()

function load(value: InvoiceDetail) {
  const next = formFromInvoice(value, locale.value)
  form.header = next.header
  form.lines = next.lines
  errors.value = {}
  partner.reset(value)
}

watch(inv, (value) => value && load(value), { immediate: true })
watch(locale, (to, from) => relocalizeForm(form, from, to))

const dirty = computed(() => !!inv.value && (buildPatch(form, inv.value, locale.value).changed || partner.changed.value))
const currency = computed(() => form.header.currency || inv.value?.currency || 'HUF')
const isForeign = computed(() => currency.value.toUpperCase() !== 'HUF')
const inbound = computed(() => form.header.direction === 'INBOUND')

const title = computed(() => {
  const v = inv.value
  if (!v) return t('common.routes.invoice')
  const name = v.direction === 'INBOUND' ? v.supplierName : v.customerName
  if (name) return name
  return v.invoiceNumber ? t('invoice.title', { number: v.invoiceNumber }) : t('invoice.titleFallback')
})

const treatments = computed<SelectOption[]>(() =>
  (lists.value?.vatTreatments[inbound.value ? 'INBOUND' : 'OUTBOUND'] ?? []).map((k) => ({ value: k, label: vatTreatment[k].label, hint: vatTreatment[k].hint })),
)
const countries = computed(() => (lists.value ? countryOptions(lists.value.countries, locale.value) : []))
const currencies = computed(() => (lists.value ? currencyOptions(lists.value.currencies, locale.value) : []))
const vatRates = computed(() => (lists.value ? vatRateOptions(lists.value.vatRates, locale.value) : []))
/** MNB or the invoice's rate; a stored source outside the list stays visible as it is. */
const fxRateSources = computed<SelectOption[]>(() => {
  const listed = (lists.value?.fxRateSources ?? []).map((s) => ({ value: s, label: t(`invoice.fxRateSources.${s}`) }))
  const stored = form.header.fxRateSource
  return stored && !listed.some((o) => o.value === stored) ? [...listed, { value: stored, label: stored }] : listed
})
const percentLabel = (value: string) => `${value} %`
/** A typed rate may carry its percent sign ("23 %"); the form holds the number. */
const typedRate = (value: string) => value.replace('%', '').trim()

const directionOptions = computed<SelectOption[]>(() => (['INBOUND', 'OUTBOUND'] as const).map((d) => ({ value: d, label: directionLabel[d] })))
const billingOptions = computed<SelectOption[]>(() => [
  { value: '', label: t('invoice.notSet') },
  ...BILLING_KINDS.map((k) => ({ value: k, label: t(`invoice.billing.${k}`), hint: t(`invoice.billing.hints.${k}`) })),
])
const goodsOptions = computed<SelectOption[]>(() => [
  { value: '', label: t('invoice.notSet') },
  ...GOODS_OR_SERVICES.map((g) => ({ value: g, label: t(`invoice.goods.${g}`) })),
])

/**
 * The source most fields of this invoice came from: only fields from elsewhere get a badge. An
 * invoice entered by hand keeps its document's source (upload, e-mail), so its verification tells.
 */
const usualSource = computed(() => {
  const source = inv.value?.source
  if (source === 'NAV') return 'NAV' as const
  if (source === 'MANUAL' || verification.value === 'MANUAL') return 'OWNER' as const
  return 'CLAUDE' as const
})
/** "Needs review" says the same as the AI badge while the invoice is unchecked; shown only otherwise. */
const showStatusChip = computed(() => !!inv.value && inv.value.status !== 'CONFIRMED' && !(inv.value.status === 'NEEDS_REVIEW' && verification.value === 'AI_UNVERIFIED'))

// ---- per-field review: provenance, checks, live arithmetic, NAV value ---------------------------

const hints = computed(() => arithmeticHints(form, locale.value))

function hintText(h: ArithmeticHint): string {
  const money = (n: number) => displayValue('netAmount', n, currency.value)
  return t(`invoice.hints.${h.code}` as MessageKey, { expected: money(h.expected), actual: money(h.actual) })
}

/** The server's check that says what a live hint says, for the values as saved. */
const CHECK_OF_HINT: Partial<Record<ArithmeticHint['code'], string>> = {
  lineVat: 'LINE_VAT_NOT_RATE_TIMES_NET',
  netTotal: 'LINES_DO_NOT_ADD_UP',
  vatTotal: 'LINES_DO_NOT_ADD_UP',
  grossTotal: 'NET_PLUS_VAT_NOT_GROSS',
}

function checksAt(path: string | null): Check[] {
  return path ? (review.value?.checks ?? []).filter((c) => c.field === path) : []
}

/** `saved` is the path in the saved invoice (provenance, checks); `current` the form position (errors, hints). */
function fieldReview(saved: string | null, current: string): FieldReview {
  const provenance = saved ? review.value?.provenance[saved] : undefined
  const value = formValue(form, current.startsWith('lines.') ? (saved ?? current) : current, locale.value)
  const out: FieldReview = {
    provenance,
    checks: checksAt(saved),
    // A failed check already says it under the field; the hint would repeat it.
    hints: hints.value.filter((h) => h.field === current && !checksAt(saved).some((c) => c.code === CHECK_OF_HINT[h.code])).map(hintText),
    error: errors.value[current],
  }
  if (provenance?.nav !== undefined && saved && !sameValue(provenance.nav, value)) out.nav = displayValue(saved, provenance.nav, currency.value)
  if (provenance?.original !== undefined && saved && !sameValue(provenance.original, value)) out.original = displayValue(saved, provenance.original, currency.value)
  return out
}

const headerReview = (field: HeaderField) => fieldReview(field, field)

/** "Not on the invoice" for a field of a read document that nobody filled in, so it does not look forgotten. */
function notPrinted(field: 'billingPeriodStart' | 'billingPeriodEnd' | 'paidDate'): string | undefined {
  const v = inv.value
  if (!v?.documentId || v[field] != null || form.header[field] || review.value?.provenance[field]?.source) return undefined
  return t('invoice.notOnInvoice')
}
const lineReview = (line: LineForm, index: number, name: LineField) => fieldReview(savedPath(line, name), `lines.${index}.${name}`)

const headerId = (field: string) => `f-${field}`
const lineId = (line: LineForm, name: string) => `f-l${line.key}-${name}`

// ---- empty optional fields wait behind "More details" -------------------------------------------

const opened = ref(new Set<string>())
const isOpen = (group: string) => opened.value.has(group)
function toggleGroup(group: string) {
  const next = new Set(opened.value)
  if (next.has(group)) next.delete(group)
  else next.add(group)
  opened.value = next
}

const LINE_EXTRAS = ['description', 'taxPoint'] as const satisfies readonly LineField[]

function needsAttention(r: FieldReview): boolean {
  return r.checks.length > 0 || r.hints.length > 0 || !!r.error || r.nav !== undefined
}

/** A field holds something, or needs a look: it is shown whatever the group's state. */
function headerFilled(field: HeaderField): boolean {
  const saved = inv.value?.[field]
  return !!form.header[field]?.trim() || (saved !== null && saved !== undefined && saved !== '') || needsAttention(headerReview(field))
}

function lineFilled(line: LineForm, index: number, name: LineField): boolean {
  return line.origIndex === null || !!line[name]?.trim() || needsAttention(lineReview(line, index, name))
}

const optionalFields = computed<Record<string, HeaderField[]>>(() => ({
  basics: ['paymentDueDate', 'goodsOrServices'],
  'party-supplier': ['supplierTaxNumber', 'supplierEuVatNumber', 'supplierCountry'],
  'party-customer': ['customerTaxNumber', 'customerEuVatNumber', 'customerCountry'],
  amounts: isForeign.value ? ['fxRateSource', 'reverseChargeText'] : ['reverseChargeText'],
}))

const showHeader = (field: HeaderField, group: string) => isOpen(group) || headerFilled(field)

function hiddenCount(group: string): number {
  if (group.startsWith('line-')) {
    const index = form.lines.findIndex((l) => `line-${l.key}` === group)
    const line = form.lines[index]
    return line ? LINE_EXTRAS.filter((name) => !lineFilled(line, index, name)).length : 0
  }
  return (optionalFields.value[group] ?? []).filter((field) => !headerFilled(field)).length
}

// ---- supply date: the rule core applied, and what decides it for a foreign supplier --------------

const supply = computed(() => inv.value?.supplyDate ?? null)
const BILLING_FIELDS = ['billingKind', 'billingPeriodStart', 'billingPeriodEnd', 'paidDate'] as const satisfies readonly HeaderField[]
/** What the invoice bills matters when the rules for a foreign supplier apply, it cannot be determined, or the owner set it. */
const showBilling = computed(
  () => !!supply.value && (supply.value.blocking || !supply.value.rule?.startsWith('ISSUER_') || BILLING_FIELDS.some((f) => headerFilled(f))),
)
const showPeriod = computed(
  () => !periodIgnored(form) && (form.header.billingKind === 'PERIODIC' || headerFilled('billingPeriodStart') || headerFilled('billingPeriodEnd')),
)
/** What the supply date waits for: the panel asks the owner for it, beside its field. */
const supplyQuestion = computed(() => supply.value?.missing ?? null)
/** A customs decision bills no supply: its date is the decision's or the payment day's, so "what it bills" is not asked. */
const customsDecision = computed(() => supply.value?.rule === 'CUSTOMS_DECISION' || supplyQuestion.value === 'IMPORT_VAT_PAID')
/** The basics date the supply date waits for, asked in the supply panel rather than among the basics. */
const askedDate = computed(() => {
  if (supplyQuestion.value === 'DUE_DATE') return 'paymentDueDate' as const
  if (supplyQuestion.value === 'SUPPLY_DATE') return 'deliveryDate' as const
  return null
})

/**
 * "This supplier's invoices are always due on their issue date", offered while a period waits for
 * its due date and the invoice has a partner. It is the supplier's setting (DUE_ON_ISSUE), not this
 * invoice's, so it is confirmed first; then the page shows the supply date worked out again.
 */
const dueOnIssueOffered = computed(() => supplyQuestion.value === 'DUE_DATE' && !!inv.value?.partner && !dirty.value)
const dueOnIssueAsking = ref(false)
/** Opens or closes the confirmation, keeping the focus on the button that took the place of the one pressed. */
async function askDueOnIssue(asking: boolean) {
  dueOnIssueAsking.value = asking
  await nextTick()
  document.getElementById(asking ? 'due-on-issue-yes' : 'due-on-issue-offer')?.focus()
}
const setDueOnIssue = useAction(async () => {
  const supplier = inv.value?.partner
  if (!supplier) return
  const current = await unwrap(api.GET('/api/v1/partners/{id}', { params: { path: { id: supplier.id } } }))
  await unwrap(
    api.PUT('/api/v1/partners/{id}/decisions', {
      params: { path: { id: supplier.id }, header: ifMatch(current.version) },
      body: { decisions: { DUE_ON_ISSUE: 'true' } },
    }),
  )
  dueOnIssueAsking.value = false
  await invoice.reload()
  toast(t('invoice.supply.dueOnIssueAsk.done'))
})

const visibleDates = computed(() =>
  (['issueDate', 'deliveryDate', 'paymentDueDate'] as const).filter((d) => d !== askedDate.value && (d !== 'paymentDueDate' || showHeader(d, 'basics'))),
)
const visibleLineExtras = (line: LineForm, index: number) => LINE_EXTRAS.filter((name) => isOpen(`line-${line.key}`) || lineFilled(line, index, name))

/** A line's forint amounts are worked out by the server from the rate: shown, not typed. */
function hufOf(line: LineForm, name: 'netHuf' | 'vatHuf'): string {
  const value = inv.value ? lineHuf(form, inv.value, line, name, locale.value) : null
  return value === null ? '–' : formatHuf(value)
}

function takeNav(saved: string | null) {
  const nav = saved ? review.value?.provenance[saved]?.nav : undefined
  if (!saved || nav === undefined) return
  applyValue(form, saved, nav, locale.value)
  toast(t('invoice.nav.taken'))
}

/** The input for a check's field path, so the summary can jump to it. */
function inputIdFor(path: string | null): string | null {
  if (!path) return null
  const line = lineFieldOf(path)
  if (line) {
    const target = form.lines.find((l) => l.origIndex === line.index)
    return target ? lineId(target, line.name) : null
  }
  return path in form.header ? headerId(path) : null
}

function focusField(id: string) {
  const el = document.getElementById(id)
  if (!el) return
  el.scrollIntoView({ block: 'center', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
  el.focus({ preventScroll: true })
}

const failedChecks = computed(() => review.value?.problems ?? null)
/** An empty draft (a document no details were read from yet): no check failing means nothing was checked. */
const nothingFilledIn = computed(() => !!inv.value && invoiceIsEmpty(inv.value))
/** Nothing typed into the form either: confirming would confirm an empty invoice. */
const nothingToConfirm = computed(() => !!inv.value && formIsEmpty(form))
/** What the other checks noticed (e.g. a matching bank payment); passed checks are not listed. */
const findings = computed(() => (review.value?.findings ?? []).filter((c) => c.level === 'INFO' || c.level === 'WARNING'))
const blocking = computed(() => (failedChecks.value ?? []).filter((c) => c.blocking))

// ---- lines ---------------------------------------------------------------------------------------

async function onAddLine() {
  const line = addLine(form, locale.value)
  await nextTick()
  document.getElementById(lineId(line, 'description'))?.focus()
}

const addLineButton = ref<HTMLButtonElement>()

async function onRemoveLine(index: number) {
  const saved = savedLine(form.lines[index]!)
  const assetId = saved?.assetId ?? saved?.soldAssetId
  if (assetId) {
    const name = assets.data.value?.find((a) => a.id === assetId)?.name ?? ''
    const ask = saved?.assetId ? 'assets.line.removeAsk' : 'assets.line.removeSoldAsk'
    if (!window.confirm(t(ask, { n: index + 1, name }))) return
  }
  form.lines.splice(index, 1)
  toast(t('invoice.lineRemoved', { n: index + 1 }))
  await nextTick()
  const next = form.lines[index] ?? form.lines[index - 1]
  if (next) document.getElementById(lineId(next, 'vatTreatment'))?.focus()
  else addLineButton.value?.focus()
}

// ---- saving and confirming -----------------------------------------------------------------------

const impactPanel = ref<HTMLElement>()

function focusFirstError() {
  requestAnimationFrame(() => document.querySelector<HTMLElement>('.review [aria-invalid="true"]')?.focus())
}

// ---- the asset library: a saved line's asset, its "not an asset" mark, the asset a sale line sells ----------
const assets = useResource(listAssets)
const purchaseMonth = computed(() => (inv.value?.deliveryDate ?? inv.value?.issueDate ?? '').slice(0, 7))
const savedLine = (line: LineForm) => (line.origIndex === null ? null : (inv.value?.lines[line.origIndex] ?? null))

/** A line's mark saved on a page opened before another change: the owner reloads the invoice first. */
const markStale = ref(false)

/**
 * A line's mark ("not an asset", the asset a sale line sells) saves at once through its own route, which changes
 * only that line: the invoice's classification and other lines stay as they are. The marks wait while the form has
 * unsaved changes, since the mark moves the invoice's version on.
 */
function linkSaver(line: LineForm) {
  return async (links: Partial<LineLinks>) => {
    const v = inv.value!
    const saved = savedLine(line)!
    const mark = {
      soldAssetId: links.soldAssetId !== undefined ? links.soldAssetId : (saved.soldAssetId ?? null),
      notAsset: links.notAsset ?? saved.notAsset ?? false,
    }
    markStale.value = false
    try {
      await applyResult(await markInvoiceLine(v, saved.lineNo, mark))
    } catch (e) {
      markStale.value = (e as { code?: unknown } | null)?.code === VERSION_MISMATCH
      throw e
    }
    void assets.reload()
  }
}

function reloadLatest() {
  markStale.value = false
  void invoice.reload()
}

function onAssetCreated() {
  void invoice.reload()
  void assets.reload()
  historyKey.value++
}

async function applyResult(result: InvoiceDetail) {
  invoice.data.value = result
  impact.value = (result.filingImpact ?? []).filter((i) => i.outcome !== 'UNCHANGED')
  historyKey.value++
  void refreshInbox()
  if (impact.value.length) {
    await nextTick()
    impactPanel.value?.focus()
  }
}

/** Validates and, when something changed, saves. Returns false when the form has errors. */
async function saveIfChanged(requireTreatment: boolean): Promise<boolean> {
  const v = inv.value
  if (!v) return false
  const result = buildPatch(form, v, locale.value, { requireTreatment })
  errors.value = result.errors
  if (!result.patch) {
    focusFirstError()
    throw new Error(t('invoice.actions.fixFields'))
  }
  const partnerPatch = partner.patch.value
  if (partner.reasonNeeded.value && partnerPatch && !partnerPatch.reason) {
    errors.value = { ...errors.value, partnerReason: t('partners.pick.reasonNeeded') }
    document.getElementById('partner-reason')?.focus()
    throw new Error(t('invoice.actions.fixFields'))
  }
  const changed = result.changed || partnerPatch !== undefined
  if (!changed) return false
  if (navReasonNeeded.value && !navReason.value.trim()) {
    errors.value = { ...errors.value, navReason: t('invoice.navReason.needed') }
    document.getElementById('nav-reason')?.focus()
    throw new Error(t('invoice.actions.fixFields'))
  }
  const withPartner = partnerPatch ? { ...result.patch, partner: partnerPatch } : result.patch
  try {
    await applyResult(await saveInvoice(v, navReasonNeeded.value ? { ...withPartner, reason: navReason.value.trim() } : withPartner))
    navReasonNeeded.value = false
    navReason.value = ''
  } catch (e) {
    if (e instanceof ApiError && e.code === NAV_NEEDS_REASON) {
      navReasonNeeded.value = true
      await nextTick()
      document.getElementById('nav-reason')?.focus()
    }
    if (e instanceof ApiError && e.code === PARTNER_NEEDS_REASON) {
      partner.reasonNeeded.value = true
      errors.value = { ...errors.value, partnerReason: t('partners.pick.reasonNeeded') }
      await nextTick()
      document.getElementById('partner-reason')?.focus()
    }
    throw e
  }
  return true
}

/** The side of the invoice the partner is on: the supplier of a purchase, the customer of a sale. */
const partnerSide = computed(() => (inbound.value ? 'supplier' : 'customer'))
partner.followPrintedTaxNumber(() => form.header[`${partnerSide.value}TaxNumber`] ?? '')

/** "+ New partner from this invoice": a partner named and identified as the invoice prints it, then picked. */
const createPartner = useAction(async () => {
  const side = partnerSide.value
  const name = form.header[`${side}Name`].trim()
  const taxNumber = form.header[`${side}TaxNumber`].trim()
  const euVatNumber = form.header[`${side}EuVatNumber`].trim()
  const identifiers = [
    ...(taxNumber ? [{ kind: 'HU_TAX' as const, value: taxNumber }] : []),
    ...(euVatNumber ? [{ kind: 'EU_VAT' as const, value: euVatNumber }] : []),
  ]
  const created = await unwrap(
    api.POST('/api/v1/partners', {
      body: { displayName: name || taxNumber || euVatNumber, kind: 'BUSINESS', country: form.header[`${side}Country`] || null, identifiers },
    }),
  )
  partner.choose(created.id, partnerName(created))
})

const save = useAction(async () => {
  const changed = await saveIfChanged(false)
  toast(changed ? t('invoice.actions.saved') : t('invoice.actions.nothingToSave'))
})

const confirm = useAction(async (reason?: string) => {
  await saveIfChanged(true)
  if (reason === undefined && blocking.value.length) {
    throw new Error(t('invoice.actions.stillBlocked'))
  }
  // After a save the page holds the saved version, which the confirm is based on.
  const current = inv.value
  if (!current) return
  await applyResult(await confirmInvoice(current, reason))
  overrideOpen.value = false
  overrideReason.value = ''
  toast(t('invoice.actions.confirmed'))
})

function submitOverride() {
  overrideError.value = overrideReason.value.trim() ? null : t('invoice.actions.overrideNeedsReason')
  if (overrideError.value) {
    document.getElementById('override-reason')?.focus()
    return
  }
  void confirm.run(overrideReason.value.trim())
}

async function openOverride() {
  overrideOpen.value = true
  await nextTick()
  document.getElementById('override-reason')?.focus()
}

const verification = computed(() => review.value?.verification ?? null)
/** The supply date is still unknown while confirming is offered: confirming does not settle it. */
const supplyOpen = computed(() => needsConfirm.value && !!supply.value?.blocking && !dirty.value)
const needsConfirm = computed(() => {
  const v = inv.value
  return !!v && v.status !== 'CANCELLED' && (v.status === 'NEEDS_REVIEW' || v.classificationStatus !== 'CONFIRMED' || verification.value === 'AI_UNVERIFIED')
})
/** The classification's reasons are a question for the owner only while it is not decided; after that they say how it was decided. */
/**
 * Why the invoice awaits classification. The supply date's own issue is written out in full under
 * "Supply date", together with its question, so it is not repeated here.
 */
const classificationReasons = computed(() =>
  (inv.value?.classificationReasons ?? []).filter((r) => !(supply.value && r.key.startsWith('issue.SUPPLY_DATE_UNKNOWN'))),
)
const awaitsClassification = computed(() => inv.value?.classificationStatus === 'NEEDS_REVIEW' || inv.value?.classificationStatus === 'UNCLASSIFIED')
/** Blocking checks on the saved invoice stop a plain confirm, unless edits are waiting: saving them may fix it. */
const confirmBlocked = computed(() => blocking.value.length > 0 && !dirty.value)
const pending = computed(() => save.pending.value || confirm.pending.value)

interface BarAction {
  label: string
  icon: Component
  disabled: boolean
  describedby?: string
  run: () => void
}

const saveAction = computed<BarAction>(() => ({
  label: save.pending.value ? t('invoice.actions.saving') : t('invoice.actions.save'),
  icon: Save,
  disabled: pending.value,
  run: () => void save.run(),
}))
const confirmAction = computed<BarAction>(() => ({
  label: confirm.pending.value ? t('invoice.actions.confirming') : verification.value === 'AI_UNVERIFIED' ? t('invoice.actions.confirmVerified') : t('invoice.actions.confirm'),
  icon: CircleCheck,
  disabled: pending.value || confirmBlocked.value || nothingToConfirm.value,
  describedby:
    [
      nothingToConfirm.value ? 'confirm-empty' : confirmBlocked.value ? 'confirm-blocked' : verification.value === 'AI_UNVERIFIED' ? 'unverified-hint' : null,
      supplyOpen.value ? 'confirm-supply-open' : null,
    ]
      .filter((id) => id !== null)
      .join(' ') || undefined,
  run: () => void confirm.run(),
}))
/** One main button: Save while edits wait (confirming saves them too), else Confirm when it is due. */
const primary = computed(() => (dirty.value || !needsConfirm.value ? saveAction.value : confirmAction.value))
/** The other of the two, shown beside the main one where there is room and in the menu otherwise. */
const secondary = computed(() => {
  if (!needsConfirm.value) return null
  return dirty.value ? confirmAction.value : null
})
const moreActions = computed<MenuAction[]>(() => [
  ...(secondary.value && !roomy.value ? [{ key: 'secondary', label: secondary.value.label, disabled: secondary.value.disabled, run: secondary.value.run }] : []),
  { key: 'reextract', label: t('invoice.actions.reExtract'), disabled: pending.value, run: () => void openReExtract() },
  ...(needsConfirm.value && blocking.value.length && !overrideOpen.value
    ? [{ key: 'override', label: t('invoice.actions.override'), disabled: pending.value, run: () => void openOverride() }]
    : []),
  ...(dirty.value ? [{ key: 'discard', label: t('invoice.actions.discard'), disabled: pending.value, run: discard }] : []),
])

/** The bar's left side where there is room: where the invoice stands, without scrolling up to the checks. */
const barStatus = computed<{ tone: 'danger' | 'warning' | 'success' | 'muted'; text: string; toChecks: boolean } | null>(() => {
  if (!inv.value || dirty.value) return null
  const failed = failedChecks.value ?? []
  if (failed.length) return { tone: blocking.value.length ? 'danger' : 'warning', text: tn('invoice.checks.failedCount', failed.length), toChecks: true }
  // The line under the bar already says why an empty draft cannot be confirmed.
  if (nothingFilledIn.value) return needsConfirm.value && nothingToConfirm.value ? null : { tone: 'muted', text: t('invoice.actions.emptyStatus'), toChecks: false }
  if (needsConfirm.value) return { tone: 'success', text: t('invoice.actions.ready'), toChecks: false }
  return inv.value.status === 'CONFIRMED' ? { tone: 'muted', text: t('invoice.actions.confirmedStatus'), toChecks: false } : null
})

function focusChecks() {
  const title = document.getElementById('checks-title')
  title?.scrollIntoView({ block: 'center', behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
}

function discard() {
  if (inv.value) load(inv.value)
}

function onAccepted(result: AcceptedProposal) {
  void applyResult(result.invoice)
}

async function openReExtract() {
  reExtractOpen.value = true
  await nextTick()
  document.getElementById('reextract-title')?.focus()
}

// ---- leaving with unsaved edits ------------------------------------------------------------------

onBeforeRouteLeave(() => !dirty.value || window.confirm(t('invoice.actions.leaveUnsaved')))
const beforeUnload = (e: BeforeUnloadEvent) => {
  if (dirty.value) e.preventDefault()
}
onMounted(() => window.addEventListener('beforeunload', beforeUnload))
onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))

// ---- layout: preview beside the form on wide screens, collapsible above it on phones ------------

const wideQuery = matchMedia('(min-width: 64rem)')
const wide = ref(wideQuery.matches)
const onWide = () => (wide.value = wideQuery.matches)
onMounted(() => wideQuery.addEventListener('change', onWide))
onBeforeUnmount(() => wideQuery.removeEventListener('change', onWide))
const previewOpen = ref(false)
/** Room for a second button beside the main one in the action bar. */
const roomyQuery = matchMedia('(min-width: 40rem)')
const roomy = ref(roomyQuery.matches)
const onRoomy = () => (roomy.value = roomyQuery.matches)
onMounted(() => roomyQuery.addEventListener('change', onRoomy))
onBeforeUnmount(() => roomyQuery.removeEventListener('change', onRoomy))

const impactText = (i: FilingImpact) =>
  t(`invoice.impact.${i.outcome}` as MessageKey, {
    label: i.label ?? t('invoice.impact.unnamed'),
  })

const PARTY_FIELDS = ['Name', 'TaxNumber', 'EuVatNumber', 'Country'] as const
const parties = computed(() => (inbound.value ? (['supplier', 'customer'] as const) : (['customer', 'supplier'] as const)))
const partyField = (side: 'supplier' | 'customer', suffix: (typeof PARTY_FIELDS)[number]) => `${side}${suffix}` as HeaderField
const AMOUNT_FIELDS = ['netAmount', 'vatAmount', 'grossAmount'] as const satisfies readonly HeaderField[]
const LINE_NUMBERS = ['vatRate', 'netAmount', 'vatAmount', 'grossAmount'] as const satisfies readonly LineField[]
</script>

<template>
  <div class="review">
    <PageHeader :title="title" :back="paths.documents" :back-label="t('invoice.backLabel')">
      <div v-if="inv" class="row meta">
        <span class="badge-with-tip">
          <VerificationBadge :verification="verification" size="md" />
          <InfoTip v-if="needsConfirm && verification === 'AI_UNVERIFIED'" :text="t('invoice.actions.unverifiedHint')" :label="t('common.moreInfo', { label: t('invoice.verification.AI_UNVERIFIED') })" />
        </span>
        <StatusChip v-if="showStatusChip" v-bind="invoiceStatus[inv.status]" />
        <StatusChip v-if="inv.classificationStatus !== 'CONFIRMED' && inv.classificationStatus !== 'CLASSIFIED'" v-bind="classificationStatus[inv.classificationStatus]" />
        <span v-if="inv.grossAmount != null"><Money :value="inv.grossAmount" :currency="inv.currency" exact /></span>
        <PaymentState :invoice="inv" />
        <span v-if="inv.issueDate">{{ formatDate(inv.issueDate) }}</span>
      </div>
      <span v-if="needsConfirm && verification === 'AI_UNVERIFIED'" id="unverified-hint" class="sr-only">{{ t('invoice.actions.unverifiedHint') }}</span>
    </PageHeader>

    <AsyncState :loading="loading" :error="loadError" :has-data="!!inv && !!lists" :skeleton-rows="8" @retry="reloadAll">
      <div v-if="inv && lists" class="layout">
        <section v-if="wide" class="preview-col panel panel-pad" aria-labelledby="preview-title">
          <h2 id="preview-title" class="sr-only">{{ t('invoice.preview.title') }}</h2>
          <DocumentPreview :document-id="inv.documentId" />
        </section>
        <details v-else class="panel preview-fold" :open="previewOpen" @toggle="previewOpen = ($event.target as HTMLDetailsElement).open">
          <summary>
            <FileText :size="18" aria-hidden="true" />
            {{ t('invoice.preview.show') }}
          </summary>
          <div class="fold-body">
            <DocumentPreview v-if="previewOpen" :document-id="inv.documentId" />
          </div>
        </details>

        <div class="form-col stack-lg">
          <section v-if="impact.length" ref="impactPanel" class="notice notice-warning impact" tabindex="-1" aria-labelledby="impact-title" role="status">
            <ShieldAlert :size="18" aria-hidden="true" />
            <div class="stack-sm">
              <h2 id="impact-title" class="impact-title">{{ t('invoice.impact.title') }}</h2>
              <ul class="stack-sm">
                <li v-for="(i, n) in impact" :key="n" class="impact-row">
                  <strong>{{ impactText(i) }}</strong>
                  <span v-if="i.message" class="small">{{ serverText(i.message) }}</span>
                  <span class="row">
                    <RouterLink v-if="i.filingId" :to="paths.filing(i.filingId)" class="btn btn-sm">{{ t('invoice.impact.openFiling') }}</RouterLink>
                    <RouterLink v-if="i.alertId" :to="paths.alert(i.alertId)" class="btn btn-sm btn-ghost">{{ t('invoice.impact.openAlert') }}</RouterLink>
                  </span>
                </li>
              </ul>
            </div>
          </section>

          <InvoiceChainNotice v-if="inv.chain" :chain="inv.chain" :currency="inv.currency ?? null" :modification-index="inv.nav?.modificationIndex ?? null" :invoice-id="inv.id" />

          <section v-if="failedChecks && failedChecks.length" class="panel panel-pad stack-sm checks" aria-labelledby="checks-title">
            <h2 id="checks-title" class="row">
              <CircleAlert :size="18" class="danger-icon" aria-hidden="true" />
              {{ tn('invoice.checks.failedCount', failedChecks.length) }}
            </h2>
            <ul class="check-list">
              <li v-for="(c, n) in failedChecks" :key="`${c.field}-${c.code}-${n}`" class="check" :class="c.blocking ? 'is-blocking' : 'is-warning'">
                <CircleAlert v-if="c.blocking" :size="14" aria-hidden="true" />
                <TriangleAlert v-else :size="14" aria-hidden="true" />
                <span class="check-text">
                  <span class="sr-only">{{ c.blocking ? t('invoice.checks.blocking') : t('invoice.checks.warning') }}: </span>
                  <a v-if="inputIdFor(c.field)" :href="`#${inputIdFor(c.field)}`" @click.prevent="focusField(inputIdFor(c.field)!)">{{ fieldLabel(c.field!) }}</a>
                  <strong v-else>{{ c.field ? fieldLabel(c.field) : t('invoice.checks.invoiceLevel') }}</strong>
                  · {{ serverText(c.message) }}
                </span>
              </li>
            </ul>
            <p v-if="needsConfirm && blocking.length" id="confirm-blocked" class="small blocked">
              <template v-if="overrideOpen">{{ blocking.length === 1 ? t('invoice.actions.blockedReasonOneOverriding') : t('invoice.actions.blockedReasonOverriding') }}</template>
              <template v-else>
                {{ blocking.length === 1 ? t('invoice.actions.blockedReasonOne') : t('invoice.actions.blockedReason') }}
                <button type="button" class="link-button" :disabled="pending" @click="openOverride">{{ t('invoice.actions.overrideInline') }}</button>
              </template>
            </p>
          </section>
          <p v-else-if="failedChecks && nothingFilledIn" class="small secondary">{{ t('invoice.checks.nothingFilledIn') }}</p>
          <p v-else-if="failedChecks" class="small success-text row">
            <CircleCheck :size="16" aria-hidden="true" />
            {{ t('invoice.checks.allPassed') }}
          </p>

          <div v-if="classificationReasons.length && awaitsClassification" class="notice notice-info">
            <div class="stack-sm">
              <p class="strong">{{ t('invoice.classificationReasons') }}</p>
              <ul class="plain-list">
                <li v-for="(r, n) in classificationReasons" :key="n">{{ serverText(r.message) }}</li>
              </ul>
            </div>
          </div>
          <ul v-else-if="classificationReasons.length" class="plain-list small secondary">
            <li v-for="(r, n) in classificationReasons" :key="n">{{ serverText(r.message) }}</li>
          </ul>

          <div v-if="findings.length" class="notice notice-info">
            <div class="stack-sm">
              <p class="strong">{{ t('invoice.findings') }}</p>
              <ul class="plain-list">
                <li v-for="(c, n) in findings" :key="`${c.code}-${n}`">{{ serverText(c.message) }}</li>
              </ul>
            </div>
          </div>

          <ReExtractPanel v-if="reExtractOpen" :invoice="inv" :dirty="dirty" @accepted="onAccepted" @close="reExtractOpen = false" @reload="invoice.reload" />

          <CashPaymentsPanel :invoice="inv" :dirty="dirty" @applied="applyResult" />

          <form id="invoice-form" class="stack-lg" novalidate @submit.prevent="save.run()">
            <section class="panel panel-pad stack" aria-labelledby="basics-title">
              <h2 id="basics-title">{{ t('invoice.sections.basics') }}</h2>
              <div class="form-grid">
                <ReviewField :id="headerId('invoiceNumber')" v-slot="f" :label="t('invoice.fields.invoiceNumber')" :review="headerReview('invoiceNumber')" :usual-source="usualSource" @take-nav="takeNav('invoiceNumber')">
                  <input :id="f.id" v-model="form.header.invoiceNumber" class="input mono" autocomplete="off" spellcheck="false" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
                </ReviewField>
                <ReviewField :id="headerId('direction')" v-slot="f" :label="t('invoice.fields.direction')" :review="headerReview('direction')" :usual-source="usualSource" @take-nav="takeNav('direction')">
                  <FormSelect :id="f.id" v-model="form.header.direction" :options="directionOptions" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <ReviewField
                  v-for="d in visibleDates"
                  :id="headerId(d)"
                  :key="d"
                  v-slot="f"
                  size="short"
                  :label="t(`invoice.fields.${d}`)"
                  :review="headerReview(d)"
                  :usual-source="usualSource"
                  @take-nav="takeNav(d)"
                >
                  <DateInput :id="f.id" v-model="form.header[d]" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <ReviewField v-if="showHeader('goodsOrServices', 'basics')" :id="headerId('goodsOrServices')" v-slot="f" size="short" :label="t('invoice.fields.goodsOrServices')" :review="headerReview('goodsOrServices')" :usual-source="usualSource" @take-nav="takeNav('goodsOrServices')">
                  <FormSelect :id="f.id" v-model="form.header.goodsOrServices" :options="goodsOptions" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <MoreToggle :expanded="isOpen('basics')" :hidden="hiddenCount('basics')" @toggle="toggleGroup('basics')" />
              </div>
            </section>

            <section v-if="supply" class="panel panel-pad stack" aria-labelledby="supply-title">
              <h2 id="supply-title">{{ t('invoice.supply.title') }}</h2>
              <p v-if="showBilling && !customsDecision && !supply?.acquisitionTaxPoint" class="muted">{{ t('invoice.supply.intro') }}</p>
              <!-- The server works the date out from the saved invoice: an unsaved change makes its words stale. -->
              <p v-if="dirty" role="status" aria-live="polite">{{ t('invoice.supply.onSave') }}</p>
              <div v-else :class="supply.blocking ? 'notice notice-warning stack-sm' : 'stack-sm'" role="status" aria-live="polite">
                <p>
                  <strong>{{ t('invoice.supply.date') }}: </strong>
                  <span>{{ supply.date ? formatDate(supply.date) : t('invoice.supply.unknown') }}</span>
                </p>
                <p class="muted">{{ serverText(supply.message) }}</p>
                <p v-if="supply.acquisitionTaxPoint" class="small" data-acquisition-tax-point>
                  {{ t('invoice.supply.acquisitionTaxPoint', { date: formatDate(supply.acquisitionTaxPoint) }) }}
                </p>
                <p v-if="supplyOpen" id="confirm-supply-open" class="small">{{ t('invoice.supply.confirmOpen') }}</p>
                <p v-if="supply.dueOnIssue" class="small" data-due-on-issue>
                  {{ t('invoice.supply.dueOnIssue') }}
                  <RouterLink v-if="inv.partner" :to="paths.partner(inv.partner.id)">{{ t('invoice.supply.dueOnIssueOpen', { name: inv.partner.displayName }) }}</RouterLink>
                </p>
              </div>
              <div v-if="supplyQuestion" class="stack-sm">
                <h3 id="supply-question" class="group">{{ t(`invoice.supply.ask.${supplyQuestion}.question`) }}</h3>
                <p class="muted">{{ t(`invoice.supply.ask.${supplyQuestion}.help`) }}</p>
                <template v-if="dueOnIssueOffered && inv.partner">
                  <div v-if="dueOnIssueAsking" class="notice stack-sm" data-due-on-issue-confirm>
                    <p>{{ t('invoice.supply.dueOnIssueAsk.confirm', { name: inv.partner.displayName }) }}</p>
                    <p v-if="setDueOnIssue.error.value" class="field-error" role="alert">{{ setDueOnIssue.error.value }}</p>
                    <div class="row">
                      <button id="due-on-issue-yes" type="button" class="btn btn-primary btn-sm" :disabled="setDueOnIssue.pending.value" @click="setDueOnIssue.run()">
                        {{ setDueOnIssue.pending.value ? t('common.saving') : t('invoice.supply.dueOnIssueAsk.yes') }}
                      </button>
                      <button type="button" class="btn btn-ghost btn-sm" :disabled="setDueOnIssue.pending.value" @click="askDueOnIssue(false)">{{ t('common.cancel') }}</button>
                    </div>
                  </div>
                  <div v-else class="row">
                    <button id="due-on-issue-offer" type="button" class="btn btn-sm" @click="askDueOnIssue(true)">{{ t('invoice.supply.dueOnIssueAsk.offer') }}</button>
                  </div>
                </template>
              </div>
              <div v-if="showBilling" class="form-grid">
                <ReviewField v-if="askedDate" :id="headerId(askedDate)" v-slot="f" size="short" :label="t(`invoice.fields.${askedDate}`)" :review="headerReview(askedDate)" :usual-source="usualSource" @take-nav="takeNav(askedDate)">
                  <DateInput :id="f.id" v-model="form.header[askedDate]" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <ReviewField v-if="!customsDecision" :id="headerId('billingKind')" v-slot="f" :label="t('invoice.fields.billingKind')" :review="headerReview('billingKind')" :usual-source="usualSource" @take-nav="takeNav('billingKind')">
                  <FormSelect :id="f.id" v-model="form.header.billingKind" :options="billingOptions" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <template v-if="showPeriod">
                  <ReviewField
                    v-for="d in ['billingPeriodStart', 'billingPeriodEnd'] as const"
                    :id="headerId(d)"
                    :key="d"
                    v-slot="f"
                    size="short"
                    :label="t(`invoice.fields.${d}`)"
                    :review="headerReview(d)"
                    :usual-source="usualSource"
                    :note="notPrinted(d)"
                    @take-nav="takeNav(d)"
                  >
                    <DateInput :id="f.id" v-model="form.header[d]" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                </template>
                <ReviewField
                  :id="headerId('paidDate')"
                  v-slot="f"
                  size="short"
                  :label="t('invoice.fields.paidDate')"
                  :review="headerReview('paidDate')"
                  :usual-source="usualSource"
                  :note="notPrinted('paidDate')"
                  @take-nav="takeNav('paidDate')"
                >
                  <DateInput :id="f.id" v-model="form.header.paidDate" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
              </div>
            </section>

            <section class="panel panel-pad stack" aria-labelledby="parties-title">
              <h2 id="parties-title">{{ t('invoice.sections.parties') }}</h2>
              <div v-for="side in parties" :key="side" class="stack-sm">
                <h3 class="group">{{ t(`invoice.sections.${side}`) }}</h3>
                <div v-if="side === partnerSide" class="form-grid">
                  <FormField
                    id="invoice-partner"
                    :label="t('partners.pick.label')"
                    :label-prefix="t(`invoice.sections.${side}`)"
                    size="full"
                    :hint="partner.chosenId.value ? undefined : t('partners.pick.automatic')"
                    :error="createPartner.error.value ?? undefined"
                  >
                    <template #badge>
                      <StatusChip v-if="inv.partner && !partner.changed.value" :label="t(`partners.pick.link.${inv.partner.link}`)" :tone="inv.partner.link === 'OWNER' ? 'accent' : 'neutral'" />
                    </template>
                    <template #default="f">
                      <PartnerPick
                        :id="f.id"
                        v-model="partner.chosenId.value"
                        :selected-label="partner.chosenLabel.value"
                        :new-option="{ label: t('partners.pick.newFromInvoice'), hint: t('partners.pick.newHint') }"
                        :describedby="f.describedby"
                        :disabled="createPartner.pending.value"
                        @select="(o) => (partner.chosenLabel.value = o.label)"
                        @create-new="createPartner.run()"
                      />
                    </template>
                  </FormField>
                  <p v-if="partner.chosenId.value && !partner.changed.value" class="small partner-open">
                    <RouterLink :to="paths.partner(partner.chosenId.value)">{{ t('partners.pick.open', { name: partner.chosenLabel.value ?? '' }) }}</RouterLink>
                  </p>
                  <FormField
                    v-if="partner.reasonNeeded.value && partner.changed.value"
                    id="partner-reason"
                    :label="t('partners.pick.reason')"
                    :hint="partner.holder.value ? t('partners.pick.reasonHolder', { number: partner.holder.value.printed, name: partner.holder.value.name }) : t('partners.pick.reasonHint')"
                    :error="errors.partnerReason"
                    size="full"
                  >
                    <template #default="f">
                      <input :id="f.id" v-model="partner.reason.value" class="input" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="!!errors.partnerReason" />
                    </template>
                  </FormField>
                </div>
                <h4 v-if="side === partnerSide" class="xs muted as-printed">{{ t('partners.pick.asPrinted') }}</h4>
                <div class="form-grid">
                  <template v-for="suffix in PARTY_FIELDS" :key="suffix">
                    <ReviewField
                      v-if="suffix === 'Name' || showHeader(partyField(side, suffix), `party-${side}`)"
                      :id="headerId(partyField(side, suffix))"
                      v-slot="f"
                      :size="suffix === 'Name' ? 'full' : suffix === 'Country' ? 'short' : 'half'"
                      :label="t(`invoice.partyFields.${suffix}`)"
                      :label-prefix="t(`invoice.sections.${side}`)"
                      :review="headerReview(partyField(side, suffix))"
                      :usual-source="usualSource"
                      @take-nav="takeNav(partyField(side, suffix))"
                    >
                      <FormCombobox
                        v-if="suffix === 'Country'"
                        :id="f.id"
                        v-model="form.header[partyField(side, suffix)]"
                        :options="countries"
                        :describedby="f.describedby"
                        :invalid="f.invalid"
                      />
                      <input
                        v-else
                        :id="f.id"
                        v-model="form.header[partyField(side, suffix)]"
                        class="input"
                        :class="{ mono: suffix !== 'Name' }"
                        autocomplete="off"
                        :spellcheck="suffix === 'Name'"
                        :aria-describedby="f.describedby"
                        :aria-invalid="f.invalid"
                      />
                    </ReviewField>
                  </template>
                  <MoreToggle :expanded="isOpen(`party-${side}`)" :hidden="hiddenCount(`party-${side}`)" @toggle="toggleGroup(`party-${side}`)" />
                </div>
              </div>
            </section>

            <section class="panel panel-pad stack" aria-labelledby="amounts-title">
              <h2 id="amounts-title">{{ t('invoice.sections.amounts') }}</h2>
              <div class="form-grid">
                <ReviewField :id="headerId('currency')" v-slot="f" size="full" :label="t('invoice.fields.currency')" :review="headerReview('currency')" :usual-source="usualSource" @take-nav="takeNav('currency')">
                  <FormCombobox :id="f.id" v-model="form.header.currency" :options="currencies" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <ReviewField v-for="a in AMOUNT_FIELDS" :id="headerId(a)" :key="a" v-slot="f" size="short" :label="t(`invoice.fields.${a}`)" :review="headerReview(a)" :usual-source="usualSource" @take-nav="takeNav(a)">
                  <AmountInput :id="f.id" v-model="form.header[a]" :suffix="currency" :describedby="f.describedby" :invalid="f.invalid" />
                </ReviewField>
                <template v-if="isForeign">
                  <ReviewField :id="headerId('fxRate')" v-slot="f" size="short" :label="t('invoice.fields.fxRate')" :review="headerReview('fxRate')" :usual-source="usualSource" @take-nav="takeNav('fxRate')">
                    <AmountInput :id="f.id" v-model="form.header.fxRate" :suffix="`HUF/${currency}`" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                  <ReviewField :id="headerId('fxRateDate')" v-slot="f" size="short" :label="t('invoice.fields.fxRateDate')" :review="headerReview('fxRateDate')" :usual-source="usualSource" @take-nav="takeNav('fxRateDate')">
                    <DateInput :id="f.id" v-model="form.header.fxRateDate" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                  <ReviewField v-if="showHeader('fxRateSource', 'amounts')" :id="headerId('fxRateSource')" v-slot="f" size="short" :label="t('invoice.fields.fxRateSource')" :review="headerReview('fxRateSource')" :usual-source="usualSource" @take-nav="takeNav('fxRateSource')">
                    <FormSelect :id="f.id" v-model="form.header.fxRateSource" :options="fxRateSources" :placeholder="t('invoice.choose')" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                </template>
                <ReviewField v-if="showHeader('reverseChargeText', 'amounts')" :id="headerId('reverseChargeText')" v-slot="f" size="full" :label="t('invoice.fields.reverseChargeText')" :review="headerReview('reverseChargeText')" :usual-source="usualSource" @take-nav="takeNav('reverseChargeText')">
                  <input :id="f.id" v-model="form.header.reverseChargeText" class="input" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
                </ReviewField>
                <MoreToggle :expanded="isOpen('amounts')" :hidden="hiddenCount('amounts')" @toggle="toggleGroup('amounts')" />
              </div>
            </section>

            <section class="panel panel-pad stack" aria-labelledby="lines-title">
              <div class="row-between">
                <h2 id="lines-title">{{ t('invoice.sections.lines') }}</h2>
                <button ref="addLineButton" type="button" class="btn btn-sm" @click="onAddLine">
                  <Plus :size="16" aria-hidden="true" />
                  {{ t('invoice.addLine') }}
                </button>
              </div>
              <div v-if="inv.linePeriods.length" class="stack-sm" data-printed-lines>
                <h3 class="group">{{ t('invoice.printedLines.title') }}</h3>
                <p class="small muted">{{ t('invoice.printedLines.help') }}</p>
                <ul class="printed-lines">
                  <li v-for="(item, n) in inv.linePeriods" :key="n">
                    <span class="printed-name">{{ item.description ?? '–' }}</span>
                    <span v-if="item.amount != null" class="tnum">{{ formatMoney(item.amount, inv.currency) }}</span>
                    <span class="muted">{{ item.periodStart && item.periodEnd ? serverText(`${item.periodStart} – ${item.periodEnd}`) : t('invoice.printedLines.noPeriod') }}</span>
                  </li>
                </ul>
              </div>
              <p v-if="!form.lines.length" class="small secondary">{{ t('invoice.noLines') }}</p>
              <fieldset v-for="(line, i) in form.lines" :key="line.key" class="line">
                <legend class="line-title">
                  {{ line.description ? t('invoice.lineTitleWith', { n: i + 1, description: line.description }) : t('invoice.lineTitle', { n: i + 1 }) }}
                </legend>
                <div class="form-grid">
                  <ReviewField
                    :id="lineId(line, 'vatTreatment')"
                    v-slot="f"
                    size="full"
                    :label="t('invoice.lineFields.vatTreatment')"
                    :review="lineReview(line, i, 'vatTreatment')"
                    :usual-source="usualSource"
                    @take-nav="takeNav(savedPath(line, 'vatTreatment'))"
                  >
                    <FormSelect :id="f.id" v-model="line.vatTreatment" :options="treatments" :placeholder="t('invoice.choose')" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                  <ReviewField
                    v-for="name in LINE_NUMBERS"
                    :id="lineId(line, name)"
                    :key="name"
                    v-slot="f"
                    size="short"
                    :label="t(`invoice.lineFields.${name}`)"
                    :review="lineReview(line, i, name)"
                    :usual-source="usualSource"
                    @take-nav="takeNav(savedPath(line, name))"
                  >
                    <FormCombobox
                      v-if="name === 'vatRate'"
                      :id="f.id"
                      :model-value="line.vatRate"
                      :options="vatRates"
                      allow-custom
                      :label-for="percentLabel"
                      inputmode="decimal"
                      enterkeyhint="done"
                      :describedby="f.describedby"
                      :invalid="f.invalid"
                      @update:model-value="line.vatRate = typedRate($event)"
                    />
                    <AmountInput v-else :id="f.id" v-model="line[name]" :suffix="currency" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                  <template v-if="isForeign">
                    <div v-for="name in (['netHuf', 'vatHuf'] as const)" :key="name" class="ffield-ro f-short">
                      <span :id="`${lineId(line, name)}-label`" class="ro-label">{{ t(`invoice.lineFields.${name}`) }}</span>
                      <output class="readonly-value num" :aria-labelledby="`${lineId(line, name)}-label`">{{ hufOf(line, name) }}</output>
                    </div>
                  </template>
                  <ReviewField
                    :id="lineId(line, 'deductibleShare')"
                    v-slot="f"
                    size="short"
                    :label="t('invoice.lineFields.deductibleShare')"
                    :review="lineReview(line, i, 'deductibleShare')"
                    :usual-source="usualSource"
                    @take-nav="takeNav(savedPath(line, 'deductibleShare'))"
                  >
                    <AmountInput :id="f.id" v-model="line.deductibleShare" suffix="%" :describedby="f.describedby" :invalid="f.invalid" />
                  </ReviewField>
                  <ReviewField
                    v-for="name in visibleLineExtras(line, i)"
                    :id="lineId(line, name)"
                    :key="name"
                    v-slot="f"
                    :size="name === 'description' ? 'full' : 'short'"
                    :label="t(`invoice.lineFields.${name}`)"
                    :review="lineReview(line, i, name)"
                    :usual-source="usualSource"
                    @take-nav="takeNav(savedPath(line, name))"
                  >
                    <DateInput v-if="name === 'taxPoint'" :id="f.id" v-model="line.taxPoint" :describedby="f.describedby" :invalid="f.invalid" />
                    <input v-else :id="f.id" v-model="line.description" class="input" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
                  </ReviewField>
                  <MoreToggle :expanded="isOpen(`line-${line.key}`)" :hidden="hiddenCount(`line-${line.key}`)" @toggle="toggleGroup(`line-${line.key}`)" />
                </div>
                <LineAssetActions
                  :invoice-id="inv.id"
                  :line="savedLine(line)"
                  :purchase="inv.direction === 'INBOUND'"
                  :purchase-month="purchaseMonth"
                  :assets="assets.data.value ?? []"
                  :disabled="dirty"
                  :save-links="linkSaver(line)"
                  @created="onAssetCreated"
                />
                <div>
                  <button type="button" class="btn btn-sm btn-ghost danger-text" @click="onRemoveLine(i)">
                    <Trash2 :size="16" aria-hidden="true" />
                    {{ t('invoice.removeLine', { n: i + 1 }) }}
                  </button>
                </div>
              </fieldset>
            </section>
          </form>

          <section v-if="navReasonNeeded" class="panel panel-pad stack-sm" aria-labelledby="nav-reason-title">
            <h2 id="nav-reason-title">{{ t('invoice.navReason.title') }}</h2>
            <FormField id="nav-reason" :label="t('invoice.navReason.label')" :hint="t('invoice.navReason.hint')" :error="errors.navReason" size="full">
              <template #default="f">
                <textarea :id="f.id" v-model="navReason" class="textarea" rows="3" :aria-describedby="f.describedby" :aria-invalid="!!errors.navReason"></textarea>
              </template>
            </FormField>
          </section>

          <section v-if="overrideOpen" class="panel panel-pad stack-sm" aria-labelledby="override-title">
            <h2 id="override-title">{{ t('invoice.actions.overrideTitle') }}</h2>
            <p class="small secondary">{{ t('invoice.actions.overrideHelp') }}</p>
            <div class="field">
              <label for="override-reason">{{ t('invoice.actions.overrideReason') }}</label>
              <textarea
                id="override-reason"
                v-model="overrideReason"
                class="textarea"
                rows="3"
                :aria-invalid="!!overrideError"
                :aria-describedby="overrideError ? 'override-err' : undefined"
              ></textarea>
              <p v-if="overrideError" id="override-err" class="field-error">{{ overrideError }}</p>
            </div>
            <div class="row">
              <button type="button" class="btn btn-primary" :disabled="pending" @click="submitOverride">{{ t('invoice.actions.overrideSubmit') }}</button>
              <button type="button" class="btn btn-ghost" @click="overrideOpen = false">{{ t('common.cancel') }}</button>
            </div>
          </section>

          <section class="panel panel-pad stack-sm" aria-labelledby="history-title">
            <h2 id="history-title">{{ t('invoice.history.title') }}</h2>
            <InvoiceHistory :invoice-id="inv.id" :currency="inv.currency" :refresh-key="historyKey" />
          </section>

          <div class="actions" data-bottom-bar role="group" :aria-label="t('invoice.actions.label')">
            <p v-if="save.error.value || confirm.error.value" class="field-error" role="alert">{{ save.error.value ?? confirm.error.value }}</p>
            <ReloadLatest v-if="save.stale.value || confirm.stale.value || markStale" @reload="reloadLatest" />
            <p v-if="needsConfirm && nothingToConfirm" id="confirm-empty" class="small secondary">{{ t('invoice.actions.nothingToConfirm') }}</p>
            <div class="action-row">
              <span v-if="dirty" class="xs unsaved" role="status">{{ t('invoice.actions.unsaved') }}</span>
              <a v-else-if="roomy && barStatus?.toChecks" href="#checks-title" class="bar-status small" :class="`tone-${barStatus.tone}`" @click.prevent="focusChecks">
                <CircleAlert :size="16" aria-hidden="true" />
                <span>{{ barStatus.text }}</span>
              </a>
              <span v-else-if="roomy && barStatus" class="bar-status small" :class="`tone-${barStatus.tone}`">
                <CircleCheck :size="16" aria-hidden="true" />
                <span>{{ barStatus.text }}</span>
              </span>
              <span class="grow"></span>
              <button v-if="roomy && secondary" type="button" class="btn" :disabled="secondary.disabled" @click="secondary.run()">
                <component :is="secondary.icon" :size="18" aria-hidden="true" />
                {{ secondary.label }}
              </button>
              <!--
                Save is the form's submit button, so it is the form's default button: Enter in a field
                submits through it (HTML implicit submission), and not while it is disabled.
              -->
              <button
                v-if="primary === saveAction"
                type="submit"
                form="invoice-form"
                class="btn btn-primary"
                :disabled="primary.disabled"
              >
                <component :is="primary.icon" :size="18" aria-hidden="true" />
                {{ primary.label }}
              </button>
              <button
                v-else
                type="button"
                class="btn btn-primary"
                :disabled="primary.disabled"
                :aria-describedby="primary.describedby"
                @click="primary.run()"
              >
                <component :is="primary.icon" :size="18" aria-hidden="true" />
                {{ primary.label }}
              </button>
              <ActionMenu :label="t('invoice.actions.more')" :actions="moreActions" />
            </div>
          </div>
        </div>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.meta {
  gap: var(--s-2) var(--s-3);
  font-size: var(--t-sm);
  color: var(--ink-2);
}

.layout {
  display: flex;
  flex-direction: column;
  gap: var(--s-4);
}

@media (min-width: 64rem) {
  .layout {
    display: grid;
    grid-template-columns: minmax(0, 5fr) minmax(0, 6fr);
    align-items: start;
    gap: var(--s-5);
  }

  .preview-col {
    position: sticky;
    top: var(--s-4);
    height: calc(100dvh - 2 * var(--s-4));
    display: flex;
    flex-direction: column;
  }
}

.preview-fold summary {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  min-height: var(--touch);
  padding: 0 var(--s-4);
  font-weight: 600;
  cursor: pointer;
}

.fold-body {
  padding: 0 var(--s-4) var(--s-4);
}

.badge-with-tip {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
}

/* A computed value in the grid: the same label row height as FormField, so it lines up. */
.ffield-ro {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  min-width: 0;
}

.ro-label {
  display: flex;
  align-items: center;
  height: 1.375rem;
  overflow: hidden;
  font-size: var(--t-sm);
  font-weight: 500;
  color: var(--ink-2);
  white-space: nowrap;
  text-overflow: ellipsis;
}

.group {
  font-size: var(--t-sm);
  color: var(--ink-2);
}

.line {
  display: flex;
  flex-direction: column;
  gap: var(--s-3);
  padding-top: var(--s-4);
  border-top: 1px solid var(--line);
}

.line:first-of-type {
  border-top: 0;
  padding-top: 0;
}

.line legend {
  float: left;
  width: 100%;
  margin-bottom: var(--s-2);
  color: var(--ink);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.impact {
  outline: none;
}

.plain-list {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding-left: var(--s-4);
}

.impact:focus-visible {
  outline: 2px solid var(--focus);
  outline-offset: 2px;
}

.impact-title {
  font-size: var(--t-base);
}

.impact-row {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  list-style: none;
}

.printed-lines {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
}

.printed-lines li {
  display: flex;
  flex-wrap: wrap;
  gap: 0 var(--s-2);
  list-style: none;
  font-size: var(--t-sm);
}

.printed-name {
  font-weight: 500;
  overflow-wrap: anywhere;
}

.checks {
  border-color: color-mix(in srgb, var(--danger) 35%, var(--line));
}

.checks h2 {
  gap: var(--s-2);
  font-size: var(--t-base);
}

.danger-icon {
  color: var(--danger);
}

.check-list {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
}

.check {
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
  list-style: none;
  font-size: var(--t-sm);
  color: var(--warning-soft-ink);
}

.check svg {
  flex-shrink: 0;
  margin-top: 0.2em;
}

.check.is-blocking {
  color: var(--danger);
}

.check-text {
  min-width: 0;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.check-text a {
  font-weight: 600;
}

.success-text {
  gap: var(--s-1);
  color: var(--success-soft-ink);
}

.danger-text {
  color: var(--danger);
}

.danger-text:hover {
  background: var(--danger-soft);
  color: var(--danger-soft-ink);
}

.blocked {
  color: var(--danger-soft-ink);
}

.unsaved {
  color: var(--warning-soft-ink);
  font-weight: 600;
}

/*
 * The action bar sticks to the bottom of the viewport (above the tab bar on phones) as one compact
 * row, opaque so nothing shows through it. It sits last in the form column, so at the end of the
 * page it rests below the history instead of over a field.
 */
.actions {
  position: sticky;
  bottom: calc(3.5rem + 1px + env(safe-area-inset-bottom));
  z-index: 5;
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  padding: var(--s-2) var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-3);
  background: var(--surface);
  box-shadow: var(--shadow-2);
}

.action-row {
  display: flex;
  align-items: center;
  gap: var(--s-2);
}

.bar-status {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  min-width: 0;
  font-weight: 600;
  white-space: nowrap;
}

.bar-status span {
  overflow: hidden;
  text-overflow: ellipsis;
}

.bar-status.tone-danger {
  color: var(--danger);
}

.bar-status.tone-warning {
  color: var(--warning-soft-ink);
}

.bar-status.tone-success {
  color: var(--success-soft-ink);
}

.bar-status.tone-muted {
  color: var(--ink-3);
}

.action-row .grow {
  flex: 1;
}

.action-row .btn-primary {
  min-width: 0;
}

@media (min-width: 60rem) {
  .actions {
    bottom: 0;
    border-bottom-left-radius: 0;
    border-bottom-right-radius: 0;
    border-bottom: 0;
  }
}

.review :deep(.rfield) {
  scroll-margin: 6rem 0 12rem;
}
.as-printed {
  margin-top: var(--s-2);
  text-transform: uppercase;
  letter-spacing: 0.04em;
}

.partner-open {
  grid-column: 1 / -1;
}
</style>
