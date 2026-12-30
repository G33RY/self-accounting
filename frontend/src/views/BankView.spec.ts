import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { formatDate, formatMoney, formatShortDate } from '@/lib/format'
import { toasts } from '@/lib/toast'

const get = vi.fn()
const patch = vi.fn()
const postForm = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), PATCH: (...args: unknown[]) => patch(...args) },
  postForm: (...args: unknown[]) => postForm(...args),
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))
const listInvoices = vi.fn(() => Promise.resolve([] as unknown[]))
vi.mock('@/api/review', () => ({ listInvoices: () => listInvoices() }))
vi.mock('@/lib/inbox', () => ({ refreshInbox: () => Promise.resolve() }))
const route = vi.hoisted(() => ({ query: {} }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: () => Promise.resolve() }) }))

const { default: BankView } = await import('./BankView.vue')

/** Invented accounts: the monthly Revolut and the quarterly BinX one. */
const revolut = { id: '0190a4b2-7c00-7000-8000-000000000401', code: 'revolut-pro-huf', bank: 'Revolut', name: 'Revolut Pro (HUF)', currency: 'HUF', statements: 'MONTHLY' }
const binx = { id: '0190a4b2-7c00-7000-8000-000000000402', code: 'binx-huf', bank: 'BinX', name: 'BinX e-pénz', currency: 'HUF', statements: 'QUARTERLY' }

const binxImport = {
  id: '0190a4b2-7c00-7000-8000-000000000403',
  bankAccountId: binx.id,
  fileName: 'BinX_tranzakcio_export.csv',
  status: 'IMPORTED',
  rowsTotal: 4,
  rowsNew: 4,
  rowsDuplicate: 0,
  firstBookedAt: '2026-10-02T00:00:00',
  lastBookedAt: '2026-10-09T00:00:00',
  periodStart: '2026-10-01',
  periodEnd: '2026-12-26',
  importedAt: '2026-12-27T09:00:00Z',
  importedBy: 'owner@localhost',
  issues: [],
  skipped: [],
}

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

let w: VueWrapper | undefined

beforeEach(() => {
  route.query = {}
  get.mockReset()
  postForm.mockReset()
  listInvoices.mockReset()
  listInvoices.mockImplementation(() => Promise.resolve([]))
  get.mockImplementation((url: string) => {
    if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
    if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
    if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [], nextCursor: null } })
    return Promise.resolve({ data: undefined })
  })
})

afterEach(() => {
  w?.unmount()
  w = undefined
})

async function open() {
  w = mount(BankView, { attachTo: document.body, global: { stubs: { RouterLink: true } } })
  await flushPromises()
  return w
}

async function chooseAccount(name: string) {
  await w!.find('#import-account').trigger('click')
  const option = w!.findAll('[role="option"]').find((o) => o.text().includes(name))
  await option!.trigger('click')
  await flushPromises()
}

describe('BankView', () => {
  it('shows the period an export names on the import in the history', async () => {
    await open()

    expect(w!.find('.imp').text()).toContain('1 Oct – 26 Dec')
  })

  it('shows the period an export names after it is imported', async () => {
    postForm.mockResolvedValue(binxImport)
    await open()
    await chooseAccount('BinX e-pénz')
    const input = w!.find('#import-file')
    Object.defineProperty(input.element, 'files', { value: [new File(['x'], 'BinX_tranzakcio_export.csv', { type: 'text/csv' })] })
    await input.trigger('change')

    await w!.find('form').trigger('submit')
    await flushPromises()

    expect(w!.find('.result').text()).toContain('1 Oct – 26 Dec')
  })

  // The owner's words: "pressing Import on the Bank page with no file chosen does nothing visible".
  it('says to choose the file when Import is pressed without one, at the file field', async () => {
    await open()
    await chooseAccount('BinX e-pénz')

    await w!.findAll('button').find((b) => b.text() === 'Import')!.trigger('click')
    await flushPromises()

    expect(postForm).not.toHaveBeenCalled()
    expect(w!.find('#import-file-err').text()).toBe('Choose the CSV file.')
    expect(w!.find('#import-file').attributes('aria-invalid')).toBe('true')
    expect(document.activeElement).toBe(w!.find('#import-file').element)
  })

  it('names the file the chosen account’s bank expects', async () => {
    await open()

    await chooseAccount('BinX e-pénz')
    expect(w!.find('#import-file-hint').text()).toContain('Tranzakció export (CSV)')

    await chooseAccount('Revolut Pro (HUF)')
    expect(w!.find('#import-file-hint').text()).toContain('Statement → CSV')
  })
})

