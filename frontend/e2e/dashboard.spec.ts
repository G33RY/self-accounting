import { expect, test } from './test'
import type { Page, Route } from '@playwright/test'

/**
 * The dashboard on a 375 px phone, with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/dashboard.spec.ts --project=mobile`). Every figure, number and
 * name is invented.
 */

type Language = 'en' | 'hu'

const languageOf = (route: Route): Language => (route.request().headers()['accept-language'] === 'hu' ? 'hu' : 'en')

/** Two overdue deadlines, worded as the server words them in each language. */
const overdue: Record<Language, string[]> = {
  en: [
    'Overdue by 9 days: VAT return and payment (form 2665), 2026-11-01..2026-11-30, deadline 2026-12-20.',
    'Overdue by 2 days: Contributions return and payment of the SZJA advance, TB and szocho (form 2658), 2026-11-01..2026-11-30, deadline 2026-12-27.',
  ],
  hu: [
    'Lejárt 9 napja: Áfabevallás és -befizetés (nyomtatvány: 2665), 2026-11-01..2026-11-30, határidő 2026-12-20.',
    'Lejárt 2 napja: Járulékbevallás és az SZJA-előleg, TB, szocho befizetése (nyomtatvány: 2658), 2026-11-01..2026-11-30, határidő 2026-12-27.',
  ],
}

const alerts = (language: Language) =>
  overdue[language].map((message, i) => ({
    id: `0190a4b2-7c00-7000-8000-00000000090${i}`,
    code: 'DEADLINE_OVERDUE',
    severity: 'CRITICAL',
    text: { key: 'signal.DEADLINE_OVERDUE', params: { days: '9' }, message },
    details: [],
    subjectType: null,
    subjectId: null,
    createdAt: '2026-12-21T07:00:00Z',
    ackedAt: null,
    ackedBy: null,
  }))

/** A blocked November VAT return, past its deadline. */
const blocked = {
  id: '0190a4b2-7c00-7000-8000-000000000705',
  kind: 'VAT_RETURN',
  label: 'VAT',
  state: 'BLOCKED',
  version: 5,
  required: true,
  periodStart: '2026-11-01',
  periodEnd: '2026-11-30',
  deadline: '2026-12-20',
  payableHuf: { amount: '54000', currency: 'HUF' },
  issues: [
    { code: 'SUPPLY_DATE_UNKNOWN', key: 'REPEATED', params: {}, message: 'One', blocking: true },
    { code: 'INVOICE_NOT_REVIEWED', key: 'INVOICE_NOT_REVIEWED.many', params: {}, message: 'Two', blocking: true },
  ],
  result: { form: '2665' },
}

async function serve(page: Page, language: Language, jobs: unknown[] = []) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    const lang = languageOf(route)
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (path === '/api/v1/dashboard') {
      return route.fulfill({
        json: {
          today: '2026-12-29',
          profileMissing: false,
          alerts: alerts(lang),
          openQuestions: [],
          upcoming: [],
          bankTransactionsNeedingReview: 0,
          invoicesToCheck: 0,
          invoicesToCheckAiRead: 0,
        },
      })
    }
    if (path === '/api/v1/filings') return route.fulfill({ json: [blocked] })
    if (path === '/api/v1/alerts') return route.fulfill({ json: { items: alerts(lang), nextCursor: null } })
    if (path === '/api/v1/jobs') return route.fulfill({ json: jobs })
    if (path === '/api/v1/operations/health') {
      return route.fulfill({
        json: {
          status: 'UP',
          database: true,
          navConnected: true,
          lastNavSyncAt: '2026-12-26T04:02:00Z',
          lastMnbFetchAt: '2026-12-29T09:30:00Z',
          telegram: { enabled: false, alive: false },
          jobs: { gaveUp: [], missed: [], undeliveredEvents: 0 },
        },
      })
    }
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

/** A day as each language writes it, and an ISO day; spaces may be no-break ones. */
const dayPattern: Record<Language, string> = {
  en: String.raw`\d{1,2}[ \u00A0](?:January|February|March|April|May|June|July|August|September|October|November|December)[ \u00A0]\d{4}`,
  hu: String.raw`\d{4}\.[ \u00A0](?:január|február|március|április|május|június|július|augusztus|szeptember|október|november|december)[ \u00A0]\d{1,2}\.`,
}
const ISO_DAY = String.raw`\d{4}-\d{2}-\d{2}`

