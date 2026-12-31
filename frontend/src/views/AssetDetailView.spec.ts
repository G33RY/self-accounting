import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AssetView } from '@/api/types'
import { setLocale } from '@/i18n'
import { assetFixture, purchaseFixture } from '@/test/assets'
import { testId } from '@/test/ids'
import { toasts } from '@/lib/toast'

const push = vi.fn()
const replace = vi.fn()
vi.mock('vue-router', () => ({ useRouter: () => ({ push, replace }), useRoute: () => ({ query: {} }) }))

let asset: AssetView = assetFixture()
const history = [
  {
    id: testId(90),
    at: '2026-12-02T09:30:00Z',
    actor: 'owner',
    action: 'ASSET_CHANGED',
    subjectType: 'asset',
    subjectId: testId(40),
    details: '{}',
    actorLabel: { key: 'audit.actor.owner', message: 'You' },
    actionLabel: { key: 'audit.action.ASSET_CHANGED', message: 'Asset changed' },
    subjectLabel: null,
    detailLines: [{ text: { key: 'audit.detail.assetEvent', message: 'Asset created from an invoice line' }, detail: 'assetEvent', link: null }],
  },
]
const patch = vi.fn()
const del = vi.fn()

vi.mock('@/api/client', () => ({
  api: {
    GET: (url: string) => {
      if (url === '/api/v1/assets/{id}') return Promise.resolve({ data: asset })
      if (url === '/api/v1/assets/{id}/history') return Promise.resolve({ data: history })
      return Promise.resolve({ data: undefined })
    },
    PATCH: (...args: unknown[]) => patch(...args),
    DELETE: (...args: unknown[]) => del(...args),
  },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  ApiError: class extends Error {},
}))

const { default: AssetDetailView } = await import('./AssetDetailView.vue')

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  asset = assetFixture()
  patch.mockReset()
  del.mockReset()
  push.mockReset()
  replace.mockReset()
  toasts.value = []
  setLocale('en')
})

