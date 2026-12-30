import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Settings } from '@/api/types'
import { setLocale } from '@/i18n'

const get = vi.fn()
const put = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: OwnTaxNumberSettings } = await import('./OwnTaxNumberSettings.vue')

const settings = (over: Partial<Settings>): Settings => ({
  language: 'en',
  managedFrom: '2027-04-01',
  managedFromSource: 'SETTINGS',
  openingVatCarryForward: null,
  ownTaxNumber: null,
  ownTaxNumberSource: 'NONE',
  version: 3,
  ...over,
})

// The owner's request (2026-12-30): the tax-number blocker must be "fixable in the app (for example in Settings)".
describe('OwnTaxNumberSettings', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
  })
  afterEach(() => setLocale('en'))

  it('asks for the tax number while none is set, and saves it with the version it read', async () => {
    get.mockResolvedValue({ data: settings({}) })
    put.mockResolvedValue({ data: settings({ ownTaxNumber: '12345676-1-42', ownTaxNumberSource: 'SETTINGS', version: 4 }) })
    const w = mount(OwnTaxNumberSettings)
    await flushPromises()
    expect(w.text()).toContain('Not set yet: the app cannot tell which invoices are yours, so they wait for it.')

    await w.find('#own-tax-number').setValue('12345676-1-42')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put).toHaveBeenCalledWith('/api/v1/settings', {
      params: { header: { 'If-Match': '"3"' } },
      body: { language: 'en', ownTaxNumber: '12345676-1-42' },
    })
    expect(w.text()).not.toContain('Not set yet')
  })

  it('shows a number set on the server read-only, with where it comes from', async () => {
    get.mockResolvedValue({ data: settings({ ownTaxNumber: '12345676-1-42', ownTaxNumberSource: 'ENV' }) })
    const w = mount(OwnTaxNumberSettings)
    await flushPromises()
    expect(w.find('[data-own-tax-number-env]').text()).toBe('12345676-1-42')
    expect(w.text()).toContain("Set in the server's settings")
    expect(w.find('input').exists()).toBe(false)
    expect(w.find('button[type="submit"]').exists()).toBe(false)
  })

  it('shows the server’s refusal of a wrong number, and asks for a number before sending', async () => {
    get.mockResolvedValue({ data: settings({}) })
    put.mockResolvedValue({ error: { detail: '“12345678-1-42” is not a whole Hungarian tax number: enter all 11 digits, as 12345678-1-42, and check them.' } })
    const w = mount(OwnTaxNumberSettings)
    await flushPromises()
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put).not.toHaveBeenCalled()
    expect(w.find('[role="alert"]').text()).toBe('Enter your tax number, as 12345678-1-42.')

    await w.find('#own-tax-number').setValue('12345678-1-42')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(w.find('[role="alert"]').text()).toBe('“12345678-1-42” is not a whole Hungarian tax number: enter all 11 digits, as 12345678-1-42, and check them.')
  })

  it('speaks Hungarian', async () => {
    setLocale('hu')
    get.mockResolvedValue({ data: settings({}) })
    const w = mount(OwnTaxNumberSettings)
    await flushPromises()
    expect(w.text()).toContain('Még nincs megadva: az app nem tudja, melyik számla a tiéd, ezért a számláid erre várnak.')
    expect(w.find('label').text()).toContain('Adószám')
  })
})
