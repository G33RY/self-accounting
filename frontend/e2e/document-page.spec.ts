import { expect, test } from './test'
import type { Page, Route } from '@playwright/test'

/**
 * The page of the XML the app sent to NAV, in a real browser with the API answered here: no
 * backend is needed (`pnpm exec playwright test e2e/document-page.spec.ts --project=desktop`). Every
 * name, number and hash is invented.
 */

type Language = 'en' | 'hu'

const documentId = '0190a4b2-7c00-7000-8000-000000000d01'
const filingId = '0190a4b2-7c00-7000-8000-000000000a05'

const sentXml = {
  id: documentId,
  fileName: 'vat_declaration-2026-11-01-v1.xml',
  status: 'FILING',
  filingRole: 'SENT_TO_NAV',
  filingId,
  source: 'NAV',
  receivedAt: '2026-12-27T10:05:00Z',
  mimeType: 'application/xml',
  sizeBytes: 3277,
  emailFrom: null,
  emailSubject: null,
  sha256: 'ab'.repeat(32),
  invoiceId: null,
  lastError: null,
  extractionAttempts: 0,
}

const languageOf = (route: Route): Language => (route.request().headers()['accept-language'] === 'hu' ? 'hu' : 'en')

async function serve(page: Page, language: Language) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === `/api/v1/documents/${documentId}`) return route.fulfill({ json: sentXml })
    if (path === `/api/v1/documents/${documentId}/file`) return route.fulfill({ body: '<xml/>', contentType: 'application/xml' })
    if (path === `/api/v1/filings/${filingId}`) {
      return route.fulfill({ json: { id: filingId, kind: 'VAT_RETURN', periodStart: '2026-11-01', periodEnd: '2026-11-30', language: languageOf(route) } })
    }
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

/** The words of the details panel that a line break cuts in two. */
async function brokenWords(page: Page): Promise<string[]> {
  const details = page.locator('section[aria-labelledby="doc-info"] dl')
  await expect(details).toContainText('application/xml')
  return details.evaluate((dl) => {
    const out: string[] = []
    const walker = document.createTreeWalker(dl, NodeFilter.SHOW_TEXT)
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      // A hash is one long token with no word to keep: it may wrap anywhere.
      if (node.parentElement?.closest('.mono')) continue
      for (const m of (node.textContent ?? '').matchAll(/[^\s\u00A0]+/g)) {
        const range = document.createRange()
        range.setStart(node, m.index)
        range.setEnd(node, m.index + m[0].length)
        if (new Set([...range.getClientRects()].map((r) => Math.round(r.top))).size > 1) out.push(m[0])
      }
    }
    return out
  })
}

for (const language of ['en', 'hu'] as const) {
  test.describe(`the sent XML's page on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 375, height: 667 }, isMobile: true, hasTouch: true })

    test('no word of its details breaks across lines, application/xml included', async ({ page }) => {
      await serve(page, language)
      await page.goto(`/documents/file/${documentId}`)

      expect(await brokenWords(page)).toEqual([])
    })
  })
}
