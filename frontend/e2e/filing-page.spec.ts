import { expect, test } from './test'
import type { Page, Route } from '@playwright/test'
import type { FilingDetail, ShadowComparison } from '@/api/types'

/**
 * The VAT return page in a real browser, with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/filing-page.spec.ts --project=desktop`). Every figure, number
 * and name is invented.
 */

type Language = 'en' | 'hu'

/** The issues as the server words them in each language, so a test sees which language was asked. */
const issueText: Record<Language, [string, string]> = {
  en: ['Invoice EX-2026-0101 bills the period 2026-10-01 – 2026-10-31 without a payment due date (and 2 more like it)', '3 invoices: their data has not been confirmed yet.'],
  hu: ['Az EX-2026-0101 számla a 2026-10-01 – 2026-10-31 időszakot fizetési határidő nélkül számlázza (és még 2 hasonló)', '3 számla adatai még nincsenek jóváhagyva.'],
}

const id = '0190a4b2-7c00-7000-8000-000000000a05'
const inputInvoices = Array.from({ length: 12 }, (_, i) => ({
  id: `0190a4b2-7c00-7000-8000-0000000001${String(i).padStart(2, '0')}`,
  invoiceNumber: `EX-2026-01${String(i).padStart(2, '0')}`,
  supplierName: 'Example Supplier Kft',
  grossAmount: '12700',
  currency: 'HUF',
  verification: 'AI_UNVERIFIED',
  link: '',
}))

function filing(language: Language, over: Partial<FilingDetail> = {}): FilingDetail {
  const [first, second] = issueText[language]
  return {
    id,
    kind: 'VAT_RETURN',
    label: 'VAT',
    state: 'BLOCKED',
    version: 5,
    rowVersion: 7,
    required: true,
    periodStart: '2026-10-01',
    periodEnd: '2026-10-31',
    deadline: '2026-11-20',
    createdAt: '2026-12-29T01:53:00Z',
    updatedAt: '2026-12-29T01:53:00Z',
    inputsHash: 'h1',
    resultHash: 'h2',
    inputInvoiceIds: inputInvoices.map((i) => i.id),
    inputInvoices,
    unverifiedInvoiceIds: inputInvoices.map((i) => i.id),
    provisionalInputs: [],
    payments: [],
    payableHuf: { amount: '54000', currency: 'HUF' },
    issues: [
      { code: 'SUPPLY_DATE_UNKNOWN', key: 'REPEATED', params: {}, message: first, blocking: true },
      { code: 'INVOICE_NOT_REVIEWED', key: 'INVOICE_NOT_REVIEWED.many', params: {}, message: second, blocking: true },
    ],
    result: {
      form: '2665',
      vat: {
        rows: Object.fromEntries(
          ['18', '36', '66', '67', '76', '82', '83', '84', '86'].map((code) => [code, { code, base: 65, tax: 18 }]),
        ),
      },
    },
    ...over,
  } as FilingDetail
}

/** Earlier versions of the same return, newest first after the one shown. */
function versions(current: FilingDetail) {
  return [current, ...[4, 3, 2, 1].map((v) => ({ ...current, id: `0190a4b2-7c00-7000-8000-000000000a0${v}`, version: v, state: 'SUPERSEDED' }))]
}

/** A return filed by the accountant whose figures are not typed in yet, as on its comparison panel. */
const notRecorded: ShadowComparison = {
  filingId: id,
  kind: 'VAT_RETURN',
  periodStart: '2026-10-01',
  periodEnd: '2026-10-31',
  deadline: '2026-11-20',
  status: 'NOT_RECORDED',
  unit: 'THOUSAND_HUF',
  appFigures: {},
  requiredFigures: [],
  missingFigures: [],
  differences: [],
  payments: [],
  accountant: null,
  accountantFiguresVersion: null,
} as unknown as ShadowComparison

/** The by-hand filing guide of the return, in the language asked (its wording invented). */
function guide(language: Language) {
  const text = (key: string, message: string) => ({ key, params: {}, message })
  return {
    form: '2665',
    surface: text('guide.surface.anyk', language === 'hu' ? 'ÁNYK, a NAV nyomtatványkitöltő programja' : 'ÁNYK, NAV’s form filler'),
    steps: [text('guide.vat.step.open', language === 'hu' ? 'Nyisd meg a 2665-ös nyomtatványt a 2026-10-01 – 2026-10-31 időszakra.' : 'Open form 2665 for 2026-10-01 – 2026-10-31.')],
    issues: [],
    sections: [],
    notes: [],
    invoicesNotInOnlineSzamla: [],
    xml: { available: false, url: null, reason: null },
  }
}

