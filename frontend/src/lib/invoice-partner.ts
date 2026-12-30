import { computed, ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import type { InvoiceDetail, InvoicePatch } from '@/api/types'
import { partnerName } from '@/lib/partners'

/** The error the server answers when the chosen partner does not hold the tax number the invoice prints. */
export const PARTNER_NEEDS_REASON = 'error.invoice.partnerNeedsReason'

/** A Hungarian tax number's first eight digits (törzsszám), the part a partner is identified by. */
const TORZSSZAM_DIGITS = 8
/** A tax number is one partner's; a few results are plenty to find it among names that contain it. */
const HOLDER_LOOKUP_SIZE = 5

/**
 * The partner pick on the invoice form (design §9.3): part of the form, saved with Save in the same
 * PATCH. `chosenId` is the picked partner, `''` to hand the link back to the automatic resolution.
 */
export function useInvoicePartner() {
  const savedId = ref('')
  const chosenId = ref('')
  const chosenLabel = ref<string | undefined>()
  const reason = ref('')
  /** This choice needs a reason (the server said so, or the printed number is `holder`'s); the field stays until the form is reloaded. */
  const reasonNeeded = ref(false)
  /** The partner holding the printed tax number, when it is not the chosen one. */
  const holder = ref<{ name: string; printed: string } | null>(null)

  function reset(invoice: InvoiceDetail) {
    savedId.value = invoice.partner?.id ?? ''
    chosenId.value = savedId.value
    chosenLabel.value = invoice.partner?.displayName
    reason.value = ''
    reasonNeeded.value = false
    holder.value = null
  }

  const changed = computed(() => chosenId.value !== savedId.value)

  /** The PATCH's `partner` part, or nothing when the pick is unchanged. */
  const patch = computed<InvoicePatch['partner']>(() =>
    changed.value ? { partnerId: chosenId.value || null, reason: reason.value.trim() || null } : undefined,
  )

  function choose(id: string, label?: string) {
    chosenId.value = id
    if (label !== undefined) chosenLabel.value = label
  }

  /**
   * Asks the server who holds the tax number the invoice prints on the partner's side whenever the
   * pick or that number changes, so a choice of another partner asks for its reason before Save
   * instead of after it. Save is still the server's to refuse.
   */
  function followPrintedTaxNumber(printed: () => string) {
    let generation = 0
    watch([chosenId, printed], async ([id, number]) => {
      const mine = ++generation
      holder.value = null
      const base = number.replace(/\D/g, '').slice(0, TORZSSZAM_DIGITS)
      if (!changed.value || !id || base.length < TORZSSZAM_DIGITS) return
      try {
        const page = await unwrap(api.GET('/api/v1/partners', { params: { query: { q: base, size: HOLDER_LOOKUP_SIZE } } }))
        const held = page.items.find((p) => p.taxNumber === base)
        if (mine !== generation || !held || held.id === id) return
        holder.value = { name: partnerName(held), printed: number.trim() }
        reasonNeeded.value = true
      } catch (e) {
        // Only the early warning is lost: Save still sends the choice, and the server asks for the reason.
        console.warn('Could not look up who holds the printed tax number', e)
      }
    })
  }

  return { chosenId, chosenLabel, reason, reasonNeeded, holder, changed, patch, reset, choose, followPrintedTaxNumber }
}
