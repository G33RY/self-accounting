import { isIsoDate } from './date-input'
import type { Invoice, InvoiceLine, InvoicePatch, LinePatch, VatTreatment } from '@/api/types'
import type { ApiValue } from '@/api/review'
import { t, type Locale, type MessageKey } from '@/i18n'
import type { Money } from '@/api/types'
import { amountInput, decimalText, formatDate, formatDecimal, formatHuf, formatMoney, formatPercent, hufMoney, parseAmount, toNumber } from './format'
import { directionLabel, invoiceStatus, vatTreatment } from './labels'

/**
 * The invoice review form as plain data, apart from the page so it can be tested: loading an
 * invoice into text fields, reading them back into a PATCH, live arithmetic hints, and applying a
 * value from NAV or a re-extraction proposal.
 *
 * Field paths are the ones the backend uses for provenance and checks: a header field by name
 * (`supplierTaxNumber`) and a line field as `lines.<index>.<name>`, the index counting the saved
 * invoice's lines from 0. Rates and deductible shares are fractions in the API (0.27) and percents
 * in the form ("27").
 */

export const HEADER_TEXT = [
  'invoiceNumber',
  'supplierName',
  'supplierTaxNumber',
  'supplierEuVatNumber',
  'supplierCountry',
  'customerName',
  'customerTaxNumber',
  'customerEuVatNumber',
  'customerCountry',
  'currency',
  'fxRateSource',
  'reverseChargeText',
] as const
export const HEADER_DATES = ['issueDate', 'deliveryDate', 'paymentDueDate', 'fxRateDate', 'billingPeriodStart', 'billingPeriodEnd', 'paidDate'] as const
export const HEADER_AMOUNTS = ['netAmount', 'vatAmount', 'grossAmount', 'fxRate'] as const
export const HEADER_CHOICES = ['direction', 'goodsOrServices', 'billingKind'] as const

export type HeaderField = (typeof HEADER_TEXT)[number] | (typeof HEADER_DATES)[number] | (typeof HEADER_AMOUNTS)[number] | (typeof HEADER_CHOICES)[number]
export const HEADER_FIELDS: readonly HeaderField[] = [...HEADER_CHOICES, ...HEADER_TEXT, ...HEADER_DATES, ...HEADER_AMOUNTS]

/** The details that make an invoice something to check and confirm; with none of them and no line it is empty. */
const DETAIL_FIELDS = [
  'invoiceNumber',
  'issueDate',
  'deliveryDate',
  'supplierName',
  'supplierTaxNumber',
  'customerName',
  'customerTaxNumber',
  'netAmount',
  'vatAmount',
  'grossAmount',
] as const satisfies readonly HeaderField[]

/** A saved invoice with nothing read or typed into it yet. */
export function invoiceIsEmpty(inv: Invoice): boolean {
  return DETAIL_FIELDS.every((name) => inv[name] == null || inv[name] === '') && !inv.lines.length
}

/** The form with nothing filled in, so there is nothing to confirm. */
export function formIsEmpty(form: InvoiceForm): boolean {
  return DETAIL_FIELDS.every((name) => !form.header[name].trim()) && !form.lines.length
}

export const LINE_AMOUNTS = ['netAmount', 'vatAmount', 'grossAmount', 'netHuf', 'vatHuf'] as const
export const LINE_PERCENTS = ['vatRate', 'deductibleShare'] as const
export type LineField = 'description' | 'vatTreatment' | 'taxPoint' | (typeof LINE_AMOUNTS)[number] | (typeof LINE_PERCENTS)[number]
export const LINE_FIELDS: readonly LineField[] = ['description', 'vatTreatment', 'vatRate', ...LINE_AMOUNTS, 'deductibleShare', 'taxPoint']

export const GOODS_OR_SERVICES = ['SERVICES', 'GOODS', 'MIXED'] as const

/** What an invoice bills, which decides a foreign supplier's supply date (Áfa tv. 55–59. §). */
export const BILLING_KINDS = ['ONE_OFF', 'PERIODIC', 'PREPAYMENT'] as const

