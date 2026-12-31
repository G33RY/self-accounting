import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import type { AssetView } from '@/api/types'
import { setLocale } from '@/i18n'
import { assetFixture, purchaseFixture } from '@/test/assets'
import { testId } from '@/test/ids'

const route = reactive<{ query: Record<string, string | undefined> }>({ query: {} })
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: vi.fn(), push: vi.fn() }) }))

let assets: AssetView[] = []
let failing = false
vi.mock('@/api/client', () => ({
  api: {
    GET: (url: string) => {
      if (url !== '/api/v1/assets') return Promise.resolve({ data: undefined })
      return failing ? Promise.reject(new Error('The server did not answer.')) : Promise.resolve({ data: assets })
    },
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: AssetsView } = await import('./AssetsView.vue')

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  assets = []
  failing = false
  route.query = {}
  setLocale('en')
})

async function opened() {
  w = mount(AssetsView, { attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const titles = () => w!.findAll('.row-title').map((t) => t.text())

describe('AssetsView', () => {
  it('is the Asset library, and while empty says how to add the first asset from a purchase invoice line', async () => {
    await opened()

    expect(w!.find('h1').text()).toBe('Asset library')
    expect(w!.text()).toContain('No assets yet')
    expect(w!.text()).toContain('Make it an asset')
    expect(w!.findAllComponents(RouterLinkStub).some((l) => l.props('to') === '/documents')).toBe(true)
  })

  it('is called Eszköznyilvántartás in Hungarian', async () => {
    setLocale('hu')
    await opened()

    expect(w!.find('h1').text()).toBe('Eszköznyilvántartás')
  })

  it('lists each asset with its kind, first month in use, deducted VAT and status, linking to its page', async () => {
    assets = [assetFixture(), assetFixture({ id: testId(50), name: 'Office flat', kind: 'PROPERTY', status: 'SOLD' })]
    await opened()

    expect(titles()).toEqual(['Work laptop', 'Office flat'])
    const laptop = w!.findAll('.rows > li')[0]!
    expect(laptop.text()).toContain('Other asset')
    expect(laptop.text()).toContain('July 2026')
    expect(laptop.text()).toContain('108,000')
    expect(laptop.text()).toContain('In use')
    expect(w!.findAll('.rows > li')[1]!.text()).toContain('Sold')
    expect(w!.findAllComponents(RouterLinkStub).map((l) => l.props('to'))).toContain(`/assets/${testId(40)}`)
  })

  it('shows only the assets of the status chosen, and says so when none has it', async () => {
    assets = [assetFixture(), assetFixture({ id: testId(50), name: 'Old printer', status: 'DISPOSED', disposedOn: '2026-11-30' })]
    route.query = { status: 'DISPOSED' }
    await opened()

    expect(titles()).toEqual(['Old printer'])

    route.query = { status: 'SOLD' }
    await flushPromises()
    expect(titles()).toEqual([])
    expect(w!.text()).toContain('No asset has this status')
  })

  it('never shows an unknown deducted VAT as 0, and flags an asset that lost its line', async () => {
    assets = [
      assetFixture({
        deductedVatHuf: null,
        deductedVatUnknown: 'INVOICE_NOT_REVIEWED',
        purchases: [purchaseFixture({ deductedVatHuf: null, deductedVatUnknown: 'INVOICE_NOT_REVIEWED' })],
        lostLinks: [{ invoiceId: testId(41), invoiceNumber: 'LAP-0077', direction: 'PURCHASE', recordedAt: '2026-12-01T10:00:00Z' }],
      }),
    ]
    await opened()

    const row = w!.find('.rows > li').text()
    expect(row).toContain('VAT not known yet')
    expect(row).not.toMatch(/\b0 Ft/)
    expect(row).toContain('Lost its invoice line')
  })

  it('says the list did not load and offers to try again', async () => {
    failing = true
    await opened()

    expect(w!.text()).toContain('The server did not answer.')
    expect(w!.find('button').text()).toMatch(/try again/i)
  })
})
