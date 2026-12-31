import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { InvoiceDetail } from '@/api/types'
import { setLocale } from '@/i18n'
import { invoiceDetailFixture } from '@/test/invoice'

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
    api: { POST: (...args: unknown[]) => post(...args) },
    unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string; code?: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.detail ?? 'The server returned an error.', r.error.code ?? null)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})
vi.mock('@/lib/toast', () => ({ toast: vi.fn() }))

const { default: CashPaymentsPanel } = await import('./CashPaymentsPanel.vue')

const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ').replace(/\s+/g, ' ').trim()

/** An invented sale of HUF 254,000 gross, marked paid on 14 August 2026, with no bank credit. */
function sale(cashPayments: Partial<NonNullable<InvoiceDetail['cashPayments']>> = {}): InvoiceDetail {
  return {
    ...invoiceDetailFixture(),
    direction: 'OUTBOUND',
    currency: 'HUF',
    grossAmount: '254000',
    paidDate: '2026-08-14',
    version: 4,
    cashPayments: {
      payments: [],
      paidByBank: { amount: '0', currency: 'HUF' },
      paidInCash: { amount: '0', currency: 'HUF' },
      open: { amount: '254000', currency: 'HUF' },
      suggestion: null,
      ...cashPayments,
    },
  }
}

const question = {
  date: '2026-08-14',
  amount: { amount: '254000', currency: 'HUF' },
  message: 'Paid on 2026-08-14, but no bank credit matches. Was it paid in cash?',
}

let w: VueWrapper | undefined

function open(invoice: InvoiceDetail, dirty = false) {
  w = mount(CashPaymentsPanel, { props: { invoice, dirty }, attachTo: document.body })
  return w
}

beforeEach(() => {
  post.mockReset()
  setLocale('en')
})
afterEach(() => {
  w?.unmount()
  w = undefined
  setLocale('en')
})

describe('the cash question of a paid date no bank credit covers', () => {
  it('asks in the app’s date format and answers with one button that records the uncovered part on that day', async () => {
    const answered = sale({ suggestion: null, payments: [{ id: 'p1', date: '2026-08-14', amount: { amount: '254000', currency: 'HUF' } }] })
    post.mockResolvedValue({ data: answered })
    open(sale({ suggestion: question }))

    expect(plain(w!.find('[data-cash-question] p').text())).toBe('Paid on 14 August 2026, but no bank credit matches. Was it paid in cash?')
    const button = w!.find('[data-cash-answer]')
    expect(plain(button.text())).toBe('Yes, record HUF 254,000 paid in cash on 14 August 2026')

    await button.trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledTimes(1)
    expect(post.mock.calls[0]![0]).toBe('/api/v1/invoices/{id}/cash-payments')
    expect(post.mock.calls[0]![1]).toMatchObject({
      params: { header: { 'If-Match': '"4"' } },
      body: { date: '2026-08-14', amount: { amount: '254000', currency: 'HUF' } },
    })
    expect(w!.emitted('applied')?.[0]).toEqual([answered])
  })

  it('asks in Hungarian with Hungarian dates and money', () => {
    setLocale('hu')
    open(sale({ suggestion: { ...question, message: 'Fizetve: 2026-08-14, de nincs hozzá banki jóváírás. Készpénzben fizették?' } }))

    expect(plain(w!.find('[data-cash-question] p').text())).toBe('Fizetve: 2026. augusztus 14., de nincs hozzá banki jóváírás. Készpénzben fizették?')
    expect(plain(w!.find('[data-cash-answer]').text())).toBe('Igen, rögzítem: 254 000 Ft készpénzben, 2026. augusztus 14.')
  })

  it('is not shown without a question', () => {
    open(sale())
    expect(w!.find('[data-cash-question]').exists()).toBe(false)
  })
})

