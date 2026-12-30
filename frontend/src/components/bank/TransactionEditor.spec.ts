import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { BankTransaction, Invoice } from '@/api/types'
import { setLocale } from '@/i18n'
import { formatDate, formatMoney } from '@/lib/format'

const get = vi.fn()
const patch = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PATCH: (...args: unknown[]) => patch(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: TransactionEditor } = await import('./TransactionEditor.vue')

/** Invented partners and a card payment to one of them. */
const kavezo = { id: '0190a4b2-7c00-7000-8000-000000000201', displayName: 'Kávézó Bt', kind: 'BUSINESS', country: 'HU', taxNumber: '22222222', identifiers: [], decisions: [], mergeSuggestions: [] }
const nyomda = { id: '0190a4b2-7c00-7000-8000-000000000202', displayName: 'Nyomda Kft', kind: 'BUSINESS', country: 'HU', taxNumber: '33333333' }

function row(partnerLink: BankTransaction['partnerLink']): BankTransaction {
  return {
    id: '0190a4b2-7c00-7000-8000-000000000301',
    bankAccountId: '0190a4b2-7c00-7000-8000-000000000302',
    bankImportId: '0190a4b2-7c00-7000-8000-000000000303',
    bank: 'REVOLUT',
    product: 'Current',
    type: 'CARD_PAYMENT',
    startedAt: '2026-10-05T11:00:00',
    bookedAt: '2026-10-05T12:00:00',
    description: 'To Kavezo',
    counterparty: 'Kavezo',
    amount: { amount: '-1500', currency: 'HUF' },
    fee: { amount: '0', currency: 'HUF' },
    category: 'BUSINESS_EXPENSE',
    classificationStatus: 'NEEDS_REVIEW',
    classificationReasons: [],
    dedupeKey: 'k',
    version: 3,
    partnerLink,
  } as unknown as BankTransaction
}

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

let w: VueWrapper | undefined

/** A link renders as an anchor to where it goes, so a test can follow it. */
const RouterLink = { props: ['to'], template: '<a :href="to"><slot /></a>' }

async function open(tx: BankTransaction, invoices: Invoice[] = [], rows: BankTransaction[] = [tx]) {
  w = mount(TransactionEditor, { props: { tx, invoices, rows }, attachTo: document.body, global: { stubs: { RouterLink } } })
  await flushPromises()
  return w
}

async function save() {
  await w!.find('form').trigger('submit')
  await flushPromises()
  return patch.mock.calls.at(-1)?.[1]?.body
}

beforeEach(() => {
  get.mockReset()
  patch.mockReset()
  get.mockImplementation((url: string, init?: { params?: { path?: { id?: string } } }) => {
    if (url === '/api/v1/partners/{id}') return Promise.resolve({ data: init?.params?.path?.id === nyomda.id ? nyomda : kavezo })
    if (url === '/api/v1/partners') return Promise.resolve({ data: { items: [kavezo, nyomda], nextCursor: null } })
    return Promise.resolve({ data: undefined })
  })
  patch.mockImplementation(() => Promise.resolve({ data: row(null) }))
})
afterEach(() => {
  w?.unmount()
  w = undefined
})

describe('TransactionEditor partner', () => {
  it('keeps a partner matched by name automatic when the owner leaves it, and says the category is what is remembered for it', async () => {
    await open(row({ partnerId: kavezo.id, basis: 'NAME', linkedBy: null, linkedAt: null }))
    const pick = control('Partner')!
    expect((pick.element as HTMLInputElement).value).toBe('Kávézó Bt')
    expect(w!.text()).toContain('Matched by name')
    expect(rememberBox().text()).toBe('Use this category for Kávézó Bt next time')

    expect((await save()).partnerId).toBeNull()
  })

  it('sends the partner the owner picks', async () => {
    await open(row(null))
    const pick = control('Partner')!
    await pick.setValue('nyomda')
    await new Promise((resolve) => setTimeout(resolve, 250))
    await flushPromises()
    const listbox = `#${pick.attributes('aria-controls')}`
    await w!.findAll(`${listbox} [role="option"]`).find((o) => o.find('.opt-label').text() === 'Nyomda Kft')!.trigger('click')

    expect(rememberBox().text()).toBe('Use this category for Nyomda Kft next time, and treat “Kavezo” as Nyomda Kft')
    expect((await save()).partnerId).toBe(nyomda.id)
  })
})

