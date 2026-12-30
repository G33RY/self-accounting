import { setLocale } from '@/i18n'
import { testId } from '@/test/ids'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const get = vi.fn()
const replace = vi.fn()
vi.mock('vue-router', () => ({ useRoute: () => ({ query: {}, hash: '' }), useRouter: () => ({ replace, push: vi.fn() }) }))
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: vi.fn() },
  postForm: vi.fn(),
  unwrap: async (p: Promise<{ data?: unknown; error?: unknown }>) => {
    const r = await p
    if (r.error) throw new Error('The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: FilingDetailView } = await import('./FilingDetailView.vue')

function filing(over: Record<string, unknown> = {}) {
  return {
    id: testId(7),
    rowVersion: 4,
    kind: 'VAT_RETURN',
    state: 'APPROVED',
    version: 1,
    periodStart: '2026-11-01',
    periodEnd: '2026-11-30',
    deadline: '2026-12-21',
    required: true,
    revisesFilingId: null,
    issues: [],
    provisionalInputs: [],
    inputs: [],
    rows: [],
    // Every filing the API sends has its stored result; a VAT return's sits under `vat`.
    result: { vat: { rows: {}, a60: [] } },
    resultHash: 'example-result-hash',
    payableHuf: { amount: '32000', currency: 'HUF' },
    approvedAt: '2026-12-12T09:00:00Z',
    approvedVia: 'WEB',
    submittedAt: null,
    submissionRef: null,
    receiptDocumentId: null,
    paidAt: null,
    payments: [],
    createdAt: '2026-12-12T08:00:00Z',
    ...over,
  }
}

/** The versions list's answer; empty unless a test needs versions. */
let versions: Record<string, unknown>[] = []

function serve(f: Record<string, unknown>) {
  get.mockImplementation((path: string) => {
    switch (path) {
      case '/api/v1/filings/{id}':
        return Promise.resolve({ data: f })
      case '/api/v1/filings/{id}/versions':
        return Promise.resolve({ data: versions })
      default:
        return Promise.resolve({ data: null })
    }
  })
}

/** What the stubbed NAV panel reports: filed through NAV or not, or nothing yet (still loading). */
let navFiled: boolean | null = false

async function page(f: Record<string, unknown>) {
  serve(f)
  const w = mount(FilingDetailView, {
    props: { id: testId(7) },
    global: {
      stubs: {
        RouterLink: RouterLinkStub,
        NavSubmissionPanel: {
          template: '<section data-nav-panel><button data-stub-changed @click="$emit(\'changed\')" /></section>',
          emits: ['filed', 'changed'],
          mounted(this: { $emit: (event: 'filed', filed: boolean) => void }) {
            if (navFiled !== null) this.$emit('filed', navFiled)
          },
        },
        FilingGuide: true,
        VatReturnResult: true,
        ContributionsResult: true,
        HipaResult: { template: '<div data-hipa-result />' },
        ShadowCompare: true,
        ApprovePanel: true,
        HipaAdvancePanel: {
          template: '<section data-hipa-advance :data-year="year"><button data-stub-recalculated @click="$emit(\'recalculated\')" /></section>',
          props: ['year'],
          emits: ['recalculated'],
        },
      },
    },
  })
  await flushPromises()
  return w
}

describe('FilingDetailView, NAV submission', () => {
  beforeEach(() => {
    get.mockReset()
    navFiled = false
  })

  it('puts the NAV panel first in the main column, before the guide, so a phone reaches it at once', async () => {
    const w = await page(filing())

    const main = w.find('.main')
    expect(main.find('[data-nav-panel]').exists()).toBe(true)
    const order = main.findAll('[data-nav-panel], #guide').map((e) => (e.attributes('data-nav-panel') !== undefined ? 'nav' : 'guide'))
    expect(order).toEqual(['nav', 'guide'])
  })

  it('shows no NAV panel before the return is approved', async () => {
    const w = await page(filing({ state: 'AWAITING_APPROVAL', approvedAt: null }))

    expect(w.find('.main').exists()).toBe(true)
    expect(w.find('[data-nav-panel]').exists()).toBe(false)
  })

  it('a submitted return shows its deadline with the day it was submitted, never as days ago', async () => {
    const w = await page(filing({ state: 'SUBMITTED', deadline: '2026-11-20', submittedAt: '2026-11-12T10:00:00Z', submissionRef: 'PROC-1' }))

    const meta = w.find('.meta').text()
    expect(meta).toContain('Deadline: 20 November 2026 · submitted on 12 November 2026')
    expect(meta).not.toContain('ago')
  })

  it('a red deadline that has passed says it is overdue and names the deadline day, as the alerts do, in English and Hungarian', async () => {
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date(2026, 11, 29, 10, 0))
    try {
      const en = await page(filing({ deadline: '2026-12-21' }))
      expect(en.find('.meta .overdue').text()).toBe('Overdue, the deadline was 21\u00A0December\u00A02026')
      setLocale('hu', { remember: false })
      const hu = await page(filing({ deadline: '2026-12-21' }))
      expect(hu.find('.meta .overdue').text()).toBe('Lejárt, a határidő 2026.\u00A0december\u00A021. volt')
    } finally {
      setLocale('en', { remember: false })
      vi.useRealTimers()
    }
  })

  it('a submitted return’s deadline in Hungarian', async () => {
    setLocale('hu', { remember: false })
    const w = await page(filing({ state: 'SUBMITTED', deadline: '2026-11-20', submittedAt: '2026-11-12T10:00:00Z', submissionRef: 'PROC-1' }))
    setLocale('en', { remember: false })

    expect(w.find('.meta').text()).toContain('Határidő: 2026. november 20. · beküldve: 2026. november 12.')
  })

  it('says in natural Hungarian that the return was approved on the web', async () => {
    setLocale('hu', { remember: false })
    const w = await page(filing())
    setLocale('en', { remember: false })

    const approved = w.findAll('dt').find((d) => d.text() === 'Jóváhagyva')!.element.nextElementSibling!.textContent
    expect(approved).toMatch(/, a webes felületen$/)
    expect(approved).not.toMatch(/ weben$/)
  })

  it('the receipt link does not call NAV’s XML receipt a PDF', async () => {
    const w = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'PROC-1', receiptDocumentId: testId(3) }))

    const link = w.findAllComponents(RouterLinkStub).find((l) => l.text().includes('receipt'))
    expect(link?.text()).toBe('Open the receipt')
  })

  it('once NAV filed the return, the by-hand guide is gone and the ID is called by its name', async () => {
    navFiled = true
    const w = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'PROC-1', receiptDocumentId: testId(3) }))

    expect(w.find('#guide').exists()).toBe(false)
    expect(w.text()).not.toContain('Receipt number (érkeztetési szám)')
    expect(w.text()).toContain('NAV processing ID')
  })

  it('once NAV filed the return, its receipt is linked once, in the NAV panel, not again under Submission', async () => {
    navFiled = true
    const w = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'PROC-1', receiptDocumentId: testId(3) }))

    expect(w.findAllComponents(RouterLinkStub).filter((l) => l.props('to') === `/documents/file/${testId(3)}`)).toHaveLength(0)
  })

  it('a return filed by hand keeps its guide and its receipt number', async () => {
    const w = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'ERK-2026-001' }))

    expect(w.find('#guide').exists()).toBe(true)
    expect(w.text()).toContain('Receipt number (érkeztetési szám)')
  })

  it('the Accepted and Rejected buttons say when to use them', async () => {
    navFiled = true
    const w = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'PROC-1' }))

    expect(w.text()).toContain(
      'Nothing to do unless NAV writes to you about this return in your Ügyfélkapu storage (tárhely). If it does, record its answer here: ' +
        'Accepted closes the return; Rejected raises an alert so that you file it again.',
    )
  })

  it('shows no by-hand guide, form or receipt number until the NAV panel says whether NAV filed the return', async () => {
    navFiled = null
    const approved = await page(filing())
    expect(approved.find('#guide').exists()).toBe(false)
    expect(approved.text()).not.toContain('Receipt number (érkeztetési szám)')
    approved.unmount()

    const submitted = await page(filing({ state: 'SUBMITTED', submittedAt: '2026-12-12T10:00:00Z', submissionRef: 'PROC-1' }))
    expect(submitted.text()).not.toContain('Receipt number (érkeztetési szám)')
  })

  it('a return NAV filed shows no by-hand form while the page still reads it as approved', async () => {
    navFiled = true
    const w = await page(filing())

    expect(w.text()).not.toContain('Receipt number (érkeztetési szám)')
    expect(w.find('#guide').exists()).toBe(false)
  })

  it('after a submit from the NAV panel, the header and the Submission card show the return submitted without a reload', async () => {
    navFiled = true
    const w = await page(filing())
    expect(w.find('.meta').text()).toContain('Approved')
    expect(w.text()).toContain('not yet')

    serve(filing({ state: 'SUBMITTED', rowVersion: 5, submittedAt: '2026-12-27T10:35:00Z', submissionRef: 'PROC-1' }))
    await w.find('[data-stub-changed]').trigger('click')
    await flushPromises()

    expect(w.find('.meta').text()).toContain('Submitted')
    expect(w.text()).not.toContain('not yet')
    expect(w.text()).toContain('PROC-1')
  })
})