/** An invented Revolut card payment to categorise, and the monthly fee the app categorised itself. */
const transaction = (n: number, over: Record<string, unknown> = {}) => ({
  id: `0190a4b2-7c00-7000-8000-00000000042${n}`,
  amount: { amount: '-12700', currency: 'HUF' },
  balance: null,
  bank: 'Revolut',
  bankAccountId: revolut.id,
  bankImportId: '0190a4b2-7c00-7000-8000-000000000410',
  bankReference: null,
  bookedAt: `2026-12-0${n}`,
  category: null,
  classificationReasons: [],
  classificationStatus: 'UNCLASSIFIED',
  counterparty: 'Example Supplier Kft',
  counterpartyAccount: null,
  dedupeKey: `k${n}`,
  description: 'Card payment',
  explainedNetHuf: null,
  explanation: null,
  fee: { amount: '0', currency: 'HUF' },
  invoiceId: null,
  isCredit: false,
  note: null,
  partnerLink: null,
  product: 'CURRENT',
  startedAt: `2026-12-0${n}T10:00:00Z`,
  taxType: null,
  type: 'CARD_PAYMENT',
  version: 1,
  ...over,
})
const fee = transaction(2, { counterparty: null, description: 'Monthly fee', type: 'FEE', amount: { amount: '-990', currency: 'HUF' }, category: 'BANK_FEE', classificationStatus: 'CLASSIFIED' })

/** Revolut has a card payment and its monthly fee; BinX has nothing yet. */
function serveTransactions() {
  get.mockImplementation((url: string, init?: { params?: { query?: { accountId?: string } } }) => {
    if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
    if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
    if (url === '/api/v1/bank-transactions') {
      const items = init?.params?.query?.accountId === binx.id ? [] : [transaction(1), fee]
      return Promise.resolve({ data: { items, nextCursor: null } })
    }
    return Promise.resolve({ data: undefined })
  })
}

/** The options of the select whose button has this id, in order. */
function optionsOf(id: string) {
  const list = w!.find(`#${id}`).attributes('aria-controls')
  return w!.findAll(`#${list} [role="option"]`)
}

async function filterTo(name: string) {
  await w!.find('#tx-account').trigger('click')
  await optionsOf('tx-account').find((o) => o.text() === name)!.trigger('click')
  await flushPromises()
}

describe('BankView, filtered to an account', () => {
  afterEach(() => setLocale('en'))

  for (const [language, title, action] of [
    ['en', 'No transactions on BinX e-pénz (HUF)', 'Show all accounts'],
    ['hu', 'Nincs tétel ezen a számlán: BinX e-pénz (HUF)', 'Az összes számla mutatása'],
  ] as const) {
    it(`with no transactions says this account has none, and shows them all again on a tap (${language})`, async () => {
      setLocale(language, { remember: false })
      serveTransactions()
      await open()
      await filterTo('BinX e-pénz (HUF)')

      expect(w!.find('main, .main').text()).toContain(title)
      const showAll = w!.findAll('button').find((b) => b.text() === action)
      expect(showAll).toBeDefined()
      await showAll!.trigger('click')
      await flushPromises()
      expect(w!.findAll('.tx')).toHaveLength(2)
    })
  }
})

