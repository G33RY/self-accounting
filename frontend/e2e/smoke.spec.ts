import { expect, test } from './test'
import type { Page, Route } from '@playwright/test'
import type { Filing, InvoiceDetail } from '@/api/types'
import { ID_PATTERN } from '@/lib/ids'
import { testId } from '@/test/ids'
import { invoiceDetailFixture, lineFixture } from '@/test/invoice'

/**
 * The app against a running backend with a taxpayer profile (frontend/README.md, "End-to-end smoke
 * test"). Each test chooses its language on the device, as the owner does in Settings, so the
 * server's shared language setting never decides what a test reads; the language switch itself is
 * checked against a stubbed write, so the server's setting stays as it is.
 */

type Language = 'en' | 'hu'

/** The device's own language choice, the one the app keeps in localStorage; a choice made during the test stands. */
async function chooseOnDevice(page: Page, language: Language) {
  await page.addInitScript((lang) => {
    if (localStorage.getItem('locale') === null) localStorage.setItem('locale', lang)
  }, language)
}

/** Only the server's paths: Vite serves the app's own modules under /src/api/, which must not match. */
function apiPath(path: string) {
  return (url: URL) => url.pathname === path
}

/** A minimal one-page PDF; the timestamp makes every run a new file, not a duplicate. */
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

const FILING_PAGE = new RegExp(`/filings/${ID_PATTERN}$`)

test('the dashboard loads in English when English is chosen', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  await page.goto('/')
  await expect(page.getByRole('heading', { level: 1, name: 'Overview' })).toBeVisible()
  await expect(page.locator('html')).toHaveAttribute('lang', 'en')
  await expect(page.getByText('Something went wrong')).toHaveCount(0)
})

test('the language switch turns the app Hungarian, tells the server and is remembered', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  // The server's setting is shared by every test; the write is checked, not sent.
  const puts: { body: unknown; ifMatch: string | undefined }[] = []
  await page.route(apiPath('/api/v1/settings'), async (route) => {
    const request = route.request()
    if (request.method() !== 'PUT') return route.fallback()
    puts.push({ body: request.postDataJSON(), ifMatch: request.headers()['if-match'] })
    await route.fulfill({ json: { ...request.postDataJSON(), managedFromSource: 'NONE', version: 2 } })
  })
  await page.goto('/settings')
  await expect(page.getByRole('heading', { level: 1, name: 'Settings' })).toBeVisible()
  await page.getByText('Magyar', { exact: true }).click()
  await expect.poll(() => puts.map((p) => p.body)).toEqual([{ language: 'hu' }])
  // The write is based on the settings' current version, like every conditional write.
  expect(puts[0]?.ifMatch).toMatch(/^"\d+"$/)
  await expect(page.locator('html')).toHaveAttribute('lang', 'hu')
  await expect(page.getByRole('heading', { level: 1, name: 'Beállítások' })).toBeVisible()
  await page.goto('/')
  await expect(page.getByRole('heading', { level: 1, name: 'Áttekintés' })).toBeVisible()
})

for (const [language, overview] of [
  ['hu', 'Áttekintés'],
  ['en', 'Overview'],
] as const) {
  test(`a device without its own choice starts in the server’s language (${language})`, async ({ page }) => {
    await page.route(apiPath('/api/v1/settings'), (route) =>
      route.request().method() === 'GET' ? route.fulfill({ json: { language, managedFromSource: 'NONE', version: 1 } }) : route.fallback(),
    )
    await page.goto('/')
    await expect(page.getByRole('heading', { level: 1, name: overview })).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('lang', language)
  })
}

test('old Hungarian addresses lead to the English ones', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  await page.goto('/bizonylatok?nezet=dokumentumok')
  await expect(page).toHaveURL(/\/documents\?view=files$/)
})

test('an uploaded PDF is stored and listed', async ({ page }, testInfo) => {
  await chooseOnDevice(page, 'en')
  const name = `smoke-${testInfo.project.name}-${Date.now()}.pdf`
  await page.goto('/documents/upload')
  await expect(page.getByRole('heading', { level: 1, name: 'Upload an invoice' })).toBeVisible()

  const chooser = page.waitForEvent('filechooser')
  await page.getByRole('button', { name: 'Choose a file' }).click()
  await (await chooser).setFiles({ name, mimeType: 'application/pdf', buffer: pdf(name) })

  const row = page.getByRole('listitem').filter({ hasText: name })
  await expect(row).toContainText('Saved, waiting to be read')

  await page.goto('/documents?view=files')
  await expect(page.getByText(name)).toBeVisible()
})