/** An invented purchase invoice from Nyomda Kft, linked to its partner by tax number. */
const printInvoice = {
  id: '0190a4b2-7c00-7000-8000-000000000501',
  direction: 'INBOUND',
  invoiceNumber: 'NY-2026-0007',
  supplierName: 'Nyomda Kft',
  customerName: 'Example Owner EV',
  issueDate: '2026-10-01',
  currency: 'HUF',
  grossAmount: '1500',
  status: 'CONFIRMED',
  partnerLink: { partnerId: nyomda.id, basis: 'IDENTIFIER', linkedBy: null, linkedAt: null },
} as unknown as Invoice

/** The editor's "remember" box, not the invoice picker's own. */
function rememberBox() {
  return w!.findAll('label.checkbox').find((l) => !l.element.closest('.invoice-pick'))!
}

/** The control a field's label names. */
function control(label: string) {
  const forId = w!.findAll('label').find((l) => l.text() === label)?.attributes('for')
  return forId ? w!.find(`#${forId}`) : undefined
}

async function chooseInvoice(number: string) {
  const picker = control('Linked invoice') ?? control('Kapcsolt számla')
  await picker!.trigger('click')
  await flushPromises()
  const list = picker!.attributes('aria-controls')
  await w!.findAll(`#${list} [role="option"]`).find((o) => o.text().includes(number))!.trigger('click')
  await flushPromises()
}

describe('TransactionEditor, the partner of a linked invoice', () => {
  afterEach(() => setLocale('en'))

  it('shows the partner the invoice brings as text, not a picker to fill, and leaves the link to the invoice when saved', async () => {
    await open(row({ partnerId: kavezo.id, basis: 'NAME', linkedBy: null, linkedAt: null }), [printInvoice])

    await chooseInvoice('NY-2026-0007')

    expect(w!.text()).toContain('Partner: Nyomda Kft, from the invoice')
    expect(control('Partner')).toBeUndefined()
    const body = await save()
    expect(body.invoiceId).toBe(printInvoice.id)
    expect(body.partnerId).toBeNull()
  })

  it('says so in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await open(row(null), [printInvoice])

    await chooseInvoice('NY-2026-0007')

    expect(w!.text()).toContain('Partner: Nyomda Kft, a számláról')
  })

  it('lets the invoice’s partner replace one the owner chose for the row before', async () => {
    await open(row({ partnerId: kavezo.id, basis: 'OWNER', linkedBy: 'owner@localhost', linkedAt: null }), [printInvoice])

    await chooseInvoice('NY-2026-0007')

    expect(w!.text()).toContain('Partner: Nyomda Kft, from the invoice')
    expect((await save()).partnerId).toBeNull()
  })

  it('remembers the category for the invoice’s partner', async () => {
    await open(row(null), [printInvoice])

    await chooseInvoice('NY-2026-0007')

    expect(rememberBox().text()).toBe('Use this category for Nyomda Kft next time')
  })

  it('still lets the owner choose another partner than the invoice’s, on purpose', async () => {
    await open(row(null), [printInvoice])
    await chooseInvoice('NY-2026-0007')

    await w!.findAll('button').find((b) => b.text() === 'Choose another partner')!.trigger('click')
    await flushPromises()
    const pick = control('Partner')!
    await pick.setValue('kávé')
    await new Promise((resolve) => setTimeout(resolve, 250))
    await flushPromises()
    await w!.findAll(`#${pick.attributes('aria-controls')} [role="option"]`).find((o) => o.find('.opt-label').text() === 'Kávézó Bt')!.trigger('click')

    expect((await save()).partnerId).toBe(kavezo.id)
  })
})

