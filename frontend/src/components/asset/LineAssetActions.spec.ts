import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AssetView, InvoiceLine } from '@/api/types'
import FormSelect from '@/components/form/FormSelect.vue'
import { setLocale } from '@/i18n'
import { assetFixture } from '@/test/assets'
import { testId } from '@/test/ids'
import { lineFixture } from '@/test/invoice'

const post = vi.fn()
vi.mock('@/api/client', () => ({
  api: { POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: LineAssetActions } = await import('./LineAssetActions.vue')

const INVOICE = testId(41)
const laptop = assetFixture()
const printer = assetFixture({ id: testId(51), name: 'Old printer' })
const soldFlat = assetFixture({ id: testId(52), name: 'Office flat', kind: 'PROPERTY', status: 'SOLD' })

let w: VueWrapper | undefined
const saveLinks = vi.fn<(links: object) => Promise<void>>()
afterEach(() => {
  w?.unmount()
  w = undefined
  post.mockReset()
  saveLinks.mockReset()
  setLocale('en')
})

function mounted(line: InvoiceLine | null, options: { purchase?: boolean; disabled?: boolean; assets?: AssetView[] } = {}) {
  w = mount(LineAssetActions, {
    attachTo: document.body,
    props: {
      invoiceId: INVOICE,
      line,
      purchase: options.purchase ?? true,
      purchaseMonth: '2026-07',
      assets: options.assets ?? [laptop, printer, soldFlat],
      disabled: options.disabled ?? false,
      saveLinks,
    },
    global: { stubs: { RouterLink: RouterLinkStub } },
  })
  return w
}

const button = (label: string) => {
  const found = w!.findAll('button').find((b) => b.text() === label)
  if (!found) throw new Error(`no button ${label}: ${w!.findAll('button').map((b) => b.text()).join(', ')}`)
  return found
}
const hasButton = (label: string) => w!.findAll('button').some((b) => b.text() === label)

describe('LineAssetActions on a purchase line', () => {
  it('shows the asset the line is in as a chip linking to it', () => {
    mounted(lineFixture({ lineNo: 2, assetId: laptop.id }))

    const link = w!.findComponent(RouterLinkStub)
    expect(link.props('to')).toBe(`/assets/${laptop.id}`)
    expect(link.text()).toBe('Asset: Work laptop')
    expect(hasButton('Make it an asset')).toBe(false)
  })

  it('makes the line an asset, with its name and month prefilled, and cannot be sent twice', async () => {
    let answer: (v: { data: AssetView }) => void = () => {}
    post.mockReturnValue(new Promise((resolve) => (answer = resolve)))
    mounted(lineFixture({ lineNo: 2, description: 'Laptop 14"' }))

    await button('Make it an asset').trigger('click')
    expect((w!.find('input#asset-name-2').element as HTMLInputElement).value).toBe('Laptop 14"')
    expect((w!.find('input#asset-month-2-year').element as HTMLInputElement).value).toBe('2026')
    await w!.find('form').trigger('submit')
    await w!.find('form').trigger('submit')

    expect(post).toHaveBeenCalledTimes(1)
    expect(post.mock.calls[0]).toEqual(['/api/v1/assets', { body: { invoiceId: INVOICE, lineNo: 2, kind: 'ASSET', name: 'Laptop 14"', inUseFrom: '2026-07' } }])
    expect(button('Creating…').attributes('disabled')).toBeDefined()

    answer({ data: assetFixture() })
    await flushPromises()
    expect(w!.emitted('created')).toHaveLength(1)
  })

  it('adds the line to an asset in use, as an upgrade', async () => {
    post.mockResolvedValue({ data: laptop })
    mounted(lineFixture({ lineNo: 3, description: 'Memory' }))

    await button('Make it an asset').trigger('click')
    const target = w!.findAllComponents(FormSelect).find((s) => s.props('options').some((o: { label: string }) => o.label === 'Work laptop'))!
    expect(target.props('options').map((o: { label: string }) => o.label)).toEqual(['A new asset', 'Work laptop', 'Old printer'])
    target.vm.$emit('update:modelValue', laptop.id)
    await flushPromises()
    expect(w!.find('input#asset-name-3').exists()).toBe(false)
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(post.mock.calls[0]).toEqual(['/api/v1/assets/{id}/lines', { params: { path: { id: laptop.id } }, body: { invoiceId: INVOICE, lineNo: 3 } }])
  })

  it('says a line added to an asset in use is an upgrade counted from that asset’s first month of use', async () => {
    mounted(lineFixture({ lineNo: 3, description: 'Memory' }))

    await button('Make it an asset').trigger('click')
    const target = w!.findAllComponents(FormSelect).find((s) => s.props('options').some((o: { label: string }) => o.label === 'Work laptop'))!
    target.vm.$emit('update:modelValue', laptop.id)
    await flushPromises()

    expect(w!.text().replace(/ /g, ' ')).toContain('Line 3 is added to “Work laptop” as an upgrade, counted from that asset’s first month of use, July 2026.')
    expect(w!.find('form').attributes('aria-label')).toBe('Add line 3 to an asset')
  })

  it('shows the new asset’s chip as soon as it is created, before the invoice is loaded again', async () => {
    post.mockResolvedValue({ data: assetFixture({ id: testId(53), name: 'Laptop 14"' }) })
    mounted(lineFixture({ lineNo: 2, description: 'Laptop 14"' }))

    await button('Make it an asset').trigger('click')
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(w!.findComponent(RouterLinkStub).text()).toBe('Asset: Laptop 14"')
    expect(hasButton('Make it an asset')).toBe(false)
  })

  it('does not ask to save first on a line already in an asset, where nothing waits', () => {
    mounted(lineFixture({ lineNo: 2, assetId: laptop.id }), { disabled: true })

    expect(w!.text()).not.toContain('Save or undo your changes first')
  })

  it('keeps what the owner typed and says why when the server refuses', async () => {
    post.mockRejectedValue(new Error('Give the asset a name.'))
    mounted(lineFixture({ lineNo: 2, description: 'Laptop' }))

    await button('Make it an asset').trigger('click')
    await w!.find('input#asset-name-2').setValue('Laptop for work')
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(w!.text()).toContain('Give the asset a name.')
    expect((w!.find('input#asset-name-2').element as HTMLInputElement).value).toBe('Laptop for work')
  })

  it('marks the line not an asset, and takes the mark off again', async () => {
    saveLinks.mockResolvedValue()
    mounted(lineFixture({ lineNo: 2 }))
    await button('Not an asset').trigger('click')
    expect(saveLinks).toHaveBeenCalledWith({ notAsset: true })

    w!.unmount()
    mounted(lineFixture({ lineNo: 2, notAsset: true }))
    expect(w!.text()).toContain('Not an asset')
    expect(hasButton('Make it an asset')).toBe(false)
    await button('Undo').trigger('click')
    expect(saveLinks).toHaveBeenLastCalledWith({ notAsset: false })
  })

  it('works only once the form is saved, and says so', () => {
    mounted(lineFixture({ lineNo: 2 }), { disabled: true })

    expect(button('Make it an asset').attributes('disabled')).toBeDefined()
    expect(button('Not an asset').attributes('disabled')).toBeDefined()
    expect(w!.text()).toContain('Save or undo your changes first')
  })

  it('asks to save a new line first', () => {
    mounted(null)

    expect(w!.text()).toContain('Save the new line first.')
    expect(w!.findAll('button')).toHaveLength(0)
  })

  it('reads in Hungarian', () => {
    setLocale('hu')
    mounted(lineFixture({ lineNo: 2 }))

    expect(hasButton('Felvétel eszközként')).toBe(true)
  })
})

describe('LineAssetActions on a sale line', () => {
  it('picks the asset it sells from the assets in use, keeping the one it already sells', async () => {
    saveLinks.mockResolvedValue()
    mounted(lineFixture({ lineNo: 1, vatTreatment: 'DOMESTIC_SALE', soldAssetId: soldFlat.id }), { purchase: false })

    const picker = w!.findComponent(FormSelect)
    expect(picker.props('options').map((o: { label: string }) => o.label)).toEqual(['No asset', 'Work laptop', 'Old printer', 'Office flat'])
    expect(picker.props('modelValue')).toBe(soldFlat.id)
    expect(hasButton('Make it an asset')).toBe(false)

    picker.vm.$emit('update:modelValue', laptop.id)
    await flushPromises()
    expect(saveLinks).toHaveBeenCalledWith({ soldAssetId: laptop.id })

    picker.vm.$emit('update:modelValue', '')
    await flushPromises()
    expect(saveLinks).toHaveBeenLastCalledWith({ soldAssetId: null })
  })
})
