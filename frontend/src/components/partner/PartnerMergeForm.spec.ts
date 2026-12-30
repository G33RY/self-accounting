import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'

/** Two invented partners that are the same café under two names. */
const survivor = { id: 'p-1', version: 2, displayName: 'Kávézó Bt', identifiers: [], decisions: [], mergeSuggestions: [] }
const absorbed = { id: 'p-2', version: 5, displayName: 'Kavezo Bt.', identifiers: [], decisions: [], mergeSuggestions: [] }

vi.mock('@/api/client', () => ({
  api: { GET: () => Promise.resolve({ data: absorbed }) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: PartnerMergeForm } = await import('./PartnerMergeForm.vue')
const { default: PartnerPick } = await import('./PartnerPick.vue')

describe('PartnerMergeForm', () => {
  it('says which partner stays and what moves to it, and names both on the button', async () => {
    const w = mount(PartnerMergeForm, { props: { partner: survivor as never } })
    w.findComponent(PartnerPick).vm.$emit('update:modelValue', absorbed.id)
    await flushPromises()

    expect(w.find('[data-merge-summary]').text()).toBe(
      'Kavezo Bt. becomes part of Kávézó Bt: its names, identifiers, addresses, decisions, invoices and bank rows move over, and the name Kávézó Bt stays.',
    )
    expect(w.find('button[type="submit"]').text()).toBe('Merge Kavezo Bt. into Kávézó Bt')
    w.unmount()
  })
})
