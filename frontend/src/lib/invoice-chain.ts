import type { ChainInvoice } from '@/api/types'
import { t } from '@/i18n'
import type { Tone } from '@/lib/labels'

/**
 * The list chip of an original a storno cancels: cancelled only once the storno is confirmed;
 * until then the storno waits for the owner's review and the chip says so.
 */
export function cancellationChip(cancelledBy: ChainInvoice | null | undefined): { label: string; tone: Tone } | null {
  if (!cancelledBy) return null
  return cancelledBy.status === 'CONFIRMED' ? { label: t('invoice.chain.cancelledChip'), tone: 'warning' } : { label: t('invoice.chain.waitingChip'), tone: 'info' }
}
