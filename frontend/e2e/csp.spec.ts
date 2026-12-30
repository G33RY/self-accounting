import { expect, test } from './test'
import type { Page } from '@playwright/test'
import { invoiceDetailFixture } from '@/test/invoice'

/**
 * The frontend's Content-Security-Policy (report-only, sent by the backend's SpaSecurityConfiguration)
 * against what the built app really loads: its scripts, styles, fonts, service worker and manifest,
 * and both PDF previews (the file page's `<object>` and the invoice page's pdf.js pages). It needs the
 * build the backend serves, started with the `local` profile, since only the backend sends the header:
 * `E2E_BASE_URL=http://localhost:8080 pnpm exec playwright test e2e/csp.spec.ts`.
 */

test.skip(!process.env.E2E_BASE_URL, 'Only the backend that serves the built app sends the policy (E2E_BASE_URL)')

/** A minimal one-page PDF; the marker makes every run a new file. */
function pdf(marker: string): Buffer {
  return Buffer.from(
    `%PDF-1.4
1 0 obj <</Type/Catalog/Pages 2 0 R>> endobj
2 0 obj <</Type/Pages/Kids[3 0 R]/Count 1>> endobj
3 0 obj <</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>> endobj
% ${marker}
trailer <</Root 1 0 R>>
%%EOF
`,
  )
}

type Violation = { directive: string; blocked: string; source: string }

/**
 * Every violation the page and its workers report: the documents' `securitypolicyviolation` events,
 * and the browser's console line for one in a worker, where no document sees the event.
 */
async function watchViolations(page: Page): Promise<Violation[]> {
  const seen: Violation[] = []
  await page.exposeFunction('reportViolation', (v: Violation) => seen.push(v))
  await page.addInitScript(() => {
    document.addEventListener('securitypolicyviolation', (e) => {
      void (window as unknown as { reportViolation: (v: unknown) => Promise<void> }).reportViolation({
        directive: e.effectiveDirective,
        blocked: e.blockedURI,
        source: `${e.sourceFile}:${e.lineNumber}`,
      })
    })
  })
  page.on('console', (message) => {
    if (message.text().includes('Content Security Policy')) seen.push({ directive: 'console', blocked: message.text(), source: message.location().url })
  })
  return seen
}

let token = ''

test.beforeAll(async ({ request, baseURL }) => {
  const answer = await request.get(`${baseURL}/api/v1/dev/token`)
  expect(answer.ok(), 'start the backend with the local profile').toBe(true)
  token = ((await answer.json()) as { token: string }).token
})

test.beforeEach(async ({ page }) => {
  // The local edge's token on every request, as Cloudflare Access adds its own in production.
  await page.context().setExtraHTTPHeaders({ authorization: `Bearer ${token}` })
  await page.addInitScript(() => {
    if (localStorage.getItem('locale') === null) localStorage.setItem('locale', 'en')
  })
})

test('a violation is reported to the server, which takes it', async ({ page }) => {
  const violations = await watchViolations(page)
  const response = await page.goto('/')
  expect(response?.headers()['content-security-policy-report-only']).toContain('; report-uri /api/v1/csp-reports')
  await expect(page.getByRole('heading', { level: 1 })).toBeVisible()

  const reported = page.waitForResponse((r) => r.url().endsWith('/api/v1/csp-reports') && r.request().method() === 'POST')
  await page.evaluate(() => {
    const probe = new Image()
    probe.src = 'http://127.0.0.1:9/csp-probe.png'
  })
  expect((await reported).status()).toBe(204)
  expect(violations.map((v) => v.directive)).toContain('img-src')
})

test('every page, the installed app and both PDF previews load without a violation', async ({ page, request, baseURL }, testInfo) => {
  const violations = await watchViolations(page)
  for (const path of ['/', '/questions', '/documents', '/documents?view=files', '/partners', '/filings', '/bank', '/calendar', '/alerts', '/settings']) {
    await page.goto(path)
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible()
  }
  // The service worker and the manifest of the installable app.
  await page.goto('/')
  expect(await page.evaluate(async () => (await navigator.serviceWorker.ready).active?.state)).toBe('activated')
  await expect(page.locator('link[rel="manifest"]')).toHaveAttribute('href', '/manifest.webmanifest')

  // A stored PDF, shown on its file page as an <object> of a blob: URL.
  const name = `csp-${Date.now()}.pdf`
  const upload = await request.post(`${baseURL}/api/v1/documents`, {
    headers: { authorization: `Bearer ${token}`, 'Idempotency-Key': crypto.randomUUID() },
    multipart: { files: { name, mimeType: 'application/pdf', buffer: pdf(name) } },
  })
  expect(upload.ok()).toBe(true)
  const documentId = ((await upload.json()) as { documentId?: string }[])[0]?.documentId
  expect(documentId).toBeTruthy()
  await page.goto(`/documents/file/${documentId}`)
  await expect(page.locator('object[type="application/pdf"]')).toHaveAttribute('data', /^blob:/)

  // The same PDF drawn by pdf.js (its worker, its rendered page images) next to an invoice.
  const invoice = invoiceDetailFixture({ documentId })
  await page.route(`**/api/v1/invoices/${invoice.id}`, (route) => route.fulfill({ json: invoice, headers: { etag: `"${invoice.version}"` } }))
  await page.goto(`/documents/invoice/${invoice.id}`)
  // A phone folds the document above the form.
  if (testInfo.project.name === 'mobile') await page.getByText('Show the original document').click()
  await expect(page.locator('img[src^="blob:"]').first()).toBeVisible()

  expect(violations).toEqual([])
})
