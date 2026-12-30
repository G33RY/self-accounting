import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Settings } from '@/api/types'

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

const { default: FilingStartSettings } = await import('./FilingStartSettings.vue')

const settings = (over: Partial<Settings>): Settings => ({ language: 'en', managedFrom: '2027-04-01', managedFromSource: 'SETTINGS', openingVatCarryForward: null, ownTaxNumber: null, ownTaxNumberSource: 'NONE', version: 3, ...over })

describe('FilingStartSettings', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
  })

  it('shows a month the server sets as read-only and leaves it alone on save', async () => {
    get.mockResolvedValue({ data: settings({ managedFromSource: 'ENV' }) })
    put.mockResolvedValue({ data: settings({ managedFromSource: 'ENV', openingVatCarryForward: 12 }) })
    const w = mount(FilingStartSettings)
    await flushPromises()
    expect(w.find('[data-managed-from-env]').text()).toBe('April 2027')
    expect(w.text()).toContain("Set in the server's settings")
    expect(w.find('[role="combobox"]').exists()).toBe(false)

    await w.find('#filing-start-carry').setValue('12')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put).toHaveBeenCalledWith('/api/v1/settings', {
      params: { header: { 'If-Match': '"3"' } },
      body: { language: 'en', managedFrom: null, openingVatCarryForward: 12 },
    })
  })

  it('lets the owner choose the month when the server does not set it, and shows a refusal', async () => {
    get.mockResolvedValue({ data: settings({}) })
    put.mockResolvedValue({ error: { detail: 'The switchover date is set by MANAGED_FROM on the server.' } })
    const w = mount(FilingStartSettings)
    await flushPromises()
    expect(w.find('[data-managed-from-env]').exists()).toBe(false)
    expect(w.find('[role="combobox"]').exists()).toBe(true)
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put.mock.calls[0]![1].body.managedFrom).toBe('2027-04-01')
    expect(w.find('[role="alert"]').text()).toBe('The switchover date is set by MANAGED_FROM on the server.')
  })
})
