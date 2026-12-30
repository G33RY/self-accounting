import { expect, test } from './test'
import type { Page, Route } from '@playwright/test'

/**
 * A quarterly contributions return (2658) on a 375 px phone, with the API answered here: no backend
 * is needed (`pnpm exec playwright test e2e/contributions-page.spec.ts --project=mobile`). Every
 * figure and name is invented.
 */

type Language = 'en' | 'hu'

const id = '0190a4b2-7c00-7000-8000-000000000c01'

const month = (m: string) => ({ month: m, actualBase: 412_500, minimumBase: 348_800, base: 412_500, socialSecurity: 76_313, socialContributionTax: 53_625 })

function filing() {
  return {
    id,
    kind: 'CONTRIBUTIONS_2658',
    label: '2658',
    state: 'APPROVED',
    approvedAt: '2026-12-29T09:00:00Z',
    approvedVia: 'WEB',
    version: 1,
    rowVersion: 1,
    required: true,
    periodStart: '2026-07-01',
    periodEnd: '2026-09-30',
    deadline: '2027-01-12',
    createdAt: '2026-12-29T01:53:00Z',
    updatedAt: '2026-12-29T01:53:00Z',
    inputsHash: 'h1',
    resultHash: 'h2',
    inputInvoiceIds: [],
    inputInvoices: [],
    unverifiedInvoiceIds: [],
    provisionalInputs: [],
    payments: [],
    payableHuf: { amount: '389814', currency: 'HUF' },
    issues: [],
    result: {
      form: '2658',
      quarter: {
        revenueCumulative: 4_950_000,
        incomeCumulative: 2_475_000,
        taxableCumulative: 1_237_500,
        quarterTaxable: 1_237_500,
        personalIncomeTaxAdvance: 185_625,
        socialSecurity: 228_939,
        socialContributionTax: 160_875,
        months: [month('2026-07'), month('2026-08'), month('2026-09')],
      },
    },
  }
}

/** The by-hand guide, with labels as long as the real 2658 ones (wording invented). */
function guide(language: Language) {
  const text = (message: string) => ({ key: 'guide.test', params: {}, message })
  const hu = language === 'hu'
  const row = (r: string, label: string, value: string) => ({ sheet: '2658-M-02', row: r, column: 'c', label: text(label), value, unit: 'HUF', prefill: null })
  return {
    filingId: id,
    form: '2658',
    surface: text(hu ? 'ÁNYK, a NAV nyomtatványkitöltő programja' : 'ÁNYK, NAV’s form filler'),
    steps: [text(hu ? 'Nyisd meg a 2658-as nyomtatványt.' : 'Open form 2658.')],
    issues: [],
    sections: [
      {
        title: text(hu ? 'Járulékalap és járulékok, havonta' : 'Contribution bases and contributions, by month'),
        rows: [
          row('22', hu ? 'Társadalombiztosítási járulék alapja (minimum alap figyelembevételével)' : 'Social security contribution base (with the minimum base applied)', '412500'),
          row('23', hu ? 'Szociális hozzájárulási adó alapja (minimum alap figyelembevételével)' : 'Social contribution tax base (with the minimum base applied)', '412500'),
          row('24', hu ? 'Fizetendő társadalombiztosítási járulék' : 'Social security contribution payable', '76313'),
        ],
      },
    ],
    notes: [],
    invoicesNotInOnlineSzamla: [],
    xml: { available: false, url: null, reason: text(hu ? 'XML csak az áfabevalláshoz készül.' : 'An XML is made only for the VAT return.') },
  }
}

const languageOf = (route: Route): Language => (route.request().headers()['accept-language'] === 'hu' ? 'hu' : 'en')

async function serve(page: Page, language: Language) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/v1/filings/${id}`) return route.fulfill({ json: filing() })
    if (path === `/api/v1/filings/${id}/versions`) return route.fulfill({ json: [filing()] })
    if (path === `/api/v1/filings/${id}/guide`) return route.fulfill({ json: guide(languageOf(route)) })
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

/** Everything inside [selector] that reaches past the right edge of the screen or of a scroll box. */
async function cutOff(page: Page, selector: string): Promise<string[]> {
  return page.locator(selector).evaluate((root) => {
    const width = document.documentElement.clientWidth
    const found: string[] = []
    for (const el of root.querySelectorAll<HTMLElement>('button, th, td, .copy-value')) {
      const right = el.getBoundingClientRect().right
      let clip = width
      let forScreenReaders = false
      for (let p: HTMLElement | null = el; p && p !== root.parentElement; p = p.parentElement) {
        const style = getComputedStyle(p)
        // Visually hidden (the column headers once each figure carries its own name) is not cut off.
        if (style.clipPath !== 'none') forScreenReaders = true
        if (p !== el && style.overflowX !== 'visible') clip = Math.min(clip, p.getBoundingClientRect().right)
      }
      if (forScreenReaders) continue
      if (right > clip + 0.5) found.push(`${el.tagName.toLowerCase()} "${(el.textContent ?? '').trim().slice(0, 40)}" ends at ${Math.round(right)} past ${Math.round(clip)}`)
    }
    return found
  })
}

for (const language of ['en', 'hu'] as const) {
  test.describe(`a contributions return on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 375, height: 667 }, isMobile: true, hasTouch: true })

    test('every copy button of the guide is whole on the screen', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      await expect(page.locator('[data-guide-row]').first()).toBeVisible()

      expect(await cutOff(page, 'section[aria-labelledby="guide-title"]')).toEqual([])
    })

    test('every figure of the lines of the return is whole on the screen, with no sideways scrolling', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/filings/${id}`)
      await expect(page.locator('#rows-title')).toBeVisible()

      expect(await cutOff(page, 'section[aria-labelledby="rows-title"]')).toEqual([])
    })
  })
}
