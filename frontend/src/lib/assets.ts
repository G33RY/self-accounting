import type { AssetStatus } from '@/api/types'
import { t } from '@/i18n'
import type { Tone } from '@/lib/labels'

/** An asset in use is the normal case; a sold or disposed of one is history. */
export function statusTone(status: AssetStatus): Tone {
  return status === 'IN_USE' ? 'success' : 'neutral'
}

/** Why a purchase line shows no deducted VAT, in words; never a 0 that reads like a real amount. */
export function unknownVatText(reason: string): string {
  if (reason === 'INVOICE_NOT_REVIEWED') return t('assets.detail.unknownINVOICE_NOT_REVIEWED')
  if (reason === 'LINE_CANCELLED') return t('assets.detail.unknownLINE_CANCELLED')
  return t('assets.detail.unknownOther')
}
