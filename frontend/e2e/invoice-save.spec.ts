import { expect, test } from './test'
import type { Page } from '@playwright/test'
import type { InvoiceDetail, ReferenceLists } from '@/api/types'
import { invoiceDetailFixture } from '@/test/invoice'

/**
 * Saving the invoice page in a real browser, where pressing Enter in a field submits its form the
 * way the HTML standard says (jsdom does not). The API is answered here, so no backend is needed:
 * `pnpm exec playwright test e2e/invoice-save.spec.ts`.
 */

/** Just enough of `GET /api/v1/reference` for the invoice page; invented where it does not matter. */
const reference = {
  currencies: [{ code: 'HUF', decimals: 0, mnbQuoted: true, group: 'COMMON' }],
  countries: [{ code: 'HU', eu: true, group: 'HOME' }],
  vatRates: { options: [{ kind: 'RATE', value: '0.27' }, { kind: 'NO_RATE' }], source: 'Áfa tv. 82. §', certainty: 'CONFIRMED' },
  costRatios: [],
  vatTreatments: { INBOUND: ['DOMESTIC_PURCHASE'], OUTBOUND: ['DOMESTIC_SALE'] },
  fxRateSources: ['MNB', 'INVOICE'],
  activityCodes: { url: '/api/v1/reference/activity-codes', edition: "TEÁOR'25", asOf: '2025-01-01', source: 'KSH' },
  settlements: { url: '/api/v1/reference/settlements', edition: 'KSH Helységnévtár', asOf: '2026-01-01', source: 'KSH' },
} as unknown as ReferenceLists

const invoice = invoiceDetailFixture({ supplierName: 'Example Supplier Kft.' })

const TEXT = {
  en: { actions: 'Invoice actions', save: 'Save', saved: 'Changes saved.' },
  hu: { actions: 'Műveletek a számlával', save: 'Mentés', saved: 'Változások elmentve.' },
} as const

/**
 * Answers the API the way the server would; each PATCH body is recorded. A PATCH waits for
 * `release` when one is given, so a test can act while the save is still on its way.
 */
async function serve(page: Page, language: 'en' | 'hu', release?: Promise<void>) {
  const patches: Partial<InvoiceDetail>[] = []
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  // Vite serves the app's own modules under /src/api/; only the server's paths start with /api/.
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const method = route.request().method()
    if (method === 'PATCH' && url.pathname === `/api/v1/invoices/${invoice.id}`) {
      const body = route.request().postDataJSON() as Partial<InvoiceDetail>
      patches.push(body)
      await release
      return route.fulfill({ json: { ...invoice, ...body, version: invoice.version + 1 }, headers: { ETag: `"${invoice.version + 1}"` } })
    }
    if (url.pathname === `/api/v1/invoices/${invoice.id}`) return route.fulfill({ json: invoice, headers: { ETag: `"${invoice.version}"` } })
    if (url.pathname === '/api/v1/reference') return route.fulfill({ json: reference })
    if (url.pathname === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (url.pathname.startsWith('/api/v1/documents/')) return route.fulfill({ status: 404, json: { detail: 'No document.' } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
  return patches
}

for (const width of [1440, 375]) {
  for (const language of ['en', 'hu'] as const) {
    const text = TEXT[language]

    test(`Enter in a single-line field saves the invoice, at ${width} px in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
      await page.setViewportSize({ width, height: width > 600 ? 900 : 812 })
      const patches = await serve(page, language)
      await page.goto(`/documents/invoice/${invoice.id}`)

      const number = page.locator('#f-invoiceNumber')
      await number.fill('A-2')
      await number.press('Enter')

      await expect(page.locator('.toast', { hasText: text.saved })).toBeVisible()
      expect(patches).toEqual([{ invoiceNumber: 'A-2' }])
    })
  }

  test(`a mouse click on Save saves once, at ${width} px`, async ({ page }) => {
    await page.setViewportSize({ width, height: width > 600 ? 900 : 812 })
    const patches = await serve(page, 'en')
    await page.goto(`/documents/invoice/${invoice.id}`)

    await page.locator('#f-l1-description').fill('Example hosting')
    await page.getByRole('group', { name: TEXT.en.actions }).getByRole('button', { name: TEXT.en.save, exact: true }).click()

    await expect(page.locator('.toast', { hasText: TEXT.en.saved })).toBeVisible()
    expect(patches).toEqual([{ lines: [expect.objectContaining({ description: 'Example hosting' })] }])
  })
}

test('Enter again while the save is on its way sends it only once', async ({ page }) => {
  let answer = () => {}
  const patches = await serve(page, 'en', new Promise<void>((resolve) => (answer = resolve)))
  await page.goto(`/documents/invoice/${invoice.id}`)

  const number = page.locator('#f-invoiceNumber')
  await number.fill('A-2')
  await number.press('Enter')
  const bar = page.getByRole('group', { name: TEXT.en.actions })
  await expect(bar.getByRole('button', { name: 'Saving…' })).toBeDisabled()
  await number.press('Enter')
  answer()

  await expect(page.locator('.toast', { hasText: TEXT.en.saved })).toBeVisible()
  expect(patches).toEqual([{ invoiceNumber: 'A-2' }])
})