describe('recording a cash payment', () => {
  it('defaults the amount to the part still unpaid', async () => {
    open(sale({ paidByBank: { amount: '127000', currency: 'HUF' }, open: { amount: '127000', currency: 'HUF' } }))
    await w!.find('[data-cash-record]').trigger('click')

    const amount = w!.find('[data-cash-form] input.num').element as HTMLInputElement
    expect(plain(amount.value)).toBe('127,000')
  })

  it('shows the server’s reason at the amount field when the amount is above the unpaid part, and keeps what was typed', async () => {
    post.mockResolvedValue({
      error: {
        code: 'error.invoice.cashAboveOpen',
        detail: 'The most you can record is HUF 254,000, the part of this invoice still unpaid.',
      },
    })
    open(sale())
    await w!.find('[data-cash-record]').trigger('click')
    const amount = w!.find('[data-cash-form] input.num')
    await amount.setValue('300000')
    await w!.find('[data-cash-form]').trigger('submit')
    await flushPromises()

    expect(amount.attributes('aria-invalid')).toBe('true')
    const described = (amount.attributes('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '')
    expect(described).toContain('The most you can record is HUF 254,000, the part of this invoice still unpaid.')
    expect(plain((amount.element as HTMLInputElement).value).replace(/,/g, '')).toBe('300000')
    expect(w!.find('[data-cash-form]').text()).not.toContain('At most the')
  })

  it('says nothing about problems when the invoice can be counted and part of it is unpaid', () => {
    open(sale())

    expect(w!.text()).not.toContain('once the problems listed above are fixed')
    expect(w!.find('[data-cash-paid-in-full]').exists()).toBe(false)
  })

  it('says payments wait for the listed problems only when nothing can be counted on the invoice', () => {
    open(sale({ paidByBank: null, paidInCash: null, open: null }))

    expect(plain(w!.text())).toContain('Payments can be counted on this invoice once the problems listed above are fixed.')
  })

  // The figure counts bank credits and cash recorded here, not the paid date on the invoice: next to a filled
  // "Paid on" it must not say the invoice is unpaid, only that no payment covers it yet.
  it('says what no recorded payment covers of an invoice marked paid, without calling it unpaid, in English and Hungarian', () => {
    open(sale())
    const label = () => plain(w!.findAll('.cash-figures dt').at(-1)!.text())

    expect(label()).toBe('Not matched to a payment yet')
    w!.unmount()
    setLocale('hu')
    open(sale())
    expect(label()).toBe('Még nincs fizetéshez párosítva')
  })

  it('says the invoice is paid in full with nothing still unpaid', () => {
    open(sale({ paidInCash: { amount: '254000', currency: 'HUF' }, open: { amount: '0', currency: 'HUF' } }))

    const unpaid = w!.findAll('.cash-figures > div').at(2)!
    expect(plain(unpaid.find('dt').text())).toBe('Not matched to a payment yet')
    expect(plain(unpaid.find('dd').text())).toBe('HUF 0')
    expect(plain(w!.find('[data-cash-paid-in-full]').text())).toBe('Paid in full.')
  })

  it('removes a recorded payment', async () => {
    post.mockResolvedValue({ data: sale() })
    open(sale({ payments: [{ id: 'p1', date: '2026-08-14', amount: { amount: '254000', currency: 'HUF' } }] }))

    const remove = w!.findAll('button').find((b) => b.text().includes('Remove'))!
    expect(plain(remove.attributes('aria-label') ?? '')).toBe('Remove the cash payment of HUF 254,000 on 14 August 2026')
    await remove.trigger('click')
    await flushPromises()

    expect(post.mock.calls[0]![0]).toBe('/api/v1/invoices/{id}/cash-payments/{paymentId}/remove')
    expect(post.mock.calls[0]![1]).toMatchObject({ params: { path: { paymentId: 'p1' } } })
  })

  it('asks to save the invoice’s own edits first', async () => {
    open(sale({ suggestion: question }), true)
    await w!.find('[data-cash-answer]').trigger('click')
    await flushPromises()

    expect(post).not.toHaveBeenCalled()
    expect(w!.find('[data-cash-question] [role="alert"]').text()).toBe('Save or discard your changes to the invoice first.')
  })
})

describe('the day of a cash payment', () => {
  async function submit(day: string, amount = '254000') {
    await w!.find('[data-cash-record]').trigger('click')
    const date = w!.find('[data-cash-form] input:not(.num)')
    await date.setValue(day)
    await w!.find('[data-cash-form] input.num').setValue(amount)
    await w!.find('[data-cash-form]').trigger('submit')
    await flushPromises()
    return date
  }

  it('refuses a day in the future with the reason at the date field, keeping what was typed', async () => {
    post.mockResolvedValue({
      error: { code: 'error.invoice.cashDateFuture', detail: 'The day of a cash payment cannot be in the future: record it once the money has arrived.' },
    })
    open({ ...sale(), issueDate: '2026-08-01' })
    const date = await submit('2027-01-15')

    expect(date.attributes('aria-invalid')).toBe('true')
    const described = (date.attributes('aria-describedby') ?? '').split(' ').map((id) => document.getElementById(id)?.textContent ?? '')
    expect(described).toContain('The day of a cash payment cannot be in the future: record it once the money has arrived.')
    expect((date.element as HTMLInputElement).value).toBe('2027-01-15')
  })

  it('asks to confirm a day before the issue date as an advance payment, and records it only on yes', async () => {
    const recorded = sale({ payments: [{ id: 'p1', date: '2026-07-20', amount: { amount: '254000', currency: 'HUF' } }] })
    post
      .mockResolvedValueOnce({
        error: { code: 'error.invoice.cashBeforeIssue', detail: "The day is before the invoice's issue date: confirm that it was paid in advance." },
      })
      .mockResolvedValueOnce({ data: recorded })
    open({ ...sale(), issueDate: '2026-08-01' })
    const date = await submit('2026-07-20')

    const confirm = w!.find('[data-cash-before-issue]')
    expect(plain(confirm.text())).toContain('20 July 2026 is before the invoice’s issue date, 1 August 2026. Was it paid in advance?')
    expect((date.element as HTMLInputElement).value).toBe('2026-07-20')
    expect(post).toHaveBeenCalledTimes(1)
    // While it asks, its own two buttons are the way on: the form's save is not offered beside them.
    expect(w!.find('[data-cash-form] button[type="submit"]').exists()).toBe(false)

    await confirm.find('button.btn-primary').trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledTimes(2)
    expect(post.mock.calls[1]![1]).toMatchObject({ body: { date: '2026-07-20', beforeIssueConfirmed: true } })
    expect(w!.emitted('applied')?.[0]).toEqual([recorded])
  })

  it('asks the same before the question’s one button records a paid date before the issue date', async () => {
    post.mockResolvedValueOnce({
      error: { code: 'error.invoice.cashBeforeIssue', detail: "The day is before the invoice's issue date: confirm that it was paid in advance." },
    })
    open({ ...sale({ suggestion: { ...question, date: '2026-07-20', message: 'Paid on 2026-07-20, but no bank credit matches. Was it paid in cash?' } }), issueDate: '2026-08-01' })
    await w!.find('[data-cash-answer]').trigger('click')
    await flushPromises()

    expect(plain(w!.find('[data-cash-before-issue]').text())).toContain('20 July 2026 is before the invoice’s issue date, 1 August 2026. Was it paid in advance?')
  })

  it('asks in Hungarian too', async () => {
    setLocale('hu')
    post.mockResolvedValue({ error: { code: 'error.invoice.cashBeforeIssue', detail: 'A nap a számla kiállítása előtti: erősítsd meg, hogy előre fizették.' } })
    open({ ...sale(), issueDate: '2026-08-01' })
    await submit('2026-07-20')

    expect(plain(w!.find('[data-cash-before-issue]').text())).toContain('2026. július 20. korábbi, mint a számla kiállításának napja (2026. augusztus 1.). Előre fizették?')
  })
})

/** An invented purchase of HUF 17,536 gross; the server sends what bank rows pay of it as `payment`, and no cash figures. */
function purchase(payment: InvoiceDetail['payment']): InvoiceDetail {
  return { ...invoiceDetailFixture(), direction: 'INBOUND', currency: 'HUF', grossAmount: '17536', version: 2, cashPayments: null, payment }
}
const huf = (amount: string) => ({ amount, currency: 'HUF' })
const pairs = (panel: VueWrapper) => panel.findAll('.cash-figures > div').map((d) => plain(`${d.find('dt').text()}: ${d.find('dd').text()}`))

// The owner's words: a purchase's page has no Payments block like a sale's; show how it was paid the same way.
describe('the Payments block of a purchase', () => {
  it('shows what bank rows paid, such as two card charges, and says it is paid in full, in English and Hungarian', () => {
    const paid = purchase({ status: 'PAID', byBank: huf('17536'), inCash: huf('0'), unpaid: huf('0') })
    const figures = () => open(paid).find('[data-cash-payments]')

    expect(figures().exists()).toBe(true)
    expect(plain(figures().find('h2').text())).toBe('Payments')
    expect(pairs(open(paid))).toEqual(['Paid by bank: HUF 17,536', 'Not matched to a payment yet: HUF 0'])
    expect(figures().find('[data-cash-paid-in-full]').text()).toBe('Paid in full.')
    expect(figures().find('[data-cash-record]').exists()).toBe(false)

    w!.unmount()
    setLocale('hu')
    expect(plain(figures().find('h2').text())).toBe('Fizetések')
  })

  it('shows what is still unpaid of a purchase the bank rows pay in part, and nothing to record in cash', () => {
    const part = open(purchase({ status: 'PART_PAID', byBank: huf('8310'), inCash: huf('0'), unpaid: huf('9226') }))

    expect(pairs(part)).toEqual(['Paid by bank: HUF 8,310', 'Not matched to a payment yet: HUF 9,226'])
    expect(part.find('[data-cash-paid-in-full]').exists()).toBe(false)
    expect(part.find('[data-cash-record]').exists()).toBe(false)
  })

  it('shows no Payments block on a purchase nothing can be counted on (a cancelled one)', () => {
    expect(open(purchase(null)).find('[data-cash-payments]').exists()).toBe(false)
  })
})
