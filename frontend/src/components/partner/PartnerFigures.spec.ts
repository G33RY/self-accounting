import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'

const huf = (amount: string) => ({ amount, currency: 'HUF' })
const payments = { open: 0, overdue: 0, paid: 1, withoutDueDate: 0 }
const direction = { byCurrency: [], byTreatment: [], invoiceCount: 1, payments }

/** An invented partner with one month of sales. */
const analytics = {
  partnerId: testId(5),
  from: '2026-01-01',
  to: '2026-12-31',
  granularity: 'MONTH',
  dateBasis: 'ISSUE_DATE',
  sales: { ...direction, net: huf('120000') },
  purchases: { ...direction, invoiceCount: 0 },
  bank: { moneyIn: [], moneyOut: [], rowsWithoutInvoice: 0 },
  excluded: { unconverted: 0, unconvertedInvoiceIds: [] },
  quality: { needsReview: 0, unverified: 0 },
  series: [{ period: '2026-11', salesNet: huf('120000'), purchasesNet: huf('0'), invoiceCount: 1 }],
}

vi.mock('@/api/client', () => ({
  api: { GET: () => Promise.resolve({ data: analytics }) },
  unwrap: async (p: Promise<{ data?: unknown }>) => (await p).data,
  errorMessage: (e: unknown) => String(e),
}))

const { default: PartnerFigures } = await import('./PartnerFigures.vue')

describe('PartnerFigures', () => {
  // A table ignores the 1 px box and overflow of .sr-only, so a hidden table must sit inside a hidden
  // block that clips it; otherwise it widens a 375 px page and the page scrolls sideways.
  it('keeps the chart’s table for screen readers inside a hidden block, so it cannot widen the page', async () => {
    const w = mount(PartnerFigures, { props: { partnerId: testId(5) } })
    await flushPromises()

    const table = w.findAll('table').find((t) => t.find('caption').exists() && t.text().includes('2026-11'))!
    expect(table.classes()).not.toContain('sr-only')
    expect(table.element.parentElement!.tagName).toBe('DIV')
    expect(table.element.parentElement!.classList.contains('sr-only')).toBe(true)
  })
})

describe('PartnerFigures with no invoices one way', () => {
  afterEach(() => setLocale('en'))

  async function purchases() {
    const w = mount(PartnerFigures, { props: { partnerId: testId(5) } })
    await flushPromises()
    return w.findAll('.breakdowns section').find((s) => /Purchases|Beszerzés/.test(s.find('h3').text()))!
  }

  it('says there are no purchase invoices in the period and what to do, instead of a lone dash', async () => {
    const section = await purchases()

    expect(section.find('p').text()).toBe('No purchase invoices from this partner in this period. Choose a longer period above to see earlier ones.')
  })

  it('says it in Hungarian', async () => {
    setLocale('hu')
    const section = await purchases()

    expect(section.find('p').text()).toBe('Ebben az időszakban nincs beszerzési számla ettől a partnertől. Fent hosszabb időszakot választva a korábbiakat is látod.')
  })
})

describe('PartnerFigures lateness', () => {
  it('says 1 day, not 1 days, for an average and a median of one day', async () => {
    analytics.sales.payments = { ...payments, averageDaysLate: '1', medianDaysLate: '1', onTimeShare: '0.5' } as typeof payments
    const w = mount(PartnerFigures, { props: { partnerId: testId(5) } })
    await flushPromises()

    const tile = w.findAll('.tile').find((t) => t.text().startsWith('Average days late'))!
    expect(tile.find('dd').text()).toBe('1 day')
    expect(tile.find('[role="tooltip"]').text()).toMatch(/^Median 1 day;/)
  })
})