/** The NAV panel of a return the owner filed by hand: nothing to send, so filing by hand applies. */
function filedByHand(language: Language) {
  const message = language === 'hu' ? 'Ezt a bevallást kézzel beküldöttnek jelölted.' : 'You marked this return submitted by hand.'
  return {
    enabled: true,
    notOffered: { key: 'filing.nav.notOffered.markedSubmitted', params: {}, message },
    documents: [],
    canSubmit: false,
    canSubmitA60Only: false,
    canSkip: false,
    canUndoSkip: false,
    canRecheck: false,
  }
}

const languageOf = (route: Route): Language => (route.request().headers()['accept-language'] === 'hu' ? 'hu' : 'en')

/** Answers the API as the server would: in the language each request asks for; lists are empty. */
async function serve(page: Page, language: Language, over: Partial<FilingDetail> = {}) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/v1/filings/${id}`) return route.fulfill({ json: filing(languageOf(route), over) })
    if (path === `/api/v1/filings/${id}/versions`) return route.fulfill({ json: versions(filing(languageOf(route), over)) })
    if (path === `/api/v1/filings/${id}/shadow`) return route.fulfill({ json: notRecorded })
    if (path === `/api/v1/filings/${id}/guide`) return route.fulfill({ json: guide(languageOf(route)) })
    if (path === `/api/v1/filings/${id}/nav-submission`) return route.fulfill({ json: filedByHand(languageOf(route)) })
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

const box = async (page: Page, selector: string) => {
  const b = await page.locator(selector).boundingBox()
  expect(b, selector).not.toBeNull()
  return b!
}

/** A return filed by hand, with the receipt number the owner typed from the tárhely (invented). */
const receiptNumber = 'EX2026KR00012345678ABCDEF'
const submittedByHand: Partial<FilingDetail> = {
  state: 'SUBMITTED',
  issues: [],
  approvedAt: '2026-11-18T09:00:00Z',
  approvedVia: 'WEB',
  submittedAt: '2026-11-19T10:00:00Z',
  submissionRef: receiptNumber,
}

/** How many lines of the page the text takes where it first appears in the Submission panel. */
async function linesOf(page: Page, text: string): Promise<number> {
  const panel = page.locator('section[aria-labelledby="status-title"]')
  await expect(panel).toContainText(text)
  return panel.evaluate((section, wanted) => {
    const walker = document.createTreeWalker(section, NodeFilter.SHOW_TEXT)
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      const at = (node.textContent ?? '').indexOf(wanted)
      if (at < 0) continue
      const range = document.createRange()
      range.setStart(node, at)
      range.setEnd(node, at + wanted.length)
      return new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size
    }
    return 0
  }, text)
}

for (const language of ['en', 'hu'] as const) {
  test.describe(`on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 375, height: 667 }, isMobile: true, hasTouch: true })

    test('the payment summary comes before the lines of the return', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      const payment = await box(page, '#payment')
      const lines = await box(page, 'section:has(#rows-title)')

      expect(payment.y).toBeLessThan(lines.y)
    })

    test('a blocked return shows the problems that block it first, then its payment', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      const problems = await box(page, 'section[aria-labelledby="issues-title"]')
      const payment = await box(page, '#payment')
      const lines = await box(page, 'section:has(#rows-title)')

      expect(problems.y).toBeLessThan(payment.y)
      expect(payment.y).toBeLessThan(lines.y)
    })

    test('every invoice number on the page stays on one line', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      await expect(page.locator('section[aria-labelledby="issues-title"]')).toContainText('EX-2026-0101')
      await expect(page.locator('[data-inputs]')).toContainText('EX-2026-0100')

      const broken = await page.locator('main').evaluate((main) => {
        const out: string[] = []
        const walker = document.createTreeWalker(main, NodeFilter.SHOW_TEXT)
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          for (const m of (node.textContent ?? '').matchAll(/EX-\d{4}-\d{4}/g)) {
            const range = document.createRange()
            range.setStart(node, m.index)
            range.setEnd(node, m.index + m[0].length)
            if (new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size > 1) out.push(m[0])
          }
        }
        return out
      })
      expect(broken).toEqual([])
    })

    test("the problems write their dates the way the app writes a day, each on one line", async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      const problems = page.locator('section[aria-labelledby="issues-title"]')
      await expect(problems).toContainText('EX-2026-0101')

      const iso = await problems.evaluate((section) => (section.textContent ?? '').match(/\d{4}-\d{2}-\d{2}/g) ?? [])
      expect(iso).toEqual([])
      const day =
        language === 'en'
          ? String.raw`\d{1,2}[ \u00A0]October[ \u00A0]2026`
          : String.raw`2026\.[ \u00A0]október[ \u00A0]\d{1,2}\.`
      const lines = await problems.evaluate((section, source) => {
        const out: { text: string; lines: number }[] = []
        const walker = document.createTreeWalker(section, NodeFilter.SHOW_TEXT)
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          for (const m of (node.textContent ?? '').matchAll(new RegExp(source, 'g'))) {
            const range = document.createRange()
            range.setStart(node, m.index)
            range.setEnd(node, m.index + m[0].length)
            out.push({ text: m[0], lines: new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size })
          }
        }
        return out
      }, day)
      expect(lines.length).toBe(2)
      expect(lines.filter((d) => d.lines !== 1)).toEqual([])
    })

    test('the Submission panel keeps the receipt number of a submitted return whole', async ({ page }) => {
      await serve(page, language, submittedByHand)
      await page.goto(`/filings/${id}`)

      expect(await linesOf(page, receiptNumber)).toBe(1)
    })

    test('a return that is not blocked shows its payment first, before its warnings', async ({ page }) => {
      const [warning] = issueText[language]
      await serve(page, language, {
        state: 'AWAITING_APPROVAL',
        issues: [{ code: 'SUPPLY_DATE_UNKNOWN', key: 'REPEATED', params: {}, message: warning, blocking: false }],
      })
      await page.goto(`/filings/${id}`)
      const payment = await box(page, '#payment')
      const warnings = await box(page, 'section[aria-labelledby="issues-title"]')

      expect(payment.y).toBeLessThan(warnings.y)
    })
  })

  test.describe(`at 1440 px, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 1440, height: 900 }, isMobile: false, hasTouch: false })

    test("the title names the return's form once, with the code its lines show", async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      const named = language === 'en' ? 'VAT return (form\u00A02665)' : 'ÁFA-bevallás (nyomtatvány:\u00A02665)'
      await expect(page.locator('h1')).toContainText(named)
      await expect(page.locator('section:has(#rows-title)')).toContainText('2665')
      await expect(page.locator('main')).not.toContainText(/\((?:form|nyomtatvány:)[ \u00A0]65\)/)
    })

    test('the Submission panel keeps the receipt number of a submitted return whole', async ({ page }) => {
      await serve(page, language, submittedByHand)
      await page.goto(`/filings/${id}`)

      expect(await linesOf(page, receiptNumber)).toBe(1)
    })

    test('the payment summary stays in the column beside the lines of the return', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      const payment = await box(page, '#payment')
      const lines = await box(page, 'section:has(#rows-title)')

      expect(payment.x).toBeGreaterThanOrEqual(lines.x + lines.width)
    })

    test('the version being viewed and its "you are viewing this" note each stay on one line next to "Filed by the accountant"', async ({ page }) => {
      await serve(page, language, { state: 'EXTERNAL' })
      await page.goto(`/filings/${id}`)
      const current = page.locator('.version[aria-current="page"]')
      await expect(current).toBeVisible()

      // Each text of the row's left side, with how many lines it takes on screen.
      const lines = await current.locator('.row-main').evaluate((main) => {
        const walker = document.createTreeWalker(main, NodeFilter.SHOW_TEXT)
        const out: Record<string, number> = {}
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          const text = node.textContent?.trim()
          if (!text) continue
          const range = document.createRange()
          range.selectNodeContents(node)
          out[text] = new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size
        }
        return out
      })

      expect(Object.values(lines).every((n) => n === 1), JSON.stringify(lines)).toBe(true)
    })
  })
}

test.describe('a device without its own language, on a server set to Hungarian', () => {
  test.use({ viewport: { width: 1440, height: 900 }, isMobile: false, hasTouch: false })

  test('shows the blocking issues in Hungarian, even when the return was first asked for in English', async ({ page }) => {
    // The app starts in English and takes the server's Hungarian a moment later; the return asked
    // for in English before that answers only after the switch.
    let askedInEnglish!: () => void
    const filingAskedInEnglish = new Promise<void>((resolve) => (askedInEnglish = resolve))
    let switched!: () => void
    const settingsAnswered = new Promise<void>((resolve) => (switched = resolve))
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      const language = languageOf(route)
      if (path === `/api/v1/filings/${id}` || path === `/api/v1/filings/${id}/versions`) {
        if (language === 'en') {
          askedInEnglish()
          await settingsAnswered
          await new Promise((resolve) => setTimeout(resolve, 300))
        }
        const json = path.endsWith('/versions') ? versions(filing(language)) : filing(language)
        return route.fulfill({ json })
      }
      if (path === '/api/v1/settings') {
        await filingAskedInEnglish
        await route.fulfill({ json: { language: 'hu', version: 1 } })
        switched()
        return
      }
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/filings/${id}`)

    const issues = page.locator('section[aria-labelledby="issues-title"]')
    // The first issue's dates show the way the app writes a day, so compare the words before them.
    await expect(issues).toContainText(issueText.hu[0].slice(0, issueText.hu[0].indexOf(' 2026-')))
    await expect(issues).toContainText(issueText.hu[1])
    await page.waitForTimeout(500)
    await expect(issues).not.toContainText('has not been confirmed yet')
  })
})