describe('FilingDetailView, a deadline that has passed', () => {
  beforeEach(() => {
    get.mockReset()
    navFiled = false
  })
  afterEach(() => setLocale('en', { remember: false }))

  const overdue = { deadline: '2020-01-20' }
  const nextStep = (w: Awaited<ReturnType<typeof page>>) => w.find('[data-overdue-next]')

  it('says what to do now, for a return still to be approved', async () => {
    const w = await page(filing({ ...overdue, state: 'AWAITING_APPROVAL', approvedAt: null }))

    expect(nextStep(w).text()).toBe(
      'The deadline has passed. Approve the return below and file it as soon as you can: NAV may charge a default penalty (mulasztási bírság) for a late return and a late-payment surcharge (késedelmi pótlék) on tax paid late.',
    )
  })

  it('says what to do now in Hungarian, for a blocked return and for an approved one', async () => {
    setLocale('hu', { remember: false })
    const blocked = await page(filing({ ...overdue, state: 'BLOCKED', approvedAt: null }))
    expect(nextStep(blocked).text()).toBe(
      'Lejárt a határidő. Oldd meg a lenti problémákat, hagyd jóvá a bevallást, és küldd be minél előbb: a késve beküldött bevallásért a NAV mulasztási bírságot, a késve megfizetett adó után késedelmi pótlékot számíthat fel.',
    )

    const approved = await page(filing(overdue))
    expect(nextStep(approved).text()).toBe(
      'Lejárt a határidő. Küldd be a bevallást minél előbb, lent: a késve beküldött bevallásért a NAV mulasztási bírságot, a késve megfizetett adó után késedelmi pótlékot számíthat fel.',
    )
  })

  it('says nothing more before the deadline or once the return is filed', async () => {
    expect(nextStep(await page(filing({ deadline: '2999-01-20' }))).exists()).toBe(false)
    expect(nextStep(await page(filing({ ...overdue, state: 'SUBMITTED', submittedAt: '2020-01-25T10:00:00Z' }))).exists()).toBe(false)
    navFiled = true
    expect(nextStep(await page(filing(overdue))).exists()).toBe(false)
  })
})

