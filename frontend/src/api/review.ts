import { t } from '@/i18n'
import { isId } from '@/lib/ids'
import { fieldLabel, fromApiString } from '@/lib/invoice-form'
import { api, unwrap } from './client'
import { ifMatch } from './etag'
import { allPages, MAX_PAGE_SIZE } from './paging'
import type { AcceptedProposal, AuditEntry, FieldProvenance, Invoice, InvoiceCheck, InvoiceDetail, InvoicePatch, InvoiceProposal, Issue, Verification } from './types'

/**
 * Invoice review on top of the generated API: provenance and checks read into the form's field
 * paths and value types, saving, confirming, re-extraction proposals, and the invoice's history.
 *
 * The server keys a line's parts as `lines[0].netAmount` and sends every value as a string (amounts
 * as plain decimals, rates as fractions, dates ISO). Here paths become `lines.0.netAmount`, the form's
 * notation, and amounts and rates become numbers, so they compare with what the form holds.
 */

export type ApiValue = string | number | boolean | null

export interface FieldReview {
  source: FieldProvenance['source']
  /** Claude read it with less confidence than the server's LOW_CONFIDENCE (0.8), and its value stands. */
  lowConfidence: boolean
  /** What the source said (NAV's, else Claude's), when the current value differs from it. */
  original?: ApiValue
  /** NAV's value, when NAV reported the field. */
  nav?: ApiValue
}

export interface Check {
  /** Field path (`supplierName`, `lines.0.vatAmount`), or null for the invoice as a whole. */
  field: string | null
  code: string
  message: string
  blocking: boolean
  level: InvoiceCheck['level']
}

export interface InvoiceReview {
  verification: Verification
  provenance: Record<string, FieldReview>
  /** Failed checks, by field: blocking ones stop a plain confirm, the others ask for a look. */
  checks: Check[]
  /** The failed checks the page lists as its problems: [checks] with a repeated pointer listed once. */
  problems: Check[]
  /** What the other checks found, e.g. a bank payment of exactly the gross amount. */
  findings: Check[]
}

/** Mirrors InvoiceChecks.LOW_CONFIDENCE on the server. */
const LOW_CONFIDENCE = 0.8

/** `lines[2].netAmount` → `lines.2.netAmount`; header fields stay as they are. */
export function canonicalField(field: string): string {
  return field.trim().replace(/\[(\d+)\]/g, '.$1')
}

function check(c: InvoiceCheck): Check {
  return { field: c.field ? canonicalField(c.field) : null, code: c.code, message: c.message, blocking: c.blocking, level: c.level }
}

export function reviewOf(invoice: InvoiceDetail): InvoiceReview {
  const provenance: Record<string, FieldReview> = {}
  for (const [raw, p] of Object.entries(invoice.provenance)) {
    const field = canonicalField(raw)
    const entry: FieldReview = { source: p.source ?? null, lowConfidence: p.source === 'CLAUDE' && p.confidence != null && p.confidence < LOW_CONFIDENCE }
    if (p.originalValue != null) entry.original = fromApiString(field, p.originalValue)
    if (p.navValue != null) entry.nav = fromApiString(field, p.navValue)
    provenance[field] = entry
  }
  const checks = withoutRepeats(invoice, invoice.checks.map(check)).map(supplyPointer)
  return {
    verification: invoice.verification,
    provenance,
    checks: checks.filter((c) => c.code !== SUPPLY_DATE_UNKNOWN),
    problems: oncePerLinesTotal(oncePerSupplyDate(checks)),
    findings: invoice.findings.map(check),
  }
}

/**
 * The supply date's question is written out in full once, under "Supply date" (its `supplyDate`), with
 * the fields it asks for right under it; the problems list points there once, and the fields repeat nothing.
 */
function supplyPointer(c: Check): Check {
  return c.code === SUPPLY_DATE_UNKNOWN ? { ...c, message: t('invoice.supply.checkPointer') } : c
}

/** One problem for the supply date, however many fields its question asks for. */
function oncePerSupplyDate(checks: Check[]): Check[] {
  const first = checks.find((c) => c.code === SUPPLY_DATE_UNKNOWN)
  return checks.filter((c) => c.code !== SUPPLY_DATE_UNKNOWN || c === first)
}