/**
 * An invented BinX "Tranzakció export": a top-up, a transfer and its fee sharing one id, and a card
 * purchase. The marker makes the ids and partner names new on every run, so the rows import as new.
 */
function binxExport(marker: string): Buffer {
  const lines = [
    'Konverziós számla száma,HU00 0000 0000 0000 0000 0000 0001',
    'E-pénz rendelkezési számla száma,00000000-00000000-00000002',
    'Időszak kezdete,2026.10.01',
    'Időszak vége,2026.12.28',
    'Devizanem,HUF',
    ',',
    'Értéknap,Könyvelés napja,Terhelés vagy jóváírás (T/J),Összeg,Tranzakció típusa,Tranzakciós kód,Partner neve,Partner bankszámlaszáma,Közlemény,Tranzakció azonosító',
    `2026.10.02,2026.10.02,J,200000,Azonnali forint átutalás jóváírása,CDPT,Example Owner ${marker},HU00 0000 0000 0000 0000 0000 0009,Feltöltés,${marker}-1`,
    `2026.10.05,2026.10.05,T,-120000,E-pénz visszaváltás azonnali forint átutalással,DMCT,Example Supplier ${marker} Kft,00000000-11111111-22222222,INV-2026-001,${marker}-2`,
    `2026.10.05,2026.10.05,T,-150,Tranzakciós díj,CHRG,Tranzakciós díj,,,${marker}-2`,
    `2026.10.09,2026.10.09,T,-4990,Vásárlás kártyával,CAPA,BARION *EXAMPLESHOP ${marker},"000000******0000 ",,${marker}-3`,
  ]
  return Buffer.from(`\uFEFF${lines.join('\r\n')}\r\n`, 'utf8')
}

test('a BinX export chosen on the bank page imports, and its rows and period are shown', async ({ page }, testInfo) => {
  // The owner's widths: a desktop at 1440 px and a phone at 375 px.
  await page.setViewportSize({ width: testInfo.project.name === 'mobile' ? 375 : 1440, height: 900 })
  await chooseOnDevice(page, 'en')
  const marker = `E2E${Date.now()}${testInfo.project.name === 'mobile' ? 'M' : 'D'}`
  const fileName = `BinX_tranzakcio_export_${marker}.csv`
  await page.goto('/bank')
  await expect(page.getByRole('heading', { level: 1, name: 'Bank' })).toBeVisible()

  const account = page.getByRole('combobox', { name: 'Bank account' })
  await account.click()
  const binx = page.getByRole('option', { name: 'BinX e-pénz (HUF)' })
  test.skip((await binx.count()) === 0, 'The backend has no BinX account (BANK_ACCOUNTS_FILE).')
  await binx.click()
  await expect(page.getByText('In BinX: Tranzakció export (CSV).')).toBeVisible()

  await page.getByLabel('CSV file', { exact: true }).setInputFiles({ name: fileName, mimeType: 'text/csv', buffer: binxExport(marker) })
  await page.getByRole('button', { name: 'Import', exact: true }).click()

  const result = page.locator('[aria-live="polite"]').filter({ has: page.getByRole('heading', { name: 'Imported' }) })
  await expect(result).toContainText('New transactions4')
  await expect(result).toContainText('Period1 Oct – 28 Dec')

  const history = page.getByRole('listitem').filter({ hasText: fileName })
  await expect(history).toContainText('BinX e-pénz')
  await expect(history).toContainText('Covers 1 Oct – 28 Dec')

  for (const partner of [`Example Owner ${marker}`, `Example Supplier ${marker} Kft`, `BARION *EXAMPLESHOP ${marker}`]) {
    await expect(page.getByText(partner, { exact: true })).toBeVisible()
  }
})

test('importing on the bank page with nothing chosen says what to choose', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  await page.goto('/bank')
  const account = page.getByRole('combobox', { name: 'Bank account' })
  await expect(account).toBeVisible()
  test.skip(!(await account.textContent())?.includes('Choose…'), 'With one account the page chooses it itself.')
  await page.getByRole('button', { name: 'Import', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('Choose the bank account.')
})

/**
 * The filings page once it has loaded, so a link that is missing is missing from the backend's data,
 * not still on its way: the list (or its empty state) and the profile the guide's link follows.
 */
async function openFilings(page: Page) {
  await page.goto('/filings')
  await expect(page.getByRole('heading', { level: 1, name: 'Tax returns' })).toBeVisible()
  const filing = page.locator('a[href^="/filings/"]:not([href^="/filings/annual-income-tax/"])').first()
  await expect(filing.or(page.getByText('No tax returns yet'))).toBeVisible()
  await page.waitForLoadState('networkidle')
  return { filing, guide: page.locator('a[href^="/filings/annual-income-tax/"]') }
}

test('a filing opens with its rows and versions', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  const { filing } = await openFilings(page)
  test.skip((await filing.count()) === 0, 'The backend has no filings yet.')
  await filing.click()
  await expect(page).toHaveURL(FILING_PAGE)
  await expect(page.getByRole('heading', { level: 2, name: 'Versions' })).toBeVisible()
})

