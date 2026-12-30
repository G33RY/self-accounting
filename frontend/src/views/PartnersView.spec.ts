import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'

const route = reactive<{ query: Record<string, string> }>({ query: {} })
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }))

/** An invented partner with no tax number, as a café known only by its bank name. */
const kavezo = {
  id: 'p-1',
  displayName: 'Kávézó Bt',
  kind: 'BUSINESS',
  country: 'HU',
  taxNumber: null,
  euVatNumber: null,
  roles: ['PURCHASE'],
  invoiceCount: 1,
  lastInvoiceDate: '2026-10-02',
  provisional: false,
  mergeSuggestions: 0,
  yearToDate: { salesNet: null, salesUnconverted: 0, purchasesGross: null, purchasesUnconverted: 0 },
}

/** An invented foreign supplier: one of its invoices is in forints, one is not yet. */
const cloud = {
  ...kavezo,
  id: 'p-2',
  displayName: 'Example Cloud Ltd',
  country: 'IE',
  invoiceCount: 2,
  yearToDate: { salesNet: null, salesUnconverted: 0, purchasesGross: { amount: '15200', currency: 'HUF' }, purchasesUnconverted: 1 },
}

/** What /partners/top answers, per direction. */
const top: Record<string, { partners: unknown[]; unconverted: number }> = {
  PURCHASE: { partners: [], unconverted: 0 },
  SALE: { partners: [], unconverted: 0 },
}
const listed = { items: [kavezo] as unknown[] }

vi.mock('@/api/client', () => ({
  api: {
    GET: (url: string, options: { params: { query: { direction?: string } } }) =>
      Promise.resolve({
        data: url === '/api/v1/partners/top' ? top[options.params.query.direction ?? ''] : { items: listed.items, nextCursor: null },
      }),
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: PartnersView } = await import('./PartnersView.vue')

async function opened() {
  const w = mount(PartnersView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

describe('PartnersView', () => {
  it('says a partner has no tax number instead of showing its kind where the number goes', async () => {
    const w = await opened()

    expect(w.find('.row-meta').text()).toContain('HU · No tax number · one invoice · last ')
    w.unmount()
  })

  it('says how many invoices the top suppliers leave out because their forint amount is not known yet', async () => {
    top.PURCHASE = { partners: [cloud], unconverted: 1 }
    listed.items = [cloud]
    const w = await opened()

    expect(w.find('.top-list').text()).toContain('Example Cloud Ltd')
    expect(w.find('.top-unconverted').text()).toBe('One invoice is left out: its amount in forints is not known yet.')
    expect(w.find('.row-unconverted').text()).toBe('not counted: one invoice not yet in forints')
    top.PURCHASE = { partners: [], unconverted: 0 }
    listed.items = [kavezo]
    w.unmount()
  })

  it('marks the list as being updated from the first key typed until the search answers', async () => {
    const w = await opened()

    await w.find('input[type="search"]').setValue('nyomda')
    expect(w.find('ul.rows').attributes('aria-busy')).toBe('true')
    w.unmount()
  })
})
