import { expect, test } from './test'
import type { Page } from '@playwright/test'

/**
 * The bank page on a 375 px phone, with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/bank-page.spec.ts --project=mobile`). Every account, file name and
 * amount is invented.
 */

type Language = 'en' | 'hu'

const revolut = { id: '0190a4b2-7c00-7000-8000-000000000401', code: 'revolut-pro-huf', bank: 'Revolut', name: 'Revolut Pro (HUF)', currency: 'HUF', statements: 'MONTHLY' }
const binx = { id: '0190a4b2-7c00-7000-8000-000000000402', code: 'binx-huf', bank: 'BinX', name: 'BinX e-pénz', currency: 'HUF', statements: 'QUARTERLY' }

/** Imports with long file names as the banks write them. */
const imports = [
  ['BinX_Tranzakcio_export_HU12345678901234567890123456_20261001_20261226.csv', binx.id, '2026-10-01', '2026-12-26'],
  ['account-statement_2026-11-01_2026-11-30_en-gb_a1b2c3d4e5f6.csv', revolut.id, null, null],
].map(([fileName, bankAccountId, periodStart, periodEnd], i) => ({
  id: `0190a4b2-7c00-7000-8000-00000000041${i}`,
  bankAccountId,
  fileName,
  status: 'IMPORTED',
  rowsNew: 4,
  rowsDuplicate: 0,
  firstBookedAt: '2026-10-02T00:00:00',
  lastBookedAt: '2026-10-09T00:00:00',
  periodStart,
  periodEnd,
  importedAt: '2026-12-27T09:00:00Z',
  importedBy: 'owner@localhost',
  issues: [],
  skipped: [],
}))

const transactions = [1, 2, 3].map((n) => ({
  id: `0190a4b2-7c00-7000-8000-00000000042${n}`,
  amount: { amount: '-12700', currency: 'HUF' },
  balance: null,
  bank: 'Revolut',
  bankAccountId: revolut.id,
  bankImportId: imports[1]!.id,
  bankReference: null,
  bookedAt: `2026-12-0${n}`,
  category: null,
  classificationReasons: [],
  classificationStatus: 'UNCLASSIFIED',
  counterparty: 'Example Supplier Kft',
  counterpartyAccount: null,
  dedupeKey: `k${n}`,
  description: 'Card payment',
  explainedNetHuf: null,
  explanation: null,
  fee: { amount: '0', currency: 'HUF' },
  invoiceId: null,
  isCredit: false,
  note: null,
  partnerLink: null,
  product: 'CURRENT',
  startedAt: `2026-12-0${n}T10:00:00Z`,
  taxType: null,
  type: 'CARD_PAYMENT',
  version: 1,
}))

