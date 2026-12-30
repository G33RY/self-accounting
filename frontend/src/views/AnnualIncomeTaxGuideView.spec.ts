import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const get = vi.fn()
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
    api: { GET: (...args: unknown[]) => get(...args) },
    unwrap: async (p: Promise<{ data?: unknown; error?: { status: number; code: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.code, r.error.status, 'http', r.error.code)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})

const { default: AnnualIncomeTaxGuideView } = await import('./AnnualIncomeTaxGuideView.vue')

function serve(businessStart: string) {
  get.mockImplementation((path: string) => {
    switch (path) {
      case '/api/v1/filings/annual-income-tax/{year}/guide':
        return Promise.resolve({ data: { title: { key: 'k', params: {}, message: 'Guide' }, steps: [], sections: [] } })
      case '/api/v1/profile':
        return Promise.resolve({ data: { version: 1, profile: { businessStart, businessEnd: null } } })
      default:
        throw new Error(`unexpected GET ${path}`)
    }
  })
}

async function open(year: number) {
  const w = mount(AnnualIncomeTaxGuideView, { props: { year }, global: { stubs: { RouterLink: RouterLinkStub, FilingGuide: true } } })
  await flushPromises()
  return w
}

describe('AnnualIncomeTaxGuideView year navigation', () => {
  beforeEach(() => {
    get.mockReset()
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2033-03-15T10:00:00'))
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('does not offer the year before the business started', async () => {
    serve('2031-07-01')

    const w = await open(2031)

    expect(w.find('[data-year-prev]').exists()).toBe(false)
    expect(w.find('[data-year-next]').text()).toContain('2032')
  })

  it('offers the previous year while the business already ran in it', async () => {
    serve('2031-07-01')

    const w = await open(2032)

    expect(w.find('[data-year-prev]').text()).toContain('2031')
  })
})

describe('AnnualIncomeTaxGuideView for a year without a rule book', () => {
  // As the server answers it: no form, no figures, the next step and the blocking issue.
  const blocked = {
    filingId: null,
    form: null,
    surface: { key: 'guide.surface.eSzja', params: {}, message: 'e-SZJA (eszja.nav.gov.hu)' },
    steps: [
      {
        key: 'guide.szja.step.rulesMissing',
        params: { year: 2030 },
        message: 'The 2030 figures appear here once the app has the 2030 rule book; until then there is nothing to check.',
      },
    ],
    sections: [],
    invoicesNotInOnlineSzamla: [],
    xml: { available: false, url: null, template: null, reason: null },
    notes: [],
    issues: [{ code: 'RULES_MISSING', key: 'RULES_MISSING', params: { year: 2030 }, message: 'There is no rule book for 2030.', blocking: true }],
  }

  beforeEach(() => {
    get.mockReset()
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2031-03-15T10:00:00'))
    get.mockImplementation((path: string) => {
      switch (path) {
        case '/api/v1/filings/annual-income-tax/{year}/guide':
          return Promise.resolve({ data: blocked })
        case '/api/v1/profile':
          return Promise.resolve({ data: { version: 1, profile: { businessStart: '2030-06-01', businessEnd: null } } })
        default:
          throw new Error(`unexpected GET ${path}`)
      }
    })
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('says what is missing and what happens next instead of an error', async () => {
    const w = mount(AnnualIncomeTaxGuideView, { props: { year: 2030 }, global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const text = w.text()
    expect(text).not.toContain('Could not load')
    expect(text).toContain('There is no rule book for this year yet (rates, limits, account numbers).')
    expect(text).toContain('A developer has to update the rule book.')
    expect(text).toContain('The 2030 figures appear here once the app has the 2030 rule book; until then there is nothing to check.')
    // No form code to name: the intro does not print "form null".
    expect(text).not.toContain('null')
    expect(w.findAll('[data-guide-row]')).toHaveLength(0)
  })
})
