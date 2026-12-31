import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Dashboard, JobView, OperationsHealth } from '@/api/types'
import { formatDateTime } from '@/lib/format'
import { locale, setLocale } from '@/i18n'

const get = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args) },
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => {
    const r = await p
    if (r.error) throw new Error('request failed')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: DashboardView } = await import('./DashboardView.vue')

const dashboard = {
  today: '2031-04-14',
  profileMissing: false,
  alerts: [],
  openQuestions: [],
  upcoming: [],
  bankTransactionsNeedingReview: 0,
  invoicesToCheck: 0,
  invoicesToCheckAiRead: 0,
} as unknown as Dashboard

function job(name: string, lastSuccessAt: string | null): JobView {
  return { name, schedule: '0 0 6 * * *', state: 'IDLE', lastSuccessAt, nextFireAt: '2031-04-15T04:00:00Z' }
}

function health(over: Partial<OperationsHealth>): OperationsHealth {
  return {
    status: 'UP',
    database: true,
    navConnected: true,
    lastNavSyncAt: null,
    lastMnbFetchAt: null,
    telegram: { enabled: false, alive: false },
    jobs: { gaveUp: [], retryPending: [], undeliveredEvents: 0 },
    ...over,
  } as OperationsHealth
}

function serve(details: OperationsHealth, jobs: JobView[], board: Dashboard = dashboard, filingList: unknown[] = []) {
  get.mockImplementation((path: string) => {
    switch (path) {
      case '/api/v1/dashboard':
        return Promise.resolve({ data: board })
      case '/api/v1/filings':
        return Promise.resolve({ data: filingList })
      case '/api/v1/operations/health':
        return Promise.resolve({ data: details })
      case '/api/v1/jobs':
        return Promise.resolve({ data: jobs })
      default:
        throw new Error(`unexpected GET ${path}`)
    }
  })
}

const huf = (amount: string) => ({ amount, currency: 'HUF' })

async function sourceRow(label: string) {
  const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
  await flushPromises()
  const row = w.findAll('.sync-row').find((r) => r.text().startsWith(label))
  expect(row, `a "${label}" row`).toBeDefined()
  return row!.text()
}

describe('DashboardView data sources', () => {
  beforeEach(() => {
    get.mockReset()
  })

  it('shows the latest exchange-rate fetch even when it was a fetch on demand, not the scheduled job', async () => {
    const fetchedOnDemand = '2031-04-12T09:30:00Z'
    serve(health({ lastMnbFetchAt: fetchedOnDemand }), [job('mnb-rates', null), job('nav-sync', null)])

    const text = await sourceRow('MNB exchange rates')

    expect(text).toContain(formatDateTime(fetchedOnDemand))
    expect(text).not.toContain('not run yet')
  })

  it('says the NAV sync is not set up when NAV is not connected, instead of "not run yet"', async () => {
    serve(health({ navConnected: false }), [job('mnb-rates', null), job('nav-sync', null)])

    const text = await sourceRow('NAV sync')

    expect(text).toContain('not set up')
    expect(text).not.toContain('not run yet')
  })

  it('shows when NAV last synced while it is connected', async () => {
    const synced = '2031-04-14T04:02:00Z'
    serve(health({ navConnected: true, lastNavSyncAt: synced }), [job('mnb-rates', null), job('nav-sync', synced)])

    expect(await sourceRow('NAV sync')).toContain(formatDateTime(synced))
  })
})

