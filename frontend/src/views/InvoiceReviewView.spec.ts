import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { AssetView, InvoiceDetail, ReferenceLists } from '@/api/types'
import { assetFixture } from '@/test/assets'
import { invoiceDetailFixture, lineFixture } from '@/test/invoice'
import { setLocale } from '@/i18n'
import { formatMoney } from '@/lib/format'

const get = vi.fn()
const patch = vi.fn()
const put = vi.fn()
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn(), useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/lib/inbox', () => ({ refreshInbox: vi.fn() }))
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
    api: { GET: (...args: unknown[]) => get(...args), PATCH: (...args: unknown[]) => patch(...args), PUT: (...args: unknown[]) => put(...args), POST: vi.fn() },
    unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string; code?: string } }>) => {
      const r = await p
      if (r.error) throw new ApiError(r.error.detail ?? 'The server returned an error.', r.error.code ?? null)
      return r.data
    },
    errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
  }
})

const { default: InvoiceReviewView } = await import('./InvoiceReviewView.vue')

/** Lists unlike the app's own, so the page visibly shows what the server sends. */
const reference = {
  currencies: [
    { code: 'HUF', decimals: 0, mnbQuoted: true, group: 'COMMON' },
    { code: 'EUR', decimals: 2, mnbQuoted: true, group: 'COMMON' },
    { code: 'GBP', decimals: 2, mnbQuoted: true, group: 'MNB' },
    { code: 'BRL', decimals: 2, mnbQuoted: false, group: 'OTHER' },
  ],
  countries: [
    { code: 'HU', eu: true, group: 'HOME' },
    { code: 'DE', eu: true, group: 'EU' },
    { code: 'CH', eu: false, group: 'OTHER' },
  ],
  vatRates: { options: [{ kind: 'RATE', value: '0.27' }, { kind: 'RATE', value: '0.18' }, { kind: 'RATE', value: '0.05' }, { kind: 'NO_RATE' }, { kind: 'OTHER' }], source: 'Áfa tv. 82. §', certainty: 'CONFIRMED' },
  costRatios: [],
  vatTreatments: { INBOUND: ['DOMESTIC_PURCHASE', 'NO_VAT_PURCHASE', 'UNSUPPORTED'], OUTBOUND: ['DOMESTIC_SALE', 'UNSUPPORTED'] },
  fxRateSources: ['MNB', 'INVOICE'],
  activityCodes: { url: '/api/v1/reference/activity-codes', edition: "TEÁOR'25", asOf: '2025-01-01', source: 'KSH' },
  settlements: { url: '/api/v1/reference/settlements', edition: 'KSH Helységnévtár', asOf: '2026-01-01', source: 'KSH' },
} as unknown as ReferenceLists

/** The asset library the page reads for its line chips and pickers; empty unless a test fills it. */
let assets: AssetView[] = []

function serve(invoice: InvoiceDetail) {
  get.mockImplementation((url: string) => {
    if (url === '/api/v1/assets') return Promise.resolve({ data: assets })
    if (url === '/api/v1/invoices/{id}') return Promise.resolve({ data: invoice })
    if (url === '/api/v1/reference') return Promise.resolve({ data: reference })
    if (url === '/api/v1/partners') return Promise.resolve({ data: { items: partners, nextCursor: null } })
    if (url === '/api/v1/partners/{id}') return Promise.resolve({ data: { id: invoice.partner?.id, version: 7, displayName: invoice.partner?.displayName, decisions: [] } })
    return Promise.resolve({ data: { items: [], nextCursor: null } })
  })
  patch.mockResolvedValue({ data: invoice })
  put.mockResolvedValue({ data: {} })
}

/** Partners the pick finds; invented names and numbers. */
const partners = [
  { id: '0190a4b2-7c00-7000-8000-000000000101', displayName: 'Felhő Kft', kind: 'BUSINESS', country: 'HU', taxNumber: '11111111', roles: ['PURCHASE'], invoiceCount: 3, yearToDate: {}, provisional: false, mergeSuggestions: 0 },
  { id: '0190a4b2-7c00-7000-8000-000000000102', displayName: 'Nyomda Kft', kind: 'BUSINESS', country: 'HU', taxNumber: '33333333', roles: ['PURCHASE'], invoiceCount: 1, yearToDate: {}, provisional: false, mergeSuggestions: 0 },
]

// jsdom lays nothing out, so it has no scrolling.
Element.prototype.scrollIntoView = () => {}

let w: VueWrapper | undefined

async function open(invoice: InvoiceDetail) {
  serve(invoice)
  w = mount(InvoiceReviewView, {
    props: { id: invoice.id },
    attachTo: document.body,
    global: { stubs: { RouterLink: RouterLinkStub, DocumentPreview: true, InvoiceHistory: true, ReExtractPanel: true } },
  })
  await flushPromises()
  return w
}

async function choose(id: string, typed: string) {
  const input = w!.find(`#${id}`)
  await input.setValue(typed)
  await input.trigger('keydown', { key: 'Enter' })
}

async function save() {
  const button = w!.findAll('button').find((b) => b.text() === 'Save')!
  await button.trigger('click')
  await flushPromises()
  return patch.mock.calls.at(-1)?.[1]?.body
}

