import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Alert } from '@/api/types'

const get = vi.fn()
vi.mock('@/lib/inbox', () => ({ refreshInbox: vi.fn() }))
vi.mock('@/lib/toast', () => ({ toast: vi.fn() }))
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: vi.fn() },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: AlertsView } = await import('./AlertsView.vue')

/** Two invented invoices whose supply dates are not known, as the supply-date alert lists them. */
const FIRST = '0190a4b2-7c00-7000-8000-000000000201'
const SECOND = '0190a4b2-7c00-7000-8000-000000000202'

const supplyDateAlert: Alert = {
  id: '0190a4b2-7c00-7000-8000-000000000301',
  code: 'SUPPLY_DATE_MISSING',
  severity: 'WARNING',
  text: { key: 'signal.SUPPLY_DATE_MISSING', params: { count: '2' }, message: 'Invoices without a supply date: 2.' },
  details: [
    { key: 'issue.SUPPLY_DATE_UNKNOWN.kind', params: { number: 'EC-1', invoiceIds: FIRST }, message: 'Invoice EC-1: it is not known what it bills' },
    { key: 'issue.SUPPLY_DATE_UNKNOWN.dueDate', params: { number: 'EC-2', invoiceIds: SECOND }, message: 'Invoice EC-2 bills a period without a payment due date' },
  ],
  subjectType: null,
  subjectId: null,
  createdAt: '2026-12-01T08:00:00Z',
  ackedAt: null,
  ackedBy: null,
}

let w: ReturnType<typeof mount> | undefined
afterEach(() => {
  w?.unmount()
  w = undefined
})

describe('AlertsView', () => {
  it('links each line of an alert that names one invoice to that invoice’s page', async () => {
    get.mockResolvedValue({ data: { items: [supplyDateAlert], nextCursor: null } })
    w = mount(AlertsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const lines = w.findAll('.details li')
    expect(lines.map((l) => l.text())).toEqual(['Invoice EC-1: it is not known what it bills', 'Invoice EC-2 bills a period without a payment due date'])
    expect(lines.map((l) => l.findComponent(RouterLinkStub).props('to'))).toEqual([`/documents/invoice/${FIRST}`, `/documents/invoice/${SECOND}`])
  })
})

describe('AlertsView, Hungarian hyphenated words', () => {
  it('shows ÁFA-bevallás és -befizetés so that no line can end on one of its hyphens', async () => {
    const overdue: Alert = {
      ...supplyDateAlert,
      code: 'DEADLINE_OVERDUE',
      text: { key: 'signal.DEADLINE_OVERDUE', params: {}, message: 'Lejárt 8 napja: ÁFA-bevallás és -befizetés (nyomtatvány: 2665), határidő 2026-12-21.' },
      details: [],
    }
    get.mockResolvedValue({ data: { items: [overdue], nextCursor: null } })
    w = mount(AlertsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(w.find('.message').text()).toContain('ÁFA-\u2060bevallás és -\u2060befizetés')
  })
})

describe('AlertsView, dates in an alert', () => {
  it('writes an alert’s dates as the dashboard does, kept whole, so no line ends inside a date', async () => {
    const overdue: Alert = {
      ...supplyDateAlert,
      code: 'DEADLINE_OVERDUE',
      text: { key: 'signal.DEADLINE_OVERDUE', params: {}, message: 'Overdue by 8 days: VAT return and payment (form 2665), 2026-11-01..2026-11-30, deadline 2026-12-21.' },
      details: [],
    }
    get.mockResolvedValue({ data: { items: [overdue], nextCursor: null } })
    w = mount(AlertsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(w.find('.message').text()).toBe('Overdue by 8 days: VAT return and payment (form 2665), November\u00A02026, deadline 21\u00A0December\u00A02026.')
  })
})