describe('DashboardView › To set aside', () => {
  beforeEach(() => {
    get.mockReset()
  })

  it('lists every part the total is made of, HIPA included, so the parts add up to it', async () => {
    const reserve = {
      unpaidFilingsHuf: huf('120000.00'),
      currentQuarterContributionsHuf: huf('90000.00'),
      currentVatPeriodHuf: huf('54000.00'),
      localBusinessTaxHuf: huf('7000.00'),
      totalHuf: huf('271000.00'),
      estimateIssues: [],
    }
    serve(health({}), [], { ...dashboard, reserve })
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const legend = w.find('[aria-labelledby="reserve-title"] .legend')
    const rows = legend.findAll('.legend-row').map((r) => r.find('dt').text())
    expect(rows).toEqual(['Returns not paid yet', 'Contributions and tax advance, this quarter', 'VAT so far, open period', 'Local business tax (HIPA) accrued this year'])
    expect(legend.text()).toContain('7,000')
  })

  it('explains on the HIPA row how its amount is worked out, since the banded base does not follow the revenue', async () => {
    // Invented figures: the server renders the basis in the owner's language.
    const basis = 'HIPA is set aside with the banded base (Htv. 39/A. §), which does not depend on how much you invoice: …'
    const reserve = {
      unpaidFilingsHuf: huf('0.00'),
      currentQuarterContributionsHuf: huf('0.00'),
      currentVatPeriodHuf: huf('0.00'),
      localBusinessTaxHuf: huf('12329.00'),
      localBusinessTaxBasis: { key: 'reserve.hipaBasis.firstYear', params: {}, message: basis },
      totalHuf: huf('12329.00'),
      estimateIssues: [],
    }
    serve(health({}), [], { ...dashboard, reserve })
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const hipa = w.findAll('[aria-labelledby="reserve-title"] .legend-row').at(3)!
    const tip = hipa.find('button[aria-label="How the local business tax is worked out"]')
    expect(tip.exists()).toBe(true)
    await tip.trigger('click')
    expect(hipa.text()).toContain(basis)
  })
})

describe('DashboardView in Hungarian', () => {
  /** An invented overdue-deadline alert, worded as the server words it in each language. */
  const overdue = (message: string) => ({
    id: '0190a4b2-7c00-7000-8000-000000000901',
    code: 'DEADLINE_OVERDUE',
    severity: 'CRITICAL',
    text: { key: 'signal.DEADLINE_OVERDUE', params: { days: '3' }, message },
    details: [],
    subjectType: null,
    subjectId: null,
    createdAt: '2031-04-11T08:00:00Z',
    ackedAt: null,
    ackedBy: null,
  })

  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => setLocale('en'))

  it('shows an alert in Hungarian when the app turns Hungarian while the dashboard is still loading', async () => {
    // A device with no language of its own starts in English and takes the server's Hungarian a moment later.
    let answerEnglish!: (r: { data: Dashboard }) => void
    serve(health({}), [])
    const served = get.getMockImplementation()!
    get.mockImplementation((path: string) => {
      if (path !== '/api/v1/dashboard') return served(path)
      if (locale.value === 'en') return new Promise((resolve) => (answerEnglish = resolve))
      return Promise.resolve({ data: { ...dashboard, alerts: [overdue('Lejárt 3 napja: Példa bevallás, határidő 2031. 04. 11.')] } })
    })
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })

    setLocale('hu', { remember: false })
    answerEnglish({ data: { ...dashboard, alerts: [overdue('Overdue by 3 day(s): Example return, deadline 2031-04-11.')] } as unknown as Dashboard })
    await flushPromises()

    expect(w.text()).toContain('Lejárt 3 napja: Példa bevallás')
    expect(w.text()).not.toContain('Overdue by')
  })
})