/** A line's place in the asset library, set by the line's asset actions, never typed: a save sends it back unchanged. */
export interface LineLinks {
  assetId: string | null
  soldAssetId: string | null
  notAsset: boolean
}

export interface LineForm extends Record<LineField, string> {
  /** Stable identity for rendering; survives adding and removing lines. */
  key: number
  /** This line's index in the saved invoice, or null for a line added here. */
  origIndex: number | null
  links: LineLinks
}

const NO_LINKS: LineLinks = { assetId: null, soldAssetId: null, notAsset: false }

export function linksOf(line: InvoiceLine | null | undefined): LineLinks {
  return line ? { assetId: line.assetId ?? null, soldAssetId: line.soldAssetId ?? null, notAsset: line.notAsset } : { ...NO_LINKS }
}

function sameLinks(a: LineLinks, b: LineLinks): boolean {
  return a.assetId === b.assetId && a.soldAssetId === b.soldAssetId && a.notAsset === b.notAsset
}

export interface InvoiceForm {
  header: Record<HeaderField, string>
  lines: LineForm[]
}

type Kind = 'text' | 'date' | 'amount' | 'percent' | 'choice'

function baseName(field: string): string {
  const parts = field.split('.')
  return parts[parts.length - 1] ?? field
}

export function kindOf(field: string): Kind {
  const name = baseName(field)
  if ((LINE_PERCENTS as readonly string[]).includes(name)) return 'percent'
  if ((LINE_AMOUNTS as readonly string[]).includes(name) || (HEADER_AMOUNTS as readonly string[]).includes(name)) return 'amount'
  if ((HEADER_DATES as readonly string[]).includes(name) || name === 'taxPoint') return 'date'
  if ((HEADER_CHOICES as readonly string[]).includes(name) || name === 'vatTreatment') return 'choice'
  return 'text'
}

/** "lines.2.netAmount" → { index: 2, name: "netAmount" }; a header field → null. */
export function lineFieldOf(field: string): { index: number; name: LineField } | null {
  const match = /^lines\.(\d+)\.(\w+)$/.exec(field)
  if (!match || !(LINE_FIELDS as readonly string[]).includes(match[2] ?? '')) return null
  return { index: Number(match[1]), name: match[2] as LineField }
}

const roundTo = (n: number, digits: number) => Math.round(n * 10 ** digits) / 10 ** digits

/** A line's forint amounts come as Money; the form holds the number, the API takes Money back. */
const HUF_AMOUNTS: readonly string[] = ['netHuf', 'vatHuf']

/** An invoice field as the form compares it: a forint Money as its amount text. */
function plain(value: ApiValue | Money | undefined): ApiValue | undefined {
  return value !== null && typeof value === 'object' ? value.amount : value
}

/** A form value as the PATCH takes it: amounts as exact decimal text, forint amounts as Money (D11). */
function forApi(field: string, value: ApiValue): unknown {
  const name = baseName(field)
  if (typeof value !== 'number' || kindOf(field) !== 'amount' || name === 'fxRate') return value
  return HUF_AMOUNTS.includes(name) ? hufMoney(value) : decimalText(value)
}

/** An API value as the form shows it. */
export function toInput(field: string, apiValue: ApiValue | Money | undefined, lang: Locale): string {
  const raw = plain(apiValue)
  if (raw === null || raw === undefined) return ''
  const value = typeof raw === 'string' ? fromApiString(field, raw) : raw
  const kind = kindOf(field)
  if (kind === 'amount' && typeof value === 'number') return amountInput(value, lang)
  if (kind === 'percent' && typeof value === 'number') return amountInput(roundTo(value * 100, 4), lang)
  return String(value)
}

/** What a form field holds, as the API takes it; NaN for a number field that does not parse. */
export function fromInput(field: string, text: string, lang: Locale): ApiValue {
  const kind = kindOf(field)
  if (kind === 'amount') return parseAmount(text, lang)
  if (kind === 'percent') {
    const n = parseAmount(text, lang)
    return n === null || Number.isNaN(n) ? n : roundTo(n / 100, 6)
  }
  const trimmed = text.trim()
  if (baseName(field) === 'currency') return trimmed.toUpperCase() || null
  return trimmed || null
}

