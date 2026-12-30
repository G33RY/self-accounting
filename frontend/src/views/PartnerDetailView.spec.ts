import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))

/** An invented partner with a Hungarian tax number, no figures and no rows. */
const partner = {
  id: '0190a4b2-7c00-7000-8000-000000000501',
  version: 2,
  displayName: 'Ügyfél Kft',
  kind: 'BUSINESS',
  country: 'HU',
  taxNumber: '87654323',
  provisional: false,
  mergedInto: null,
  nameSource: 'NAV',
  address: null,
  identifiers: [{ id: 'i-1', kind: 'HU_TAX', value: '87654323-2-42', origin: 'NAV', firstSeen: '2026-06-01', lastSeen: '2026-12-01' }],
  addressHistory: [],
  decisions: [],
  mergeSuggestions: [],
}

/** What the partner page reads; a test sets the lookup state it needs. */
let current: typeof partner & { taxpayerLookup?: string | null } = partner
const post = vi.fn()

vi.mock('@/api/client', () => ({
  api: {
    POST: (...args: unknown[]) => post(...args),
    GET: (url: string) => {
      if (url === '/api/v1/partners/{id}') return Promise.resolve({ data: current })
      if (url === '/api/v1/invoices' || url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    },
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: PartnerDetailView } = await import('./PartnerDetailView.vue')

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  current = partner
  post.mockReset()
})

async function opened() {
  w = mount(PartnerDetailView, { props: { id: partner.id }, attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const selected = () => w!.findAll('[role="tab"]').filter((tab) => tab.attributes('aria-selected') === 'true').map((tab) => tab.text())

describe('PartnerDetailView', () => {
  it('moves between the record tabs with the arrow keys, focus following', async () => {
    await opened()
    const tablist = w!.find('[role="tablist"]')

    await tablist.trigger('keydown', { key: 'ArrowRight' })
    expect(selected()).toEqual(['Bank'])
    expect(document.activeElement?.textContent?.trim()).toBe('Bank')

    await tablist.trigger('keydown', { key: 'ArrowLeft' })
    await tablist.trigger('keydown', { key: 'ArrowLeft' })
    expect(selected()).toEqual(['Decisions'])
  })

  it('says the record tabs list everything, whatever the period chosen for the figures', async () => {
    await opened()

    expect(w!.find('[role="tablist"] + p').text()).toBe('Every invoice and bank row with this partner, whatever the period above.')
  })

  it('labels the tax numbers briefly, so the number keeps its line on a phone', async () => {
    await opened()

    expect(w!.find('dl.kv dt').text()).toBe('Tax numbers')
  })

  describe('a NAV lookup that gave up', () => {
    const lookUpAgain = () => w!.findAll('button').find((b) => b.text() === 'Look up again' || b.text() === 'Starting the lookup…')

    it('offers "Look up again" only when the lookup gave up', async () => {
      current = { ...partner, taxpayerLookup: 'GAVE_UP' }
      await opened()
      expect(lookUpAgain()?.text()).toBe('Look up again')

      for (const state of ['PENDING', 'FOUND', 'INVALID', 'NAV_NOT_SET_UP', null]) {
        w!.unmount()
        current = { ...partner, taxpayerLookup: state }
        await opened()
        expect(lookUpAgain(), `state ${state}`).toBeUndefined()
      }
    })

    it('can be pressed once while the request runs, then shows the lookup as pending', async () => {
      current = { ...partner, taxpayerLookup: 'GAVE_UP' }
      let answer!: (value: { data: unknown }) => void
      post.mockReturnValue(new Promise((resolve) => (answer = resolve)))
      await opened()

      await lookUpAgain()!.trigger('click')
      expect(lookUpAgain()!.attributes('disabled')).toBeDefined()
      expect(lookUpAgain()!.text()).toBe('Starting the lookup…')
      await lookUpAgain()!.trigger('click')
      expect(post).toHaveBeenCalledTimes(1)
      expect(post).toHaveBeenCalledWith('/api/v1/partners/{id}/taxpayer-lookup', {
        params: { path: { id: partner.id }, header: { 'If-Match': '"2"' } },
      })

      answer({ data: { ...partner, version: 3, taxpayerLookup: 'PENDING' } })
      await flushPromises()

      expect(lookUpAgain()).toBeUndefined()
      expect(w!.text()).toContain('NAV lookup pending')
    })

    it('says what went wrong and can be pressed again after a failed request', async () => {
      current = { ...partner, taxpayerLookup: 'GAVE_UP' }
      post.mockRejectedValue(new Error('Only a NAV lookup that gave up can be started again. Reload the page to see where this one stands.'))
      await opened()

      await lookUpAgain()!.trigger('click')
      await flushPromises()

      expect(w!.find('[role="alert"]').text()).toContain('Reload the page to see where this one stands.')
      expect(lookUpAgain()!.attributes('disabled')).toBeUndefined()
      expect(w!.find('dl.kv').exists()).toBe(true)
      expect(w!.text()).toContain('NAV could not be asked; check the tax number yourself')
    })

    it('lets the long "NAV could not be asked" label wrap instead of sticking out of its card on a phone', async () => {
      current = { ...partner, taxpayerLookup: 'GAVE_UP' }
      await opened()

      const label = w!.findAll('.chip').find((c) => c.text() === 'NAV could not be asked; check the tax number yourself')
      // jsdom applies no stylesheet, so the test checks the chip carries the wrapping variant (StatusChip's .chip-wrap).
      expect(label?.classes()).toContain('chip-wrap')
    })
  })
})