describe('BankView names an account one way', () => {
  it('with its currency, in the import, the filter and the earlier imports alike', async () => {
    serveTransactions()
    await open()

    const importNames = optionsOf('import-account').map((o) => o.text())
    const filterNames = optionsOf('tx-account').map((o) => o.text())

    expect(importNames).toEqual(['Revolut Pro (HUF)', 'BinX e-pénz (HUF)'])
    expect(filterNames).toEqual(['All accounts', 'Revolut Pro (HUF)', 'BinX e-pénz (HUF)'])
    expect(w!.find('.imp').text()).toContain('BinX e-pénz (HUF) ·')
  })
})

describe('BankView, the count of transactions to categorise', () => {
  afterEach(() => setLocale('en'))

  for (const [language, count, why] of [
    ['en', '1 to categorise', 'Bank fees are categorised automatically, so they are not counted.'],
    ['hu', '1 besorolásra vár', 'A banki díjakat az app maga sorolja be, ezért nem számolja őket.'],
  ] as const) {
    it(`says beside it why a bank fee is not counted (${language})`, async () => {
      setLocale(language, { remember: false })
      serveTransactions()
      await open()

      const header = w!.find('section[aria-labelledby="tx-title"]').text()
      expect(header).toContain(count)
      expect(header).toContain(why)
    })
  }

  it('shows the bank-fee note as the page’s other notes are shown: a hint, not a right-aligned line of its own', async () => {
    serveTransactions()
    await open()

    const note = w!.findAll('section[aria-labelledby="tx-title"] p').find((p) => p.text().startsWith('Bank fees are categorised automatically'))!
    expect(note.classes()).toEqual(['hint'])
  })
})

describe('BankView in Hungarian', () => {
  afterEach(() => setLocale('en'))

  it('calls the filter a bank account, not a "számla", which is an invoice everywhere else', async () => {
    setLocale('hu', { remember: false })
    serveTransactions()
    await open()

    expect(w!.find('label[for="tx-account"]').text()).toBe('Bankszámla')
    expect(optionsOf('tx-account')[0]!.text()).toBe('Minden bankszámla')
  })
})

describe('BankView, after a row is saved', () => {
  it('opens the next row at the version the save left it, so it is stored rather than refused as changed by somebody else', async () => {
    // Remembering the first row's category for its partner re-sorts the open rows on the server.
    const first = transaction(1, { category: 'BUSINESS_EXPENSE', classificationStatus: 'NEEDS_REVIEW', counterparty: 'Example Printer Kft' })
    const second = transaction(3, { category: 'BUSINESS_EXPENSE', classificationStatus: 'NEEDS_REVIEW', counterparty: 'Example Supplier Kft' })
    let server = [first, second]
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: server, nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    patch.mockImplementation((_url: string, init: { params: { path: { id: string } } }) => {
      const saved = server.find((row) => row.id === init.params.path.id)!
      server = server.map((row) =>
        row.id === saved.id ? { ...row, classificationStatus: 'CONFIRMED', version: row.version + 1 } : { ...row, classificationStatus: 'CLASSIFIED', version: row.version + 1 },
      )
      return Promise.resolve({ data: server.find((row) => row.id === saved.id) })
    })
    await open()

    await w!.find(`#tx-${first.id}-btn`).trigger('click')
    await w!.find(`#tx-${first.id}-editor form`).trigger('submit')
    await flushPromises()
    await w!.find(`#tx-${second.id}-btn`).trigger('click')
    await w!.find(`#tx-${second.id}-editor form`).trigger('submit')
    await flushPromises()

    expect(patch.mock.calls.at(-1)?.[1]?.params?.header).toEqual({ 'If-Match': '"2"' })
  })
})

describe('BankView, after an invoice is linked', () => {
  it('reads the invoices again, so the next row is not offered the invoice just paid as unpaid', async () => {
    const payment = transaction(1, { amount: { amount: '127000', currency: 'HUF' }, category: 'REVENUE', classificationStatus: 'NEEDS_REVIEW' })
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [payment], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    patch.mockImplementation(() => Promise.resolve({ data: { ...payment, classificationStatus: 'CONFIRMED', version: 2 } }))
    await open()
    const readsBefore = listInvoices.mock.calls.length

    await w!.find(`#tx-${payment.id}-btn`).trigger('click')
    await w!.find(`#tx-${payment.id}-editor form`).trigger('submit')
    await flushPromises()

    expect(listInvoices.mock.calls.length).toBe(readsBefore + 1)
  })
})

