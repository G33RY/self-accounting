import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { setLocale } from '@/i18n'
import { formatDateTime } from '@/lib/format'
import { testId } from '@/test/ids'

const get = vi.fn()
const post = vi.fn()
vi.mock('@/api/client', () => ({
  api: { GET: (...args: unknown[]) => get(...args), POST: (...args: unknown[]) => post(...args) },
  ApiError: class ApiError extends Error {},
  unwrap: async (p: Promise<{ data?: unknown; error?: { detail?: string } }>) => {
    const r = await p
    if (r.error) throw new Error(r.error.detail ?? 'The server returned an error.')
    return r.data
  },
  errorMessage: (e: unknown) => (e instanceof Error ? e.message : String(e)),
}))

const { default: SettingsView } = await import('./SettingsView.vue')

const page = (items: unknown[]) => ({ data: { items, nextCursor: null } })
const health = { status: 'UP', database: true, telegram: { enabled: false, alive: false }, jobs: { gaveUp: [], missed: [], undeliveredEvents: 0 } }

function serve(responses: { jobRuns?: unknown[]; audit?: unknown[]; health?: unknown }) {
  get.mockImplementation((path: string) => {
    switch (path) {
      case '/api/v1/job-runs':
        return page(responses.jobRuns ?? [])
      case '/api/v1/audit-log':
        return page(responses.audit ?? [])
      case '/api/v1/operations/health':
        return { data: responses.health ?? health }
      case '/api/v1/profile/history':
        return { data: [] }
      default:
        return { data: null }
    }
  })
}

async function render() {
  const w = mount(SettingsView, { global: { stubs: { RouterLink: RouterLinkStub, FilingStartSettings: true, LanguageSwitch: true } } })
  await flushPromises()
  return w
}

type Wrapper = Awaited<ReturnType<typeof render>>
const jobRows = (w: Wrapper) => w.find('#system').findAll('tbody tr')

const run = (over: Record<string, unknown>) => ({
  id: testId(1),
  job: 'filings-refresh',
  trigger: 'SCHEDULED',
  attempt: 1,
  startedAt: '2026-12-27T06:00:00Z',
  finishedAt: '2026-12-27T06:00:05Z',
  outcome: 'SUCCEEDED',
  summary: null,
  error: null,
  ...over,
})