const options = (listboxOf: string) => w!.findAll(`#${w!.find(`#${listboxOf}`).attributes('aria-controls')} [role="option"]`).map((o) => o.find('.opt-label').text())

beforeEach(() => {
  get.mockReset()
  patch.mockReset()
  put.mockReset()
  vi.stubGlobal('matchMedia', (query: string) => ({ matches: query.includes('64rem') === false, media: query, addEventListener: vi.fn(), removeEventListener: vi.fn() }))
})
afterEach(() => {
  w?.unmount()
  w = undefined
  vi.unstubAllGlobals()
})

describe('InvoiceReviewView choice lists', () => {
  it('chooses the supplier country from the list, found by its name without accents', async () => {
    await open(invoiceDetailFixture({ supplierCountry: 'HU' }))
    const country = w!.find('#f-supplierCountry')
    expect(country.attributes('role')).toBe('combobox')
    expect((country.element as HTMLInputElement).value).toBe('Hungary (HU)')

    await choose('f-supplierCountry', 'switzer')
    expect(await save()).toEqual({ supplierCountry: 'CH' })
  })

  it('chooses the currency from the server’s list, and says when MNB has no rate for it', async () => {
    await open(invoiceDetailFixture())
    const currency = w!.find('#f-currency')
    expect((currency.element as HTMLInputElement).value).toBe('HUF — Hungarian Forint')
    await currency.setValue('brl')
    expect(w!.text()).toContain('MNB publishes no rate: you will enter the rate')
    await currency.trigger('keydown', { key: 'Enter' })
    expect((await save()).currency).toBe('BRL')
  })

  // "HUF — Hungarian Forint" is cut off in half or a third of a row, on a phone and next to the document alike.
  it('gives the currency a whole row of the form, so its name shows in full at any width', async () => {
    await open(invoiceDetailFixture())

    expect(w!.find('#f-currency').element.closest('.ffield')!.classList.contains('f-full')).toBe(true)
  })

  it('offers MNB or the invoice’s own rate as the exchange-rate source', async () => {
    await open(invoiceDetailFixture({ currency: 'EUR', fxRate: 400, fxRateSource: 'MNB' }))
    const source = w!.find('#f-fxRateSource')
    expect(source.element.tagName).toBe('BUTTON')
    expect(source.text()).toBe('MNB rate')
    await source.trigger('click')
    const items = w!.findAll(`#${source.attributes('aria-controls')} [role="option"]`)
    expect(items.map((o) => o.text())).toEqual(['MNB rate', 'Rate printed on the invoice'])
    await items[1]!.trigger('click')
    expect(await save()).toEqual({ fxRateSource: 'INVOICE' })
  })

  it('offers the Hungarian VAT rates and "no rate" for a line, and accepts a typed foreign rate', async () => {
    await open(invoiceDetailFixture())
    const rateId = w!.find('[id$="-vatRate"]').attributes('id')!
    expect((w!.find(`#${rateId}`).element as HTMLInputElement).value).toBe('27 %')
    await w!.find(`#${rateId}`).trigger('keydown', { key: 'ArrowDown' })
    expect(options(rateId)).toEqual(['27 %', '18 %', '5 %', 'No rate on the line'])

    await choose(rateId, '18')
    expect((await save()).lines[0]).toMatchObject({ vatRate: 0.18 })

    await choose(rateId, '23')
    expect((await save()).lines[0]).toMatchObject({ vatRate: 0.23 })

    await choose(rateId, 'no rate')
    expect((await save()).lines[0]).toMatchObject({ vatRate: null })
  })

  it('offers the VAT treatments the server lists for the invoice’s direction', async () => {
    await open(invoiceDetailFixture({ lines: [lineFixture({ vatTreatment: 'DOMESTIC_PURCHASE' })] }))
    const treatment = w!.find('[id$="-vatTreatment"]')
    await treatment.trigger('click')
    const items = w!.findAll(`#${treatment.attributes('aria-controls')} [role="option"]`).map((o) => o.find('span > span').text())
    expect(items).toEqual(['Domestic purchase', 'Purchase without VAT effect', 'Unsupported case'])
  })
})

describe('InvoiceReviewView supply date', () => {
  /** An invented Irish supplier's invoice whose billing kind nobody has set, so its supply date is not known. */
  const blocked = () =>
    invoiceDetailFixture({
      supplierCountry: 'IE',
      currency: 'EUR',
      supplyDate: {
        date: null,
        rule: null,
        blocking: true,
        dueOnIssue: false,
        message: 'Invoice INV-0042: it is not known whether it bills a one-off supply, a period or a prepayment, which decides its supply date (Áfa tv. 55–59. §); set what it bills',
      },
    })

  async function setDate(id: string, typed: string) {
    const input = w!.find(`#${id}`)
    await input.setValue(typed)
    await input.trigger('blur')
  }

  it('says why the supply date is unknown and saves what the invoice bills with "Save"', async () => {
    await open(blocked())
    expect(w!.text()).toContain('Supply date for VAT: Not known yet')
    expect(w!.text()).toContain('set what it bills')

    const kind = w!.find('#f-billingKind')
    await kind.trigger('click')
    const items = w!.findAll(`#${kind.attributes('aria-controls')} [role="option"]`)
    expect(items.map((o) => o.find('span > span').text())).toEqual(['Not set', 'One supply', 'A period', 'A prepayment'])
    expect(items[2]!.text()).toContain('A subscription, rental or usage for a stated period')
    await items[2]!.trigger('click')
    await setDate('f-billingPeriodStart', '2026-10-01')
    await setDate('f-billingPeriodEnd', '2026-10-31')

    expect(await save()).toEqual({ billingKind: 'PERIODIC', billingPeriodStart: '2026-10-01', billingPeriodEnd: '2026-10-31' })
  })

  it('says the supply date is worked out again on save once what decides it changes, instead of the old reason', async () => {
    await open(blocked())
    const kind = w!.find('#f-billingKind')
    await kind.trigger('click')
    await w!.findAll(`#${kind.attributes('aria-controls')} [role="option"]`)[1]!.trigger('click')

    expect(w!.text()).not.toContain('set what it bills')
    expect(w!.text()).toContain('The supply date is worked out again when you save.')
  })

  it('hides the period once the invoice is switched to "One supply", and does not save it', async () => {
    await open(blocked())
    const kind = w!.find('#f-billingKind')
    await kind.trigger('click')
    await w!.findAll(`#${kind.attributes('aria-controls')} [role="option"]`)[2]!.trigger('click')
    await setDate('f-billingPeriodStart', '2026-10-31')
    await setDate('f-billingPeriodEnd', '2026-10-01')

    await kind.trigger('click')
    await w!.findAll(`#${kind.attributes('aria-controls')} [role="option"]`)[1]!.trigger('click')

    expect(w!.find('#f-billingPeriodStart').exists()).toBe(false)
    expect(w!.find('#f-billingPeriodEnd').exists()).toBe(false)
    expect(await save()).toEqual({ billingKind: 'ONE_OFF' })
  })

  it('refuses a period that ends before it starts, on the "Period to" field', async () => {
    await open(blocked())
    const kind = w!.find('#f-billingKind')
    await kind.trigger('click')
    await w!.findAll(`#${kind.attributes('aria-controls')} [role="option"]`)[2]!.trigger('click')
    await setDate('f-billingPeriodStart', '2026-10-31')
    await setDate('f-billingPeriodEnd', '2026-10-01')

    await save()
    expect(patch).not.toHaveBeenCalled()
    expect(w!.text()).toContain('The period cannot end before it starts: check both days.')
  })

  it('says when the VAT of goods from another EU country is due, apart from their supply date', async () => {
    await open({
      ...blocked(),
      supplierCountry: 'DE',
      supplyDate: { date: '2026-10-20', rule: 'ONE_OFF_PRINTED', blocking: false, dueOnIssue: false, message: '2026-10-20: a one-off supply', acquisitionTaxPoint: '2026-11-15' },
    })

    const panel = w!.find('section[aria-labelledby="supply-title"]')
    expect(panel.text()).toContain('The VAT on goods from another EU country is due on 15 November 2026')
    expect(panel.text()).not.toContain('the month its supply date falls in')
  })

  it('gives a customs decision no word about foreign suppliers and what an invoice bills', async () => {
    await open({ ...blocked(), supplyDate: { date: '2026-11-12', rule: 'CUSTOMS_DECISION', blocking: false, dueOnIssue: false, message: '2026-11-12: import VAT set by a customs decision' } })

    const panel = w!.find('section[aria-labelledby="supply-title"]')
    expect(panel.text()).not.toContain('what the invoice bills')
  })

  it('asks a customs decision for the day its import VAT was paid, not what it bills', async () => {
    await open({ ...blocked(), supplyDate: { ...blocked().supplyDate!, missing: 'IMPORT_VAT_PAID' } })

    const panel = w!.find('[aria-labelledby="supply-title"]')
    expect(panel.find('#supply-question').text()).toBe('On which day did you pay the import VAT?')
    expect(panel.find('#f-paidDate').exists()).toBe(true)
    expect(panel.find('#f-billingKind').exists()).toBe(false)
  })

  it('asks the one question the supply date waits for, beside its field', async () => {
    await open({ ...blocked(), supplyDate: { ...blocked().supplyDate!, missing: 'KIND' } })

    const panel = w!.find('section[aria-labelledby="supply-title"]')
    expect(panel.find('#supply-question').text()).toBe('What does this invoice bill?')
    expect(panel.find('#f-billingKind').exists()).toBe(true)
  })

  it('asks for a period’s missing due date in the supply panel, says the payment day does not count, and saves it', async () => {
    await open(
      invoiceDetailFixture({
        supplierCountry: 'IE',
        currency: 'EUR',
        billingKind: 'PERIODIC',
        billingPeriodStart: '2026-11-01',
        billingPeriodEnd: '2026-11-30',
        paymentDueDate: null,
        supplyDate: {
          date: null,
          rule: null,
          blocking: true,
          dueOnIssue: false,
          missing: 'DUE_DATE',
          message: 'Invoice INV-0042 bills the period 2026-11-01 – 2026-11-30 without a payment due date.',
        },
      }),
    )

    const panel = w!.find('section[aria-labelledby="supply-title"]')
    expect(panel.find('#supply-question').text()).toBe('When did payment fall due under the supplier’s terms?')
    expect(panel.text()).toContain('The day you paid does not count')
    expect(w!.findAll('#f-paymentDueDate')).toHaveLength(1)
    expect(panel.find('#f-paymentDueDate').exists()).toBe(true)

    await setDate('f-paymentDueDate', '2026-12-15')
    expect(await save()).toEqual({ paymentDueDate: '2026-12-15' })
  })

  describe('a period’s missing due date, when the supplier’s invoices are always due on issue', () => {
    const hosting = { id: '0190a4b2-7c00-7000-8000-000000000601', displayName: 'Example Hosting GmbH', link: 'IDENTIFIER' as const, linkedBy: null, linkedAt: null }
    const waitingForDueDate = (partner: typeof hosting | null) =>
      invoiceDetailFixture({
        supplierCountry: 'DE',
        currency: 'EUR',
        billingKind: 'PERIODIC',
        billingPeriodStart: '2026-11-01',
        billingPeriodEnd: '2026-11-30',
        paymentDueDate: null,
        partner,
        supplyDate: {
          date: null,
          rule: null,
          blocking: true,
          dueOnIssue: false,
          missing: 'DUE_DATE',
          message: 'Invoice EH-2026-0401 bills the period 2026-11-01 – 2026-11-30 without a payment due date.',
        },
      })
    const oneClick = () => w!.findAll('section[aria-labelledby="supply-title"] button').find((b) => b.text() === 'This supplier’s invoices are always due on their issue date')
    const invoiceLoads = () => get.mock.calls.filter(([url]) => url === '/api/v1/invoices/{id}').length

    it('asks first, saying it is for every invoice from the supplier, and records it for the supplier once confirmed', async () => {
      await open(waitingForDueDate(hosting))

      await oneClick()!.trigger('click')
      const confirmation = w!.find('[data-due-on-issue-confirm]')
      expect(confirmation.text()).toContain(
        'This applies to every invoice from Example Hosting GmbH: any that prints no due date takes its issue date as its due date, ' +
          'which decides its supply date for VAT. A due date printed on an invoice still wins. You can undo it on the supplier’s page.',
      )
      expect(put).not.toHaveBeenCalled()

      await confirmation.findAll('button').find((b) => b.text() === 'Yes, for every invoice from this supplier')!.trigger('click')
      await flushPromises()

      expect(put).toHaveBeenCalledTimes(1)
      expect(put.mock.calls[0]![0]).toBe('/api/v1/partners/{id}/decisions')
      expect(put.mock.calls[0]![1]).toEqual({ params: { path: { id: hosting.id }, header: { 'If-Match': '"7"' } }, body: { decisions: { DUE_ON_ISSUE: 'true' } } })
      // The page shows the supply date worked out again.
      expect(invoiceLoads()).toBe(2)
      expect(w!.find('[data-due-on-issue-confirm]').exists()).toBe(false)
    })

    it('records nothing when the owner cancels', async () => {
      await open(waitingForDueDate(hosting))

      await oneClick()!.trigger('click')
      await w!.find('[data-due-on-issue-confirm]').findAll('button').find((b) => b.text() === 'Cancel')!.trigger('click')

      expect(w!.find('[data-due-on-issue-confirm]').exists()).toBe(false)
      expect(put).not.toHaveBeenCalled()
    })

    it('is not offered for an invoice without a partner', async () => {
      await open(waitingForDueDate(null))

      expect(w!.find('#supply-question').exists()).toBe(true)
      expect(oneClick()).toBeUndefined()
    })
  })

  it('asks nothing once the supply date is known', async () => {
    await open(invoiceDetailFixture({ supplierCountry: 'IE', supplyDate: { date: '2026-11-30', rule: 'PERIOD_END', blocking: false, dueOnIssue: false, message: '2026-11-30' } }))

    expect(w!.find('#supply-question').exists()).toBe(false)
  })

  it('says when the due date that decided is the issue date by the owner’s setting for the supplier, with a link to change it', async () => {
    const hosting = { id: '0190a4b2-7c00-7000-8000-000000000601', displayName: 'Example Hosting GmbH', link: 'IDENTIFIER' as const, linkedBy: null, linkedAt: null }
    await open(
      invoiceDetailFixture({
        supplierCountry: 'DE',
        billingKind: 'PERIODIC',
        billingPeriodStart: '2026-11-01',
        billingPeriodEnd: '2026-11-30',
        paymentDueDate: null,
        partner: hosting,
        supplyDate: {
          date: '2026-11-01',
          rule: 'PERIOD_ISSUE_DATE',
          blocking: false,
          dueOnIssue: true,
          message: '2026-11-01: the issue date, as payment falls due by the end of the period billed (Áfa tv. 58. § (1a) a))',
        },
      }),
    )

    const line = w!.find('section[aria-labelledby="supply-title"] [data-due-on-issue]')
    expect(line.text()).toContain('Due on its issue date: your setting for this supplier.')
    const link = line.findComponent(RouterLinkStub)
    expect(link.props('to')).toBe(`/partners/${hosting.id}`)
    expect(link.text()).toBe('Change it on Example Hosting GmbH’s page')
  })

  it('says nothing of the supplier setting when the invoice’s own due date decided', async () => {
    await open(invoiceDetailFixture({ supplierCountry: 'IE', supplyDate: { date: '2026-11-30', rule: 'PERIOD_END', blocking: false, dueOnIssue: false, message: '2026-11-30' } }))

    expect(w!.find('[data-due-on-issue]').exists()).toBe(false)
  })

  it('writes the dates of the rule that decided the way the language writes a day', async () => {
    await open(
      invoiceDetailFixture({
        supplierCountry: 'IE',
        billingKind: 'PERIODIC',
        billingPeriodStart: '2026-10-01',
        billingPeriodEnd: '2026-10-31',
        supplyDate: {
          date: '2026-12-05',
          rule: 'PERIOD_DUE_DATE',
          blocking: false,
          dueOnIssue: false,
          message: '2026-12-05: the due date, as payment falls due after the period billed (2026-10-01 – 2026-10-31) (Áfa tv. 58. § (1a) b))',
        },
      }),
    )
    // Each date is held together with no-break spaces; compare with plain ones.
    expect(w!.text().replace(/\u00A0/g, ' ')).toContain(
      '5 December 2026: the due date, as payment falls due after the period billed (1 October 2026 – 31 October 2026) (Áfa tv. 58. § (1a) b))',
    )
  })

  /** An invented plan upgrade whose two lines bill different periods, so the whole invoice takes its issue date (the owner's decision). */
  const upgrade = {
    documentId: testId(70),
    supplierCountry: 'IE',
    currency: 'EUR',
    billingKind: 'PERIODIC' as const,
    billingPeriodStart: null,
    billingPeriodEnd: null,
    paidDate: null,
    linePeriods: [
      { description: 'Example Pro plan', amount: '30.00', periodStart: '2026-11-20', periodEnd: '2026-12-20' },
      { description: 'Setup fee', amount: '5.00', periodStart: null, periodEnd: null },
    ],
    supplyDate: {
      date: '2026-11-20',
      rule: 'LINE_PERIODS_ISSUE_DATE' as const,
      blocking: false,
      dueOnIssue: false,
      message: "2026-11-20: its lines bill different periods, so the whole invoice takes its issue date (owner's decision)",
    },
  }

  it('lists the lines as the invoice prints them, each with its description, amount and the period it bills', async () => {
    await open(invoiceDetailFixture(upgrade))

    const printed = w!.find('[data-printed-lines]')
    const rows = printed.findAll('li').map((li) => li.text().replace(/\u00A0/g, ' '))
    expect(rows).toHaveLength(2)
    expect(rows[0]).toContain('Example Pro plan')
    expect(rows[0]).toContain('EUR 30.00')
    expect(rows[0]).toContain('20 November 2026 – 20 December 2026')
    expect(rows[1]).toContain('Setup fee')
    expect(rows[1]).toContain('No period on this line')
    expect(printed.text()).not.toContain('Line 1')
  })

  it('shows no printed lines for an invoice whose lines were not read one by one', async () => {
    await open(invoiceDetailFixture({ ...upgrade, linePeriods: [] }))

    expect(w!.find('[data-printed-lines]').exists()).toBe(false)
  })

  it('says a period or payment day the invoice does not print is not on it, rather than leaving the field looking unfinished', async () => {
    await open(invoiceDetailFixture(upgrade))

    for (const field of ['billingPeriodStart', 'billingPeriodEnd', 'paidDate']) {
      expect(w!.find(`[data-field="f-${field}"]`).text()).toContain('Not on the invoice')
    }
  })

  it('says, beside "I checked it, it is correct", that confirming leaves the supply date open while it is unknown', async () => {
    await open(
      invoiceDetailFixture({
        ...upgrade,
        supplyDate: { date: null, rule: null, blocking: true, missing: 'PERIOD', dueOnIssue: false, message: 'Invoice EP-1120 bills a period, but not which one' },
      }),
    )

    const note = w!.find('#confirm-supply-open')
    expect(note.text()).toBe(
      'Confirming does not settle the supply date: the invoice’s VAT return waits until you answer the question under “Supply date”.',
    )
    expect(w!.find('[aria-describedby~="confirm-supply-open"]').exists()).toBe(true)
  })

  it('says nothing of the supply date beside confirming once it is known', async () => {
    await open(invoiceDetailFixture(upgrade))

    expect(w!.find('#confirm-supply-open').exists()).toBe(false)
  })

  // The owner's request (2026-12-30): the supply-date question shown once per invoice, not three times.
  it('lists the supply date’s question once among the problems, as a pointer to the full text under “Supply date”, and nowhere else', async () => {
    const question = 'Invoice EP-1120 bills a period, but not which one, and its supply date depends on it (Áfa tv. 58. §); set the period’s first and last day'
    await open(
      invoiceDetailFixture({
        ...upgrade,
        supplyDate: { date: null, rule: null, blocking: true, missing: 'PERIOD', dueOnIssue: false, message: question },
        // As the server sends it: the same supply-date issue is also why the invoice awaits classification.
        classificationStatus: 'NEEDS_REVIEW',
        classificationReasons: [{ key: 'issue.SUPPLY_DATE_UNKNOWN.period', params: { number: 'EP-1120' }, message: question }],
        checks: ['billingPeriodStart', 'billingPeriodEnd'].map((field) => ({
          field,
          code: 'SUPPLY_DATE_UNKNOWN',
          level: 'WARNING' as const,
          blocking: false,
          key: 'k',
          params: {},
          message: question,
        })),
      }),
    )
    const pointer = 'The supply date waits for this: what is missing and why is explained at the top of “Supply date”.'

    const problems = w!.findAll('section[aria-labelledby="checks-title"] li')
    expect(problems).toHaveLength(1)
    expect(problems[0]!.text()).toContain(pointer)
    expect(w!.text().split(pointer)).toHaveLength(2)
    expect(w!.text().split('its supply date depends on it')).toHaveLength(2)
  })

  it('writes the date of the supply date’s explanation the way the language writes a day, and no ISO date shows on the page', async () => {
    await open(invoiceDetailFixture({ ...upgrade, supplyDate: { ...upgrade.supplyDate, date: '2026-11-22', message: upgrade.supplyDate.message.replace('2026-11-20', '2026-11-22') } }))

    const panel = w!.find('section[aria-labelledby="supply-title"]').text().replace(/\u00A0/g, ' ')
    expect(panel).toContain("22 November 2026: its lines bill different periods, so the whole invoice takes its issue date (owner's decision)")
    expect(w!.text().replace(/\u00A0/g, ' ')).not.toMatch(/\d{4}-\d{2}-\d{2}/)
  })
})

describe('InvoiceReviewView partner', () => {
  const linked = () =>
    invoiceDetailFixture({
      partner: { id: partners[0]!.id, displayName: 'Felhő Kft', link: 'IDENTIFIER', linkedBy: null, linkedAt: null },
    })

  async function pickPartner(typed: string, name: string) {
    const input = w!.find('#invoice-partner')
    await input.setValue(typed)
    // The pick searches on the server 200 ms after the last keystroke.
    await new Promise((resolve) => setTimeout(resolve, 250))
    await flushPromises()
    const listbox = `#${input.attributes('aria-controls')}`
    await w!.findAll(`${listbox} [role="option"]`).find((o) => o.find('.opt-label').text() === name)!.trigger('click')
  }

  it('shows the linked partner and how it was matched, with a link to its page', async () => {
    await open(linked())
    expect((w!.find('#invoice-partner').element as HTMLInputElement).value).toBe('Felhő Kft')
    expect(w!.text()).toContain('Matched by tax number')
    expect(w!.text()).toContain('As printed on the invoice')
    expect(w!.findAllComponents(RouterLinkStub).some((l) => l.props('to') === `/partners/${partners[0]!.id}`)).toBe(true)
  })

  it('saves the partner chosen in the Partner field with "Save"', async () => {
    await open(linked())
    await pickPartner('nyomda', 'Nyomda Kft')
    expect(w!.text()).toContain('Unsaved changes')

    expect(await save()).toEqual({ partner: { partnerId: partners[1]!.id, reason: null } })
  })

  it('warns as soon as the chosen partner is not the one holding the printed tax number, before any save', async () => {
    await open({ ...linked(), supplierTaxNumber: '11111111-2-42' })
    await pickPartner('nyomda', 'Nyomda Kft')
    await new Promise((resolve) => setTimeout(resolve, 0))
    await flushPromises()

    expect(patch).not.toHaveBeenCalled()
    expect(w!.find('#partner-reason').exists()).toBe(true)
    expect(w!.text()).toContain('The tax number printed on the invoice (11111111-2-42) is Felhő Kft’s.')
  })

  it('asks why when the tax number on the invoice is another partner’s, and saves the reason given', async () => {
    await open(linked())
    await pickPartner('nyomda', 'Nyomda Kft')
    patch.mockResolvedValueOnce({ error: { detail: 'Give a reason.', code: 'error.invoice.partnerNeedsReason' } })
    await save()

    const reason = w!.find('#partner-reason')
    expect(reason.exists()).toBe(true)
    expect(w!.text()).toContain('Say why this invoice belongs to the partner you chose.')
    await reason.setValue('Billed on behalf of the print shop')

    expect(await save()).toEqual({ partner: { partnerId: partners[1]!.id, reason: 'Billed on behalf of the print shop' } })
  })
})


describe('InvoiceReviewView payment', () => {
  afterEach(() => setLocale('en'))

  const huf = (amount: string) => ({ amount, currency: 'HUF' })

  it('says at the top whether the invoice is paid, and what is left when part paid', async () => {
    await open(invoiceDetailFixture({ status: 'CONFIRMED', payment: { status: 'PART_PAID', unpaid: huf('2700'), byBank: huf('10000'), inCash: huf('0') } }))

    expect(w!.find('.payment-state').text()).toBe(`Part paid, ${formatMoney('2700', 'HUF')} unpaid`)
  })

  it('says a paid invoice is paid, in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    await open(invoiceDetailFixture({ status: 'CONFIRMED', payment: { status: 'PAID', unpaid: huf('0'), byBank: huf('12700'), inCash: huf('0') } }))

    expect(w!.find('.payment-state').text()).toBe('Kifizetve')
  })

  // The owner (2026-12-31): “Yes, show "Paid, not matched yet" on invoices with a Paid on date and no match.”
  it('says an invoice with a paid date but no matched payment is paid, not matched yet', async () => {
    await open(invoiceDetailFixture({ status: 'CONFIRMED', paidDate: '2026-11-20', payment: { status: 'UNPAID', unpaid: huf('12700'), byBank: huf('0'), inCash: huf('0') } }))

    expect(w!.find('.payment-state').text()).toBe('Paid, not matched yet')
  })

  it('keeps an invoice with no paid date and no matched payment unpaid', async () => {
    await open(invoiceDetailFixture({ status: 'CONFIRMED', paidDate: null, payment: { status: 'UNPAID', unpaid: huf('12700'), byBank: huf('0'), inCash: huf('0') } }))

    expect(w!.find('.payment-state').text()).toBe('Unpaid')
  })

  // "Kifizetve" ("paid") read as a state next to a payment figure; the field is the day it was paid.
  it('names the paid date field as the day of payment in Hungarian, not as a state', async () => {
    setLocale('hu', { remember: false })
    // An invented prepayment, whose supply date is the day it was paid, so the billing fields show.
    await open(
      invoiceDetailFixture({
        status: 'CONFIRMED',
        paidDate: '2031-03-14',
        supplyDate: { date: '2031-03-14', rule: 'PREPAYMENT', blocking: false, dueOnIssue: false, message: '' },
      }),
    )

    expect(w!.find(`label[for="f-paidDate"]`).text()).toBe('Kifizetés napja')
  })
})

