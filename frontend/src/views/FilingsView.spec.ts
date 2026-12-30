import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const get = vi.fn()
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {} }), useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/api/client', () => {
  class ApiError extends Error {
    constructor(
      message: string,
      readonly status: number,
      readonly kind: string,
      readonly code?: string,
    ) {
      super(message)
    }
  }
  return {
    ApiError,
    api: { GET: (...args: unknown[]) => get(...args), POST: vi.fn() },
    unwrap: async (p: Promise<{ data?: unknown; error?: { status: number; code: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.code, r.error.status, 'http', r.error.code)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})

const { default: FilingsView } = await import('./FilingsView.vue')

type ProfileAnswer = { data: unknown } | { error: { status: number; code: string } }

function serve(profile: ProfileAnswer) {
  get.mockImplementation((path: string) => {
    switch (path) {
      case '/api/v1/filings':
        return Promise.resolve({ data: [] })
      case '/api/v1/filings/shadow':
        return Promise.resolve({ data: { comparisons: [] } })
      case '/api/v1/profile':
        return Promise.resolve(profile)
      default:
        throw new Error(`unexpected GET ${path}`)
    }
  })
}

function businessFrom(businessStart: string, businessEnd: string | null = null): ProfileAnswer {
  return { data: { version: 1, profile: { businessStart, businessEnd } } }
}

async function annualGuide() {
  const w = mount(FilingsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w.find('[data-annual-guide]')
}

describe('FilingsView annual income tax guide', () => {
  beforeEach(() => {
    get.mockReset()
    vi.useFakeTimers({ toFake: ['Date'] })
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('offers the guide for last year when the business already ran then', async () => {
    vi.setSystemTime(new Date('2032-02-10T10:00:00'))
    serve(businessFrom('2031-05-01'))

    const guide = await annualGuide()

    expect(guide.exists()).toBe(true)
    expect(guide.text()).toContain('Figures to check in your 2031 e-SZJA draft')
    expect(guide.findComponent(RouterLinkStub).props('to')).toBe('/filings/annual-income-tax/2031')
  })

  it('offers no guide while the business has not finished a year yet, not one for the year before it started', async () => {
    vi.setSystemTime(new Date('2032-11-20T10:00:00'))
    serve(businessFrom('2032-03-01'))

    const guide = await annualGuide()

    expect(guide.exists()).toBe(false)
  })

  it('offers no guide for last year when the business had already ended before it', async () => {
    vi.setSystemTime(new Date('2032-04-02T10:00:00'))
    serve(businessFrom('2028-01-01', '2030-09-30'))

    expect((await annualGuide()).exists()).toBe(false)
  })

  it('offers no guide before a taxpayer profile is saved', async () => {
    vi.setSystemTime(new Date('2032-04-02T10:00:00'))
    serve({ data: undefined })

    expect((await annualGuide()).exists()).toBe(false)
  })
})

describe('FilingsView list rows', () => {
  beforeEach(() => {
    get.mockReset()
  })

  it('starts a row’s details with its first part, with no separator before it, when the return has no deadline', async () => {
    const filing = {
      id: '0190a4b2-7c00-7000-8000-000000000901',
      kind: 'CONTRIBUTIONS_2658',
      label: 'CONTRIBUTIONS_2658',
      state: 'SUBMITTED',
      version: 2,
      rowVersion: 3,
      required: true,
      periodStart: '2026-04-01',
      periodEnd: '2026-06-30',
      deadline: null,
      createdAt: '2026-12-29T01:53:00Z',
      updatedAt: '2026-12-29T01:53:00Z',
      inputsHash: 'h1',
      resultHash: 'h2',
      inputInvoiceIds: [],
      issues: [],
      payments: [],
      provisionalInputs: [],
      payableHuf: { amount: '0', currency: 'HUF' },
      result: { form: '2658' },
    }
    get.mockImplementation((path: string) => {
      if (path === '/api/v1/filings') return Promise.resolve({ data: [filing] })
      if (path === '/api/v1/filings/shadow') return Promise.resolve({ data: { comparisons: [] } })
      if (path === '/api/v1/profile') return Promise.resolve({ data: undefined })
      throw new Error(`unexpected GET ${path}`)
    })
    const w = mount(FilingsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(w.find('.row-meta').text()).toBe('Version 2')
  })
})

describe('FilingsView, a blocked return', () => {
  beforeEach(() => {
    get.mockReset()
  })

  it('shows no amount beside a return that cannot be completed yet, and still shows one beside a complete return', async () => {
    const base = {
      kind: 'VAT_RETURN',
      label: 'VAT_RETURN',
      version: 1,
      rowVersion: 1,
      required: true,
      deadline: '2027-01-20',
      createdAt: '2026-12-29T01:53:00Z',
      updatedAt: '2026-12-29T01:53:00Z',
      inputsHash: 'h1',
      resultHash: 'h2',
      inputInvoiceIds: [],
      payments: [],
      provisionalInputs: [],
      payableHuf: { amount: '54000', currency: 'HUF' },
      result: { form: '2665' },
    }
    const blocked = {
      ...base,
      id: '0190a4b2-7c00-7000-8000-000000000911',
      state: 'BLOCKED',
      periodStart: '2026-12-01',
      periodEnd: '2026-12-31',
      issues: [{ code: 'INVOICE_NOT_REVIEWED', key: 'INVOICE_NOT_REVIEWED', params: {}, message: 'Not confirmed', blocking: true }],
    }
    const ready = { ...base, id: '0190a4b2-7c00-7000-8000-000000000912', state: 'AWAITING_APPROVAL', periodStart: '2026-11-01', periodEnd: '2026-11-30', issues: [] }
    get.mockImplementation((path: string) => {
      if (path === '/api/v1/filings') return Promise.resolve({ data: [blocked, ready] })
      if (path === '/api/v1/filings/shadow') return Promise.resolve({ data: { comparisons: [] } })
      if (path === '/api/v1/profile') return Promise.resolve({ data: undefined })
      throw new Error(`unexpected GET ${path}`)
    })
    const w = mount(FilingsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const amounts = w.findAllComponents(RouterLinkStub).map((row) => ({ to: row.props('to'), amount: row.findComponent({ name: 'Money' }).exists() }))
    expect(amounts).toContainEqual({ to: `/filings/${blocked.id}`, amount: false })
    expect(amounts).toContainEqual({ to: `/filings/${ready.id}`, amount: true })
  })
})