let nextKey = 1

function lineForm(line: InvoiceLine | null, origIndex: number | null, lang: Locale): LineForm {
  const form = { key: nextKey++, origIndex, links: linksOf(line) } as LineForm
  for (const name of LINE_FIELDS) form[name] = line ? toInput(name, line[name], lang) : ''
  if (!line) form.deductibleShare = '100'
  return form
}

export function formFromInvoice(inv: Invoice, lang: Locale): InvoiceForm {
  const header = {} as Record<HeaderField, string>
  for (const name of HEADER_FIELDS) header[name] = toInput(name, inv[name], lang)
  return { header, lines: inv.lines.map((line, i) => lineForm(line, i, lang)) }
}

/**
 * Rewrites the number fields after a language switch ("1234,5" → "1234.5"), so what the owner
 * typed keeps its value. A field that did not parse is left as typed.
 */
export function relocalizeForm(form: InvoiceForm, from: Locale, to: Locale): void {
  const convert = (field: string, text: string) => {
    const kind = kindOf(field)
    if (kind !== 'amount' && kind !== 'percent') return text
    const n = parseAmount(text, from)
    return n === null || Number.isNaN(n) ? text : amountInput(n, to)
  }
  for (const name of HEADER_FIELDS) form.header[name] = convert(name, form.header[name])
  for (const line of form.lines) for (const name of LINE_FIELDS) line[name] = convert(name, line[name])
}

export function addLine(form: InvoiceForm, lang: Locale): LineForm {
  const line = lineForm(null, null, lang)
  form.lines.push(line)
  return line
}

/** The form line holding the saved invoice's line [index], if it is still there. */
export function lineAt(form: InvoiceForm, index: number): LineForm | undefined {
  return form.lines.find((l) => l.origIndex === index)
}

/** The path provenance and checks use for a form field: by the line's index in the saved invoice. */
export function savedPath(line: LineForm, name: LineField): string | null {
  return line.origIndex === null ? null : `lines.${line.origIndex}.${name}`
}

/** The form's value for a field path, as the API would take it (undefined: no such line in the form). */
export function formValue(form: InvoiceForm, field: string, lang: Locale): ApiValue | undefined {
  const line = lineFieldOf(field)
  if (line) {
    const target = lineAt(form, line.index)
    return target ? fromInput(line.name, target[line.name], lang) : undefined
  }
  if ((HEADER_FIELDS as readonly string[]).includes(field)) return fromInput(field, form.header[field as HeaderField], lang)
  return undefined
}

/**
 * Puts an API value into the form: from NAV, or an accepted re-extraction change. A value for a
 * line the form does not have (the proposal found more lines) adds that line.
 */
export function applyValue(form: InvoiceForm, field: string, value: ApiValue, lang: Locale): boolean {
  const line = lineFieldOf(field)
  if (line) {
    let target = lineAt(form, line.index)
    if (!target) {
      target = lineForm(null, line.index, lang)
      form.lines.push(target)
    }
    target[line.name] = toInput(line.name, value, lang)
    return true
  }
  if (!(HEADER_FIELDS as readonly string[]).includes(field)) return false
  form.header[field as HeaderField] = toInput(field, value, lang)
  return true
}

export function sameValue(a: ApiValue | undefined, b: ApiValue | undefined): boolean {
  const empty = (v: ApiValue | undefined) => v === null || v === undefined || v === ''
  if (empty(a) || empty(b)) return empty(a) && empty(b)
  if (typeof a === 'number' || typeof b === 'number') {
    const x = Number(a)
    const y = Number(b)
    return Number.isFinite(x) && Number.isFinite(y) && Math.abs(x - y) < 1e-9
  }
  return String(a).trim() === String(b).trim()
}