describe('BankView, each row’s button', () => {
  afterEach(() => setLocale('en'))

  it('is named after the row it opens, so a screen reader can tell the rows apart', async () => {
    serveTransactions()
    await open()

    const card = transaction(1)
    expect(w!.find(`#tx-${card.id}-btn`).attributes('aria-label')).toBe(
      `Categorise: Example Supplier Kft, ${formatShortDate('2026-12-01')}, ${formatMoney({ amount: '-12700', currency: 'HUF' })}`,
    )
    expect(w!.find(`#tx-${fee.id}-btn`).attributes('aria-label')).toBe(`Change: Monthly fee, ${formatShortDate('2026-12-02')}, ${formatMoney({ amount: '-990', currency: 'HUF' })}`)
  })

  it('in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    serveTransactions()
    await open()

    expect(w!.find(`#tx-${fee.id}-btn`).attributes('aria-label')).toBe(`Módosítás: Monthly fee, ${formatShortDate('2026-12-02')}, ${formatMoney({ amount: '-990', currency: 'HUF' })}`)
  })
})

describe('BankView, the note after a save', () => {
  /** An invented sale the payment pays. */
  const invoice = { id: '0190a4b2-7c00-7000-8000-000000000801', direction: 'OUTBOUND', invoiceNumber: 'EX-2026-031', customerName: 'Example Payer Zrt', issueDate: '2026-12-01', currency: 'HUF', grossAmount: '127000', status: 'CONFIRMED', partnerLink: null, payment: { status: 'UNPAID', unpaid: { amount: '127000', currency: 'HUF' } } }

  async function saveReturning(before: Record<string, unknown>, after: Record<string, unknown>) {
    const row = transaction(1, { amount: { amount: '127000', currency: 'HUF' }, counterparty: 'Example Payer Zrt', ...before })
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [row], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    listInvoices.mockImplementation(() => Promise.resolve([invoice]))
    patch.mockImplementation(() => Promise.resolve({ data: { ...row, ...after, classificationStatus: 'CONFIRMED', version: 2 } }))
    toasts.value = []
    await open()
    await w!.find(`#tx-${row.id}-btn`).trigger('click')
    await w!.find(`#tx-${row.id}-editor form`).trigger('submit')
    await flushPromises()
    return toasts.value.map((t) => t.message)
  }

  it('says the row was categorised when its category changed', async () => {
    expect(await saveReturning({ category: 'PRIVATE', classificationStatus: 'CLASSIFIED' }, { category: 'REVENUE' })).toEqual(['Example Payer Zrt: categorised as Revenue'])
  })

  it('says the row was linked to the invoice when only the invoice changed', async () => {
    expect(await saveReturning({ category: 'REVENUE', classificationStatus: 'NEEDS_REVIEW' }, { category: 'REVENUE', invoiceId: invoice.id })).toEqual([
      'Example Payer Zrt: linked to invoice EX-2026-031',
    ])
  })

  it('says both when both changed', async () => {
    expect(await saveReturning({ category: 'PRIVATE', classificationStatus: 'CLASSIFIED' }, { category: 'REVENUE', invoiceId: invoice.id })).toEqual([
      'Example Payer Zrt: categorised as Revenue and linked to invoice EX-2026-031',
    ])
  })

  it('says it was saved when neither changed', async () => {
    expect(await saveReturning({ category: 'REVENUE', classificationStatus: 'NEEDS_REVIEW' }, { category: 'REVENUE' })).toEqual(['Example Payer Zrt: saved'])
  })
})

