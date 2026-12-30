import { api, ApiError, unwrap } from '@/api/client'
import type { PartnerKind, PartnerSummary } from '@/api/types'
import type { ComboOption } from '@/components/form/FormCombobox.vue'
import { t } from '@/i18n'

/** The server stores the private individuals' partner under this English name; the UI names it in the owner's language. */
const PRIVATE_PERSONS_NAME = 'Private individuals (not identified)'

/** A partner's name as the owner reads it. */
export function partnerName(p: { displayName: string; kind?: PartnerKind | null }): string {
  return p.kind === 'PRIVATE_PERSON' && p.displayName === PRIVATE_PERSONS_NAME ? t('partners.privatePersons') : p.displayName
}

/** The second line of a partner option: its tax number and country, when known. */
export function partnerHint(p: Pick<PartnerSummary, 'taxNumber' | 'euVatNumber' | 'country'>): string | undefined {
  const parts = [p.taxNumber ?? p.euVatNumber, p.country].filter((x): x is string => !!x)
  return parts.length ? parts.join(' · ') : undefined
}

/** The partner that already has the identifier a refused write gave, to open it instead. */
export function partnerHolding(failure: unknown): { id: string; name: string } | null {
  if (!(failure instanceof ApiError) || failure.code !== 'error.partner.identifierTaken') return null
  const { partnerId, partner } = failure.params
  return typeof partnerId === 'string' && typeof partner === 'string' ? { id: partnerId, name: partner } : null
}

/** How many partners the pick offers at once; typing narrows the rest on the server. */
const PICK_SIZE = 20

/** The partners whose name or identifier matches [query], as combobox options. */
export async function loadPartnerOptions(query: string, signal: AbortSignal): Promise<ComboOption[]> {
  const page = await unwrap(api.GET('/api/v1/partners', { params: { query: { q: query || undefined, size: PICK_SIZE } }, signal }))
  return page.items.map((p) => ({ value: p.id, label: partnerName(p), hint: partnerHint(p) }))
}