export interface FormResult {
  patch: InvoicePatch | null
  /** Field path (current line position: `lines.<i>.<name>`) → message. */
  errors: Record<string, string>
  /** True when something differs from the saved invoice. */
  changed: boolean
}

/**
 * Reads the form back into a PATCH: the header fields that changed and, when any line changed, all
 * lines (the API replaces them as a whole). With `requireTreatment`, a line without a VAT treatment
 * is an error, because the invoice cannot be confirmed without one.
 */
/**
 * A line's forint amounts are not typed: the server works them out from the amount and the rate.
 * Once the line's amounts, the currency or the rate change, the saved forints are out of date, so
 * the patch leaves them empty for the server to fill again (the page shows the expected value).
 */
function hufOutdated(form: InvoiceForm, inv: Invoice, line: LineForm, lang: Locale): boolean {
  const saved = line.origIndex === null ? undefined : inv.lines[line.origIndex]
  if (!saved) return true
  return (
    !sameValue(fromInput('currency', form.header.currency, lang), inv.currency) ||
    !sameValue(fromInput('fxRate', form.header.fxRate, lang), inv.fxRate) ||
    !sameValue(fromInput('netAmount', line.netAmount, lang), saved.netAmount) ||
    !sameValue(fromInput('vatAmount', line.vatAmount, lang), saved.vatAmount)
  )
}

/** The forint amount a line has, or will have once saved; null while it cannot be known (no rate). */
export function lineHuf(form: InvoiceForm, inv: Invoice, line: LineForm, name: 'netHuf' | 'vatHuf', lang: Locale): number | null {
  if (!hufOutdated(form, inv, line, lang)) return toNumber(inv.lines[line.origIndex ?? -1]?.[name])
  const amount = fromInput(name === 'netHuf' ? 'netAmount' : 'vatAmount', line[name === 'netHuf' ? 'netAmount' : 'vatAmount'], lang)
  if (typeof amount !== 'number' || Number.isNaN(amount)) return null
  if (fromInput('currency', form.header.currency, lang) === 'HUF') return amount
  const rate = fromInput('fxRate', form.header.fxRate, lang)
  return typeof rate === 'number' && !Number.isNaN(rate) ? roundTo(amount * rate, 2) : null
}

/** A billed period means something only for PERIODIC billing: with another kind chosen it is hidden and not saved. */
export function periodIgnored(form: InvoiceForm): boolean {
  return !!form.header.billingKind && form.header.billingKind !== 'PERIODIC'
}

export function buildPatch(form: InvoiceForm, inv: Invoice, lang: Locale, options: { requireTreatment?: boolean } = {}): FormResult {
  const errors: Record<string, string> = {}
  const patch: Record<string, unknown> = {}
  let changed = false

  const ignored = periodIgnored(form)
  for (const name of HEADER_FIELDS) {
    if (ignored && (name === 'billingPeriodStart' || name === 'billingPeriodEnd')) continue
    const value = fromInput(name, form.header[name], lang)
    if (typeof value === 'number' && Number.isNaN(value)) {
      errors[name] = t('invoice.errors.notNumber')
      continue
    }
    if (name === 'currency' && typeof value === 'string' && !/^[A-Z]{3}$/.test(value)) errors[name] = t('invoice.errors.currency')
    if (kindOf(name) === 'date' && typeof value === 'string' && !isIsoDate(value)) errors[name] = t('invoice.errors.date')
    if (!sameValue(value, inv[name])) {
      patch[name] = forApi(name, value)
      changed = true
    }
  }

  const periodStart = fromInput('billingPeriodStart', form.header.billingPeriodStart, lang)
  const periodEnd = fromInput('billingPeriodEnd', form.header.billingPeriodEnd, lang)
  if (!ignored && typeof periodStart === 'string' && typeof periodEnd === 'string' && isIsoDate(periodStart) && isIsoDate(periodEnd) && periodEnd < periodStart) {
    errors.billingPeriodEnd = t('invoice.errors.periodReversed')
  }

  const lines: LinePatch[] = form.lines.map((line, i) => {
    const out: Record<string, unknown> = {}
    for (const name of LINE_FIELDS) {
      const value = fromInput(name, line[name], lang)
      if (typeof value === 'number' && Number.isNaN(value)) {
        errors[`lines.${i}.${name}`] = t('invoice.errors.notNumber')
        out[name] = null
        continue
      }
      if (kindOf(name) === 'percent' && typeof value === 'number' && (value < 0 || value > 1)) errors[`lines.${i}.${name}`] = t('invoice.errors.percent')
      if (kindOf(name) === 'date' && typeof value === 'string' && !isIsoDate(value)) errors[`lines.${i}.${name}`] = t('invoice.errors.date')
      out[name] = forApi(name, value)
    }
    if (hufOutdated(form, inv, line, lang)) {
      out.netHuf = null
      out.vatHuf = null
    }
    if (options.requireTreatment && !line.vatTreatment) errors[`lines.${i}.vatTreatment`] = t('invoice.errors.treatmentNeeded')
    Object.assign(out, line.links)
    return out as LinePatch
  })
  const linesChanged =
    form.lines.length !== inv.lines.length ||
    form.lines.some(
      (line, i) =>
        line.origIndex !== i ||
        !sameLinks(line.links, linksOf(inv.lines[i])) ||
        LINE_FIELDS.some((name) => !sameValue(fromInput(name, line[name], lang), plain(inv.lines[i]?.[name]))),
    )
  if (linesChanged) {
    patch.lines = lines
    changed = true
  }
  const ok = Object.keys(errors).length === 0
  return { patch: ok ? (patch) : null, errors, changed }
}