describe('BankView, round two of the review', () => {
  afterEach(() => setLocale('en'))

  it('wraps a long unbroken note inside its row, so it never widens the page', async () => {
    const noted = transaction(1, { note: 'x'.repeat(60) + ' paid in advance' })
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [noted], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    await open()

    const note = w!.findAll('.row-meta span').find((s) => s.text().startsWith('xxxx'))!
    expect(note.classes()).toContain('break')
  })

  const hosting = { id: '0190a4b2-7c00-7000-8000-000000000901', direction: 'INBOUND', invoiceNumber: 'HST-1107', supplierName: 'Example Hosting Kft', issueDate: '2026-11-07', currency: 'HUF', grossAmount: '12700', status: 'CONFIRMED', partnerLink: null }
  const hostingNext = { ...hosting, id: '0190a4b2-7c00-7000-8000-000000000902', invoiceNumber: 'HST-1207', issueDate: '2026-12-07' }

  it('says when the save re-matched another row to another invoice', async () => {
    const december = transaction(3, { counterparty: 'Example Hosting', category: 'BUSINESS_EXPENSE', classificationStatus: 'NEEDS_REVIEW' })
    const november = transaction(1, { counterparty: 'Example Hosting', bookedAt: '2026-11-08', category: 'BUSINESS_EXPENSE', classificationStatus: 'CLASSIFIED', invoiceId: hosting.id })
    let server: unknown[] = [december, november]
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: server, nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    listInvoices.mockImplementation(() => Promise.resolve([hosting, hostingNext]))
    patch.mockImplementation(() => {
      server = [{ ...december, invoiceId: hosting.id, classificationStatus: 'CONFIRMED', version: 2 }, { ...november, invoiceId: hostingNext.id, version: 2 }]
      return Promise.resolve({ data: server[0] })
    })
    toasts.value = []
    await open()

    await w!.find(`#tx-${december.id}-btn`).trigger('click')
    await w!.find(`#tx-${december.id}-editor form`).trigger('submit')
    await flushPromises()

    expect(toasts.value.map((t) => t.message)).toEqual([
      `Example Hosting: linked to invoice HST-1107. The row of ${formatDate('2026-11-08')} now pays invoice HST-1207.`,
    ])
  })

  it('writes the Hungarian note without an “a(z)” placeholder', async () => {
    setLocale('hu', { remember: false })
    const row = transaction(1, { counterparty: 'Example Payer Zrt', category: 'REVENUE', classificationStatus: 'NEEDS_REVIEW', amount: { amount: '127000', currency: 'HUF' } })
    const sale = { ...hosting, id: '0190a4b2-7c00-7000-8000-000000000903', direction: 'OUTBOUND', invoiceNumber: 'EX-2026-031', customerName: 'Example Payer Zrt' }
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [row], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    listInvoices.mockImplementation(() => Promise.resolve([sale]))
    patch.mockImplementation(() => Promise.resolve({ data: { ...row, invoiceId: sale.id, classificationStatus: 'CONFIRMED', version: 2 } }))
    toasts.value = []
    await open()

    await w!.find(`#tx-${row.id}-btn`).trigger('click')
    await w!.find(`#tx-${row.id}-editor form`).trigger('submit')
    await flushPromises()

    expect(toasts.value.map((t) => t.message)).toEqual(['Example Payer Zrt: számlához kapcsolva (EX-2026-031)'])
  })
})

describe('BankView, a credit waiting for the owner’s answer', () => {
  it('opens its editor from the Categorise button', async () => {
    const waiting = transaction(1, { amount: { amount: '50000', currency: 'HUF' }, category: null, classificationStatus: 'NEEDS_REVIEW' })
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [waiting], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    await open()

    const button = w!.find(`#tx-${waiting.id}-btn`)
    expect(button.text()).toBe('Categorise')
    await button.trigger('click')
    await flushPromises()

    expect(w!.find(`#tx-${waiting.id}-editor form`).exists()).toBe(true)
  })
})