describe('FilingDetailView, payment of a blocked return', () => {
  beforeEach(() => {
    get.mockReset()
    navFiled = false
  })
  afterEach(() => setLocale('en'))

  /** A November VAT return blocked by an invented invoice nobody has confirmed, with what it would pay so far. */
  const blocked = () =>
    filing({
      state: 'BLOCKED',
      approvedAt: null,
      approvedVia: null,
      payableHuf: { amount: '54000', currency: 'HUF' },
      issues: [{ code: 'INVOICE_NOT_REVIEWED', key: 'INVOICE_NOT_REVIEWED', params: {}, message: 'Invoice EX-2026-0044 is not confirmed yet.', blocking: true }],
      payments: [{ label: { key: 'payment.vat', params: {}, message: 'VAT' }, account: '10032000-06055950', amountHuf: 54000, reference: '8765432123', taxType: 'VAT' }],
    })

  it('shows no amount or copy buttons as payable, and says the return cannot be computed yet and what to do', async () => {
    const w = await page(blocked())

    const card = w.find('#payment')
    expect(card.find('.payable').exists()).toBe(false)
    expect(card.findAllComponents({ name: 'CopyField' }).length).toBe(0)
    expect(card.text()).toBe('PaymentCannot be computed yet, so there is no amount to pay. Resolve the issue listed under Blocked; the app then recalculates the return.')
    expect(card.text()).not.toContain('Nothing to pay')
  })

  it('says so in Hungarian too', async () => {
    setLocale('hu', { remember: false })
    const w = await page(blocked())

    expect(w.find('#payment').text()).toContain(
      'Még nem számolható ki, ezért nincs fizetendő összeg. Oldd meg az Elakadt alatt felsorolt akadályt; utána a rendszer újraszámolja a bevallást.',
    )
  })

  it('shows no lines of the return, as it has no figures yet, and says when they come', async () => {
    const w = await page(blocked())

    const rows = w.find('[aria-labelledby="rows-title"]')
    expect(rows.findComponent({ name: 'VatReturnResult' }).exists()).toBe(false)
    expect(rows.text()).toContain('The lines are filled in once nothing blocks the return.')
    setLocale('hu', { remember: false })
    await w.vm.$nextTick()
    expect(w.find('[aria-labelledby="rows-title"]').text()).toContain('A sorok akkor töltődnek ki, amikor már semmi nem akadályozza a bevallást.')
  })

  it('shows its blocker once, in the list of what blocks it', async () => {
    const unchecked = { id: testId(31), invoiceNumber: 'EX-2026-0044', supplierName: 'Example Supplier Kft', grossAmount: '12700', currency: 'HUF', verification: 'AI_UNVERIFIED', link: '' }
    const w = await page({ ...blocked(), inputInvoices: [unchecked], unverifiedInvoiceIds: [unchecked.id] })

    expect(w.findAll('#issues .issues > li').length).toBe(1)
    expect(w.find('.issue-summary').exists()).toBe(false)
    expect(w.find('[data-unverified-warning]').exists()).toBe(false)
  })

  it('shows no figures for an accountant-filed period the app cannot compute either', async () => {
    const w = await page({ ...blocked(), state: 'EXTERNAL', payableHuf: { amount: '0', currency: 'HUF' } })

    expect(w.find('#payment .payable').exists()).toBe(false)
    expect(w.find('#payment').text()).not.toContain('Nothing to pay')
    expect(w.find('[aria-labelledby="rows-title"]').findComponent({ name: 'VatReturnResult' }).exists()).toBe(false)
  })

  it('shows the amount and copy buttons once nothing blocks it', async () => {
    const w = await page(filing({ state: 'AWAITING_APPROVAL', approvedAt: null, payableHuf: { amount: '54000', currency: 'HUF' }, payments: blocked().payments }))

    const card = w.find('#payment')
    expect(card.find('.payable').exists()).toBe(true)
    expect(card.findAllComponents({ name: 'CopyField' }).length).toBe(3)
  })
})