describe('InvoiceReviewView correcting what NAV holds', () => {
  it('asks why when a change touches values NAV holds, says what the server said, and saves the reason given', async () => {
    await open(invoiceDetailFixture())
    await w!.find('#f-invoiceNumber').setValue('ES-2026/416')
    patch.mockResolvedValueOnce({
      error: {
        detail: 'These fields come from NAV: invoice number. To change them anyway, write the reason in the Reason field and save again.',
        code: 'error.invoice.navCorrectionNeedsReason',
      },
    })
    await save()

    const reason = w!.find('#nav-reason')
    expect(reason.exists()).toBe(true)
    expect(w!.text()).toContain('These fields come from NAV: invoice number.')
    expect(w!.find('label[for="nav-reason"]').text()).toBe('Reason')
    await reason.setValue('The issuer sent a corrected copy')

    expect(await save()).toEqual({ invoiceNumber: 'ES-2026/416', reason: 'The issuer sent a corrected copy' })
  })
})

describe('InvoiceReviewView classification', () => {
  it('says plainly that the owner classified the invoice and when, not as a question waiting for them', async () => {
    await open(
      invoiceDetailFixture({
        status: 'CONFIRMED',
        classificationStatus: 'CONFIRMED',
        verification: 'OWNER_VERIFIED',
        classificationReasons: [{ key: 'classification.manualOn', params: { date: '2026-12-27' }, message: 'You classified it by hand on 2026-12-27.' }],
      }),
    )

    const text = w!.text().replace(/\u00A0/g, ' ')
    expect(text).toContain('You classified it by hand on 27 December 2026.')
    expect(text).not.toContain('Needs your decision')
  })

  it('still lists why an invoice waits for the owner under "Needs your decision"', async () => {
    await open(
      invoiceDetailFixture({
        classificationReasons: [{ key: 'classify.unknownSupplier', params: {}, message: 'The supplier is new: is it a business expense?' }],
      }),
    )

    const box = w!.findAll('.notice').find((n) => n.text().includes('Needs your decision'))
    expect(box?.text()).toContain('The supplier is new: is it a business expense?')
  })
})