const SUPPLY_DATE_UNKNOWN = 'SUPPLY_DATE_UNKNOWN'

/**
 * Lines that do not add up put a check on each total they miss (net, VAT, gross), each shown under
 * its total; the problems list says it once, naming those totals.
 */
function oncePerLinesTotal(checks: Check[]): Check[] {
  const totals = checks.filter((c) => c.code === LINES_DO_NOT_ADD_UP)
  const first = totals[0]
  if (!first || totals.length < 2) return checks
  const fields = totals.map((c) => fieldLabel(c.field!)).join(', ')
  const one: Check = { ...first, field: 'lines', message: t('invoice.checks.linesDoNotAddUp', { fields }) }
  return checks.flatMap((c) => (c === first ? [one] : c.code === LINES_DO_NOT_ADD_UP ? [] : [c]))
}

const LINES_DO_NOT_ADD_UP = 'LINES_DO_NOT_ADD_UP'

/**
 * An inexact storno's figures are in the storno box on the same page (InvoiceChainNotice): its
 * STORNO_NOT_MIRROR checks become one line pointing there, still blocking.
 */
function withoutRepeats(invoice: InvoiceDetail, checks: Check[]): Check[] {
  if (invoice.chain?.reversesExactly !== false) return checks
  const mirror = checks.filter((c) => c.code === 'STORNO_NOT_MIRROR')
  const first = mirror[0]
  if (!first) return checks
  const pointer: Check = { ...first, field: null, message: t('invoice.chain.checkSeeBox') }
  return [pointer, ...checks.filter((c) => c.code !== 'STORNO_NOT_MIRROR')]
}

/**
 * "Needs fixing": the list carries no check results, so this is the invoices whose source reported
 * problems (an unreadable amount, a NAV line the app cannot classify) and which are not settled yet.
 */
export function needsFix(invoice: Invoice): boolean {
  return invoice.status !== 'CANCELLED' && invoice.sourceIssues.length > 0
}

/**
 * Every invoice; optionally only the AI-read invoices nobody has checked, or only the ones the
 * Overview counts as to check (each filtered on the server, by the rule that counts them).
 */
export function listInvoices(options: { aiUnverified?: boolean; toCheck?: boolean } = {}): Promise<Invoice[]> {
  const verification = options.aiUnverified ? 'AI_UNVERIFIED' : undefined
  const toCheck = options.toCheck || undefined
  return allPages((cursor) => unwrap(api.GET('/api/v1/invoices', { params: { query: { cursor, size: MAX_PAGE_SIZE, verification, toCheck } } })))
}

/** The invoice a write is based on: the server refuses the write when it changed since (D6). */
type Based = Pick<Invoice, 'id' | 'version'>

/** The server refuses a change of values NAV holds until it carries a reason. */
export const NAV_NEEDS_REASON = 'error.invoice.navCorrectionNeedsReason'

export function saveInvoice(invoice: Based, patch: InvoicePatch): Promise<InvoiceDetail> {
  return unwrap(api.PATCH('/api/v1/invoices/{id}', { params: { path: { id: invoice.id }, header: ifMatch(invoice.version) }, body: patch }))
}

/** Sets one saved line's asset mark (the asset a sale line sells, or "not an asset"); nothing else on the invoice changes. */
export function markInvoiceLine(invoice: Based, lineNo: number, mark: { soldAssetId: string | null; notAsset: boolean }): Promise<InvoiceDetail> {
  return unwrap(
    api.PUT('/api/v1/invoices/{id}/lines/{lineNo}/asset-mark', { params: { path: { id: invoice.id, lineNo }, header: ifMatch(invoice.version) }, body: mark }),
  )
}

/** Confirms the invoice; `reason` confirms it although a blocking check fails, and is kept in the log. */
export function confirmInvoice(invoice: Based, reason?: string): Promise<InvoiceDetail> {
  const body = reason === undefined ? { override: false } : { override: true, reason }
  return unwrap(api.POST('/api/v1/invoices/{id}/confirm', { params: { path: { id: invoice.id }, header: ifMatch(invoice.version) }, body }))
}

