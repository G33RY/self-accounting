import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { Invoice } from '@/api/types'
import { setLocale } from '@/i18n'
import { formatMoney } from '@/lib/format'
import { invoiceFixture } from '@/test/invoice'
import { testId } from '@/test/ids'

const listInvoices = vi.fn()
const route = { query: {} as Record<string, string> }
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/api/review', () => ({ listInvoices: (...args: unknown[]) => listInvoices(...args), needsFix: () => false }))
vi.mock('@/api/client', () => ({ api: { GET: vi.fn(), POST: vi.fn() }, unwrap: () => Promise.resolve({ items: [], nextCursor: null }) }))

const { default: DocumentsView } = await import('./DocumentsView.vue')

/** Invented confirmed sales: one paid, one part paid, one unpaid, and a cancelled one nothing paid. */
const sale = (n: number, number: string, payment: Invoice['payment'], over: Partial<Invoice> = {}) =>
  invoiceFixture({
    id: testId(800 + n),
    direction: 'OUTBOUND',
    status: 'CONFIRMED',
    classificationStatus: 'CLASSIFIED',
    verification: 'MANUAL',
    invoiceNumber: number,
    customerName: 'Example Client Kft',
    grossAmount: '127000',
    payment,
    ...over,
  })
const huf = (amount: string) => ({ amount, currency: 'HUF' })
const invoices = [
  sale(1, 'EX-2026-201', { status: 'PAID', unpaid: huf('0'), byBank: huf('127000'), inCash: huf('0') }),
  sale(2, 'EX-2026-202', { status: 'PART_PAID', unpaid: huf('63500'), byBank: huf('63500'), inCash: huf('0') }),
  sale(3, 'EX-2026-203', { status: 'UNPAID', unpaid: huf('127000'), byBank: huf('0'), inCash: huf('0') }),
  sale(4, 'EX-2026-204', { status: 'UNPAID', unpaid: huf('127000'), byBank: huf('0'), inCash: huf('0') }, { status: 'CANCELLED' }),
]

let w: VueWrapper | undefined

async function open() {
  listInvoices.mockResolvedValue(invoices)
  w = mount(DocumentsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  return w
}

const rowOf = (number: string) => w!.findAll('li').find((li) => li.text().includes(number))!

afterEach(() => {
  w?.unmount()
  w = undefined
  route.query = {}
  listInvoices.mockReset()
  setLocale('en')
})

describe('DocumentsView, whether each invoice is paid', () => {
  it('says of each invoice whether it is paid, part paid with what is left, or unpaid', async () => {
    await open()

    expect(rowOf('EX-2026-201').find('.payment-state').text()).toBe('Paid')
    expect(rowOf('EX-2026-202').find('.payment-state').text()).toBe(`Part paid, ${formatMoney('63500', 'HUF')} unpaid`)
    expect(rowOf('EX-2026-203').find('.payment-state').text()).toBe('Unpaid')
  })

  it('says nothing of payment on a cancelled invoice, as nobody owes it', async () => {
    await open()

    expect(rowOf('EX-2026-204').find('.payment-state').exists()).toBe(false)
  })

  // The owner (2026-12-31): “Yes, show "Paid, not matched yet" on invoices with a Paid on date and no match.”
  it('says an invoice with a paid date but no matched payment is paid, not matched yet', async () => {
    listInvoices.mockResolvedValue([sale(6, 'EX-2026-206', { status: 'UNPAID', unpaid: huf('127000'), byBank: huf('0'), inCash: huf('0') }, { paidDate: '2026-11-20' })])
    w = mount(DocumentsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(rowOf('EX-2026-206').find('.payment-state').text()).toBe('Paid, not matched yet')
  })

  it('says it in Hungarian', async () => {
    setLocale('hu', { remember: false })
    await open()

    expect(rowOf('EX-2026-201').find('.payment-state').text()).toBe('Kifizetve')
    expect(rowOf('EX-2026-202').find('.payment-state').text()).toBe(`Részben fizetve, ${formatMoney('63500', 'HUF')} kifizetetlen`)
    expect(rowOf('EX-2026-203').find('.payment-state').text()).toBe('Kifizetetlen')
  })

  it('says paid, not matched yet in Hungarian', async () => {
    setLocale('hu', { remember: false })
    listInvoices.mockResolvedValue([sale(6, 'EX-2026-206', { status: 'UNPAID', unpaid: huf('127000'), byBank: huf('0'), inCash: huf('0') }, { paidDate: '2026-11-20' })])
    w = mount(DocumentsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(rowOf('EX-2026-206').find('.payment-state').text()).toBe('Fizetve, még nincs párosítva')
  })
})

describe('DocumentsView, amounts to the fillér', () => {
  it('shows a gross and an unpaid amount with fillér as they are, not rounded', async () => {
    listInvoices.mockResolvedValue([sale(5, 'SHOP-9', { status: 'PART_PAID', unpaid: huf('9226.52'), byBank: huf('8310'), inCash: huf('0') }, { direction: 'INBOUND', grossAmount: '17536.52' })])
    w = mount(DocumentsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(rowOf('SHOP-9').text()).toContain('HUF\u00A017,536.52')
    expect(rowOf('SHOP-9').find('.payment-state').text()).toBe('Part paid, HUF\u00A09,226.52 unpaid')
  })
})

describe('DocumentsView, the payment state on a phone', () => {
  // At 375 px the long "Part paid, … unpaid" chip beside the amount squeezed the partner's name and the number into a narrow column.
  it('puts the payment state under the invoice’s number, where the row has room, not beside the amount', async () => {
    await open()

    expect(rowOf('EX-2026-202').find('.row-main .payment-state').exists()).toBe(true)
    expect(rowOf('EX-2026-202').find('.row-end .payment-state').exists()).toBe(false)
  })
})

describe('DocumentsView, the invoices waiting for review', () => {
  // The Overview's "11 invoices to check" opened an empty list: the server's rule decides both.
  it('lists exactly the invoices the server counts as to check, including one whose VAT treatment still waits for a decision', async () => {
    route.query = { filter: 'review' }
    const waiting = sale(6, 'EX-2026-206', { status: 'UNPAID', unpaid: huf('127000'), byBank: huf('0'), inCash: huf('0') }, { classificationStatus: 'NEEDS_REVIEW' })
    listInvoices.mockImplementation((options?: { toCheck?: boolean }) => Promise.resolve(options?.toCheck ? [waiting] : invoices))
    w = mount(DocumentsView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    expect(listInvoices).toHaveBeenCalledWith({ toCheck: true })
    expect(w.findAll('li').filter((li) => li.text().includes('EX-2026-'))).toHaveLength(1)
    expect(rowOf('EX-2026-206').exists()).toBe(true)
    const chip = w.findAll('.chips .chip-link').find((b) => b.text().startsWith('Waiting for review'))!
    expect(chip.find('.chip-count').text()).toBe('1')
  })
})

// The owner's request (2026-12-30): "The documents page has no way to start entering an invoice by hand".
describe('DocumentsView, entering an invoice by hand', () => {
  it('offers to enter an invoice by hand next to Upload, in both languages', async () => {
    await open()
    const link = () => w!.findAllComponents(RouterLinkStub).find((l) => l.props('to') === '/documents/by-hand')
    expect(link()?.text()).toBe('Enter by hand')
    setLocale('hu')
    await flushPromises()
    expect(link()?.text()).toBe('Kézi rögzítés')
  })
})
