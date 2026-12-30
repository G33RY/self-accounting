import { expect, test } from '@playwright/test'

/**
 * The alerts page with the API answered here: no backend is needed
 * (`pnpm exec playwright test e2e/alerts-page.spec.ts`). Every figure and name is invented.
 */

const alert = (n: number, message: string) => ({
  id: `0190a4b2-7c00-7000-8000-00000000091${n}`,
  code: 'BANK_STATEMENT_MISSING',
  severity: 'WARNING',
  text: { key: 'signal.BANK_STATEMENT_MISSING', params: {}, message },
  details: [],
  subjectType: null,
  subjectId: null,
  createdAt: '2026-12-21T07:00:00Z',
  ackedAt: null,
  ackedBy: null,
})

test('acknowledging an alert sends it to the server, takes it off the list and says so', async ({ page }) => {
  const open = [alert(1, 'The November 2026 statement of Example Bank is missing.'), alert(2, 'The October 2026 statement of Example Bank is missing.')]
  const acked: string[] = []
  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const url = new URL(route.request().url())
      const ack = /^\/api\/v1\/alerts\/([^/]+)\/ack$/.exec(url.pathname)
      if (ack && route.request().method() === 'POST') {
        acked.push(ack[1]!)
        return route.fulfill({ json: { ...open.find((a) => a.id === ack[1])!, ackedAt: '2026-12-29T10:00:00Z', ackedBy: 'owner@example.test' } })
      }
      if (url.pathname === '/api/v1/alerts') return route.fulfill({ json: { items: open.filter((a) => !acked.includes(a.id)), nextCursor: null } })
      if (url.pathname === '/api/v1/settings') return route.fulfill({ json: { language: 'en', version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    },
  )
  await page.goto('/alerts')
  const first = page.locator('.alert', { hasText: 'November 2026 statement' })
  await expect(first).toBeVisible()

  await first.getByRole('button', { name: 'Acknowledge' }).click()

  await expect.poll(() => acked).toEqual([open[0]!.id])
  await expect(first).toHaveCount(0)
  await expect(page.locator('.toast')).toBeVisible()
  await expect(page.locator('.alert', { hasText: 'October 2026 statement' })).toBeVisible()
})