/** Every day written on the page's main area, with how many lines it takes on screen. */
async function daysOnScreen(page: Page, language: Language) {
  return page.locator('main').evaluate(
    (main, source) => {
      const pattern = new RegExp(source, 'g')
      const out: { text: string; lines: number }[] = []
      const walker = document.createTreeWalker(main, NodeFilter.SHOW_TEXT)
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        for (const m of (node.textContent ?? '').matchAll(pattern)) {
          const range = document.createRange()
          range.setStart(node, m.index)
          range.setEnd(node, m.index + m[0].length)
          out.push({ text: m[0], lines: new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size })
        }
      }
      return out
    },
    `${dayPattern[language]}|${ISO_DAY}`,
  )
}

for (const language of ['en', 'hu'] as const) {
  test.describe(`the dashboard on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 375, height: 667 }, isMobile: true, hasTouch: true })

    test('writes every day one way and never breaks one across lines', async ({ page }) => {
      await serve(page, language)
      await page.goto('/')
      await expect(page.locator('#needs-title')).toBeVisible()
      await expect(page.locator('.row-title', { hasText: language === 'en' ? 'Overdue by 9 days' : 'Lejárt 9 napja' })).toBeVisible()

      const days = await daysOnScreen(page, language)

      expect(days.length).toBeGreaterThan(0)
      expect(days.filter((d) => new RegExp(`^${ISO_DAY}$`).test(d.text)).map((d) => d.text)).toEqual([])
      expect(days.filter((d) => d.lines !== 1)).toEqual([])
    })

    test("names a return's form once, with NAV's full code, as its deadline alert does", async ({ page }) => {
      await serve(page, language)
      await page.goto('/')
      const stuck = page.locator('.row-title', { hasText: language === 'en' ? 'Stuck:' : 'Elakadt' })
      await expect(stuck).toBeVisible()

      await expect(stuck).toContainText(language === 'en' ? 'VAT return (form\u00A02665)' : 'ÁFA-bevallás (nyomtatvány:\u00A02665)')
      await expect(page.locator('main')).not.toContainText(/\((?:form|nyomtatvány:)[ \u00A0]65\)/)
    })

    test('names each data source on one line', async ({ page }) => {
      await serve(page, language)
      await page.goto('/')
      const labels = page.locator('section[aria-labelledby="sync-title"] .sync-row > :first-child')
      await expect(labels).toHaveCount(3)

      const wrapped = await labels.evaluateAll((all) =>
        all.filter((label) => label.getClientRects().length !== 1 || label.getBoundingClientRect().height > 1.5 * parseFloat(getComputedStyle(label).lineHeight)).map((label) => label.textContent),
      )
      expect(wrapped).toEqual([])
    })
  })
}

/** A return of the given kind and state for a period, owing an invented amount. */
function filing(n: number, kind: string, state: string, period: [string, string], deadline: string, form: string | null) {
  return {
    ...blocked,
    id: `0190a4b2-7c00-7000-8000-00000000071${n}`,
    kind,
    label: kind,
    state,
    periodStart: period[0],
    periodEnd: period[1],
    deadline,
    payableHuf: { amount: '1254000', currency: 'HUF' },
    issues: state === 'BLOCKED' ? blocked.issues.slice(0, 1) : [],
    result: form ? { form } : {},
  }
}

/** A deadline of the calendar; `filing` links it to a prepared return in that state. */
function upcoming(key: string, kind: string, deadline: string, period: [string, string], form: string | null, filing?: { id: string; state: string }) {
  return {
    done: false,
    key,
    filingId: filing?.id ?? null,
    filingState: filing?.state ?? null,
    payableHuf: filing ? { amount: '1254000', currency: 'HUF' } : null,
    obligation: {
      key,
      kind,
      deadline,
      formCode: form,
      legalBasis: 'Art. 31. §',
      nominalDueDate: deadline,
      ownerTask: false,
      payments: [],
      period: { start: period[0], end: period[1] },
      provisional: false,
      provisionalReasons: [],
      requirement: { isConditional: false, condition: null },
    },
  }
}

/** A busy day: returns to approve, one to pay, one stuck, an urgent alert, a question and the next deadlines. */
async function serveBusy(page: Page, language: Language) {
  const filings = [
    filing(1, 'VAT_RETURN', 'AWAITING_APPROVAL', ['2026-11-01', '2026-11-30'], '2027-01-20', '2665'),
    filing(2, 'CONTRIBUTIONS_2658', 'AWAITING_APPROVAL', ['2026-10-01', '2026-12-31'], '2027-01-12', '2658'),
    filing(3, 'VAT_RETURN', 'APPROVED', ['2026-10-01', '2026-10-31'], '2026-11-20', '2665'),
    filing(4, 'HIPA', 'BLOCKED', ['2025-01-01', '2025-12-31'], '2026-05-31', null),
  ]
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    const lang = languageOf(route)
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (path === '/api/v1/dashboard') {
      return route.fulfill({
        json: {
          today: '2026-12-29',
          profileMissing: false,
          alerts: alerts(lang).slice(1),
          openQuestions: [
            {
              id: '0190a4b2-7c00-7000-8000-000000000801',
              kind: 'INVOICE_PURPOSE',
              status: 'OPEN',
              createdAt: '2026-12-28T10:00:00Z',
              details: [],
              options: [],
              text: { key: 'question', params: {}, message: lang === 'en' ? 'Is invoice EX-2026-0044 from Example Supplier Kft a business expense?' : 'Üzleti költség az Example Supplier Kft EX-2026-0044 számlája?' },
            },
          ],
          upcoming: [
            upcoming('vat-2026-12', 'VAT_RETURN', '2027-01-20', ['2026-12-01', '2026-12-31'], '2665', { id: filings[0]!.id, state: 'AWAITING_APPROVAL' }),
            upcoming('hipa-adv-2027-03', 'LOCAL_BUSINESS_TAX_ADVANCE', '2027-03-16', ['2027-01-01', '2027-06-30'], null),
            upcoming('vat-2027-01', 'VAT_RETURN', '2027-02-20', ['2027-01-01', '2027-01-31'], '2665'),
            upcoming('szja-2026', 'ANNUAL_INCOME_TAX_RETURN', '2027-05-20', ['2026-01-01', '2026-12-31'], '2653'),
          ],
          bankTransactionsNeedingReview: 3,
          invoicesToCheck: 4,
          invoicesToCheckAiRead: 2,
        },
      })
    }
    if (path === '/api/v1/filings') return route.fulfill({ json: filings })
    if (path === '/api/v1/jobs') return route.fulfill({ json: [] })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

for (const language of ['en', 'hu'] as const) {
  test(`every row of "Waiting for you" and "Next deadlines" takes at most three lines on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serveBusy(page, language)
    await page.goto('/')
    const rows = page.locator('section[aria-labelledby="needs-title"] .row-link, section[aria-labelledby="deadlines-title"] .row-link')
    await expect(rows).toHaveCount(12)

    // The lines of text a person sees in each row: text boxes that overlap vertically share a line;
    // a line cut off by its box (a clamped title) is not seen, and a deadline's date tile is a badge
    // beside the lines, not one of them.
    const tall = await rows.evaluateAll((all) =>
      all
        .map((row) => {
          const boxes: { top: number; bottom: number }[] = []
          const walker = document.createTreeWalker(row, NodeFilter.SHOW_TEXT)
          for (let node = walker.nextNode(); node; node = walker.nextNode()) {
            if (!node.textContent?.trim() || node.parentElement?.closest('.date-block')) continue
            let clip = row.getBoundingClientRect().bottom
            for (let el = node.parentElement; el && el !== row; el = el.parentElement) {
              if (getComputedStyle(el).overflowY !== 'visible') clip = Math.min(clip, el.getBoundingClientRect().bottom)
            }
            const range = document.createRange()
            range.selectNodeContents(node)
            for (const r of range.getClientRects()) if (r.width > 0 && r.top < clip - 1) boxes.push({ top: r.top, bottom: r.bottom })
          }
          boxes.sort((a, b) => a.top - b.top)
          const lines: { top: number; bottom: number }[] = []
          for (const b of boxes) {
            const last = lines.at(-1)
            if (last && b.top < last.bottom - 2) last.bottom = Math.max(last.bottom, b.bottom)
            else lines.push({ ...b })
          }
          return { row: row.textContent?.trim().slice(0, 50), lines: lines.length }
        })
        .filter((r) => r.lines > 3),
    )
    expect(tall).toEqual([])
  })
}

