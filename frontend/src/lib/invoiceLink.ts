import type { BankTransaction, Invoice, Money } from '@/api/types'
import { toNumber } from '@/lib/format'

/**
 * Whether linking [tx] to an invoice would make its payments add up to more than the invoice, said
 * before the owner saves. Several rows may pay one invoice together, so a link never moves another
 * row's; these are only warnings: the owner may link a payment to any invoice.
 */
export type LinkWarning =
  /** Paid in full by other payments already. */
  | { kind: 'paid' }
  /** More money than is still unpaid. */
  | { kind: 'over'; payment: Money; unpaid: Money }

/** The rows other than [tx] paying [invoice]. */
export function otherPayments(invoice: Invoice, tx: BankTransaction, rows: BankTransaction[]): BankTransaction[] {
  return rows.filter((r) => r.id !== tx.id && r.invoiceId === invoice.id)
}

export function linkWarning(invoice: Invoice, tx: BankTransaction, rows: BankTransaction[]): LinkWarning | null {
  const payment = invoice.payment
  if (!payment) return null
  const linkedHere = tx.invoiceId === invoice.id
  // Paid in full by others, as InvoicePayment.of decides (a forint invoice with under 1 Ft left is paid).
  if (!linkedHere && payment.status === 'PAID') return otherPayments(invoice, tx, rows).length || payment.unpaid ? { kind: 'paid' } : null
  if (!payment.unpaid || payment.unpaid.currency !== tx.amount.currency) return null
  const paid = Math.abs(toNumber(tx.amount) ?? 0)
  const own = linkedHere ? paid : 0
  // What the other payments leave unpaid: from the totals, since the unpaid figure stops at zero and hides an over-payment.
  const byOthers = payment.byBank ? (toNumber(payment.byBank) ?? 0) + (toNumber(payment.inCash) ?? 0) - own : null
  const unpaid = byOthers === null ? (toNumber(payment.unpaid) ?? 0) + own : (toNumber(invoice.grossAmount) ?? 0) - byOthers
  if (unpaid <= 0) return { kind: 'paid' }
  if (paid - unpaid > 0.005) {
    return { kind: 'over', payment: { amount: String(paid), currency: tx.amount.currency }, unpaid: { amount: String(unpaid), currency: payment.unpaid.currency } }
  }
  return null
}