// The owner's words for a blocked return: "Hide until the return is complete"; its version in the list shows no amount either.
describe('FilingDetailView versions', () => {
  afterEach(() => {
    versions = []
  })

  it('shows no amount for a blocked version, and the amount of one that can be paid', async () => {
    const blocked = filing({ id: testId(7), state: 'BLOCKED', version: 3, payableHuf: { amount: '0', currency: 'HUF' } })
    versions = [blocked, filing({ id: testId(8), state: 'SUPERSEDED', version: 2, payableHuf: { amount: '41000', currency: 'HUF' } })]
    const w = await page(blocked)

    const rows = w.findAll('[aria-labelledby="versions-title"] li, .versions li')
    const amounts = rows.map((r) => ({ version: r.find('.row-title').text(), amount: r.findComponent({ name: 'Money' }).exists() }))
    expect(amounts).toEqual([
      { version: 'Version 3', amount: false },
      { version: 'Version 2', amount: true },
    ])
  })
})

// The owner's decision (2026-12-30): "A screen to enter the HIPA advance, so its blocking issue can be cleared in the app".
describe('FilingDetailView, the HIPA advance', () => {
  const hipa = (over: Record<string, unknown> = {}) =>
    filing({ kind: 'HIPA', state: 'BLOCKED', periodStart: '2026-01-01', periodEnd: '2026-12-31', deadline: '2027-05-31', result: { form: '26HIPAK' }, ...over })

  beforeEach(() => {
    get.mockReset()
    replace.mockReset()
  })
  afterEach(() => {
    versions = []
  })

  it('offers the advance of the return’s year on the HIPA return’s page, and on no other return', async () => {
    const w = await page(hipa())
    expect(w.find('[data-hipa-advance]').attributes('data-year')).toBe('2026')
    expect((await page(filing())).find('[data-hipa-advance]').exists()).toBe(false)
    expect((await page(hipa({ state: 'SUPERSEDED' }))).find('[data-hipa-advance]').exists()).toBe(false)
  })

  it('its blocking issue says where on the page to enter the advance, in both languages', async () => {
    const unknown = { code: 'HIPA_ADVANCE_PAID_UNKNOWN', key: 'issue.HIPA_ADVANCE_PAID_UNKNOWN.noBankPayments', params: { year: '2026' }, message: 'x', blocking: true }
    const w = await page(hipa({ issues: [unknown] }))
    expect(w.find('#issues').text()).toContain('Enter it on this return’s page, under “Local business tax (HIPA) advance paid”. Saving it recalculates the return.')
    setLocale('hu')
    await flushPromises()
    // Hungarian hyphenated words carry a word joiner so they break only at the hyphen.
    expect(w.find('#issues').text().replace(/\u2060/g, '')).toContain('Add meg ennek a bevallásnak az oldalán, a „befizetett HIPA-előleg” résznél. Mentéskor a bevallás újraszámolódik.')
    setLocale('en')
  })

  it('opens the recalculated version of the return once the advance is saved', async () => {
    const w = await page(hipa())
    versions = [hipa({ id: testId(8), version: 2, state: 'AWAITING_APPROVAL' }), hipa({ state: 'SUPERSEDED' })]
    await w.find('[data-stub-recalculated]').trigger('click')
    await flushPromises()
    expect(replace).toHaveBeenCalledWith(`/filings/${testId(8)}`)
  })
})

// The owner's request (2026-12-30): no raw JSON on the return page.
describe('FilingDetailView, the return’s figures', () => {
  beforeEach(() => {
    get.mockReset()
  })

  it('shows the HIPA return’s figures, and no raw calculation on any return', async () => {
    const hipa = await page(filing({ kind: 'HIPA', periodStart: '2026-01-01', periodEnd: '2026-12-31', result: { form: '26HIPAK' } }))
    expect(hipa.find('[data-hipa-result]').exists()).toBe(true)
    for (const w of [hipa, await page(filing())]) {
      expect(w.text()).not.toContain('JSON')
      expect(w.find('pre').exists()).toBe(false)
    }
  })
})