/** A job with a long name that gave up (its schedule and times invented). */
const gaveUp = {
  name: 'storno-review',
  schedule: '0 0 9 * * *',
  state: 'GAVE_UP',
  lastOutcome: 'FAILED',
  lastSuccessAt: '2026-12-20T08:00:00Z',
  lastCheckedAt: '2026-12-28T08:00:00Z',
  nextFireAt: '2026-12-30T08:00:00Z',
  nextAttemptAt: null,
  missedRunAt: null,
}

for (const [width, height] of [
  [1440, 900],
  [375, 667],
] as const) {
  for (const language of ['en', 'hu'] as const) {
    test(`a job that gave up keeps its status label inside its card at ${width} px, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
      await page.setViewportSize({ width, height })
      await serve(page, language, [gaveUp])
      await page.goto('/')
      const section = page.locator('section[aria-labelledby="sync-title"]')
      await expect(section.locator('.sync-row')).toHaveCount(4)

      const outside = await section.locator('.panel').evaluate((panel) => {
        const edge = panel.getBoundingClientRect().right
        return [...panel.querySelectorAll('.sync-row > *')].filter((el) => el.getBoundingClientRect().right > edge + 0.5).map((el) => el.textContent)
      })
      expect(outside).toEqual([])
    })
  }
}

for (const language of ['en', 'hu'] as const) {
  test(`the set-aside card's explanation opens inside a 375 px phone's screen, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 800 })
    await serve(page, language)
    const huf = (amount: string) => ({ amount, currency: 'HUF' })
    const basis =
      language === 'en'
        ? 'Local business tax (HIPA) is set aside with the banded base (Local Tax Act § 39/A), which does not depend on how much you invoice: band HUF 6,000,000, 2% for 90 of 365 days.'
        : 'A HIPA-t a sávos adóalappal tartalékoljuk (Htv. 39/A. §), ami nem függ attól, mennyit számlázol: 6 000 000 Ft-os sáv, 2%, 365 napból 90 napra.'
    // Registered after serve's own route, so this answer wins for the dashboard.
    await page.route('**/api/v1/dashboard', (route) =>
      route.fulfill({
        json: {
          today: '2026-12-29',
          profileMissing: false,
          alerts: [],
          openQuestions: [],
          upcoming: [],
          bankTransactionsNeedingReview: 0,
          invoicesToCheck: 0,
          invoicesToCheckAiRead: 0,
          reserve: {
            unpaidFilingsHuf: huf('264558'),
            currentQuarterContributionsHuf: huf('352674'),
            currentVatPeriodHuf: huf('0'),
            localBusinessTaxHuf: huf('29041'),
            localBusinessTaxBasis: { key: 'reserve.hipaBasis', params: {}, message: basis },
            totalHuf: huf('646273'),
            estimateIssues: [],
          },
        },
      }),
    )
    await page.goto('/')
    const button = page.getByRole('button', { name: language === 'en' ? 'How the local business tax is worked out' : 'Hogyan számoljuk a HIPA-t' })
    await expect(button).toHaveCount(1)
    await button.click()
    const tip = page.locator('.infotip .tip.open')
    await expect(tip).toBeVisible()

    const box = (await tip.boundingBox())!
    expect(box.x).toBeGreaterThanOrEqual(0)
    expect(box.x + box.width).toBeLessThanOrEqual(375)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(375)
  })
}