describe('Settings › Scheduled jobs', () => {
  beforeEach(() => get.mockReset())
  afterEach(() => setLocale('en', { remember: false }))

  it('lists each job once with its latest run, asked for as such, with nothing more to page through', async () => {
    serve({ jobRuns: [run({ job: 'nav-sync' }), run({ id: testId(2), job: 'mnb-rates' })] })
    const w = await render()

    expect(get).toHaveBeenCalledWith('/api/v1/job-runs', { params: { query: { latest: true } } })
    expect(jobRows(w).map((r) => r.find('td').text())).toEqual(['NAV sync', 'MNB exchange rates'])
    expect(w.find('#system').text()).not.toContain('Load more')
  })

  it('never breaks a hyphenated job name at its hyphen in the narrow job column', async () => {
    setLocale('hu', { remember: false })
    serve({ jobRuns: [run({ job: 'nav-sync' })] })
    const w = await render()

    expect(jobRows(w)[0]!.find('td').text()).toBe('NAV-\u2060szinkron')
  })

  it('shows what a run did as the server worded it, in the chosen language', async () => {
    serve({
      jobRuns: [
        run({
          summary: {
            key: 'job.result.filingsRefresh',
            params: { computed: '7', created: '3', selfRevisions: '0' },
            message: 'Returns computed: 7, new versions: 3, self-revisions: 0.',
          },
        }),
      ],
    })
    const w = await render()

    const result = jobRows(w)[0]!.findAll('td')[3]!
    // A word joiner (U+2060, never drawn) keeps self-revisions whole at a line end.
    expect(result.text()).toBe('Returns computed: 7, new versions: 3, self-\u2060revisions: 0.')
    expect(result.text()).not.toContain('job.result')
  })

  it('shows what a failed run did in the chosen language, not the program error behind it', async () => {
    serve({
      jobRuns: [
        run({
          job: 'partner-taxpayer-lookup',
          outcome: 'FAILED',
          summary: {
            key: 'job.result.taxpayerLookupsWithFailures',
            params: { count: '0', failed: '2' },
            message: 'NAV-nál lekérdezett adószámok: 0, sikertelen: 2.',
          },
          error: 'Tax numbers looked up at NAV: 0, failed: 2.',
        }),
      ],
    })
    const w = await render()

    expect(jobRows(w)[0]!.findAll('td')[3]!.text()).toBe('NAV-\u2060nál lekérdezett adószámok: 0, sikertelen: 2.')
  })

  it("sets a failed run's attempt apart from its error the same way as a result's, in Hungarian", async () => {
    setLocale('hu', { remember: false })
    serve({ jobRuns: [run({ job: 'storno-review', outcome: 'FAILED', attempt: 5, summary: null, error: 'Example failure' })] })
    const w = await render()

    expect(jobRows(w)[0]!.findAll('td')[3]!.text()).toBe('Example failure (5. próbálkozás)')
  })

  it('writes the dates of a result the way the app writes days, and sets the attempt apart from the result', async () => {
    serve({
      jobRuns: [
        run({
          job: 'mnb-rates',
          attempt: 2,
          summary: { key: 'job.result.mnbRates', params: { rates: '5', from: '2026-12-01', to: '2026-12-28' }, message: 'MNB rates stored: 5 (2026-12-01 – 2026-12-28).' },
        }),
      ],
    })
    const w = await render()

    const result = jobRows(w)[0]!.findAll('td')[3]!
    expect(result.text()).toBe('MNB rates stored: 5 (1\u00A0December\u00A02026 – 28\u00A0December\u00A02026). (attempt 2)')
  })

  it('shows no result in the old language after a switch, while the new one is on its way', async () => {
    setLocale('hu', { remember: false })
    const hungarian = { key: 'job.result.navSync', params: { created: '2', existing: '9' }, message: 'Új NAV-számlák: 2, már ismert: 9.' }
    const english = { ...hungarian, message: 'New NAV invoices: 2, already known: 9.' }
    serve({ jobRuns: [run({ job: 'nav-sync', summary: hungarian })] })
    const w = await render()
    // A server text keeps its hyphenated words whole with a word joiner (U+2060, never drawn).
    expect(jobRows(w)[0]!.findAll('td')[3]!.text()).toBe('Új NAV-\u2060számlák: 2, már ismert: 9.')

    let answer: (value: unknown) => void = () => {}
    const pending = new Promise((resolve) => (answer = resolve))
    const others = get.getMockImplementation()!
    get.mockImplementation((path: string) => (path === '/api/v1/job-runs' ? pending : others(path)))
    setLocale('en', { remember: false })
    await flushPromises()

    expect(w.find('#system').text()).not.toContain('már ismert')

    answer(page([run({ job: 'nav-sync', summary: english })]))
    await flushPromises()
    expect(jobRows(w)[0]!.findAll('td')[3]!.text()).toBe('New NAV invoices: 2, already known: 9.')
  })
})

const words = (message: string) => ({ key: 'audit.test', params: {}, message })