// The owner's words: an empty draft "says 'All checks passed'. That is misleading: say plainly that there is nothing in it yet."
describe('InvoiceReviewView an empty draft', () => {
  afterEach(() => setLocale('en'))

  const empty = () =>
    invoiceDetailFixture({
      verification: 'MANUAL',
      invoiceNumber: null,
      supplierName: null,
      supplierTaxNumber: null,
      currency: null,
      issueDate: null,
      netAmount: null,
      vatAmount: null,
      grossAmount: null,
      lines: [],
      checks: [],
    })

  it('says there is nothing in it yet, not that every check passed', async () => {
    await open(empty())
    expect(w!.text()).not.toContain('All checks passed.')
    expect(w!.text()).toContain('Nothing is filled in yet, so there is nothing to check. Enter the invoice’s details from the document, then save.')
  })

  it('says the same in Hungarian', async () => {
    setLocale('hu')
    await open(empty())
    expect(w!.text()).not.toContain('Minden ellenőrzés rendben.')
    expect(w!.text()).toContain('Még semmi nincs kitöltve, így nincs mit ellenőrizni. Írd be a számla adatait a bizonylatról, majd mentsd.')
  })

  // Found in the browser review: the same empty draft's action bar said "Ready to confirm"; and later,
  // with the reason the confirm button is disabled, it said that nothing is filled in twice.
  it('does not call the empty draft ready to confirm, and its action bar says why once', async () => {
    await open(empty())
    const bar = () => w!.find('[data-bottom-bar]').text()
    expect(bar()).not.toContain('Ready to confirm')
    expect(bar()).not.toContain('Nothing filled in yet')
    expect(bar()).toContain('Fill in the invoice’s details first: there is nothing to confirm yet.')
    setLocale('hu')
    await flushPromises()
    expect(bar()).not.toContain('Még semmi nincs kitöltve')
    expect(bar()).toContain('Előbb töltsd ki a számla adatait: még nincs mit jóváhagyni.')
  })

  // The owner's decision (2026-12-30): "disable the 'Correct, confirm' button until something is filled in, and say why it is disabled".
  it('disables "Correct, confirm" on the empty draft and says why, in both languages', async () => {
    await open(empty())
    const confirmButton = () => w!.findAll('button').find((b) => b.text() === 'Correct, confirm' || b.text() === 'Helyes, jóváhagyom')!
    expect(confirmButton().attributes('disabled')).toBeDefined()
    const reason = () => w!.find(`#${confirmButton().attributes('aria-describedby')}`)
    expect(reason().text()).toBe('Fill in the invoice’s details first: there is nothing to confirm yet.')
    expect(reason().isVisible()).toBe(true)
    setLocale('hu')
    await flushPromises()
    expect(confirmButton().attributes('disabled')).toBeDefined()
    expect(reason().text()).toBe('Előbb töltsd ki a számla adatait: még nincs mit jóváhagyni.')
  })

  it('lets the owner confirm once a detail is filled in', async () => {
    await open(empty())
    await w!.find('#f-invoiceNumber').setValue('EX-2027-001')
    const confirmButton = w!.findAll('button').find((b) => b.text() === 'Correct, confirm')!
    expect(confirmButton.attributes('disabled')).toBeUndefined()
    expect(w!.text()).not.toContain('there is nothing to confirm yet')
  })

  it('still says every check passed once the invoice has details and nothing failed', async () => {
    await open(invoiceDetailFixture({ checks: [] }))
    expect(w!.text()).toContain('All checks passed.')
  })
})