/** Claude reads the document again; the answer is a proposal that changes nothing until accepted. */
export function reExtractInvoice(invoiceId: string, hint: string): Promise<InvoiceProposal> {
  return unwrap(api.POST('/api/v1/invoices/{invoiceId}/re-extract', { params: { path: { invoiceId } }, body: { hint: hint.trim() || null } }))
}

/**
 * Accepts a proposal, once: `fields` takes just those, none accepts it in full (the values the owner
 * typed and NAV's stay). The server saves the invoice and answers which fields it took and skipped.
 */
export function acceptProposal(invoice: Based, proposalId: string, fields?: string[]): Promise<AcceptedProposal> {
  return unwrap(
    api.POST('/api/v1/invoices/{invoiceId}/proposals/{proposalId}/accept', {
      params: { path: { invoiceId: invoice.id, proposalId }, header: ifMatch(invoice.version) },
      body: fields ? { fields } : {},
    }),
  )
}

/**
 * The invoices an issue is about: its `invoiceId`, and any `…Ids` parameter naming invoices (the
 * server sends those as arrays of ids), with the invoice number when the issue gives one. Message
 * params travel as strings, so a merged issue's `invoiceIds` may be one comma-separated string; only
 * well-formed ids count.
 */
export function invoicesOfIssue(issue: Pick<Issue, 'params'>): { id: string; number: string | null }[] {
  const params = issue.params
  const number = typeof params.number === 'string' && params.number !== '–' ? params.number : null
  const ids = new Set<string>()
  const add = (value: unknown) => {
    const id = typeof value === 'string' ? value.trim() : value
    if (isId(id)) ids.add(id)
  }
  add(params.invoiceId)
  for (const [key, value] of Object.entries(params)) {
    if (!/^(input|unverified)?[iI]nvoiceIds$/.test(key)) continue
    if (Array.isArray(value)) value.forEach(add)
    else if (typeof value === 'string') value.split(',').forEach(add)
  }
  return [...ids].map((id) => ({ id, number: ids.size === 1 ? number : null }))
}

/** The invoice's audit entries. The log has no subject filter, so they are picked from the whole log. */
export async function invoiceHistory(id: string): Promise<AuditEntry[]> {
  const all = await allPages((cursor) => unwrap(api.GET('/api/v1/audit-log', { params: { query: { cursor, size: MAX_PAGE_SIZE } } })))
  return all.filter((e) => e.subjectType === 'invoice' && e.subjectId === id)
}

export interface AuditChange {
  field: string
  before?: ApiValue
  after?: ApiValue
  /** False when the entry names the field but not its values. */
  hasValues: boolean
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v)

/**
 * Reads the changed fields out of an audit entry's details: `changes` as a map of
 * `field → { before, after }` (the server's form) or a list of `{ field, before, after }`, or a
 * `fields` list of names only.
 */
export function auditChanges(details: string | null | undefined): { changes: AuditChange[]; other: Record<string, unknown> } {
  let parsed: unknown
  try {
    parsed = details ? JSON.parse(details) : {}
  } catch {
    // Not JSON: the caller shows it as plain text through `other`.
    return { changes: [], other: { details } }
  }
  if (!isObject(parsed)) return { changes: [], other: {} }
  const { changes: rawChanges, fields, ...other } = parsed
  const changes: AuditChange[] = []
  const value = (field: string, v: unknown): ApiValue | undefined => {
    if (v === undefined) return undefined
    if (typeof v === 'string') return fromApiString(field, v)
    return v === null || typeof v === 'number' || typeof v === 'boolean' ? v : JSON.stringify(v)
  }
  const add = (raw: string, before: unknown, after: unknown) => {
    const field = canonicalField(raw)
    changes.push({ field, before: value(field, before), after: value(field, after), hasValues: true })
  }
  if (Array.isArray(rawChanges)) {
    for (const c of rawChanges) if (isObject(c) && typeof c.field === 'string') add(c.field, c.before, c.after)
  } else if (isObject(rawChanges)) {
    for (const [field, c] of Object.entries(rawChanges)) if (isObject(c)) add(field, c.before, c.after)
  }
  if (Array.isArray(fields)) {
    for (const f of fields) if (typeof f === 'string' && !changes.some((c) => c.field === f)) changes.push({ field: canonicalField(f), hasValues: false })
  }
  return { changes, other }
}