describe('DashboardView › dates in alerts', () => {
  const alert = (message: string) => ({
    id: '0190a4b2-7c00-7000-8000-000000000902',
    code: 'DEADLINE_OVERDUE',
    severity: 'CRITICAL',
    text: { key: 'signal.DEADLINE_OVERDUE', params: { days: '9' }, message },
    details: [],
    subjectType: null,
    subjectId: null,
    createdAt: '2031-04-11T08:00:00Z',
    ackedAt: null,
    ackedBy: null,
  })
  /** Dates are kept whole with no-break spaces, hyphenated words with word joiners; compare without them. */
  const plain = (s: string) => s.replace(/\u00A0/g, ' ').replace(/\u2060/g, '')

  let unmount = () => {}
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => {
    unmount()
    setLocale('en')
  })

  async function alertTitle(message: string) {
    serve(health({}), [], { ...dashboard, alerts: [alert(message)] } as unknown as Dashboard)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    unmount = () => w.unmount()
    await flushPromises()
    return w.findAll('.row-title').map((r) => r.text()).find((t) => t.includes('Overdue') || t.includes('Lejárt'))!
  }

  it('shows ÁFA-bevallás és -befizetés so that no line can end on one of its hyphens', async () => {
    const title = await alertTitle('Lejárt 9 napja: ÁFA-bevallás és -befizetés (nyomtatvány: 2665), határidő 2031-04-05.')

    expect(title).toContain('ÁFA-\u2060bevallás és -\u2060befizetés')
  })

  it('writes the dates of an alert the way the rest of the dashboard writes a day, in English', async () => {
    const title = await alertTitle('Overdue by 9 days: VAT return (65), 2031-03-01..2031-03-31, deadline 2031-04-05.')

    expect(plain(title)).toBe('Overdue by 9 days: VAT return (65), March 2031, deadline 5 April 2031.')
  })

  it('writes the dates of an alert the way the rest of the dashboard writes a day, in Hungarian', async () => {
    setLocale('hu', { remember: false })
    const title = await alertTitle('Lejárt 9 napja: ÁFA-bevallás (65), 2031-03-01..2031-03-31, határidő 2031-04-05.')

    expect(plain(title)).toBe('Lejárt 9 napja: ÁFA-bevallás (65), 2031. március, határidő 2031. április 5.')
  })

  it('keeps each date of an alert whole, so a narrow screen never breaks it inside', async () => {
    const title = await alertTitle('Overdue by 9 days: VAT return (65), 2031-03-01..2031-03-31, deadline 2031-04-05.')

    expect(title).toContain('5\u00A0April\u00A02031')
    expect(title).toContain('March\u00A02031')
  })
})

describe('DashboardView › Next deadlines', () => {
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => setLocale('en'))

  const overdue = {
    key: 'vat-2031-03',
    obligation: { kind: 'VAT_RETURN', formCode: '2665', deadline: '2031-04-06', period: { start: '2031-03-01', end: '2031-03-31' }, provisional: false, provisionalReasons: [] },
    done: false,
    filingId: null,
    filingState: null,
    payableHuf: null,
  }

  async function deadlineMeta() {
    serve(health({}), [], { ...dashboard, upcoming: [overdue] } as unknown as Dashboard)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    const text = w.find('.deadline .row-meta').text()
    w.unmount()
    return text
  }

  it('a deadline that has passed and is not done says it is overdue and names the deadline day, in English and Hungarian', async () => {
    expect(await deadlineMeta()).toBe('March 2031 · overdue, the deadline was 6\u00A0April\u00A02031')
    setLocale('hu', { remember: false })
    expect(await deadlineMeta()).toBe('2031. március · lejárt, a határidő 2031.\u00A0április\u00A06. volt')
  })

  // Each year has its own form (RuleBook: 2665 for 2026, 2765 for 2027): two VAT rows of a year's turn carry two codes, and say which period each is.
  it('names the period of each return, so two years\' forms are not taken for one return', async () => {
    const december = { ...overdue, key: 'vat-2031-12', obligation: { ...overdue.obligation, formCode: '3165', deadline: '2032-01-20', period: { start: '2031-12-01', end: '2031-12-31' } } }
    const january = { ...overdue, key: 'vat-2032-01', obligation: { ...overdue.obligation, formCode: '3265', deadline: '2032-02-20', period: { start: '2032-01-01', end: '2032-01-31' } } }
    serve(health({}), [], { ...dashboard, upcoming: [december, january] } as unknown as Dashboard)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const rows = w.findAll('.deadline').map((r) => `${r.find('.row-title').text()} | ${r.find('.row-meta').text()}`)
    expect(rows[0]).toMatch(/\(form\u00A03165\) \| December 2031 · /)
    expect(rows[1]).toMatch(/\(form\u00A03265\) \| January 2032 · /)
  })
})