for (const [width, height] of [
  [1440, 900],
  [375, 667],
] as const) {
  for (const language of ['en', 'hu'] as const) {
    test(`the year's two figures stand at the same height at ${width} px, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
      await page.setViewportSize({ width, height })
      await serve(page, language)
      const huf = (amount: string) => ({ amount, currency: 'HUF' })
      // Registered after serve's own route, so this answer wins for the dashboard.
      await page.route('**/api/v1/dashboard', (route) =>
        route.fulfill({
          json: {
            today: '2026-12-29',
            profileMissing: false,
            alerts: [],
            openQuestions: [],
            upcoming: [],
            bankTransactionsNeedingReview: 0,
            invoicesToCheck: 0,
            invoicesToCheckAiRead: 0,
            year: {
              year: 2026,
              revenueYearToDate: huf('3418000'),
              revenueLeftTaxFree: huf('1186000'),
              revenueCap: huf('19200000'),
              awaitingAnswer: { count: 0, amounts: [] },
              provisionalInputs: [],
              issues: [],
            },
          },
        }),
      )
      await page.goto('/')
      const values = page.locator('section[aria-labelledby="year-title"] .figures dd')
      await expect(values).toHaveCount(2)

      const tops = await values.evaluateAll((all) => all.map((dd) => Math.round(dd.getBoundingClientRect().top)))
      expect(tops[1]).toBe(tops[0])
    })
  }
}