test('an approved filing shows how to file it, with the XML or the reason there is none', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  const response = await page.request.get('/api/v1/filings', { headers: { 'Accept-Language': 'en' } })
  expect(response.ok()).toBe(true)
  const filings = (await response.json()) as Filing[]
  const approved = filings.find((f) => f.state === 'APPROVED')
  test.skip(!approved, 'The backend has no approved filing.')
  await page.goto(`/filings/${approved?.id}`)
  await expect(page.getByRole('heading', { level: 2, name: 'How to file it' })).toBeVisible()
  const xml = page.getByRole('region', { name: 'File for ÁNYK' })
  await expect(xml.getByRole('button', { name: 'Download the XML for ÁNYK' }).or(xml.locator('p').filter({ hasText: /\S/ })).first()).toBeVisible()
  // The receipt number is required: an empty one is refused here, before the server is asked.
  await page.getByRole('button', { name: 'I have filed it' }).click()
  await expect(page.getByText('Enter the receipt number (érkeztetési szám) NAV gave.')).toBeVisible()
  await expect(page.getByLabel('Receipt number (érkeztetési szám)')).toBeFocused()
})

test('the annual income tax guide opens from the filings page', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  const { guide } = await openFilings(page)
  // Filings links the guide only once the business's first year has ended (frontend/README.md).
  test.skip((await guide.count()) === 0, 'The business has no finished year yet.')
  await guide.click()
  await expect(page).toHaveURL(/\/filings\/annual-income-tax\/\d{4}$/)
  await expect(page.getByRole('heading', { level: 1, name: /Annual personal income tax return \(SZJA\), \d{4}/ })).toBeVisible()
  // The year's figures load: the guide says where to file, not "Could not load".
  await expect(page.getByRole('region', { name: 'Figures for e-SZJA' }).getByText('Where to file:')).toBeVisible()
})

/**
 * The review page against a stubbed invoice, so it does not depend on Claude having read anything:
 * an AI-read invoice with one failed check, edited and saved. Invented data.
 */
const INVOICE_ID = testId(990001)
const AFFECTED_FILING_ID = testId(41)

const invoice: InvoiceDetail = invoiceDetailFixture({
  id: INVOICE_ID,
  invoiceNumber: 'SMOKE-1',
  supplierName: 'Example Supplier Kft.',
  supplierTaxNumber: '12345678-2-41',
  fieldSources: { supplierTaxNumber: 'CLAUDE' },
  lines: [lineFixture()],
  provenance: {
    supplierTaxNumber: { value: '12345678-2-41', source: 'CLAUDE', confidence: 0.4, navValue: '87654321-2-41' },
    'lines[0].netAmount': { value: '10000', source: 'CLAUDE', confidence: 0.95 },
  },
  checks: [
    {
      field: 'supplierTaxNumber',
      code: 'HU_TAX_NUMBER_CHECKSUM',
      level: 'BLOCKING',
      blocking: true,
      key: 'check.invoice.HU_TAX_NUMBER_CHECKSUM',
      params: { value: '12345678-2-41' },
      message: 'The tax number’s check digit is wrong.',
    },
  ],
})

const EMPTY_PAGE = { items: [], nextCursor: null }

