import { expect, test } from './test'
import type { Page } from '@playwright/test'

/**
 * The log on the settings page, with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/settings-log.spec.ts`). Every name, number and id is invented.
 */

type Language = 'en' | 'hu'

const text = (message: string) => ({ key: 'test', params: {}, message })

/** A storno invoice's confirmation, whose detail links its original invoice, and an owner's edit. */
const entries = (language: Language) => [
  {
    id: '0190a4b2-7c00-7000-8000-000000000a01',
    at: '2026-12-28T09:15:00Z',
    actor: 'system',
    action: 'INVOICE_CONFIRMED',
    subjectType: 'invoice',
    subjectId: '0190a4b2-7c00-7000-8000-000000000b02',
    details: '{}',
    actorLabel: text(language === 'en' ? 'The app' : 'Az alkalmazás'),
    actionLabel: text(language === 'en' ? 'Storno invoice confirmed: it reverses its original exactly' : 'Stornószámla megerősítve: pontosan visszafordítja az eredetit'),
    subjectLabel: text(language === 'en' ? 'Invoice SZ-2026-0705-S, Example Supplier Kft' : 'SZ-2026-0705-S számla, Example Supplier Kft'),
    detailLines: [
      {
        text: text(language === 'en' ? 'Original invoice: Invoice SZ-2026-0705, Example Supplier Kft' : 'Eredeti számla: SZ-2026-0705 számla, Example Supplier Kft'),
        link: { type: 'invoice', id: '0190a4b2-7c00-7000-8000-000000000b01' },
      },
    ],
  },
  {
    id: '0190a4b2-7c00-7000-8000-000000000a02',
    at: '2026-12-27T18:40:00Z',
    actor: 'owner@example.test',
    action: 'PROFILE_CHANGED',
    subjectType: null,
    subjectId: null,
    details: '{}',
    actorLabel: text('owner@example.test'),
    actionLabel: text(language === 'en' ? 'Profile changed' : 'Profil módosítva'),
    subjectLabel: null,
    detailLines: [],
  },
]

async function serve(page: Page, language: Language) {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (path === '/api/v1/audit-log') return route.fulfill({ json: { items: entries(language), nextCursor: null } })
    if (path === '/api/v1/profile') {
      // No profile saved yet.
      return route.fulfill({ status: 204 })
    }
    if (path === '/api/v1/profile/history') return route.fulfill({ json: [] })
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

/** Each cell of the log: its text, the lines it takes, and whether any of it lies outside what its scrolling box shows. */
function logCells(page: Page) {
  return page.locator('#log tbody tr').evaluateAll((rows) =>
    rows.flatMap((row) =>
      [...row.children].map((cell) => {
        const r = cell.getBoundingClientRect()
        let clip = { left: 0, right: document.documentElement.clientWidth }
        for (let el = cell.parentElement; el; el = el.parentElement) {
          if (getComputedStyle(el).overflowX === 'visible') continue
          const c = el.getBoundingClientRect()
          clip = { left: Math.max(clip.left, c.left), right: Math.min(clip.right, c.right) }
        }
        const range = document.createRange()
        range.selectNodeContents(cell)
        const lines = new Set([...range.getClientRects()].filter((c) => c.width > 0).map((c) => Math.round(c.bottom))).size
        return { text: cell.textContent?.trim() ?? '', lines, cut: r.width > 0 && (r.left < clip.left - 0.5 || r.right > clip.right + 0.5) }
      }),
    ),
  )
}

for (const language of ['en', 'hu'] as const) {
  const name = language === 'en' ? 'English' : 'Hungarian'
  const original = language === 'en' ? 'Original invoice: Invoice SZ-2026-0705' : 'Eredeti számla: SZ-2026-0705 számla'
  const who = language === 'en' ? 'The app' : 'Az alkalmazás'

  test(`every part of a log entry shows whole on a 375 px phone, its link to the original invoice included, in ${name}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    await page.goto('/settings')
    const link = page.locator('#log').getByRole('link', { name: original })
    await expect(link).toHaveCount(1)

    const cells = await logCells(page)
    expect(cells.filter((c) => c.cut).map((c) => c.text)).toEqual([])
    expect(cells.filter((c) => c.text === who || c.text === 'owner@example.test').map((c) => c.lines)).toEqual([1, 1])
    const box = (await link.boundingBox())!
    expect(box.x + box.width).toBeLessThanOrEqual(375)
  })

  test(`who made a log entry reads on one line at 1440 px, an email address included, in ${name}`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 900 })
    await serve(page, language)
    await page.goto('/settings')
    await expect(page.locator('#log').getByRole('link', { name: original })).toHaveCount(1)

    const cells = await logCells(page)
    expect(cells.filter((c) => c.text === who || c.text === 'owner@example.test').map((c) => c.lines)).toEqual([1, 1])
  })
}

test('a log detail that starts with a field name ("what it bills: – → One supply") shows it with a capital letter', async ({ page }) => {
  await serve(page, 'en')
  await page.goto('/settings')
  const line = page.locator('#log .details li', { hasText: 'Original invoice' })
  await expect(line).toHaveCount(1)

  const firstLetter = await line.evaluate((li) => getComputedStyle(li, '::first-letter').textTransform)
  expect(firstLetter).toBe('uppercase')
})