describe('DashboardView sales marked paid with no bank credit', () => {
  beforeEach(() => {
    get.mockReset()
  })

  const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ').replace(/\s+/g, ' ').trim()
  const invented = (n: number) => ({
    invoiceId: `0190a4b2-7c00-7000-8000-00000000020${n}`,
    number: `EX-2031-00${n}`,
    message: 'Paid on 2031-03-02, but no bank credit matches. Was it paid in cash?',
  })

  async function pointer(board: Dashboard) {
    serve(health({}), [], board)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    return w.find('[data-paid-without-bank]')
  }

  it('points to the one invoice, asking its question in the app’s date format', async () => {
    const row = await pointer({ ...dashboard, paidWithoutBankCredit: [invented(1)] })

    expect(plain(row.text())).toContain('One invoice marked paid, but no bank credit matches')
    expect(plain(row.text())).toContain('Paid on 2 March 2031, but no bank credit matches. Was it paid in cash?')
    expect(row.findComponent(RouterLinkStub).props('to')).toBe('/documents/invoice/0190a4b2-7c00-7000-8000-000000000201')
  })

  it('lists several invoices together', async () => {
    const row = await pointer({ ...dashboard, paidWithoutBankCredit: [invented(1), invented(2)] })

    expect(plain(row.text())).toContain('2 invoices marked paid, but no bank credit matches')
    expect(row.findComponent(RouterLinkStub).props('to')).toBe(
      '/documents?ids=0190a4b2-7c00-7000-8000-000000000201,0190a4b2-7c00-7000-8000-000000000202',
    )
  })

  it('is not there when every paid invoice has its payment', async () => {
    expect((await pointer({ ...dashboard, paidWithoutBankCredit: [] })).exists()).toBe(false)
  })
})

describe('DashboardView bank credits waiting for the owner’s answer', () => {
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => {
    setLocale('en')
  })

  const plain = (s: string) => s.replace(/[\u00a0\u202f]/g, ' ').replace(/\s+/g, ' ').trim()
  const year = (count: number, amounts: { amount: string; currency: string }[]) =>
    ({
      ...dashboard,
      year: {
        year: 2031,
        revenueYearToDate: { amount: '0', currency: 'HUF' },
        revenueCap: { amount: '19680000', currency: 'HUF' },
        revenueLeftTaxFree: { amount: '1000000', currency: 'HUF' },
        provisionalInputs: [],
        issues: [],
        awaitingAnswer: { count, amounts },
      },
    }) as unknown as Dashboard

  async function yearSection(board: Dashboard) {
    serve(health({}), [], board)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    return w.find('[data-awaiting-answer]')
  }

  it('shows the waiting amount apart from the year’s revenue, with the way to answer', async () => {
    const note = await yearSection(year(1, [{ amount: '127000', currency: 'HUF' }]))

    expect(plain(note.text())).toContain('Not in this figure yet: HUF 127,000 from one bank credit that waits for your answer whether it is revenue.')
    expect(note.findComponent(RouterLinkStub).props('to')).toBe('/bank?filter=open')
  })

  it('counts several credits and currencies together, in Hungarian too', async () => {
    setLocale('hu')
    const note = await yearSection(
      year(3, [
        { amount: '20', currency: 'EUR' },
        { amount: '254000', currency: 'HUF' },
      ]),
    )

    expect(plain(note.text())).toContain('Még nincs benne: 20,00 EUR + 254 000 Ft 3 banki jóváírásból, amelyekről meg kell mondanod, bevétel-e.')
  })

  it('says nothing when no credit waits', async () => {
    expect((await yearSection(year(0, []))).exists()).toBe(false)
  })
})

describe('DashboardView invoices to check', () => {
  beforeEach(() => {
    get.mockReset()
  })

  // The owner's words: the link opened an empty "Waiting for review" list. It opens the list that holds every invoice it counts.
  it('links "invoices to check" to the list of every invoice it counts, also when some were read by AI', async () => {
    serve(health({}), [], { ...dashboard, invoicesToCheck: 11, invoicesToCheckAiRead: 3 })
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()

    const link = w.findAllComponents(RouterLinkStub).find((l) => l.text().includes('11 invoices to check'))!
    expect(link.props('to')).toBe('/documents?filter=review')
  })
})