async function serve(page: Page, language: Language, earlier = imports) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (path === '/api/v1/bank-accounts') return route.fulfill({ json: [revolut, binx] })
    if (path === '/api/v1/bank-imports') return route.fulfill({ json: earlier })
    if (path === '/api/v1/bank-transactions') return route.fulfill({ json: { items: transactions, nextCursor: null } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

for (const language of ['en', 'hu'] as const) {
  test.describe(`the bank page on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, () => {
    test.use({ viewport: { width: 375, height: 667 } })

    test('breaks a long file name only between its parts, never inside a word or number', async ({ page }) => {
      await serve(page, language)
      await page.goto('/bank')
      const names = page.locator('section[aria-labelledby="history-title"] .row-title')
      await expect(names).toHaveCount(2)

      // Each place a name moves to a new line, with the characters on both sides of it.
      const breaks = await names.evaluateAll((all) =>
        all.flatMap((name) => {
          const text = name.textContent ?? ''
          const walker = document.createTreeWalker(name, NodeFilter.SHOW_TEXT)
          const tops: number[] = []
          for (let node = walker.nextNode(); node; node = walker.nextNode()) {
            for (let i = 0; i < (node.textContent ?? '').length; i++) {
              const range = document.createRange()
              range.setStart(node, i)
              range.setEnd(node, i + 1)
              tops.push(Math.round(range.getBoundingClientRect().top))
            }
          }
          return tops.flatMap((top, i) => (i > 0 && top > tops[i - 1]! ? [text.slice(Math.max(0, i - 3), i) + '|' + text.slice(i, i + 3)] : []))
        }),
      )
      expect(breaks.length).toBeGreaterThan(0)
      expect(breaks.filter((b) => /[\p{L}\p{N}]\|[\p{L}\p{N}]/u.test(b))).toEqual([])
    })

    for (const width of [375, 1440]) {
      test(`keeps each date of a file name whole, at ${width} px`, async ({ page }) => {
        await page.setViewportSize({ width, height: 900 })
        await serve(page, language)
        await page.goto('/bank')
        const names = page.locator('section[aria-labelledby="history-title"] .row-title')
        await expect(names).toHaveCount(2)

        const split = await names.evaluateAll((all) =>
          all.flatMap((name) => {
            const out: string[] = []
            const walker = document.createTreeWalker(name, NodeFilter.SHOW_TEXT)
            const chars: { c: string; top: number }[] = []
            for (let node = walker.nextNode(); node; node = walker.nextNode()) {
              for (let i = 0; i < (node.textContent ?? '').length; i++) {
                const range = document.createRange()
                range.setStart(node, i)
                range.setEnd(node, i + 1)
                chars.push({ c: node.textContent![i]!, top: Math.round(range.getBoundingClientRect().top) })
              }
            }
            const text = chars.map((c) => c.c).join('')
            for (const m of text.matchAll(/\d{4}-\d{2}-\d{2}|\d{8}/g)) {
              if (new Set(chars.slice(m.index, m.index + m[0].length).map((c) => c.top)).size > 1) out.push(m[0])
            }
            return out
          }),
        )
        expect(split).toEqual([])
      })
    }

    test('keeps the account filter above the bars at the bottom when the keyboard moves to it', async ({ page }) => {
      // Before the first import the filter sits low on the first screen, where the tab bar is.
      await serve(page, language, [])
      await page.goto('/bank')
      await expect(page.locator('.tx')).toHaveCount(3)
      const importButton = page.getByRole('button', { name: language === 'en' ? 'Import' : 'Importálás', exact: true })
      await importButton.focus()
      await page.evaluate(() => window.scrollTo(0, 0))

      // Tab from the import button to the account filter, then to "Only uncategorised".
      const covered: string[] = []
      for (const expected of ['tx-account', 'checkbox']) {
        await page.keyboard.press('Tab')
        covered.push(
          ...(await page.evaluate((name) => {
            const el = document.activeElement as HTMLElement
            const r = el.getBoundingClientRect()
            const which = el.id || el.getAttribute('type')
            if (which !== name) return [`the focus went to ${which}, not ${name}`]
            return [...document.querySelectorAll<HTMLElement>('[data-bottom-bar]')]
              .map((bar) => bar.getBoundingClientRect())
              .filter((bar) => bar.height > 0 && bar.top < r.bottom && bar.bottom > r.top)
              .map((bar) => `${which}: ${Math.round(r.bottom - bar.top)} px under a bar`)
          }, expected)),
        )
      }
      expect(covered).toEqual([])
    })

    test("says what an import with nothing chosen misses the way the app's other errors do", async ({ page }) => {
      await serve(page, language)
      await page.goto('/bank')
      await page.getByRole('button', { name: language === 'en' ? 'Import' : 'Importálás', exact: true }).click()
      const error = page.getByRole('alert')
      await expect(error).toHaveText(language === 'en' ? 'Choose the bank account.' : 'Válaszd ki a bankszámlát.')

      // The app's error notice (as on the tax returns list when a recalculation fails), side by side.
      const [shown, notice] = await error.evaluate((el) => {
        const reference = document.createElement('p')
        reference.className = 'notice notice-danger'
        reference.textContent = 'x'
        el.parentElement!.append(reference)
        const look = (e: Element) => {
          const s = getComputedStyle(e)
          return { fontSize: s.fontSize, color: s.color, background: s.backgroundColor, padding: s.padding }
        }
        const out = [look(el), look(reference)]
        reference.remove()
        return out
      })
      expect(shown).toEqual(notice)
    })
  })
}

// The owner's words: the × on the save message is a small touch target, and at 1440 the message covers the bottom of "Earlier imports".
for (const width of [1440, 375]) {
  test(`the import's save message has a full-size ×${width > 900 ? ' and covers nothing on the bank page' : ''}, at ${width} px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    await serve(page, 'en')
    await page.route(
      (url) => url.pathname === '/api/v1/bank-imports',
      (route) => (route.request().method() === 'POST' ? route.fulfill({ json: { ...imports[1], id: '0190a4b2-7c00-7000-8000-000000000419', fileName: 'statement.csv' } }) : route.fallback()),
    )
    await page.goto('/bank')
    await page.getByRole('combobox', { name: 'Bank account' }).click()
    await page.getByRole('option', { name: 'Revolut Pro (HUF)' }).click()
    await page.getByLabel('CSV file', { exact: true }).setInputFiles({ name: 'statement.csv', mimeType: 'text/csv', buffer: Buffer.from('Date,Amount\n') })
    await page.getByRole('button', { name: 'Import', exact: true }).click()
    const toast = page.locator('.toast', { hasText: '4 new transactions imported.' })
    await expect(toast).toBeVisible()

    const close = await toast.getByRole('button', { name: 'Close notification' }).boundingBox()
    expect.soft(close!.width).toBeGreaterThanOrEqual(44)
    expect.soft(close!.height).toBeGreaterThanOrEqual(44)

    // Wherever the page is scrolled, nothing of it is under the message. A phone has no free space for it: it sits above the tab bar.
    if (width < 900) return
    // Wide enough that a longer note reads in a few lines, not a narrow column.
    expect.soft((await toast.boundingBox())!.width).toBeGreaterThanOrEqual(300)
    for (const scroll of ['top', 'bottom'] as const) {
      await page.evaluate((s) => window.scrollTo(0, s === 'top' ? 0 : document.documentElement.scrollHeight), scroll)
      await page.waitForTimeout(100)
      const covered = await toast.evaluate((el) => {
        const t = el.getBoundingClientRect()
        return [...document.querySelectorAll<HTMLElement>('main h2, main p, main button, main a, main li, main dt, main dd, main input, main select, main label')]
          .filter((e) => e.getClientRects().length > 0)
          .map((e) => ({ e, r: e.getBoundingClientRect() }))
          .filter(({ r }) => r.height > 0 && r.top < t.bottom && r.bottom > t.top && r.left < t.right && r.right > t.left)
          .map(({ e }) => `${e.tagName.toLowerCase()} "${(e.textContent ?? '').trim().slice(0, 40)}"`)
      })
      expect.soft(covered, `scrolled to the ${scroll}`).toEqual([])
    }
  })
}

// Reported once, not confirmed: a mouse click on Save in the row editor did nothing after the category was picked with the mouse.
for (const width of [1440, 375]) {
  test(`a category picked with the mouse is saved by one mouse click on Save, at ${width} px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    await serve(page, 'en')
    const saved: unknown[] = []
    await page.route(
      (url) => url.pathname === `/api/v1/bank-transactions/${transactions[0]!.id}`,
      async (route) => {
        if (route.request().method() !== 'PATCH') return route.fallback()
        saved.push(route.request().postDataJSON())
        return route.fulfill({ json: { ...transactions[0], category: 'BUSINESS_EXPENSE', classificationStatus: 'CONFIRMED', version: 2 } })
      },
    )
    await page.goto('/bank')
    const editor = page.locator(`[id="tx-${transactions[0]!.id}-editor"]`)
    await page.locator(`[id="tx-${transactions[0]!.id}-btn"]`).click()
    await editor.getByRole('combobox', { name: 'Category' }).click()
    await page.getByRole('option', { name: 'Business expense', exact: true }).click()
    await editor.getByRole('button', { name: 'Save', exact: true }).click()

    await expect.poll(() => saved.length).toBe(1)
    expect(saved[0]).toMatchObject({ category: 'BUSINESS_EXPENSE' })
  })
}