/** An invented customer payment of 127,000 HUF from Example Media Bt, booked on 18 November. */
function credit(over: Partial<BankTransaction> = {}): BankTransaction {
  return {
    ...row(null),
    type: 'TOPUP',
    description: 'Payment from Example Media Bt',
    counterparty: 'Example Media Bt',
    amount: { amount: '127000', currency: 'HUF' },
    bookedAt: '2026-11-18T10:00:05',
    category: 'REVENUE',
    ...over,
  }
}

/** An invented sale: [payment] is what the invoice list says the bank rows paying it cover. */
/** What bank rows pay of a sale; none of these was paid in cash. */
type BankPayment = Omit<NonNullable<Invoice['payment']>, 'inCash'>

function sale(number: string, customer: string, issued: string, gross: string, bank: BankPayment, over: Partial<Invoice> = {}): Invoice {
  const payment: Invoice['payment'] = { ...bank, inCash: { amount: '0', currency: 'HUF' } }
  return {
    id: `0190a4b2-7c00-7000-8000-0000000006${number.slice(-2)}`,
    direction: 'OUTBOUND',
    invoiceNumber: number,
    supplierName: 'Example Owner EV',
    customerName: customer,
    issueDate: issued,
    currency: 'HUF',
    grossAmount: gross,
    grossHuf: { amount: gross, currency: 'HUF' },
    status: 'CONFIRMED',
    partnerLink: null,
    payment,
    ...over,
  } as unknown as Invoice
}
const unpaid = (amount: string, currency = 'HUF') => ({ status: 'UNPAID' as const, unpaid: { amount, currency } })
const studio = sale('EX-2026-011', 'Example Studio Kft', '2026-11-03', '254000', unpaid('254000'))
const media = sale('EX-2026-012', 'Example Media Bt', '2026-11-10', '127000', unpaid('127000'))
const studioLater = sale('EX-2026-013', 'Example Studio Kft', '2026-11-20', '381000', { status: 'PART_PAID', unpaid: { amount: '190500', currency: 'HUF' } })
const paidOff = sale('EX-2026-009', 'Example Media Bt', '2026-10-02', '63500', { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' } })
const sales = [studio, media, studioLater, paidOff]

async function openInvoicePicker() {
  const picker = control('Linked invoice') ?? control('Kapcsolt számla')
  await picker!.trigger('click')
  await flushPromises()
  return picker!
}

function shownOptions(picker: ReturnType<typeof control>) {
  return w!.findAll(`#${picker!.attributes('aria-controls')} [role="option"]`)
}

async function search(picker: NonNullable<ReturnType<typeof control>>, text: string) {
  await picker.setValue(text)
  await flushPromises()
  return shownOptions(picker).map((o) => o.find('.opt-label').text())
}

describe('TransactionEditor, the invoice picker', () => {
  afterEach(() => setLocale('en'))

  it('shows of each invoice its number, partner, issue date, gross amount, what is still unpaid and its status', async () => {
    await open(credit(), sales)
    const picker = await openInvoicePicker()

    const option = shownOptions(picker).find((o) => o.text().includes('EX-2026-013'))!.text()
    expect(option).toContain('Example Studio Kft')
    expect(option).toContain(formatDate('2026-11-20'))
    expect(option).toContain(formatMoney('381000', 'HUF'))
    expect(option).toContain(`${formatMoney('190500', 'HUF')} unpaid`)
    expect(option).toContain('Confirmed')
  })

  it('offers only invoices not paid in full, until the owner asks for the paid ones too', async () => {
    await open(credit(), sales)
    let picker = await openInvoicePicker()
    expect(shownOptions(picker).some((o) => o.text().includes('EX-2026-009'))).toBe(false)

    await w!.findAll('label').find((l) => l.text() === 'Show paid invoices too')!.find('input').setValue(true)
    picker = await openInvoicePicker()

    const paid = shownOptions(picker).find((o) => o.text().includes('EX-2026-009'))!
    expect(paid.text()).toContain('Paid')
  })

  it('finds an invoice by its number, its partner or its amount', async () => {
    await open(credit({ amount: { amount: '5000', currency: 'HUF' }, counterparty: 'Someone Else', description: 'Someone Else' }), sales)
    const picker = await openInvoicePicker()

    expect(await search(picker, '2026-012')).toEqual([expect.stringContaining('EX-2026-012')])
    expect((await search(picker, 'studio')).map((l) => l.slice(0, 11)).sort()).toEqual(['EX-2026-011', 'EX-2026-013'])
    expect(await search(picker, '254000')).toEqual([expect.stringContaining('EX-2026-011')])
    expect(await search(picker, '254 000')).toEqual([expect.stringContaining('EX-2026-011')])
  })

  it('lists the likely invoice first, marked Suggested: the same amount, the payer’s name, close to the booking', async () => {
    await open(credit(), sales)
    const picker = await openInvoicePicker()

    const options = shownOptions(picker)
    expect(options[0]!.text()).toContain('EX-2026-012')
    const group = w!.find(`#${picker.attributes('aria-controls')} [role="group"]`)
    expect(group.text()).toContain('Suggested')
    expect(group.findAll('[role="option"]').map((o) => o.find('.opt-label').text())).toEqual([expect.stringContaining('EX-2026-012')])
  })

  it('suggests a foreign-currency invoice by its forint amount when the payment arrived in forints', async () => {
    const eur = sale('EX-2026-014', 'Example GmbH', '2026-11-12', '1200', unpaid('1200', 'EUR'), { currency: 'EUR', grossHuf: { amount: '468000', currency: 'HUF' } })
    await open(credit({ amount: { amount: '468000', currency: 'HUF' }, counterparty: 'Someone Else', description: 'Someone Else' }), [...sales, eur])
    const picker = await openInvoicePicker()

    const group = w!.find(`#${picker.attributes('aria-controls')} [role="group"]`)
    expect(group.text()).toContain('Suggested')
    expect(group.findAll('[role="option"]').map((o) => o.find('.opt-label').text())).toEqual([expect.stringContaining('EX-2026-014')])
  })

  it('suggests nothing when two invoices fit equally well', async () => {
    const twin = sale('EX-2026-015', 'Example Media Bt', '2026-11-10', '127000', unpaid('127000'))
    await open(credit(), [...sales, twin])
    const picker = await openInvoicePicker()

    expect(w!.find(`#${picker.attributes('aria-controls')}`).text()).not.toContain('Suggested')
  })

  it('once an invoice is linked, sums it up with a link to the invoice', async () => {
    await open(credit(), sales)

    await chooseInvoice('EX-2026-012')

    const summary = w!.find('.linked-invoice')
    expect(summary.text()).toContain('EX-2026-012')
    expect(summary.text()).toContain('Example Media Bt')
    expect(summary.text()).toContain(formatMoney('127000', 'HUF'))
    expect(summary.text()).toContain(formatDate('2026-11-10'))
    expect(summary.find('a').attributes('href')).toBe(`/documents/invoice/${media.id}`)
    expect((await save()).invoiceId).toBe(media.id)
  })

  it('speaks Hungarian', async () => {
    setLocale('hu', { remember: false })
    await open(credit(), sales)
    const picker = await openInvoicePicker()

    expect(picker.attributes('placeholder')).toBe('Keresés: szám, partner, összeg')
    expect(w!.find(`#${picker.attributes('aria-controls')} [role="group"]`).text()).toContain('Javasolt')
    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-013'))!.text()).toContain(`${formatMoney('190500', 'HUF')} kifizetetlen`)
    expect(w!.findAll('label').some((l) => l.text() === 'Kifizetett számlák is')).toBe(true)
  })
})

describe('TransactionEditor, small things a person trips over', () => {
  it('when no unpaid invoice matches, says how to see the paid ones too', async () => {
    await open(credit(), sales)
    const picker = await openInvoicePicker()

    await search(picker, 'zzzz')

    expect(w!.find('.fcombo-note').text()).toBe('No unpaid invoice matches. Tick “Show paid invoices too” to see paid ones.')
  })

  it('puts “Show paid invoices too” above the search, where the open list cannot cover it', async () => {
    await open(credit(), sales)
    const picker = await openInvoicePicker()
    const box = w!.findAll('label').find((l) => l.text() === 'Show paid invoices too')!

    expect(box.element.compareDocumentPosition(picker.element) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  })

  it('never shows the partner’s id while its name is loading', async () => {
    get.mockImplementation((url: string) => (url === '/api/v1/partners/{id}' ? new Promise(() => {}) : Promise.resolve({ data: { items: [], nextCursor: null } })))
    await open(row({ partnerId: kavezo.id, basis: 'NAME', linkedBy: null, linkedAt: null }))

    expect((control('Partner')!.element as HTMLInputElement).value).not.toContain(kavezo.id)
  })
})

/** An invented December card payment to Example Hosting, and the November one the app matched to its invoice. */
const hostingDecember = (over: Partial<BankTransaction> = {}) =>
  ({ ...row(null), id: '0190a4b2-7c00-7000-8000-000000000701', description: 'To Example Hosting', counterparty: 'Example Hosting', amount: { amount: '-12700', currency: 'HUF' }, bookedAt: '2026-12-03T09:00:00', category: 'BUSINESS_EXPENSE', ...over }) as BankTransaction
const hostingNovember = (status: BankTransaction['classificationStatus']) =>
  ({ ...hostingDecember(), id: '0190a4b2-7c00-7000-8000-000000000702', bookedAt: '2026-11-08T09:00:00', invoiceId: hostingInvoice.id, classificationStatus: status }) as BankTransaction
const hostingInvoice = {
  id: '0190a4b2-7c00-7000-8000-000000000703',
  direction: 'INBOUND',
  invoiceNumber: 'HST-1107',
  supplierName: 'Example Hosting Kft',
  customerName: 'Example Owner EV',
  issueDate: '2026-11-07',
  currency: 'HUF',
  grossAmount: '12700',
  status: 'CONFIRMED',
  partnerLink: null,
  payment: { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' }, lastPayment: { via: 'BANK', date: '2026-11-08' } },
} as unknown as Invoice

async function showPaid() {
  await w!.findAll('label').find((l) => l.text() === 'Show paid invoices too')!.find('input').setValue(true)
}

describe('TransactionEditor, an invoice someone else already pays', () => {
  it('adds a second payment to a purchase another row pays, warning only that together they pay more than the invoice', async () => {
    await open(hostingDecember(), [hostingInvoice], [hostingDecember(), hostingNovember('CLASSIFIED')])
    await showPaid()
    const picker = await openInvoicePicker()

    const option = shownOptions(picker).find((o) => o.text().includes('HST-1107'))!.text()
    expect(option).toContain(`Paid by bank on ${formatDate('2026-11-08')}`)
    expect(option).not.toContain('moves')
    await chooseInvoice('HST-1107')
    expect(w!.find('.link-warning').text()).toBe('This invoice is already paid in full.')
    expect((await save()).invoiceId).toBe(hostingInvoice.id)
  })

  it('does not warn when two card charges together pay a purchase', async () => {
    // An invented shop purchase of HUF 17,536.52, of which the HUF 8,310 charge of the day before is linked.
    const shop = { ...hostingInvoice, id: '0190a4b2-7c00-7000-8000-000000000711', invoiceNumber: 'SHOP-7', supplierName: 'Example Shop Kft', issueDate: '2026-11-20', grossAmount: '17536.52', payment: { status: 'PART_PAID', unpaid: { amount: '9226.52', currency: 'HUF' } } } as unknown as Invoice
    const first = hostingDecember({ id: '0190a4b2-7c00-7000-8000-000000000712', counterparty: 'Example Shop Kft', amount: { amount: '-8310', currency: 'HUF' }, bookedAt: '2026-11-21T09:00:00', invoiceId: shop.id, classificationStatus: 'CONFIRMED' })
    const second = hostingDecember({ counterparty: 'Example Shop Kft', amount: { amount: '-9226', currency: 'HUF' }, bookedAt: '2026-11-22T09:00:00' })
    await open(second, [shop], [second, first])

    await chooseInvoice('SHOP-7')

    expect(w!.find('.link-warning').exists()).toBe(false)
    expect((await save()).invoiceId).toBe(shop.id)
  })

  it('warns, without blocking, when the invoice is already paid in full', async () => {
    await open(hostingDecember(), [hostingInvoice], [hostingDecember(), hostingNovember('CONFIRMED')])
    await showPaid()

    await chooseInvoice('HST-1107')

    expect(w!.find('.link-warning').text()).toBe('This invoice is already paid in full.')
    expect((await save()).invoiceId).toBe(hostingInvoice.id)
  })

  it('warns, without blocking, when the payment is more than what is still unpaid', async () => {
    const partPaid = sale('EX-2026-012', 'Example Media Bt', '2026-11-10', '127000', { status: 'PART_PAID', unpaid: { amount: '63500', currency: 'HUF' } })
    await open(credit(), [partPaid])

    await chooseInvoice('EX-2026-012')

    expect(w!.find('.link-warning').text()).toBe(`This payment (${formatMoney('127000', 'HUF')}) is more than the ${formatMoney('63500', 'HUF')} still unpaid on the invoice.`)
    expect((await save()).invoiceId).toBe(partPaid.id)
  })

  it('does not warn when a row is opened again on the invoice it pays itself', async () => {
    const paidByThisRow = sale('EX-2026-012', 'Example Media Bt', '2026-11-10', '127000', { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' } })
    const own = credit({ invoiceId: paidByThisRow.id, classificationStatus: 'CONFIRMED' })
    await open(own, [paidByThisRow], [own])

    expect(w!.find('.link-warning').exists()).toBe(false)
  })

  it('still warns when a row that pays more than the invoice is opened again', async () => {
    // An invented sale of HUF 101,600 that this row's HUF 150,000 already pays, so the app shows it paid with nothing unpaid.
    const overPaid = sale('EX-2026-015', 'Example Design Zrt', '2026-11-25', '101600', { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' }, byBank: { amount: '150000', currency: 'HUF' } })
    const own = credit({ amount: { amount: '150000', currency: 'HUF' }, invoiceId: overPaid.id, classificationStatus: 'CONFIRMED' })
    await open(own, [overPaid], [own])

    expect(w!.find('.link-warning').text()).toBe(`This payment (${formatMoney('150000', 'HUF')}) is more than the ${formatMoney('101600', 'HUF')} still unpaid on the invoice.`)
  })

  it('says it in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await open(hostingDecember(), [hostingInvoice], [hostingDecember(), hostingNovember('CLASSIFIED')])
    await w!.findAll('label').find((l) => l.text() === 'Kifizetett számlák is')!.find('input').setValue(true)

    await chooseInvoice('HST-1107')

    expect(w!.find('.link-warning').text()).toBe('Ezt a számlát már teljesen kifizették.')
    setLocale('en')
  })
})

describe('TransactionEditor, plain words and where focus goes', () => {
  afterEach(() => setLocale('en'))

  it('opens the linked invoice in a new tab, so the editor keeps what was typed', async () => {
    await open(credit(), sales)
    await chooseInvoice('EX-2026-012')

    const link = w!.find('.linked-invoice a')
    expect(link.attributes('target')).toBe('_blank')
    expect(link.attributes('rel')).toContain('noopener')
    expect(link.text()).toBe('Open invoice (opens in a new tab)')
  })

  for (const [language, remember, hint] of [
    ['en', 'Use this category for “Example Cafe” next time', 'Set when you save: the linked invoice’s partner, or the partner whose name is on the payment.'],
    ['hu', 'Legközelebb is ez a kategória ennél: „Example Cafe”', 'Mentéskor derül ki: a kapcsolt számla partnere, vagy az a partner, akinek a neve a tételen áll.'],
  ] as const) {
    it(`says what is remembered and how the partner is found in plain words, one way (${language})`, async () => {
      setLocale(language, { remember: false })
      await open({ ...row(null), description: 'To Example Cafe', counterparty: 'Example Cafe' })

      expect(rememberBox().text()).toBe(remember)
      expect(w!.text()).toContain(hint)
      expect(w!.text().toLowerCase()).not.toContain('counterparty')
    })
  }

  it('after the invoice is cleared, no longer says the partner comes from the invoice', async () => {
    const linked = credit({ invoiceId: media.id, classificationStatus: 'CONFIRMED', partnerLink: { partnerId: nyomda.id, basis: 'INVOICE', linkedBy: null, linkedAt: null } })
    await open(linked, sales, [linked])
    const picker = control('Linked invoice')!

    await w!.find(`#${picker.attributes('id')} ~ .fcombo-clear, .fcombo-clear`).trigger('click')
    await flushPromises()

    expect(w!.text()).not.toContain('From the invoice it pays')
    expect(w!.text()).toContain('Set when you save: the linked invoice’s partner, or the partner whose name is on the payment.')
    expect((await save()).partnerId).toBeNull()
  })

  it('puts the keyboard on the category when saving without one', async () => {
    await open({ ...row(null), category: null })
    ;(w!.find('button[type="submit"]').element as HTMLElement).focus()

    await save()

    expect(w!.text()).toContain('Choose a category.')
    expect(document.activeElement?.id).toBe(control('Category')!.attributes('id'))
  })
})

describe('TransactionEditor, a paid sale in the picker', () => {
  it('says which row pays it', async () => {
    const paidSale = sale('EX-2026-012', 'Example Media Bt', '2026-11-10', '127000', { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' }, lastPayment: { via: 'BANK', date: '2026-11-18' } } as unknown as Parameters<typeof sale>[4])
    const payer = credit({ id: '0190a4b2-7c00-7000-8000-000000000704', invoiceId: paidSale.id, classificationStatus: 'CONFIRMED' })
    const other = credit({ bookedAt: '2026-12-02T10:00:05' })
    await open(other, [paidSale], [other, payer])
    await showPaid()
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-012'))!.text()).toContain(`Paid by bank on ${formatDate('2026-11-18')}`)
  })

  afterEach(() => setLocale('en'))

  const paidInCash = () =>
    sale('EX-2026-016', 'Example Media Bt', '2026-11-12', '63500', { status: 'PAID', unpaid: { amount: '0', currency: 'HUF' }, lastPayment: { via: 'CASH', date: '2026-11-14' } } as unknown as Parameters<typeof sale>[4])
  const markedPaid = () => sale('EX-2026-017', 'Example Media Bt', '2026-11-13', '63500', unpaid('63500'), { paidDate: '2026-11-15' })

  it('says a sale paid in cash was paid in cash, and on which day', async () => {
    await open(credit(), [paidInCash()], [credit()])
    await showPaid()
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-016'))!.text()).toContain(`Paid in cash on ${formatDate('2026-11-14')}`)
  })

  it('says a sale the invoice marks paid, with no payment found, was marked paid, and on which day', async () => {
    await open(credit(), [markedPaid()], [credit()])
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-017'))!.text()).toContain(`The invoice says paid on ${formatDate('2026-11-15')}; no payment found`)
  })

  it('says nothing of a paid date on a part-paid invoice, as a payment is found', async () => {
    const partPaid = sale('EX-2026-018', 'Example Media Bt', '2026-11-13', '63500', { status: 'PART_PAID', unpaid: { amount: '31750', currency: 'HUF' } }, { paidDate: '2026-11-15' })
    await open(credit(), [partPaid], [credit()])
    const picker = await openInvoicePicker()

    const option = shownOptions(picker).find((o) => o.text().includes('EX-2026-018'))!.text()
    expect(option).toContain(`${formatMoney('31750', 'HUF')} unpaid`)
    expect(option).not.toContain('paid on')
  })

  it('says how a sale was paid in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await open(credit(), [paidInCash(), markedPaid()], [credit()])
    await w!.findAll('label').find((l) => l.text() === 'Kifizetett számlák is')!.find('input').setValue(true)
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-016'))!.text()).toContain(`Készpénzben fizetve: ${formatDate('2026-11-14')}`)
    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-017'))!.text()).toContain(`A számla szerint fizetve: ${formatDate('2026-11-15')}, de befizetés nem található`)
  })
})

describe('TransactionEditor, amounts a person compares', () => {
  afterEach(() => setLocale('en'))

  // An invented shop purchase of HUF 17,536.52 that an HUF 8,310 charge part pays; the next charge is HUF 9,226.
  const shop = { ...hostingInvoice, id: '0190a4b2-7c00-7000-8000-000000000721', invoiceNumber: 'SHOP-9', supplierName: 'Example Shop Kft', issueDate: '2026-11-20', grossAmount: '17536.52', payment: { status: 'PART_PAID', unpaid: { amount: '9226.52', currency: 'HUF' } } } as unknown as Invoice
  const charge = () => hostingDecember({ counterparty: 'Example Shop Kft', amount: { amount: '-9226', currency: 'HUF' }, bookedAt: '2026-11-22T09:00:00' })

  it('shows an invoice’s amounts to the fillér, so 9,226.52 unpaid does not read as 9,227 next to a 9,226 charge', async () => {
    await open(charge(), [shop])
    const picker = await openInvoicePicker()

    const option = shownOptions(picker).find((o) => o.text().includes('SHOP-9'))!.text()
    expect(option).toContain('HUF\u00A017,536.52')
    expect(option).toContain('HUF\u00A09,226.52 unpaid')
    await chooseInvoice('SHOP-9')
    expect(w!.find('.linked-invoice').text()).toContain('HUF\u00A017,536.52')
  })

  it('writes the fillér the Hungarian way', async () => {
    setLocale('hu', { remember: false })
    await open(charge(), [shop])
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('SHOP-9'))!.text()).toContain('9\u00A0226,52\u00A0Ft kifizetetlen')
  })

  it('keeps a whole-forint amount whole', async () => {
    await open(credit(), sales)
    const picker = await openInvoicePicker()

    expect(shownOptions(picker).find((o) => o.text().includes('EX-2026-013'))!.text()).toContain('HUF\u00A0190,500 unpaid')
  })
})

describe('TransactionEditor, the open invoice list', () => {
  afterEach(() => vi.restoreAllMocks())

  // A phone (375 × 667) with the picker near the bottom of the screen: opened upward, the list covered the Category field and “Show paid invoices too”.
  it('opens below the search and scrolls the page to make room, so it never covers the fields above', async () => {
    vi.spyOn(window, 'innerHeight', 'get').mockReturnValue(667)
    const scrollBy = vi.spyOn(window, 'scrollBy').mockImplementation(() => {})
    await open(credit(), sales)
    const picker = control('Linked invoice')!
    vi.spyOn(picker.element, 'getBoundingClientRect').mockReturnValue({ top: 560, bottom: 604, left: 16, right: 359, width: 343, height: 44, x: 16, y: 560, toJSON: () => ({}) })

    await openInvoicePicker()

    expect(w!.find('.fcombo-pop').classes()).not.toContain('upward')
    expect(scrollBy).toHaveBeenCalledWith(expect.objectContaining({ top: expect.any(Number) }))
    expect((scrollBy.mock.calls[0]![0] as ScrollToOptions).top).toBeGreaterThan(0)
  })
})