describe('Settings › Log', () => {
  beforeEach(() => get.mockReset())
  afterEach(() => setLocale('en', { remember: false }))

  it('says who did what to which thing in words, without codes, ids or JSON', async () => {
    serve({
      audit: [
        {
          id: testId(2),
          at: '2026-11-05T10:00:00Z',
          actor: 'owner@example.test',
          action: 'INVOICE_CONFIRM',
          subjectType: 'invoice',
          subjectId: testId(3),
          details: '{"via":"WEB","overriddenChecks":[]}',
          actorLabel: words('owner@example.test'),
          actionLabel: words('Invoice confirmed'),
          subjectLabel: words('Invoice SALE-2026-014, Example Kft'),
          detailLines: [{ text: words('Via: the web') }, { text: words('Category: Business expense') }],
        },
      ],
    })
    const w = await render()

    const cells = w.find('#log').findAll('tbody tr')[0]!.findAll('td')
    expect(cells[1]!.text()).toBe('owner@example.test')
    expect(cells[2]!.text()).toContain('Invoice confirmed')
    expect(cells[2]!.text()).toContain('Invoice SALE-2026-014, Example Kft')
    expect(cells[3]!.findAll('li').map((li) => li.text())).toEqual(['Via: the web', 'Category: Business expense'])
    const shown = w.find('#log').text()
    for (const raw of ['INVOICE_CONFIRM', 'invoice #', testId(3), '{"via"']) expect(shown).not.toContain(raw)
  })

  it("names a storno's original invoice by its number and opens it from the log, never by its id", async () => {
    serve({
      audit: [
        {
          id: testId(2),
          at: '2026-11-05T10:00:00Z',
          actor: 'system',
          action: 'STORNO_AUTO_CONFIRMED',
          subjectType: 'invoice',
          subjectId: testId(3),
          details: `{"originalId":"${testId(4)}","originalNumber":"SALE-2026-007"}`,
          actorLabel: words('The app'),
          actionLabel: words('Storno confirmed automatically'),
          subjectLabel: words('Invoice SALE-2026-019, Example Kft'),
          detailLines: [{ text: words('Original invoice: Invoice SALE-2026-007, Example Kft'), link: { type: 'invoice', id: testId(4) } }],
        },
      ],
    })
    const w = await render()

    const line = w.find('#log .details li')
    expect(line.text()).toBe('Original invoice: Invoice SALE-2026-007, Example Kft')
    expect(line.findComponent(RouterLinkStub).props('to')).toBe(`/documents/invoice/${testId(4)}`)
    expect(w.find('#log').text()).not.toContain(testId(4))
  })

  it('shows no entry in the old language after a switch, while the new one is on its way', async () => {
    const entry = (action: string, detail: string) => ({
      id: testId(2),
      at: '2026-11-05T10:00:00Z',
      actor: 'owner@example.test',
      action: 'INVOICE_CONFIRM',
      subjectType: 'invoice',
      subjectId: testId(3),
      details: '{}',
      actorLabel: words('owner@example.test'),
      actionLabel: words(action),
      subjectLabel: null,
      detailLines: [{ text: words(detail) }],
    })
    setLocale('hu', { remember: false })
    serve({ audit: [entry('Számla jóváhagyva', 'Csatorna: a webes felület')] })
    const w = await render()
    expect(w.find('#log').text()).toContain('Számla jóváhagyva')

    let answer: (value: unknown) => void = () => {}
    const pending = new Promise((resolve) => (answer = resolve))
    const others = get.getMockImplementation()!
    get.mockImplementation((path: string) => (path === '/api/v1/audit-log' ? pending : others(path)))
    setLocale('en', { remember: false })
    await flushPromises()

    expect(w.find('#log').text()).not.toContain('Számla jóváhagyva')
    expect(w.find('#log').text()).not.toContain('Csatorna')

    answer(page([entry('Invoice confirmed', 'Via: the web')]))
    await flushPromises()
    expect(w.find('#log').text()).toContain('Invoice confirmed')
    expect(w.find('#log').text()).toContain('Via: the web')
  })
})

describe('Settings › A job that needs the owner', () => {
  beforeEach(() => {
    get.mockReset()
    post.mockReset()
  })
  afterEach(() => setLocale('en', { remember: false }))

  const stuck = { ...health, jobs: { gaveUp: ['nav-sync'], missed: ['mnb-rates'], undeliveredEvents: 0 } }
  const notices = (w: Wrapper) => w.find('#system').findAll('.notice')

  it('says to run it with the Run now button beside it, and that button runs it', async () => {
    serve({ health: stuck })
    const w = await render()

    expect(notices(w).map((n) => n.find('p').text())).toEqual([
      'NAV sync failed and will not retry by itself. Run it again with the Run now button.',
      'MNB exchange rates missed a scheduled run. Run it with the Run now button.',
    ])
    post.mockReturnValue(Promise.resolve({ data: { runId: testId(9) }, response: new Response() }))
    const others = get.getMockImplementation()!
    get.mockImplementation((path: string) =>
      path === '/api/v1/job-runs/{id}' ? { data: run({ id: testId(9), job: 'nav-sync', trigger: 'MANUAL' }) } : others(path),
    )
    const button = notices(w)[0]!.find('button')
    expect(button.text()).toBe('Run now')
    await button.trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledWith('/api/v1/jobs/{name}/run', { params: { path: { name: 'nav-sync' } } })
    expect(get.mock.calls.filter(([path]) => path === '/api/v1/operations/health')).toHaveLength(2)
  })

  it('says it in Hungarian', async () => {
    setLocale('hu', { remember: false })
    serve({ health: stuck })
    const w = await render()

    expect(notices(w).map((n) => n.find('p').text())).toEqual([
      // A word joiner (U+2060, never drawn) keeps a hyphenated job name whole at a line end.
      'NAV-\u2060szinkron hibával leállt, és magától nem próbálja újra. Indítsd el újra az Indítás most gombbal.',
      'MNB-\u2060árfolyamok kihagyott egy ütemezett futást. Indítsd el az Indítás most gombbal.',
    ])
    expect(notices(w)[0]!.find('button').text()).toBe('Indítás most')
  })
})