export type HintCode = 'lineVat' | 'lineGross' | 'netTotal' | 'vatTotal' | 'grossTotal'

export interface ArithmeticHint {
  /** The field the hint sits next to (current line position for lines). */
  field: string
  code: HintCode
  expected: number
  actual: number
}

/**
 * Sums that do not add up, while the owner types: net × rate against VAT and net + VAT against
 * gross on each line, the lines against the totals, and net + VAT against gross on the invoice.
 * Forints tolerate a forint of rounding, other currencies a cent.
 */
export function arithmeticHints(form: InvoiceForm, lang: Locale): ArithmeticHint[] {
  const tolerance = (form.header.currency || 'HUF').toUpperCase() === 'HUF' ? 1 : 0.011
  const num = (field: string, text: string): number | null => {
    const v = fromInput(field, text, lang)
    return typeof v === 'number' && Number.isFinite(v) ? v : null
  }
  const off = (a: number, b: number) => Math.abs(a - b) > tolerance
  const hints: ArithmeticHint[] = []
  const nets: (number | null)[] = []
  const vats: (number | null)[] = []

  form.lines.forEach((line, i) => {
    const net = num('netAmount', line.netAmount)
    const rate = num('vatRate', line.vatRate)
    const vat = num('vatAmount', line.vatAmount)
    const gross = num('grossAmount', line.grossAmount)
    nets.push(net)
    vats.push(vat)
    // An EU goods line's rate is the one the buyer self-assesses at; the supplier charged no VAT (Áfa tv. 19. § a)).
    const selfAssessedRate = line.vatTreatment === 'EU_GOODS_PURCHASE'
    if (!selfAssessedRate && net !== null && rate !== null && vat !== null && off(roundTo(net * rate, 2), vat)) {
      hints.push({ field: `lines.${i}.vatAmount`, code: 'lineVat', expected: roundTo(net * rate, 2), actual: vat })
    }
    if (net !== null && vat !== null && gross !== null && off(net + vat, gross)) {
      hints.push({ field: `lines.${i}.grossAmount`, code: 'lineGross', expected: roundTo(net + vat, 2), actual: gross })
    }
  })

  const net = num('netAmount', form.header.netAmount)
  const vat = num('vatAmount', form.header.vatAmount)
  const gross = num('grossAmount', form.header.grossAmount)
  const sum = (values: (number | null)[]) => (values.length && values.every((v) => v !== null) ? roundTo((values).reduce((a, b) => a + b, 0), 2) : null)
  const lineNet = sum(nets)
  const lineVat = sum(vats)
  if (net !== null && lineNet !== null && off(lineNet, net)) hints.push({ field: 'netAmount', code: 'netTotal', expected: lineNet, actual: net })
  if (vat !== null && lineVat !== null && off(lineVat, vat)) hints.push({ field: 'vatAmount', code: 'vatTotal', expected: lineVat, actual: vat })
  if (net !== null && vat !== null && gross !== null && off(net + vat, gross)) hints.push({ field: 'grossAmount', code: 'grossTotal', expected: roundTo(net + vat, 2), actual: gross })
  return hints
}

