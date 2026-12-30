import type { BankTransaction, Invoice } from '@/api/types'
import { parseDay, toNumber, type Amount } from '@/lib/format'

/**
 * How likely an invoice is the one a bank row pays, to order the owner's choices. Only an order and
 * a hint: the owner links, the app never does from this.
 */
export interface InvoiceFit {
  invoice: Invoice
  /** The row's amount is the invoice's gross or what is still unpaid (in forints for a foreign invoice). */
  amount: boolean
  /** Every word of the invoice's partner name is in the row's counterparty or description. */
  name: boolean
  /** Days from the issue date to the booking; null for an invoice without an issue date. */
  days: number | null
  score: number
}

/** Company forms say nothing about who a party is ("Kft", "GmbH"). */
const LEGAL_FORMS = new Set(['kft', 'bt', 'zrt', 'nyrt', 'kkt', 'ev', 'gmbh', 'ltd', 'llc', 'inc', 'sa', 'sro', 'ag', 'co', 'plc'])
/** A bank converts at its own rate, so a forint payment of a foreign invoice differs a little from its forint value. */
const FX_TOLERANCE = 0.01
/** A card subscription is charged a few days before its invoice is dated; a transfer follows within weeks. */
const EARLIEST_DAYS = -7
const LATEST_DAYS = 60
const DAY_MS = 86_400_000
/** How far the booking is from the issue date; an undated invoice sorts last. */
const distance = (fit: InvoiceFit) => (fit.days === null ? Number.MAX_SAFE_INTEGER : Math.abs(fit.days))

const words = (text: string | null | undefined) =>
  (text ?? '')
    .normalize('NFD')
    .replace(/\p{M}/gu, '')
    .toLocaleLowerCase()
    .split(/[^\p{L}\p{N}]+/u)
    .filter((w) => w.length >= 2 && !LEGAL_FORMS.has(w))

/** The partner the invoice is with as it prints it: the customer of a sale, the supplier of a purchase. */
export function invoiceParty(invoice: Invoice): string | null | undefined {
  return invoice.direction === 'OUTBOUND' ? invoice.customerName : invoice.supplierName
}

function amountFits(tx: BankTransaction, invoice: Invoice): boolean {
  const paid = Math.abs(toNumber(tx.amount) ?? NaN)
  const same = (value: Amount) => {
    const n = toNumber(value)
    return n !== null && Math.abs(n - paid) < 0.005
  }
  if (invoice.currency === tx.amount.currency) {
    return same(invoice.grossAmount) || (invoice.payment?.unpaid?.currency === tx.amount.currency && same(invoice.payment.unpaid))
  }
  const grossHuf = toNumber(invoice.grossHuf)
  return tx.amount.currency === 'HUF' && grossHuf !== null && grossHuf > 0 && Math.abs(paid - grossHuf) <= grossHuf * FX_TOLERANCE
}

function nameFits(tx: BankTransaction, invoice: Invoice): boolean {
  const party = words(invoiceParty(invoice))
  if (!party.length) return false
  const bank = new Set([...words(tx.counterparty), ...words(tx.description)])
  return party.every((w) => bank.has(w))
}

export function fitOf(tx: BankTransaction, invoice: Invoice): InvoiceFit {
  const amount = amountFits(tx, invoice)
  const name = nameFits(tx, invoice)
  const days = invoice.issueDate ? Math.round((parseDay(tx.bookedAt.slice(0, 10)).getTime() - parseDay(invoice.issueDate).getTime()) / DAY_MS) : null
  const close = days !== null && days >= EARLIEST_DAYS && days <= LATEST_DAYS
  return { invoice, amount, name, days, score: (amount ? 4 : 0) + (name ? 2 : 0) + (close ? 1 : 0) }
}

/**
 * The invoices, likeliest first: by amount, name and date, then the closest issue date. The first is
 * the suggestion when its amount or name fits and nothing else fits as well: of two equally good
 * candidates the owner picks, the app does not.
 */
export function rankInvoices(tx: BankTransaction, invoices: Invoice[]): { ranked: InvoiceFit[]; suggested: InvoiceFit | null } {
  const ranked = invoices
    .map((i) => fitOf(tx, i))
    .sort((a, b) => b.score - a.score || distance(a) - distance(b))
  const [first, second] = ranked
  const suggested = first && (first.amount || first.name) && (!second || first.score > second.score) ? first : null
  return { ranked, suggested }
}
