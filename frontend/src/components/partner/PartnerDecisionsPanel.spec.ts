import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'

/** An invented German hosting supplier that charges the card on the day it issues the invoice. */
const partner = {
  id: '0190a4b2-7c00-7000-8000-000000000601',
  version: 4,
  displayName: 'Example Hosting GmbH',
  identifiers: [],
  decisions: [] as { field: string; value: string; note: string | null; decidedBy: string; decidedAt: string }[],
  mergeSuggestions: [],
}

const put = vi.fn<(url: string, init: unknown) => Promise<{ data: typeof partner }>>(() => Promise.resolve({ data: partner }))

vi.mock('@/api/client', () => ({
  api: {
    GET: () => Promise.resolve({ data: { vatTreatments: { INBOUND: [], OUTBOUND: [] } } }),
    PUT: (url: string, init: unknown) => put(url, init),
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: PartnerDecisionsPanel } = await import('./PartnerDecisionsPanel.vue')

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  put.mockClear()
})

async function opened(decisions: typeof partner.decisions = []) {
  w = mount(PartnerDecisionsPanel, { props: { partner: { ...partner, decisions } as never }, attachTo: document.body })
  await flushPromises()
  return w
}

const dueOnIssue = () => w!.find<HTMLInputElement>('#decision-DUE_ON_ISSUE')
const sent = () => (put.mock.calls[0]![1] as { body: unknown; params: { header: Record<string, string> } })

describe('PartnerDecisionsPanel, invoices due on their issue date', () => {
  it('says plainly what the setting means and what it changes', async () => {
    await opened()

    expect(w!.find('label[for="decision-DUE_ON_ISSUE"]').text()).toBe('This supplier’s invoices are due on their issue date')
    expect(w!.text()).toContain(
      'Use this only if this supplier’s invoices are due when issued, for example charged to your card on the invoice. ' +
        'An invoice that prints no due date then takes its issue date as the due date, which decides its supply date for VAT. ' +
        'A due date printed on the invoice or entered by you still wins.',
    )
    expect(dueOnIssue().element.checked).toBe(false)
  })

  it('sets it with Save, sending only that decision', async () => {
    await opened()

    await dueOnIssue().setValue(true)
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(sent().body).toEqual({ decisions: { DUE_ON_ISSUE: 'true' } })
    expect(sent().params.header).toEqual({ 'If-Match': '"4"' })
  })

  it('clears it by unticking, and shows who set it', async () => {
    await opened([{ field: 'DUE_ON_ISSUE', value: 'true', note: null, decidedBy: 'owner@example.com', decidedAt: '2026-12-20T10:00:00Z' }])
    expect(dueOnIssue().element.checked).toBe(true)
    expect(w!.text()).toContain('Set by you on 20 December 2026')

    await dueOnIssue().setValue(false)
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(sent().body).toEqual({ decisions: { DUE_ON_ISSUE: null } })
  })
})
