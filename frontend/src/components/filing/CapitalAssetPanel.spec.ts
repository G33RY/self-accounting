import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { CapitalAssetQuestion } from '@/api/types'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'
import { toasts } from '@/lib/toast'

const get = vi.fn()
const put = vi.fn()
const post = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args), POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: CapitalAssetPanel } = await import('./CapitalAssetPanel.vue')

const FILING = testId(60)
const RUN_ID = testId(61)
const huf = (amount: string) => ({ amount, currency: 'HUF' })

/** An invented sale of a laptop in use from July 2026, with its purchase line and a purchase in no asset. */
function saleQuestion(overrides: Partial<CapitalAssetQuestion> = {}): CapitalAssetQuestion {
  return {
    kind: 'ASSET_SALE',
    asset: { id: testId(40), name: 'Work laptop', kind: 'ASSET', inUseFrom: '2026-07' },
    sale: { invoiceId: testId(70), invoiceNumber: 'OUT-0012', lineNo: 1, taxPoint: '2026-12-10', description: 'Used laptop' },
    purchases: [
      { invoiceId: testId(41), invoiceNumber: 'LAP-0077', lineNo: 1, assetId: testId(40), assetName: 'Work laptop', capitalAsset: 'ASSET', deductedVatHuf: huf('108000') },
      { invoiceId: testId(42), invoiceNumber: 'DESK-0001', lineNo: 2, assetId: null, deductedVatHuf: huf('27000') },
    ],
    version: 0,
    ...overrides,
  }
}

function schemeExitQuestion(overrides: Partial<CapitalAssetQuestion> = {}): CapitalAssetQuestion {
  return { kind: 'SCHEME_EXIT', schemeExitDate: '2027-01-01', lastDayInScheme: '2026-12-31', purchases: [], version: 3, ...overrides }
}

let questions: CapitalAssetQuestion[] = []
function serve() {
  get.mockImplementation((url: string) => {
    if (url === '/api/v1/filings/{id}/capital-asset-adjustments') return Promise.resolve({ data: questions })
    if (url === '/api/v1/job-runs/{id}') return Promise.resolve({ data: { id: RUN_ID, outcome: 'SUCCEEDED' } })
    return Promise.resolve({ data: null })
  })
  post.mockResolvedValue({ data: { runId: RUN_ID } })
}

let w: VueWrapper | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
  questions = []
  get.mockReset()
  put.mockReset()
  post.mockReset()
  toasts.value = []
  setLocale('en')
})