// The owner's words: the "Manual" tag "shows where it shouldn't".
describe('InvoiceReviewView source tags on an invoice entered by hand', () => {
  const typed = (value: string) => ({ value, source: 'OWNER', confidence: null, originalValue: null, navValue: null })

  it('tags no field "Manual" when the owner typed the whole invoice', async () => {
    await open(
      invoiceDetailFixture({
        source: 'UPLOAD',
        verification: 'MANUAL',
        provenance: { invoiceNumber: typed('A-1'), supplierName: typed('Supplier Kft.'), grossAmount: typed('12700') },
      } as Partial<InvoiceDetail>),
    )
    expect(w!.findAll('.src [aria-hidden="true"]').map((s) => s.text())).toEqual([])
  })

  it('still tags a field the owner corrected on an invoice read by AI', async () => {
    await open(invoiceDetailFixture({ provenance: { invoiceNumber: typed('A-1') } } as Partial<InvoiceDetail>))
    expect(w!.findAll('.src [aria-hidden="true"]').map((s) => s.text())).toEqual(['Manual'])
  })
})

// The owner's words: a dangling sentence "Fix these before confirming, or" with nothing after it.
describe('InvoiceReviewView confirming despite a blocking check', () => {
  afterEach(() => setLocale('en'))

  const blocked = () =>
    invoiceDetailFixture({
      checks: [{ field: 'invoiceNumber', code: 'EXAMPLE_BLOCKER', level: 'BLOCKING', blocking: true, key: 'k', params: {}, message: 'Example blocker.' }],
    })

  async function openOverride() {
    await open(blocked())
    await w!.find('#confirm-blocked button').trigger('click')
    await flushPromises()
    return w!.find('#confirm-blocked').text()
  }

  it('finishes the sentence once the reason form is open', async () => {
    expect(await openOverride()).toBe('Fix this before confirming, or give your reason below to confirm anyway.')
  })

  it('finishes it in Hungarian too', async () => {
    setLocale('hu')
    expect(await openOverride()).toBe('Jóváhagyás előtt javítsd, vagy add meg lent az indoklást, és hagyd jóvá így.')
  })
})