/**
 * A value as the server sends it in provenance, proposals and the audit log (always a string:
 * amounts plain decimals, rates fractions) in the form's types: numbers for amounts and rates.
 * The combined `lines` field ("0.27|10000|2700|12700; …") stays a string.
 */
export function fromApiString(field: string, value: string | null): ApiValue {
  if (value === null) return null
  const kind = kindOf(field)
  if (kind !== 'amount' && kind !== 'percent') return value
  const n = Number(value)
  return value.trim() !== '' && Number.isFinite(n) ? n : value
}

/** The server's combined `lines` value as words: "27% · net HUF 10,000 · VAT HUF 2,700 · gross HUF 12,700; …". */
function linesText(value: string, currency: string | null | undefined): string {
  return value
    .split(';')
    .map((line) => {
      const [rate, net, vat, gross] = line.split('|').map((part) => (part.trim() === '' ? null : Number(part)))
      return t('invoice.linesValue', {
        rate: rate == null || Number.isNaN(rate) ? '–' : formatPercent(rate),
        net: net == null || Number.isNaN(net) ? '–' : formatMoney(net, currency, 'exact'),
        vat: vat == null || Number.isNaN(vat) ? '–' : formatMoney(vat, currency, 'exact'),
        gross: gross == null || Number.isNaN(gross) ? '–' : formatMoney(gross, currency, 'exact'),
      })
    })
    .join('; ')
}

/** "Supplier tax number", "Line 2 · Net". */
export function fieldLabel(field: string): string {
  const line = lineFieldOf(field)
  if (line) return t('invoice.lineFieldLabel', { n: line.index + 1, field: t(`invoice.lineFields.${line.name}` as MessageKey) })
  if ((HEADER_FIELDS as readonly string[]).includes(field)) return t(`invoice.fields.${field}` as MessageKey)
  if (field === 'lines') return t('invoice.linesField')
  return field
}

/** A field's API value as words and figures: an amount with its currency, a date, an enum's name. */
export function displayValue(field: string, value: ApiValue | undefined, currency: string | null | undefined): string {
  if (value === null || value === undefined || value === '') return '–'
  if (field === 'lines' && typeof value === 'string') return linesText(value, currency)
  const name = baseName(field)
  const kind = kindOf(field)
  if (kind === 'amount' && typeof value === 'number') {
    if (name === 'netHuf' || name === 'vatHuf') return formatHuf(value)
    if (name === 'fxRate') return formatDecimal(value)
    // As the invoice prints it, to the fillér, so the history agrees with the page's own figures.
    return formatMoney(value, currency, 'exact')
  }
  if (kind === 'percent' && typeof value === 'number') return formatPercent(value)
  if (kind === 'date' && typeof value === 'string') return formatDate(value)
  if (name === 'vatTreatment') return vatTreatment[value as VatTreatment]?.label ?? String(value)
  if (name === 'direction') return directionLabel[value as Invoice['direction']] ?? String(value)
  if (name === 'goodsOrServices') return (GOODS_OR_SERVICES as readonly string[]).includes(String(value)) ? t(`invoice.goods.${value}` as MessageKey) : String(value)
  if (name === 'billingKind') return (BILLING_KINDS as readonly string[]).includes(String(value)) ? t(`invoice.billing.${value}` as MessageKey) : String(value)
  if (name === 'status') return invoiceStatus[value as Invoice['status']]?.label ?? String(value)
  return String(value)
}