/** Answers the invoice's own calls; the rest of the page (reference lists, settings) comes from the backend. */
async function stubInvoice(page: Page): Promise<{ patches: unknown[]; confirms: unknown[]; ifMatches: (string | undefined)[] }> {
  const patches: unknown[] = []
  const confirms: unknown[] = []
  const ifMatches: (string | undefined)[] = []
  let current: InvoiceDetail = { ...invoice }
  const answer = (route: Route) => route.fulfill({ json: current, headers: { ETag: `"${current.version}"` } })
  await page.route(apiPath(`/api/v1/invoices/${INVOICE_ID}`), async (route) => {
    if (route.request().method() === 'PATCH') {
      const body = route.request().postDataJSON() as Partial<InvoiceDetail>
      patches.push(body)
      ifMatches.push(route.request().headers()['if-match'])
      current = {
        ...current,
        ...body,
        version: current.version + 1,
        checks: [],
        filingImpact: [
          {
            outcome: 'SELF_REVISION_NEEDED',
            filingId: AFFECTED_FILING_ID,
            alertId: testId(9),
            label: 'VAT return (65), Q4 2026',
            message: 'The submitted return differs.',
          },
        ],
      }
    }
    await answer(route)
  })
  await page.route(apiPath(`/api/v1/invoices/${INVOICE_ID}/confirm`), async (route) => {
    confirms.push(route.request().postDataJSON())
    ifMatches.push(route.request().headers()['if-match'])
    current = {
      ...current,
      version: current.version + 1,
      status: 'CONFIRMED',
      classificationStatus: 'CONFIRMED',
      verification: 'OWNER_VERIFIED',
      filingImpact: [],
    }
    await answer(route)
  })
  await page.route(apiPath('/api/v1/audit-log'), (route) => route.fulfill({ json: EMPTY_PAGE }))
  // The supplier's tax number is looked up among the partners when it changes: none holds it here.
  await page.route(apiPath('/api/v1/partners'), (route) => route.fulfill({ json: EMPTY_PAGE }))
  return { patches, confirms, ifMatches }
}

test('an AI-read invoice is reviewed, corrected and saved', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  const { patches, confirms, ifMatches } = await stubInvoice(page)
  await page.goto(`/documents/invoice/${INVOICE_ID}`)

  await expect(page.getByRole('heading', { level: 1, name: 'Example Supplier Kft.' })).toBeVisible()
  await expect(page.getByText('AI-read · unchecked').first()).toBeVisible()
  await expect(page.getByText('The tax number’s check digit is wrong.').first()).toBeVisible()
  // A blocking check stops a plain confirmation until it is fixed.
  await expect(page.getByRole('button', { name: 'I checked it, it is correct' })).toBeDisabled()

  // A sum that does not add up is pointed out while typing.
  const gross = page.locator('#f-grossAmount')
  await gross.fill('13000')
  await expect(page.getByText('Net + VAT = HUF 12,700, not HUF 13,000.')).toBeVisible()
  await gross.fill('12700')

  // NAV's differing value can be taken over with one click.
  await page.getByRole('button', { name: 'Use the NAV value' }).first().click()
  await expect(page.locator('#f-supplierTaxNumber')).toHaveValue('87654321-2-41')

  await page.getByRole('group', { name: 'Invoice actions' }).getByRole('button', { name: 'Save', exact: true }).click()
  await expect(page.getByText('Changes saved.')).toBeVisible()
  expect(patches).toEqual([{ supplierTaxNumber: '87654321-2-41' }])
  // The save answer names the returns it affected.
  await expect(page.getByText('Self-revision needed: VAT return (65), Q4 2026')).toBeVisible()
  await expect(page.getByRole('link', { name: 'Open the tax return' })).toHaveAttribute('href', `/filings/${AFFECTED_FILING_ID}`)
  await expect(page.getByRole('button', { name: 'I checked it, it is correct' })).toBeEnabled()

  await page.getByRole('button', { name: 'I checked it, it is correct' }).click()
  await expect(page.getByText('Invoice confirmed.')).toBeVisible()
  expect(confirms).toEqual([{ override: false }])
  // Each write is based on the version the page last read.
  expect(ifMatches).toEqual([`"${invoice.version}"`, `"${invoice.version + 1}"`])
  await expect(page.getByText('Checked', { exact: true }).first()).toBeVisible()
})

test('an invoice with a failed check is confirmed with a reason', async ({ page }) => {
  await chooseOnDevice(page, 'en')
  const { confirms } = await stubInvoice(page)
  await page.goto(`/documents/invoice/${INVOICE_ID}`)
  // The way past a failing check sits in the check card, next to the problem.
  await page.getByRole('button', { name: 'confirm with a reason', exact: true }).click()
  await page.getByRole('button', { name: 'Confirm with this reason' }).click()
  await expect(page.getByText('Write the reason.')).toBeVisible()
  await page.getByLabel('Reason').fill('The supplier’s tax number is printed like this on every invoice.')
  await page.getByRole('button', { name: 'Confirm with this reason' }).click()
  await expect(page.getByText('Invoice confirmed.')).toBeVisible()
  expect(confirms).toEqual([{ override: true, reason: 'The supplier’s tax number is printed like this on every invoice.' }])
})
