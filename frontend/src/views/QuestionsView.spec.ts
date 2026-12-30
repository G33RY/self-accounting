import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Question } from '@/api/types'

const get = vi.fn()
const post = vi.fn()
vi.mock('@/lib/inbox', () => ({ refreshInbox: vi.fn() }))
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: (...args: unknown[]) => post(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: QuestionsView } = await import('./QuestionsView.vue')

const row = testId(41)
const invoice = testId(42)

/** "Is it revenue?" about an invented credit. */
const question: Question = {
  id: testId(40),
  kind: 'BANK_CATEGORY',
  status: 'OPEN',
  createdAt: '2026-12-28T10:00:00Z',
  text: { key: 'question.BANK_CATEGORY', params: {}, message: 'Received HUF 127,000 on 2026-11-10 from "Example Payer Kft". Is it revenue?' },
  details: [],
  options: [
    { value: 'REVENUE', label: { key: 'option.BANK_CATEGORY.REVENUE_LINK', params: {}, message: 'Revenue (I will link it to an invoice)' } },
    { value: 'PRIVATE', label: { key: 'option.BANK_CATEGORY.NOT_REVENUE', params: {}, message: 'Not revenue' } },
  ],
  subjectType: 'bank_transaction',
  subjectId: row,
}

/** The server's answers to "what does this credit pay", one per call, the last one repeated. */
function serve(...outcomes: unknown[]) {
  get.mockImplementation((url: string, init?: { params?: { query?: { status?: string } } }) => {
    if (url === '/api/v1/questions') return Promise.resolve({ data: init?.params?.query?.status === 'OPEN' ? [question] : [] })
    if (url === '/api/v1/bank-transactions/{id}/paid-invoices') return Promise.resolve({ data: outcomes.length > 1 ? outcomes.shift() : outcomes[0] })
    return Promise.resolve({ data: [] })
  })
  post.mockResolvedValue({ data: { ...question, status: 'ANSWERED' } })
}

let w: VueWrapper | undefined

async function answer(label: string) {
  w = mount(QuestionsView, { attachTo: document.body, global: { stubs: { RouterLink: RouterLinkStub, TransitionGroup: false } } })
  await flushPromises()
  await w.findAll('button').find((b) => b.text() === label)!.trigger('click')
  // The outcome may be read again while the answer is applied: let those waits pass.
  for (let i = 0; i < 8; i++) {
    await vi.runAllTimersAsync()
    await flushPromises()
  }
}

const outcome = () => w!.find('[data-answer-outcome]')
const links = () =>
  w!
    .findAllComponents(RouterLinkStub)
    .filter((l) => outcome().element.contains(l.element))
    .map((l) => ({ to: l.props('to'), text: l.text() }))

beforeEach(() => {
  vi.useFakeTimers()
  get.mockReset()
  post.mockReset()
})
afterEach(() => {
  w?.unmount()
  w = undefined
  vi.useRealTimers()
})

describe('QuestionsView after "Revenue (I will link it to an invoice)"', () => {
  it('names the invoice the credit was matched to, with a link to it', async () => {
    serve({ state: 'PAYS_INVOICES', invoices: [{ id: invoice, invoiceNumber: 'EX-2026-401', partnerName: 'Example Payer Kft', linkedByOwner: false }] })

    await answer('Revenue (I will link it to an invoice)')

    expect(outcome().text()).toContain('It pays invoice EX-2026-401 (Example Payer Kft).')
    expect(links()).toEqual([{ to: `/documents/invoice/${invoice}`, text: 'Open invoice EX-2026-401' }])
  })

  it('says the credit still needs linking and links to the place where it is linked', async () => {
    serve({ state: 'NOT_LINKED', invoices: [] })

    await answer('Revenue (I will link it to an invoice)')

    expect(outcome().text()).toContain('It is not linked to an invoice yet.')
    expect(links()).toEqual([{ to: `/bank?tx=${row}`, text: 'Link it to an invoice' }])
  })

  it('waits while the answer is still being applied, then says what it found', async () => {
    serve({ state: 'AWAITS_ANSWER', invoices: [] }, { state: 'AWAITS_ANSWER', invoices: [] }, { state: 'NOT_LINKED', invoices: [] })

    await answer('Revenue (I will link it to an invoice)')

    expect(outcome().text()).toContain('It is not linked to an invoice yet.')
  })

  it('says nothing about invoices after another answer', async () => {
    serve({ state: 'NOT_REVENUE', invoices: [] })

    await answer('Not revenue')

    expect(outcome().exists()).toBe(false)
    expect(get.mock.calls.some(([url]) => url === '/api/v1/bank-transactions/{id}/paid-invoices')).toBe(false)
  })
})

// Found in the browser review: "Answered earlier" stood as a heading with nothing under it.
describe('QuestionsView, questions answered earlier', () => {
  const answeredQuestion = {
    ...question,
    id: testId(43),
    status: 'ANSWERED',
    answer: 'PRIVATE',
    answeredAt: '2026-12-20T10:00:00Z',
    answeredVia: 'WEB',
  } as Question

  function serveAnswered(answered: Question[]) {
    get.mockImplementation((url: string, init?: { params?: { query?: { status?: string } } }) => {
      if (url === '/api/v1/questions') return Promise.resolve({ data: init?.params?.query?.status === 'ANSWERED' ? answered : [] })
      return Promise.resolve({ data: [] })
    })
  }

  it('shows no "Answered earlier" heading while nothing was answered', async () => {
    serveAnswered([])
    w = mount(QuestionsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    expect(w.text()).not.toContain('Answered earlier')
  })

  it('lists the questions answered earlier under their heading', async () => {
    serveAnswered([answeredQuestion])
    w = mount(QuestionsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    expect(w.find('.answered summary').text()).toBe('Answered earlier')
    expect(w.find('.answered').text()).toContain('Not revenue')
  })
})