async function opened() {
  w = mount(AssetDetailView, { props: { id: asset.id }, attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const button = (label: string | RegExp) => {
  const found = w!.findAll('button').find((b) => (typeof label === 'string' ? b.text() === label : label.test(b.text())))
  if (!found) throw new Error(`no button ${label}: ${w!.findAll('button').map((b) => b.text()).join(', ')}`)
  return found
}

describe('AssetDetailView', () => {
  it('shows the asset, until when its VAT can be adjusted, and goes back to the Asset library', async () => {
    await opened()

    expect(w!.find('h1').text()).toBe('Work laptop')
    expect(w!.text()).toContain('July 2026')
    expect(w!.text()).toContain('June 2031')
    expect(w!.text()).toContain('108,000')
    expect(w!.findAllComponents(RouterLinkStub).map((l) => l.props('to'))).toContain('/assets')
  })

  it('links each purchase line to its invoice, and words a VAT not known yet instead of showing 0', async () => {
    asset = assetFixture({
      deductedVatHuf: null,
      deductedVatUnknown: 'INVOICE_NOT_REVIEWED',
      purchases: [
        purchaseFixture({ deductedVatHuf: null, deductedVatUnknown: 'INVOICE_NOT_REVIEWED' }),
        purchaseFixture({ invoiceId: testId(42), invoiceNumber: 'RAM-0003', description: 'Memory upgrade', live: false, deductedVatHuf: null, deductedVatUnknown: 'LINE_CANCELLED' }),
      ],
    })
    await opened()

    const links = w!.findAllComponents(RouterLinkStub).filter((l) => {
      const to: unknown = l.props('to')
      return typeof to === 'string' && to.startsWith('/documents/invoice/')
    })
    expect(links.map((l) => [l.props('to'), l.text()])).toEqual([
      [`/documents/invoice/${testId(41)}`, 'LAP-0077'],
      [`/documents/invoice/${testId(42)}`, 'RAM-0003'],
    ])
    expect(w!.text()).toContain('Not known yet: the invoice waits for your review')
    expect(w!.text()).toContain('Cancelled or reversed: it counts for nothing')
  })

  it('shows the change history in words', async () => {
    await opened()

    const entries = w!.find('[data-history]').text()
    expect(entries).toContain('Asset changed')
    expect(entries).toContain('Asset created from an invoice line')
  })

  it('saves a change from the version shown, says so, and cannot be sent twice', async () => {
    let answer: (v: { data: AssetView }) => void = () => {}
    patch.mockReturnValue(new Promise((resolve) => (answer = resolve)))
    await opened()

    await button('Edit').trigger('click')
    await w!.find('input#asset-name').setValue('Work laptop 14"')
    await w!.find('form').trigger('submit')
    await w!.find('form').trigger('submit')

    expect(patch).toHaveBeenCalledTimes(1)
    const [url, options] = patch.mock.calls[0] as [string, { params: { header: Record<string, string> }; body: unknown }]
    expect(url).toBe('/api/v1/assets/{id}')
    expect(options.params.header['If-Match']).toBe('"1"')
    expect(options.body).toEqual({ name: 'Work laptop 14"' })
    expect(button(/Saving/).attributes('disabled')).toBeDefined()

    answer({ data: assetFixture({ name: 'Work laptop 14"', version: 2 }) })
    await flushPromises()
    expect(w!.find('h1').text()).toBe('Work laptop 14"')
    expect(toasts.value.map((t) => t.message)).toContain('Asset saved')
  })

  it('keeps what the owner typed and says why when a save is refused', async () => {
    patch.mockRejectedValue(new Error('Give the asset a name.'))
    await opened()

    await button('Edit').trigger('click')
    await w!.find('input#asset-name').setValue(' ')
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(w!.text()).toContain('Give the asset a name.')
    expect((w!.find('input#asset-name').element as HTMLInputElement).value).toBe(' ')
  })

  it('marks the asset disposed of on the day given', async () => {
    patch.mockResolvedValue({ data: assetFixture({ status: 'DISPOSED', disposedOn: '2026-12-05', version: 2 }) })
    await opened()

    await button('Mark as disposed of').trigger('click')
    await w!.find('input#asset-disposed-on').setValue('2026-12-05')
    await button('Save disposal').trigger('click')
    await flushPromises()

    expect((patch.mock.calls[0] as [string, { body: unknown }])[1].body).toEqual({ disposed: true, disposedOn: '2026-12-05' })
    expect(w!.text()).toContain('Disposed of')
  })

  it('asks before deleting, then goes back to the library so Back skips the deleted asset; a refusal is shown as the server words it', async () => {
    del.mockRejectedValueOnce(new Error('This asset cannot be deleted: a sale names it, or you answered its sale\'s VAT question.'))
    await opened()

    await button('Delete').trigger('click')
    expect(del).not.toHaveBeenCalled()
    await button('Yes, delete it').trigger('click')
    await flushPromises()
    expect(w!.text()).toContain('This asset cannot be deleted')
    expect(replace).not.toHaveBeenCalled()

    del.mockResolvedValueOnce({ data: undefined })
    await button('Yes, delete it').trigger('click')
    await flushPromises()
    expect(replace).toHaveBeenCalledWith('/assets')
    expect(push).not.toHaveBeenCalled()
  })

  it('refuses a disposal day that is not a real day, keeps what was typed and says how to write it', async () => {
    await opened()

    await button('Mark as disposed of').trigger('click')
    await w!.find('input#asset-disposed-on').setValue('20 December 2026')
    await button('Save disposal').trigger('click')
    await flushPromises()

    expect(patch).not.toHaveBeenCalled()
    expect((w!.find('input#asset-disposed-on').element as HTMLInputElement).value).toBe('20 December 2026')
    expect(w!.text()).toContain('Write the day as yyyy-mm-dd, year first, or pick it from the calendar.')
    expect(w!.find('input#asset-disposed-on').attributes('aria-invalid')).toBe('true')
  })

  it('marks an empty name at the Name field and sends nothing', async () => {
    await opened()

    await button('Edit').trigger('click')
    await w!.find('input#asset-name').setValue('')
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(patch).not.toHaveBeenCalled()
    const name = w!.find('input#asset-name')
    expect(name.attributes('aria-invalid')).toBe('true')
    expect(w!.find(`#${name.attributes('aria-describedby')!.split(' ')[0]}`).text()).toBe('Give the asset a name.')
  })

  it('asks before taking a line off the asset, and says how to add it back', async () => {
    del.mockResolvedValue({ data: assetFixture({ version: 2 }) })
    await opened()

    await button('Remove from asset').trigger('click')
    expect(del).not.toHaveBeenCalled()
    expect(w!.text()).toContain('Take line 1 of invoice LAP-0077 off this asset?')
    await button('Keep it').trigger('click')
    expect(del).not.toHaveBeenCalled()

    await button('Remove from asset').trigger('click')
    await button('Yes, remove it').trigger('click')
    await flushPromises()

    expect(del.mock.calls[0]?.[0]).toBe('/api/v1/assets/{id}/lines/{invoiceId}/{lineNo}')
    expect(toasts.value.map((t) => t.message)).toContain('Line taken off the asset. To add it back, open its invoice.')
  })

  it('names a line NAV no longer has and lets the owner dismiss it', async () => {
    asset = assetFixture({ lostLinks: [{ invoiceId: testId(41), invoiceNumber: 'LAP-0077', direction: 'PURCHASE', recordedAt: '2026-12-01T10:00:00Z' }] })
    del.mockResolvedValue({ data: assetFixture({ version: 2 }) })
    await opened()

    expect(w!.text()).toContain('LAP-0077')
    await button('Dismiss').trigger('click')
    await flushPromises()

    expect(del.mock.calls[0]?.[0]).toBe('/api/v1/assets/{id}/lost-links/{invoiceId}')
    expect(w!.text()).not.toContain('no longer has')
  })

  it('reads in Hungarian', async () => {
    setLocale('hu')
    await opened()

    expect(w!.text()).toContain('2026. július')
    expect(button('Szerkesztés')).toBeTruthy()
  })
})