describe('Settings › eÁFA connection', () => {
  beforeEach(() => {
    get.mockReset()
    post.mockReset()
  })

  it('shows the latest eÁFA connection test from the job list, with its button', async () => {
    serve({
      jobRuns: [
        run({ job: 'nav-sync' }),
        run({
          id: testId(2),
          job: 'eafa-connection-test',
          trigger: 'MANUAL',
          summary: { key: 'job.result.eafaConnection.connected', params: {}, message: "Connected to NAV's test system." },
        }),
      ],
    })
    const w = await render()

    const section = w.find('#eafa')
    expect(section.find('h2').text()).toBe('eÁFA connection (NAV)')
    expect(section.find('[data-eafa-result]').text()).toContain("Connected to NAV's test system.")
    expect(section.find('button').text()).toBe('Test the eÁFA connection')
  })

  it('reloads the job list and the log after a test, so both show it at once', async () => {
    serve({})
    post.mockResolvedValue({ data: { runId: testId(9) }, response: new Response() })
    const others = get.getMockImplementation()!
    get.mockImplementation((path: string) => (path === '/api/v1/job-runs/{id}' ? { data: run({ id: testId(9), job: 'eafa-connection-test' }) } : others(path)))
    const w = await render()
    const calls = (path: string) => get.mock.calls.filter(([p]) => p === path).length
    const before = { runs: calls('/api/v1/job-runs'), log: calls('/api/v1/audit-log') }

    await w.find('#eafa button').trigger('click')
    await flushPromises()

    expect(calls('/api/v1/job-runs')).toBe(before.runs + 1)
    expect(calls('/api/v1/audit-log')).toBe(before.log + 1)
  })
})

describe('Settings › MNB base rate', () => {
  beforeEach(() => {
    get.mockReset()
    post.mockReset()
  })
  afterEach(() => setLocale('en', { remember: false }))

  const checked = { ...health, baseRate: { rate: 0.0525, since: '2027-01-27', checkedAt: '2027-02-10T09:00:00Z' } }
  const baseRateRow = (w: Wrapper) => {
    const terms = w.find('#system').findAll('dt')
    const i = terms.findIndex((dt) => dt.text() === 'MNB base rate' || dt.text() === 'MNB-\u2060alapkamat')
    return w.find('#system').findAll('dd')[i]!
  }

  it('shows the current base rate, since when it is in force and when it was last checked, and runs the check now', async () => {
    serve({ health: checked })
    const w = await render()

    expect(baseRateRow(w).text()).toContain(`5.25% since 27 January 2027 · checked ${formatDateTime('2027-02-10T09:00:00Z')}`)
    post.mockReturnValue(Promise.resolve({ data: { runId: testId(9) }, response: new Response() }))
    const others = get.getMockImplementation()!
    get.mockImplementation((path: string) =>
      path === '/api/v1/job-runs/{id}' ? { data: run({ id: testId(9), job: 'mnb-base-rate', trigger: 'MANUAL' }) } : others(path),
    )
    const button = baseRateRow(w).find('button')
    expect(button.text()).toBe('Run now')
    await button.trigger('click')
    await flushPromises()

    expect(post).toHaveBeenCalledWith('/api/v1/jobs/{name}/run', { params: { path: { name: 'mnb-base-rate' } } })
    expect(get.mock.calls.filter(([path]) => path === '/api/v1/operations/health')).toHaveLength(2)
  })

  it('says it in Hungarian', async () => {
    setLocale('hu', { remember: false })
    serve({ health: checked })
    const w = await render()

    expect(baseRateRow(w).text()).toContain(`5,25% (2027. január 27. óta) · ellenőrizve: ${formatDateTime('2027-02-10T09:00:00Z')}`)
    expect(baseRateRow(w).find('button').text()).toBe('Indítás most')
  })

  it("says the rule book's rate has not been checked at MNB yet", async () => {
    serve({ health: { ...health, baseRate: { rate: 0.055, since: '2026-08-26', checkedAt: null } } })
    const w = await render()

    expect(baseRateRow(w).text()).toContain('5.5% since 26 August 2026 · not checked at MNB yet')
  })
})