// The owner's words: "the lines-mismatch message shown three times (show it once)".
describe('InvoiceReviewView lines that do not add up to the totals', () => {
  afterEach(() => setLocale('en'))

  const mismatch = (field: string, header: string, lines: string) => ({
    field,
    code: 'LINES_DO_NOT_ADD_UP',
    level: 'BLOCKING',
    blocking: true,
    key: 'check.invoice.LINES_DO_NOT_ADD_UP',
    params: {},
    message: `The lines add up to ${lines}, but the invoice total (${field}) is ${header}.`,
  })
  // An invented invoice of HUF 14,000 + 27% whose second line is gone: every total is off.
  const oneLineGone = () =>
    invoiceDetailFixture({
      netAmount: '14000',
      vatAmount: '3780',
      grossAmount: '17780',
      checks: [mismatch('netAmount', 'HUF 14,000', 'HUF 10,000'), mismatch('vatAmount', 'HUF 3,780', 'HUF 2,700'), mismatch('grossAmount', 'HUF 17,780', 'HUF 12,700')],
    } as Partial<InvoiceDetail>)

  it('lists the mismatch once among the problems, naming the totals it affects', async () => {
    await open(oneLineGone())
    expect(w!.findAll('.check-list li').map((li) => li.text())).toEqual([
      'Must fix: Lines · The lines do not add up to these totals: Net, VAT, Gross. Each shows the difference under it.',
    ])
  })

  it('says it in Hungarian too', async () => {
    setLocale('hu')
    await open(oneLineGone())
    expect(w!.find('.check-list li').text()).toContain('A sorok összege nem egyezik ezekkel a végösszegekkel: ')
  })

  it('shows the mismatch once under each total, not again as a hint', async () => {
    await open(oneLineGone())
    for (const field of ['netAmount', 'vatAmount', 'grossAmount']) {
      expect(w!.findAll(`#f-${field}-checks li, #f-${field}-hints li`).map((li) => li.text())).toHaveLength(1)
    }
  })

  it('keeps one mismatch as the check says it', async () => {
    await open(invoiceDetailFixture({ netAmount: '14000', grossAmount: '16700', checks: [mismatch('netAmount', 'HUF 14,000', 'HUF 10,000')] } as Partial<InvoiceDetail>))
    expect(w!.findAll('.check-list li').map((li) => li.text())).toEqual(['Must fix: Net · The lines add up to HUF 10,000, but the invoice total (netAmount) is HUF 14,000.'])
  })
})

