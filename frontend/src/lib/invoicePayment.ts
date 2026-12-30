import type { Invoice } from '@/api/types'
import { t } from '@/i18n'
import { formatMoney } from '@/lib/format'
import type { Tone } from '@/lib/labels'

const TONES: Record<NonNullable<Invoice['payment']>['status'], Tone> = { PAID: 'success', PART_PAID: 'warning', UNPAID: 'neutral' }

/**
 * Whether the invoice is paid, as the server's InvoicePayment.of decides (a forint invoice with under
 * 1 Ft left is paid): paid, part paid with what is left, or unpaid. A cancelled invoice is owed by
 * nobody, and a draft without amounts has nothing to pay, so neither says anything (null).
 */
export function paymentState(invoice: Pick<Invoice, 'status' | 'payment'>): { label: string; tone: Tone } | null {
  const payment = invoice.payment
  if (!payment || invoice.status === 'CANCELLED') return null
  return { label: t(`invoice.payment.${payment.status}`, { amount: formatMoney(payment.unpaid, null, 'exact') }), tone: TONES[payment.status] }
}