describe('BankView, a category remembered for the next time', () => {
  /** The server lists rows newest first; the other tests keep them oldest first. */
  let newestFirst = false
  afterEach(() => {
    setLocale('en')
    newestFirst = false
  })

  /** Invented card payments to one café: the one saved, two open ones the remembered category reaches, and one at another shop. */
  const cafe = (n: number, bookedAt: string, over: Record<string, unknown> = {}) =>
    transaction(n, { counterparty: 'Example Cafe', description: 'To Example Cafe', bookedAt, category: null, classificationStatus: 'NEEDS_REVIEW', ...over })

  async function saveRemembering(language: 'en' | 'hu') {
    setLocale(language, { remember: false })
    // Saved as it was offered; the server answers with the category the owner chose.
    const saved = cafe(1, '2026-11-03T09:00:00', { category: 'BUSINESS_EXPENSE' })
    const second = cafe(2, '2026-11-10T09:00:00')
    const third = cafe(3, '2026-11-17T09:00:00')
    const shop = transaction(4, { counterparty: 'Example Shop', description: 'To Example Shop', bookedAt: '2026-11-20T09:00:00', category: null, classificationStatus: 'NEEDS_REVIEW' })
    let server: unknown[] = [saved, second, third, shop]
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: server, nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    patch.mockImplementation(() => {
      server = [
        { ...saved, category: 'PRIVATE', classificationStatus: 'CONFIRMED', version: 2 },
        { ...second, category: 'PRIVATE', classificationStatus: 'CLASSIFIED', version: 2 },
        { ...third, category: 'PRIVATE', classificationStatus: 'CLASSIFIED', version: 2 },
        shop,
      ]
      const answer = server[0]
      if (newestFirst) server = [...server].reverse()
      return Promise.resolve({ data: answer })
    })
    toasts.value = []
    await open()
    await w!.find(`#tx-${saved.id}-btn`).trigger('click')
    await w!.find(`#tx-${saved.id}-editor form`).trigger('submit')
    await flushPromises()
    return toasts.value.map((t) => t.message)
  }

  it('says which other rows got the same category, how many and which', async () => {
    expect(await saveRemembering('en')).toEqual([
      `Example Cafe: categorised as Private. 2 other rows got the same category: Example Cafe, ${formatDate('2026-11-10')}; Example Cafe, ${formatDate('2026-11-17')}.`,
    ])
  })

  // The Hungarian date ends in its own full stop, so the sentence takes no second one.
  it('names the other rows oldest first, though the list shows the newest first', async () => {
    newestFirst = true
    expect(await saveRemembering('en')).toEqual([
      `Example Cafe: categorised as Private. 2 other rows got the same category: Example Cafe, ${formatDate('2026-11-10')}; Example Cafe, ${formatDate('2026-11-17')}.`,
    ])
  })

  it('says so in Hungarian too', async () => {
    expect(await saveRemembering('hu')).toEqual([
      `Example Cafe: besorolva, Magán. 2 másik tétel is ezt a kategóriát kapta: Example Cafe, ${formatDate('2026-11-10')}; Example Cafe, ${formatDate('2026-11-17')}`,
    ])
  })
})

describe('BankView, opened on one row (the link after "Revenue (I will link it to an invoice)")', () => {
  it('opens that row’s editor, so its invoice can be chosen at once', async () => {
    const credit = transaction(1, { amount: { amount: '127000', currency: 'HUF' }, category: 'REVENUE', classificationStatus: 'CLASSIFIED' })
    const other = transaction(3, { category: 'BUSINESS_EXPENSE', classificationStatus: 'CLASSIFIED' })
    route.query = { tx: credit.id }
    get.mockImplementation((url: string) => {
      if (url === '/api/v1/bank-accounts') return Promise.resolve({ data: [revolut, binx] })
      if (url === '/api/v1/bank-imports') return Promise.resolve({ data: [binxImport] })
      if (url === '/api/v1/bank-transactions') return Promise.resolve({ data: { items: [other, credit], nextCursor: null } })
      return Promise.resolve({ data: undefined })
    })
    await open()

    expect(w!.find(`#tx-${credit.id}-editor form`).exists()).toBe(true)
    expect(w!.find(`#tx-${other.id}-editor form`).exists()).toBe(false)
  })
})
