import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'

const get = vi.fn()
const put = vi.fn()
const post = vi.fn()
vi.mock('@/api/client', () => {
  class ApiError extends Error {
    constructor(
      message: string,
      readonly code: string | null,
    ) {
      super(message)
    }
  }
  return {
    ApiError,
    api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args), POST: (...args: unknown[]) => post(...args) },
    unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string; code?: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.detail ?? 'The server returned an error.', r.error.code ?? null)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})

const { default: HipaAdvancePanel } = await import('./HipaAdvancePanel.vue')

const RUN_ID = '0190a4b2-7c00-7000-8000-0000000000a1'

function serve(advance: { amountHuf: { amount: string; currency: string } | null; version: number }) {
  get.mockImplementation((url: string) => {
    if (url === '/api/v1/filings/hipa-advance/{year}') return Promise.resolve({ data: { year: 2026, ...advance } })
    if (url === '/api/v1/job-runs/{id}') return Promise.resolve({ data: { id: RUN_ID, outcome: 'SUCCEEDED' } })
    return Promise.resolve({ data: null })
  })
  put.mockResolvedValue({ data: { year: 2026, amountHuf: { amount: '25000', currency: 'HUF' }, version: advance.version + 1 } })
  post.mockResolvedValue({ data: { runId: RUN_ID } })
}

describe('HipaAdvancePanel', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
    post.mockReset()
  })
  afterEach(() => setLocale('en'))

  // The owner's decision (2026-12-30): "A screen to enter the HIPA advance, so its blocking issue can be cleared in the app".
  it('records the advance for the return’s year, recalculates the returns and says so', async () => {
    serve({ amountHuf: null, version: 0 })
    const w = mount(HipaAdvancePanel, { props: { year: 2026 } })
    await flushPromises()
    expect(w.find('h2').text()).toContain('Local business tax (HIPA) advance paid for 2026')
    expect(w.text()).toContain('Not recorded yet')

    await w.find('#hipa-advance-amount').setValue('25000')
    await w.find('form').trigger('submit')
    await flushPromises()

    expect(put).toHaveBeenCalledWith('/api/v1/filings/hipa-advance/{year}', {
      params: { path: { year: 2026 }, header: { 'If-Match': '"0"' } },
      body: { amountHuf: { amount: '25000', currency: 'HUF' } },
    })
    expect(post).toHaveBeenCalledWith('/api/v1/filings/refresh')
    expect(w.emitted('recalculated')).toHaveLength(1)
  })

  it('shows the recorded advance to change it, from the version it was read at', async () => {
    serve({ amountHuf: { amount: '18000', currency: 'HUF' }, version: 2 })
    const w = mount(HipaAdvancePanel, { props: { year: 2026 } })
    await flushPromises()
    expect((w.find('#hipa-advance-amount').element as HTMLInputElement).value).toBe('18,000')
    expect(w.text()).not.toContain('Not recorded yet')
    expect(w.find('[data-hipa-recorded]').text().replace(/[\u00a0\u202f]/g, ' ')).toBe('Recorded: HUF 18,000')

    await w.find('#hipa-advance-amount').setValue('25000')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put.mock.calls[0]![1].params.header).toEqual({ 'If-Match': '"2"' })
  })

  it('says what is recorded in Hungarian too, and after a save shows the new amount', async () => {
    setLocale('hu')
    serve({ amountHuf: { amount: '18000', currency: 'HUF' }, version: 2 })
    const w = mount(HipaAdvancePanel, { props: { year: 2026 } })
    await flushPromises()
    const recorded = () => w.find('[data-hipa-recorded]').text().replace(/[\u00a0\u202f]/g, ' ')
    expect(recorded()).toBe('Rögzítve: 18 000 Ft')

    await w.find('#hipa-advance-amount').setValue('25000')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(recorded()).toBe('Rögzítve: 25 000 Ft')
  })

  it('refuses an empty or negative amount and sends nothing', async () => {
    serve({ amountHuf: null, version: 0 })
    const w = mount(HipaAdvancePanel, { props: { year: 2026 } })
    await flushPromises()
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(w.find('#hipa-advance-amount-err').text()).toBe('Enter the advance in whole forints: 0 or more. Enter 0 if you paid none.')
    await w.find('#hipa-advance-amount').setValue('-5')
    await w.find('form').trigger('submit')
    await flushPromises()
    expect(put).not.toHaveBeenCalled()
  })

  it('speaks Hungarian', async () => {
    setLocale('hu')
    serve({ amountHuf: null, version: 0 })
    const w = mount(HipaAdvancePanel, { props: { year: 2026 } })
    await flushPromises()
    expect(w.find('h2').text()).toContain('2026. évre befizetett HIPA-előleg')
    expect(w.text()).toContain('Még nincs rögzítve')
  })
})
