import { expect, test } from './test'
import type { Page } from '@playwright/test'
import type { Filing } from '@/api/types'

/**
 * The tax returns list in a real browser, with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/filings-list.spec.ts --project=mobile`). Every figure is invented.
 */

type Language = 'en' | 'hu'

/** One return of each kind for November 2026, each in a state whose chip is long. */
function filing(n: number, kind: Filing['kind'], state: Filing['state'], form: string | null): Filing {
  return {
    id: `0190a4b2-7c00-7000-8000-00000000080${n}`,
    kind,
    label: kind,
    state,
    version: 2,
    rowVersion: 3,
    required: true,
    periodStart: '2026-11-01',
    periodEnd: '2026-11-30',
    deadline: '2026-12-20',
    createdAt: '2026-12-29T01:53:00Z',
    updatedAt: '2026-12-29T01:53:00Z',
    inputsHash: 'h1',
    resultHash: 'h2',
    inputInvoiceIds: [],
    issues: [],
    payments: [],
    provisionalInputs: ['MNB_RATE'],
    payableHuf: { amount: '1254000', currency: 'HUF' },
    result: form ? { form } : {},
  }
}

const filings = [
  filing(1, 'VAT_RETURN', 'AWAITING_APPROVAL', '2665'),
  filing(2, 'CONTRIBUTIONS_2658', 'AWAITING_APPROVAL', '2658'),
  filing(3, 'HIPA', 'BLOCKED', null),
]

async function serve(page: Page, language: Language) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (path === '/api/v1/filings') return route.fulfill({ json: filings })
    if (path === '/api/v1/filings/shadow') return route.fulfill({ json: { comparisons: [] } })
    if (path === '/api/v1/profile') {
      // No profile saved yet.
      return route.fulfill({ status: 204 })
    }
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

for (const language of ['en', 'hu'] as const) {
  test(`every return's name on the list wraps only between words on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    await page.goto('/filings')
    const titles = page.locator('main .row-title')
    await expect(titles).toHaveCount(3)

    // Each word of each title (a run between spaces, no-break spaces included), and how many lines it takes.
    const broken = await titles.evaluateAll((all) =>
      all.flatMap((title) => {
        const out: string[] = []
        const walker = document.createTreeWalker(title, NodeFilter.SHOW_TEXT)
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          for (const m of (node.textContent ?? '').matchAll(/[^\s\u00A0]+/g)) {
            const range = document.createRange()
            range.setStart(node, m.index)
            range.setEnd(node, m.index + m[0].length)
            if (new Set([...range.getClientRects()].filter((r) => r.width > 0).map((r) => Math.round(r.top))).size > 1) out.push(m[0])
          }
        }
        return out
      }),
    )
    expect(broken).toEqual([])
  })

  test(`the dot before a return's name never ends a line on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    await page.goto('/filings')
    const titles = page.locator('main .row-title')
    await expect(titles).toHaveCount(3)

    // The line of the "·" and of the first letter of the name after it.
    const parted = await titles.evaluateAll((all) =>
      all.flatMap((title) => {
        const walker = document.createTreeWalker(title, NodeFilter.SHOW_TEXT)
        const chars: { c: string; top: number }[] = []
        for (let node = walker.nextNode(); node; node = walker.nextNode()) {
          for (let i = 0; i < (node.textContent ?? '').length; i++) {
            const range = document.createRange()
            range.setStart(node, i)
            range.setEnd(node, i + 1)
            const r = range.getBoundingClientRect()
            if (r.width > 0) chars.push({ c: node.textContent![i]!, top: Math.round(r.top) })
          }
        }
        const dot = chars.findIndex((c) => c.c === '·')
        const next = chars.slice(dot + 1).find((c) => c.c.trim())
        return dot >= 0 && next && next.top !== chars[dot]!.top ? [title.textContent?.trim() ?? ''] : []
      }),
    )
    expect(parted).toEqual([])
  })
}

for (const language of ['en', 'hu'] as const) {
  const failed = language === 'en' ? 'This page could not be loaded. Check the connection, then try again.' : 'Az oldal nem töltődött be. Ellenőrizd a kapcsolatot, majd próbáld újra.'
  const retry = language === 'en' ? 'Try again' : 'Újrapróbálom'
  const title = language === 'en' ? 'Tax returns' : 'Bevallások'

  test(`a tax returns page whose code does not arrive says so and loads on a retry, on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    // The page's own code (a lazily loaded chunk) does not arrive: a dropped connection, or a deploy
    // replaced it since this tab loaded the app.
    let reachable = false
    await page.route(/FilingsView/, (route) => (reachable ? route.continue() : route.abort()))
    await page.goto('/filings')

    await expect(page.locator('main [role="alert"]')).toHaveText(failed)
    reachable = true
    await page.locator('main').getByRole('button', { name: retry }).click()
    await expect(page.getByRole('heading', { name: title, level: 1 })).toBeVisible()
  })

  test(`opening the tax returns from More while their code does not arrive says so, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    await page.goto('/more')
    await page.route(/FilingsView/, (route) => route.abort())
    await page.locator('main').getByRole('link', { name: title }).click()

    await expect(page.locator('main [role="alert"]')).toHaveText(failed)
  })
}
