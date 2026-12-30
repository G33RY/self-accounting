import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { ReferenceLists, TaxpayerProfile } from '@/api/types'

const get = vi.fn()
const put = vi.fn()
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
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
    api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
    unwrap: async (p: Promise<{ data?: unknown; error?: { status: number; code: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.code, r.error.status, 'http', r.error.code)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})

const { default: ProfileEditView } = await import('./ProfileEditView.vue')

const open = { start: '2026-06-01', end: null }
const profile = {
  businessStart: '2026-06-01',
  businessEnd: null,
  insurance: [{ range: open, value: 'SECONDARY' }],
  vatStatus: [{ range: open, value: 'VAT_REGISTERED' }],
  vatFrequency: [{ range: open, value: 'MONTHLY' }],
  incomeTaxRegime: [{ range: open, value: 'ATALANYADO' }],
  activities: [{ range: open, value: [{ teaor: '6201', costRatio: 0.45, needsSecondaryQualification: false }] }],
  localBusinessTax: [{ range: open, value: { name: 'Budapest', kshCode: '13578', hipaRate: 0.02 } }],
  hasEuVatNumber: [{ range: open, value: true }],
} as unknown as TaxpayerProfile

const reference = {
  costRatios: [
    { year: 2026, values: ['0.45', '0.80', '0.90'], source: 'Szja tv. 53. §', certainty: 'CONFIRMED' },
    { year: 2027, values: ['0.45', '0.80', '0.90'], source: 'Szja tv. 53. §', certainty: 'CONFIRMED' },
  ],
} as unknown as ReferenceLists
const activityCodes = {
  edition: "TEÁOR'25",
  asOf: '2025-01-01',
  source: 'KSH',
  items: [
    { code: '6210', nameHu: 'Számítógépes programozás', nameEn: 'Computer programming activities' },
    { code: '7022', nameHu: 'Üzletviteli tanácsadás', nameEn: 'Business and other management consultancy activities' },
  ],
}
const settlements = {
  edition: 'KSH Helységnévtár',
  asOf: '2026-01-01',
  source: 'KSH',
  items: [
    { kshCode: '13578', name: 'Budapest', county: 'főváros' },
    { kshCode: '09999', name: 'Példafalva', county: 'Pest' },
  ],
}

/** The profile endpoint answers `profileAnswer`; the reference endpoints answer the lists above. */
function serve(profileAnswer: unknown) {
  get.mockImplementation((url: string) => {
    if (url === '/api/v1/reference') return Promise.resolve({ data: reference })
    if (url === '/api/v1/reference/activity-codes') return Promise.resolve({ data: activityCodes })
    if (url === '/api/v1/reference/settlements') return Promise.resolve({ data: settlements })
    return Promise.resolve(profileAnswer)
  })
}

async function openForm() {
  const w = mount(ProfileEditView, { attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

async function submit(w: VueWrapper) {
  await w.find('#reason').setValue('New activity')
  await w.find('form').trigger('submit')
  await flushPromises()
}

async function saveWithReason() {
  const w = await openForm()
  await submit(w)
  return w
}

async function choose(w: VueWrapper, id: string, typed: string) {
  const input = w.find(`[id="${id}"]`)
  await input.setValue(typed)
  await input.trigger('keydown', { key: 'Enter' })
}

const saved = () => put.mock.calls.at(-1)![1].body.profile as TaxpayerProfile

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

describe('ProfileEditView', () => {
  beforeEach(() => {
    get.mockReset()
    put.mockReset()
    put.mockResolvedValue({ data: {} })
  })

  it('saves over the profile the form was filled from, naming its version', async () => {
    serve({ data: { version: 5, profile } })

    await saveWithReason()

    expect(put).toHaveBeenCalledWith('/api/v1/profile', { params: { header: { 'If-Match': '"5"' } }, body: { profile, reason: 'New activity' } })
  })

  // The owner's words: a "404 Not Found" showed in the console when Settings loaded. With no profile saved yet
  // the server answers 204 with no body, so the browser logs no error.
  it('opens the empty form with no error when no profile is saved yet', async () => {
    serve({ data: undefined })

    const w = await openForm()
    expect(w.find('[role="alert"]').exists()).toBe(false)
    expect(w.find('form').exists()).toBe(true)
  })

  it('offers the latest version when the profile changed since the form was filled', async () => {
    serve({ data: { version: 5, profile } })
    put.mockResolvedValue({ error: { status: 409, code: 'web.etag.version_mismatch' } })

    const w = await saveWithReason()
    const reload = w.findAll('button').find((b) => b.text() === 'Load the latest version')
    expect(reload).toBeDefined()
    get.mockClear()
    await reload!.trigger('click')

    expect(get).toHaveBeenCalledWith('/api/v1/profile')
  })

  it('chooses the TEÁOR class from the list, found by its name', async () => {
    serve({ data: { version: 5, profile } })
    const w = await openForm()
    await choose(w, 'activities.0.0.teaor', 'programming')
    await submit(w)
    expect(saved().activities[0]!.value[0]!.teaor).toBe('6210')
  })

  it('shows a saved TEÁOR code the list lacks with a warning, and still saves it', async () => {
    serve({ data: { version: 5, profile } })
    const w = await openForm()
    expect((w.find('[id="activities.0.0.teaor"]').element as HTMLInputElement).value).toBe('6201')
    expect(w.text()).toContain("6201 is not a TEÁOR'25 class. Check it, or choose the class it became.")
    await submit(w)
    expect(saved().activities[0]!.value[0]!.teaor).toBe('6201')
  })

  it('chooses the cost ratio among the ratios of the period’s year', async () => {
    serve({ data: { version: 5, profile } })
    const w = await openForm()
    const ratio = w.find('[id="activities.0.0.cost"]')
    expect(ratio.text()).toBe('45 %')
    await ratio.trigger('click')
    const options = w.findAll(`#${ratio.attributes('aria-controls')} [role="option"]`)
    expect(options.map((o) => o.text())).toEqual(['45 %', '80 %', '90 %'])
    await options[1]!.trigger('click')
    await submit(w)
    expect(saved().activities[0]!.value[0]!.costRatio).toBe(0.8)
  })

  it('fills both the municipality’s name and its KSH code from one choice', async () => {
    serve({ data: { version: 5, profile } })
    const w = await openForm()
    expect((w.find('[id="localBusinessTax.0.name"]').element as HTMLInputElement).value).toBe('Budapest (KSH 13578)')
    expect(w.find('[id="localBusinessTax.0.ksh"]').exists()).toBe(false)
    await choose(w, 'localBusinessTax.0.name', 'peldafalva')
    await submit(w)
    expect(saved().localBusinessTax[0]!.value).toEqual({ name: 'Példafalva', kshCode: '09999', hipaRate: 0.02 })
  })
})