async function opened() {
  serve()
  w = mount(CapitalAssetPanel, { props: { filingId: FILING }, attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

/** The panel's text with no-break spaces (dates and months are kept whole on one line) as plain spaces. */
const text = () => w!.text().replace(/\u00a0/g, ' ')

async function choose(adjustment: string) {
  await w!.find(`input[type="radio"][value="${adjustment}"]`).setValue(true)
}

describe('CapitalAssetPanel', () => {
  it('shows nothing when the return asks no capital asset question', async () => {
    await opened()

    expect(w!.find('section').exists()).toBe(false)
  })

  it('asks about a sale inside the adjustment period, naming the asset, the sale and the purchases it may concern', async () => {
    questions = [saleQuestion()]
    await opened()

    expect(text()).toContain('Capital asset questions')
    expect(text()).toContain('You sell “Work laptop” (Other asset, in use from July 2026)')
    expect(text()).toContain('Sale: invoice OUT-0012, line 1')
    expect(text()).toContain('in no asset')
    expect(w!.findAllComponents(RouterLinkStub).map((l) => l.props('to'))).toEqual([
      `/documents/invoice/${testId(70)}`,
      `/documents/invoice/${testId(41)}`,
      `/documents/invoice/${testId(42)}`,
    ])
  })

  it('saves VAT to pay back with its base and tax, recalculates the return and says so, sent once', async () => {
    questions = [saleQuestion()]
    let answer: (v: { data: unknown }) => void = () => {}
    put.mockReturnValue(new Promise((resolve) => (answer = resolve)))
    await opened()

    await choose('PAYABLE')
    await w!.find('input[id$="-base"]').setValue('100000')
    await w!.find('input[id$="-tax"]').setValue('27000')
    await w!.find('form').trigger('submit')
    await w!.find('form').trigger('submit')

    expect(put).toHaveBeenCalledTimes(1)
    expect(put.mock.calls[0]).toEqual([
      '/api/v1/filings/capital-asset-adjustments/sales/{assetId}/{saleInvoiceId}',
      {
        params: { path: { assetId: testId(40), saleInvoiceId: testId(70) }, header: { 'If-Match': '"0"' } },
        body: { adjustment: 'PAYABLE', baseHuf: huf('100000'), taxHuf: huf('27000') },
      },
    ])
    answer({ data: { answer: { adjustment: 'PAYABLE', baseHuf: huf('100000'), taxHuf: huf('27000') }, version: 1 } })
    await flushPromises()

    expect(post).toHaveBeenCalledWith('/api/v1/filings/refresh')
    expect(w!.emitted('recalculated')).toHaveLength(1)
    expect(toasts.value.map((t) => t.message)).toContain('Answer saved: the return is worked out again')
  })

  it('needs a VAT above 0 for a further deduction, and says how to fix it', async () => {
    questions = [saleQuestion()]
    await opened()

    await choose('EXTRA_DEDUCTION')
    expect(w!.find('input[id$="-base"]').exists()).toBe(false)
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(put).not.toHaveBeenCalled()
    expect(text()).toContain('Give an amount above 0 in forints.')
  })

  it('answers leaving the VAT scheme with no adjustment', async () => {
    questions = [schemeExitQuestion()]
    put.mockResolvedValue({ data: { answer: { adjustment: 'NONE' }, version: 4 } })
    await opened()

    expect(text()).toContain('You leave the VAT scheme on 1 January 2027')
    await choose('NONE')
    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(put.mock.calls[0]).toEqual([
      '/api/v1/filings/capital-asset-adjustments/{exitDate}',
      { params: { path: { exitDate: '2027-01-01' }, header: { 'If-Match': '"3"' } }, body: { adjustment: 'NONE' } },
    ])
  })

  it('shows the answer given, and lets the owner change it', async () => {
    questions = [schemeExitQuestion({ answer: { adjustment: 'EXTRA_DEDUCTION', taxHuf: huf('5000') } })]
    await opened()

    expect(text()).toContain('Your answer: Further VAT to deduct (line 75)')
    expect(w!.find('form').exists()).toBe(false)
    await w!.findAll('button').find((b) => b.text() === 'Change the answer')!.trigger('click')
    expect(w!.find('form').exists()).toBe(true)
  })

  it('opens "Change the answer" with the answer given already filled in', async () => {
    questions = [saleQuestion({ answer: { adjustment: 'PAYABLE', baseHuf: huf('145800'), taxHuf: huf('39366') } })]
    await opened()

    await w!.findAll('button').find((b) => b.text() === 'Change the answer')!.trigger('click')

    expect((w!.find('input[type="radio"][value="PAYABLE"]').element as HTMLInputElement).checked).toBe(true)
    const digits = (selector: string) => (w!.find(selector).element as HTMLInputElement).value.replace(/\D/g, '')
    expect(digits('input[id$="-base"]')).toBe('145800')
    expect(digits('input[id$="-tax"]')).toBe('39366')
  })

  it('drops "Choose an answer." once an answer is chosen', async () => {
    questions = [saleQuestion()]
    await opened()

    await w!.find('form').trigger('submit')
    await flushPromises()
    expect(text()).toContain('Choose an answer.')

    await choose('EXTRA_DEDUCTION')
    expect(text()).not.toContain('Choose an answer.')
  })

  it('says the return waits for an answer only while a question is unanswered', async () => {
    questions = [saleQuestion()]
    await opened()
    expect(text()).toContain('This return waits for your answer. The app never works out the amount')
    w!.unmount()

    questions = [saleQuestion({ answer: { adjustment: 'NONE' } })]
    await opened()
    expect(text()).not.toContain('waits for your answer')
    expect(text()).toContain('The app never works out the amount')
  })

  it('names the asset the question is about once, and its own purchase lines as "this asset"', async () => {
    questions = [saleQuestion()]
    await opened()

    expect(text().match(/Work laptop/g)).toHaveLength(1)
    expect(text()).toContain('this asset')
  })

  it('asks again when the question changed since it was answered, showing the old answer', async () => {
    questions = [saleQuestion({ previousAnswer: { adjustment: 'NONE' } })]
    await opened()

    expect(text()).toContain('The question changed since you answered “No adjustment”: answer it again.')
    expect(w!.find('form').exists()).toBe(true)
  })

  it('reads in Hungarian', async () => {
    setLocale('hu')
    questions = [saleQuestion()]
    await opened()

    expect(text()).toContain('Tárgyieszköz-kérdések')
    expect(text()).toContain('Visszafizetendő áfa (35. sor)')
  })
})