describe('InvoiceReviewView lines in the asset library', () => {
  afterEach(() => {
    assets = []
  })

  const removeButton = (n: number) => w!.findAll('button').find((b) => (b.attributes('aria-label') ?? b.text()) === `Remove line ${n}`)!

  // A mark sent as a whole-invoice correction confirmed the invoice's classification and rewrote every line's basis.
  it('marks a saved purchase line not an asset at once through its own route, sending nothing else of the invoice', async () => {
    const inv = invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'USB cable' })] })
    await open(inv)
    put.mockResolvedValue({ data: inv })

    await w!.findAll('button').find((b) => b.text() === 'Not an asset')!.trigger('click')
    await flushPromises()

    expect(patch).not.toHaveBeenCalled()
    const [url, options] = put.mock.calls.at(-1)!
    expect(url).toBe('/api/v1/invoices/{id}/lines/{lineNo}/asset-mark')
    expect(options.params.path).toEqual({ id: inv.id, lineNo: 1 })
    expect(options.params.header['If-Match']).toBe(`"${inv.version}"`)
    expect(options.body).toEqual({ soldAssetId: null, notAsset: true })
  })

  it('asks before removing a line that is in an asset, and keeps it on "no"', async () => {
    const laptop = assetFixture()
    assets = [laptop]
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false)
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'Laptop', assetId: laptop.id })] }))

    await removeButton(1).trigger('click')

    expect(ask).toHaveBeenCalledWith('Line 1 is in the asset “Work laptop”. Remove it? When you save, it is taken off that asset.')
    expect(w!.find('input[id$="description"]').exists()).toBe(true)
    ask.mockRestore()
  })

  it('removes a line in an asset once the owner says yes', async () => {
    const laptop = assetFixture()
    assets = [laptop]
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(true)
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'Laptop', assetId: laptop.id })] }))

    await removeButton(1).trigger('click')

    expect(w!.find('input[id$="description"]').exists()).toBe(false)
    ask.mockRestore()
  })

  it('removes a line in no asset without asking', async () => {
    const ask = vi.spyOn(window, 'confirm')
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'USB cable' })] }))

    await removeButton(1).trigger('click')

    expect(ask).not.toHaveBeenCalled()
    ask.mockRestore()
  })

  it('shows the asset a line is in, linking to it', async () => {
    const laptop = assetFixture()
    assets = [laptop]
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'Laptop', assetId: laptop.id })] }))

    const chip = w!.findAllComponents(RouterLinkStub).find((l) => l.props('to') === `/assets/${laptop.id}`)
    expect(chip?.text()).toBe('Asset: Work laptop')
  })

  it('holds the asset actions while the form has unsaved changes', async () => {
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'Laptop' })] }))

    await w!.find('input[id$="description"]').setValue('Laptop, 14 inch')
    const make = w!.findAll('button').find((b) => b.text() === 'Make it an asset')!
    expect(make.attributes('disabled')).toBeDefined()
    expect(w!.text()).toContain('Save or undo your changes first')
  })

  it("shows the new entry in the invoice's history once a line becomes an asset", async () => {
    await open(invoiceDetailFixture({ lines: [lineFixture({ lineNo: 1, description: 'Laptop' })] }))
    const history = w!.findComponent({ name: 'InvoiceHistory' })
    const before = history.props('refreshKey')

    w!.findComponent({ name: 'LineAssetActions' }).vm.$emit('created', assetFixture())
    await flushPromises()

    expect(history.props('refreshKey')).not.toBe(before)
  })
})