// The owner's words: "Overdue by N days" … "Name the deadline day there too", with one owner for that wording.
describe('DashboardView › Waiting for you', () => {
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => setLocale('en'))

  const blocked = {
    id: '0190a4b2-7c00-7000-8000-000000000931',
    kind: 'VAT_RETURN',
    formCode: '2665',
    state: 'BLOCKED',
    version: 1,
    periodStart: '2031-03-01',
    periodEnd: '2031-03-31',
    deadline: '2031-04-06',
    issues: [{ code: 'X', key: 'X', params: {}, message: 'Example blocker', blocking: true }],
    payableHuf: { amount: '0', currency: 'HUF' },
    paidAt: null,
    provisionalInputs: [],
    result: { form: '2665' },
  }

  async function needMeta() {
    serve(health({}), [], dashboard, [blocked])
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    const text = w.find('.row-icon.icon-danger').element.parentElement!.querySelector('.row-meta')!.textContent.replace(/[\u00a0\u202f]/g, ' ')
    w.unmount()
    return text
  }

  it('a return past its deadline names the deadline day as the alerts do, never the days since, in English and Hungarian', async () => {
    const english = await needMeta()
    expect(english).toContain('overdue, the deadline was 6 Apr')
    expect(english).not.toContain('ago')
    setLocale('hu')
    const hungarian = await needMeta()
    expect(hungarian).toContain('lejárt, a határidő ápr. 6. volt')
    expect(hungarian).not.toContain('napja')
  })
})

// The owner's words: "one invoice to check", "one bank transaction to categorise" must start with a capital letter, in both languages.
describe('DashboardView › Waiting for you, one of each', () => {
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => setLocale('en'))

  const one = {
    ...dashboard,
    invoicesToCheck: 1,
    invoicesToCheckAiRead: 0,
    bankTransactionsNeedingReview: 1,
    paidWithoutBankCredit: [{ invoiceId: '0190a4b2-7c00-7000-8000-000000000301', number: 'EX-2031-003', message: 'Example question' }],
  }

  async function rowTitles() {
    serve(health({}), [], one)
    const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
    await flushPromises()
    const titles = w.findAll('.row-title').map((r) => r.text())
    w.unmount()
    return titles
  }

  it('starts each count with a capital letter, in English', async () => {
    expect(await rowTitles()).toEqual(
      expect.arrayContaining([
        'One invoice to check',
        'One bank transaction to categorise',
        'One invoice marked paid, but no bank credit matches',
      ]),
    )
  })

  it('starts each count with its number, in Hungarian', async () => {
    setLocale('hu', { remember: false })
    expect(await rowTitles()).toEqual(
      expect.arrayContaining(['1 számla ellenőrzésre vár', '1 banki tétel besorolásra vár', '1 kifizetettnek jelölt számlához nincs banki jóváírás']),
    )
  })
})

// Found in the browser review: the card's title "Shadow phase" is jargon; it says in plain words what is compared.
describe('DashboardView › the accountant’s returns compared', () => {
  beforeEach(() => {
    get.mockReset()
  })
  afterEach(() => setLocale('en'))

  const board = {
    ...dashboard,
    shadowPhase: { from: '2031-01-01', firstAppDeadline: '2031-05-20', matching: 2, differing: 0, notRecorded: 1, cannotCompute: 0 },
  } as unknown as Dashboard

  it('names the card in plain words, in both languages', async () => {
    serve(health({}), [], board)
    const card = async () => {
      const w = mount(DashboardView, { global: { stubs: { RouterLink: RouterLinkStub } } })
      await flushPromises()
      const text = w.find('[data-shadow-phase]').text().replace(/\u00A0/g, ' ')
      w.unmount()
      return text
    }
    expect(await card()).toContain('Comparing the accountant’s returns with the app’s, until 20 May 2031')
    setLocale('hu')
    const hu = await card()
    expect(hu).toContain('A könyvelő bevallásainak összevetése az appéval (vége: 2031. május 20.)')
    expect(hu).not.toMatch(/árnyék/i)
  })
})
