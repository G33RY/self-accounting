import { expect, test, type Page } from '@playwright/test'
import type { ReferenceLists } from '@/api/types'
import { invoiceDetailFixture } from '@/test/invoice'

/**
 * How pages lay out on small phones, with the API answered here: no backend is needed, so this runs
 * on its own (`pnpm exec playwright test e2e/layout.spec.ts --project=mobile`).
 */

/** Just enough of `GET /api/v1/reference` for the invoice page; invented where it does not matter. */
const reference = {
  currencies: [{ code: 'HUF', decimals: 0, mnbQuoted: true, group: 'COMMON' }],
  countries: [
    { code: 'HU', eu: true, group: 'HOME' },
    { code: 'IE', eu: true, group: 'EU' },
  ],
  vatRates: { options: [{ kind: 'RATE', value: '0.27' }, { kind: 'NO_RATE' }], source: 'Áfa tv. 82. §', certainty: 'CONFIRMED' },
  costRatios: [],
  vatTreatments: { INBOUND: ['DOMESTIC_PURCHASE', 'EU_SERVICE_PURCHASE'], OUTBOUND: ['DOMESTIC_SALE'] },
  fxRateSources: ['MNB', 'INVOICE'],
  activityCodes: { url: '/api/v1/reference/activity-codes', edition: "TEÁOR'25", asOf: '2025-01-01', source: 'KSH' },
  settlements: { url: '/api/v1/reference/settlements', edition: 'KSH Helységnévtár', asOf: '2026-01-01', source: 'KSH' },
} as unknown as ReferenceLists

/** An invented Irish provider's usage invoice billing October, so the billed period's dates show. */
const invoice = invoiceDetailFixture({
  supplierName: 'Example Cloud Ltd',
  supplierCountry: 'IE',
  billingKind: 'PERIODIC',
  billingPeriodStart: '2026-10-01',
  billingPeriodEnd: '2026-10-31',
  paymentDueDate: '2026-12-05',
  supplyDate: { date: '2026-12-05', rule: 'PERIOD_DUE_DATE', blocking: false, dueOnIssue: false, message: '2026-12-05: the due date' },
})

/** Answers the API the way the server would for this invoice; lists are empty. */
async function serve(page: Page, language: 'en' | 'hu') {
  await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
  // Vite serves the app's own modules under /src/api/; only the server's paths start with /api/.
  await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
    const url = new URL(route.request().url())
    const method = route.request().method()
    if (method === 'PATCH' && url.pathname === `/api/v1/invoices/${invoice.id}`) return route.fulfill({ json: invoice })
    if (url.pathname === `/api/v1/invoices/${invoice.id}`) return route.fulfill({ json: invoice })
    if (url.pathname === '/api/v1/reference') return route.fulfill({ json: reference })
    if (url.pathname === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
    if (url.pathname.startsWith('/api/v1/documents/')) return route.fulfill({ status: 404, json: { detail: 'No document.' } })
    return route.fulfill({ json: { items: [], nextCursor: null } })
  })
}

for (const width of [375, 360]) {
  test(`every date on the invoice page shows whole in Hungarian, on a ${width} px phone`, async ({ page }) => {
    await page.setViewportSize({ width, height: 667 })
    await serve(page, 'hu')
    await page.goto(`/documents/invoice/${invoice.id}`)
    const dates = page.locator('.date-input input')
    await expect(page.locator('#f-billingPeriodStart')).toHaveValue('2026.\u00A0október\u00A01.')

    const clipped = await dates.evaluateAll((inputs) =>
      (inputs as HTMLInputElement[]).filter((i) => i.value && i.scrollWidth > i.clientWidth).map((i) => `${i.id}: ${i.value}`),
    )
    expect(clipped).toEqual([])
  })
}

test('"Changes saved." shows whole above the bars at the bottom of a 375 px phone', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 667 })
  await serve(page, 'en')
  await page.goto(`/documents/invoice/${invoice.id}`)
  await page.locator('#f-invoiceNumber').fill('A-2')
  await page.getByRole('group', { name: 'Invoice actions' }).getByRole('button', { name: 'Save' }).click()
  const toast = page.locator('.toast', { hasText: 'Changes saved.' })
  await expect(toast).toBeVisible()

  const hidden = await toast.evaluate((el) => {
    const t = el.getBoundingClientRect()
    return [...document.querySelectorAll<HTMLElement>('[data-bottom-bar]')]
      .map((bar) => ({ bar: bar.className, r: bar.getBoundingClientRect() }))
      .filter(({ r }) => r.height > 0 && r.top < t.bottom && r.bottom > t.top)
      .map(({ bar, r }) => `${bar} covers ${Math.round(t.bottom - r.top)} px`)
  })
  expect(hidden).toEqual([])
})

for (const language of ['en', 'hu'] as const) {
  test(`scrolled to the bottom of a 375 px phone, no bar at the bottom covers any of the invoice page, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await serve(page, language)
    await page.goto(`/documents/invoice/${invoice.id}`)
    await expect(page.locator('#f-invoiceNumber')).toBeVisible()
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight))
    await page.waitForTimeout(300)
    await expect(page.getByRole('group', { name: language === 'en' ? 'Invoice actions' : 'Műveletek a számlával' })).toBeVisible()

    // Whatever is under a bar once the page cannot scroll further can never be seen or tapped.
    const covered = await page.evaluate(() => {
      const bars = [...document.querySelectorAll<HTMLElement>('[data-bottom-bar]')].map((b) => b.getBoundingClientRect()).filter((r) => r.height > 0)
      const things = [...document.querySelectorAll<HTMLElement>('main input, main select, main textarea, main button, main a, main label, main p, main h2, main h3, main summary')]
      return things
        .filter((el) => !el.closest('[data-bottom-bar]') && el.getClientRects().length > 0)
        .map((el) => ({ el, r: el.getBoundingClientRect() }))
        .filter(({ r }) => r.height > 0 && bars.some((b) => r.top < b.bottom - 1 && r.bottom > b.top + 1))
        .map(({ el, r }) => `${el.tagName.toLowerCase()} "${(el.textContent ?? '').trim().slice(0, 40)}" ends ${Math.round(r.bottom)}`)
    })
    expect(covered).toEqual([])
  })
}

for (const colorScheme of ['light', 'dark'] as const) {
  test(`a field's hint reads as easily as other secondary text, in the ${colorScheme} theme`, async ({ page }) => {
    await page.emulateMedia({ colorScheme })
    await serve(page, 'en')
    await page.goto(`/documents/invoice/${invoice.id}`)
    const hint = page.locator('.hint').first()
    await expect(hint).toBeVisible()

    const { size, contrast } = await hint.evaluate((el) => {
      const rgb = (c: string) => c.match(/[\d.]+/g)!.slice(0, 4).map(Number)
      const luminance = ([r, g, b]: number[]) => {
        const lin = (v: number) => ((v /= 255) <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
        return 0.2126 * lin(r!) + 0.7152 * lin(g!) + 0.0722 * lin(b!)
      }
      let ground: HTMLElement | null = el as HTMLElement
      while (ground && (rgb(getComputedStyle(ground).backgroundColor)[3] ?? 1) === 0) ground = ground.parentElement
      const [a, b] = [luminance(rgb(getComputedStyle(el).color)), luminance(rgb(getComputedStyle(ground ?? document.body).backgroundColor))]
      return { size: parseFloat(getComputedStyle(el).fontSize), contrast: (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05) }
    })
    // The size of the app's other secondary text (--t-sm), and WCAG's enhanced (AAA) contrast for it.
    expect(size).toBeGreaterThanOrEqual(13)
    expect(contrast).toBeGreaterThanOrEqual(7)
  })
}

/** An invented partner whose NAV taxpayer lookup gave up, so its long warning label shows. */
const partner = {
  id: '0190a4b2-7c00-7000-8000-000000000501',
  version: 2,
  displayName: 'Example Partner Kft',
  kind: 'BUSINESS',
  country: 'HU',
  taxNumber: '87654323',
  provisional: false,
  mergedInto: null,
  nameSource: 'NAV',
  address: null,
  identifiers: [{ id: 'i-1', kind: 'HU_TAX', value: '87654323-2-42', origin: 'NAV', firstSeen: '2026-06-01', lastSeen: '2026-12-01' }],
  addressHistory: [],
  decisions: [],
  mergeSuggestions: [],
  taxpayerLookup: 'GAVE_UP',
}

for (const language of ['en', 'hu'] as const) {
  test(`the "NAV could not be asked" label stays inside its card on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/partners/${partner.id}`)
    const card = page.locator('section[aria-labelledby="partner-facts"]')
    const label = card.locator('.chips-row .chip-warning')
    await expect(label).toBeVisible()

    const [c, l] = await Promise.all([card.boundingBox(), label.boundingBox()])
    expect(l!.x + l!.width).toBeLessThanOrEqual(c!.x + c!.width)
  })

  test(`every tab of the partner page shows whole on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/partners/${partner.id}`)
    const tabs = page.getByRole('tab')
    await expect(tabs.last()).toBeAttached()

    const cut = await tabs.evaluateAll((all) =>
      all
        .map((tab) => {
          const r = tab.getBoundingClientRect()
          let clip = { left: 0, right: document.documentElement.clientWidth }
          for (let el = tab.parentElement; el; el = el.parentElement) {
            if (getComputedStyle(el).overflowX === 'visible') continue
            const c = el.getBoundingClientRect()
            clip = { left: Math.max(clip.left, c.left), right: Math.min(clip.right, c.right) }
          }
          return { tab: tab.textContent?.trim(), cut: r.left < clip.left - 0.5 || r.right > clip.right + 0.5 }
        })
        .filter((t) => t.cut)
        .map((t) => t.tab),
    )
    expect(cut).toEqual([])
  })

  test(`no period option of the partner page sits alone on its row on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/partners/${partner.id}`)
    const options = page.locator('main .segmented:not([role="tablist"]) .seg')
    await expect(options).toHaveCount(4)

    const rows = await options.evaluateAll((all) => {
      const perRow = new Map<number, string[]>()
      for (const option of all) {
        const top = Math.round(option.getBoundingClientRect().top)
        perRow.set(top, [...(perRow.get(top) ?? []), option.textContent?.trim() ?? ''])
      }
      return [...perRow.values()]
    })
    expect(rows.filter((row) => row.length === 1 && rows.length > 1)).toEqual([])
  })

  test(`a partner page whose code is slow to arrive says it is loading, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    // The page's own code (a lazily loaded chunk) arrives over a slow connection.
    let release!: () => void
    const released = new Promise<void>((resolve) => (release = resolve))
    await page.route(/PartnerDetailView/, async (route) => {
      await released
      await route.continue()
    })
    await page.goto(`/partners/${partner.id}`)

    await expect(page.locator('main [role="status"]')).toContainText(language === 'en' ? 'Loading…' : 'Betöltés…')
    release()
    await expect(page.getByRole('heading', { name: 'Example Partner Kft' })).toBeVisible()
  })
}

/** Invented job runs, summarised as the server words them in each language. */
const jobRuns = (language: 'en' | 'hu') =>
  [
    ['filings-refresh', language === 'en' ? 'Returns computed: 14, new versions: 0, self-revisions: 0.' : 'Kiszámolt bevallások: 14, új verziók: 0, önellenőrzések: 0.'],
    ['nav-sync', language === 'en' ? 'New NAV invoices: 3, already known: 41.' : 'Új NAV-számlák: 3, már ismert: 41.'],
  ].map(([job, message], i) => ({
    id: `0190a4b2-7c00-7000-8000-00000000060${i}`,
    job,
    trigger: 'SCHEDULED',
    outcome: 'SUCCEEDED',
    attempt: 1,
    startedAt: '2026-12-29T06:00:00Z',
    finishedAt: '2026-12-29T06:00:04Z',
    scheduledFor: '2026-12-29T06:00:00Z',
    nextAttemptAt: null,
    error: null,
    summary: { key: 'job.result', params: {}, message },
  }))

for (const language of ['en', 'hu'] as const) {
  test(`the partner page's three actions share one row on a 375 px phone, each label on one line, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/partners/${partner.id}`)
    const actions = page.locator('main .actions[role="group"] button')
    await expect(actions).toHaveCount(3)

    const placed = await actions.evaluateAll((all) =>
      all.map((button) => {
        const r = button.getBoundingClientRect()
        const range = document.createRange()
        range.selectNodeContents(button)
        const lines = new Set([...range.getClientRects()].filter((c) => c.width > 0).map((c) => Math.round(c.bottom))).size
        return { label: button.textContent?.trim(), top: Math.round(r.top), right: r.right, lines }
      }),
    )
    expect(new Set(placed.map((b) => b.top)).size, JSON.stringify(placed)).toBe(1)
    expect(placed.filter((b) => b.lines !== 1 || b.right > 375)).toEqual([])
  })

  test(`every column of the scheduled jobs table shows whole on a 375 px phone, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
      if (path === '/api/v1/job-runs') return route.fulfill({ json: { items: jobRuns(language), nextCursor: null } })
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
    await page.goto('/settings')
    const runs = page.locator('main tbody tr', { hasText: language === 'en' ? 'Returns computed' : 'Kiszámolt bevallások' })
    await expect(runs).toHaveCount(1)

    // Every cell of every run, and whether any of it lies outside what its scrolling box shows.
    const cut = await page.locator('main tbody tr').evaluateAll((rows) =>
      rows.flatMap((row) =>
        [...row.children].map((cell) => {
          const r = cell.getBoundingClientRect()
          let clip = { left: 0, right: document.documentElement.clientWidth }
          for (let el = cell.parentElement; el; el = el.parentElement) {
            if (getComputedStyle(el).overflowX === 'visible') continue
            const c = el.getBoundingClientRect()
            clip = { left: Math.max(clip.left, c.left), right: Math.min(clip.right, c.right) }
          }
          return { text: cell.textContent?.trim(), cut: r.left < clip.left - 0.5 || r.right > clip.right + 0.5 }
        }),
      ),
    )
    expect(cut.filter((c) => c.cut).map((c) => c.text)).toEqual([])
  })
}

for (const colorScheme of ['light', 'dark'] as const) {
  test(`the partner page's unselected tabs read as clickable and the selected one stands out, in the ${colorScheme} theme`, async ({ page }) => {
    await page.emulateMedia({ colorScheme })
    await page.addInitScript(() => localStorage.setItem('locale', 'en'))
    await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
      const path = new URL(route.request().url()).pathname
      if (path === `/api/v1/partners/${partner.id}`) return route.fulfill({ json: partner })
      if (path === '/api/v1/settings') return route.fulfill({ json: { language: 'en', version: 1 } })
      return route.fulfill({ json: { items: [], nextCursor: null } })
    })
    await page.goto(`/partners/${partner.id}`)
    await expect(page.getByRole('tab', { selected: true })).toBeVisible()

    const look = await page.getByRole('tablist').evaluate((list) => {
      const rgb = (c: string) => c.match(/[\d.]+/g)!.slice(0, 4).map(Number)
      const luminance = ([r, g, b]: number[]) => {
        const lin = (v: number) => ((v /= 255) <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)
        return 0.2126 * lin(r!) + 0.7152 * lin(g!) + 0.0722 * lin(b!)
      }
      const contrast = (x: string, y: string) => {
        const [a, b] = [luminance(rgb(x)), luminance(rgb(y))]
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05)
      }
      const ground = (el: Element | null): string => {
        for (let e = el as HTMLElement | null; e; e = e.parentElement) {
          const bg = getComputedStyle(e).backgroundColor
          if ((rgb(bg)[3] ?? 1) !== 0) return bg
        }
        return getComputedStyle(document.body).backgroundColor
      }
      // The colour of a link, which is what the app's clickable text looks like.
      const link = document.createElement('a')
      link.href = '#'
      list.append(link)
      const linkColour = getComputedStyle(link).color
      link.remove()
      const tabs = [...list.querySelectorAll<HTMLElement>('[role="tab"]')]
      const selected = tabs.find((tab) => tab.getAttribute('aria-selected') === 'true')!
      return {
        unselected: tabs
          .filter((tab) => tab !== selected)
          .map((tab) => ({
            tab: tab.textContent?.trim(),
            linkColoured: getComputedStyle(tab).color === linkColour,
            contrast: Math.round(contrast(getComputedStyle(tab).color, ground(tab)) * 10) / 10,
          })),
        selectedAgainstTrack: Math.round(contrast(ground(selected), ground(list)) * 10) / 10,
      }
    })
    // Clickable text in the app's link colour, legible at WCAG AA (4.5:1).
    expect(look.unselected.filter((t) => !t.linkColoured || t.contrast < 4.5)).toEqual([])
    // The selected tab is set off from the track at WCAG's 3:1 for the parts of a control.
    expect(look.selectedAgainstTrack).toBeGreaterThanOrEqual(3)
  })
}

/** An invented profile whose insurance periods have the longest choices, the first with an end date. */
const profile = {
  version: 3,
  reason: 'Invented for the layout test',
  createdBy: 'owner@example.test',
  createdAt: '2026-12-01T10:00:00Z',
  profile: {
    businessStart: '2026-05-15',
    businessEnd: null,
    insurance: [
      { range: { start: '2026-06-01', end: '2026-08-31' }, value: 'OWN_BENEFIT' },
      { range: { start: '2026-09-01', end: null }, value: 'SECONDARY_JOB' },
    ],
    vatStatus: [{ range: { start: '2026-06-01', end: null }, value: 'STANDARD' }],
    vatFrequency: [{ range: { start: '2026-06-01', end: null }, value: 'MONTHLY' }],
    incomeTaxRegime: [{ range: { start: '2026-06-01', end: null }, value: 'ATALANY' }],
    activities: [{ range: { start: '2026-06-01', end: null }, value: [{ teaor: '6201', costRatio: 0.45, needsSecondaryQualification: false }] }],
    localBusinessTax: [{ range: { start: '2026-06-01', end: null }, value: { name: 'Budapest', kshCode: '13578', hipaRate: 0.02 } }],
    hasEuVatNumber: [{ range: { start: '2026-06-01', end: null }, value: true }],
  },
}

for (const language of ['en', 'hu'] as const) {
  for (const width of [375, 1440]) {
    test(`every choice and every field label on the profile page shows whole at ${width} px, the longest insurance status included, in ${language === 'en' ? 'English' : 'Hungarian'}`, async ({ page }) => {
      await page.setViewportSize({ width, height: 900 })
      await page.addInitScript((lang) => localStorage.setItem('locale', lang), language)
      await page.route((url) => url.pathname.startsWith('/api/'), async (route) => {
        const path = new URL(route.request().url()).pathname
        if (path === '/api/v1/settings') return route.fulfill({ json: { language, version: 1 } })
        if (path === '/api/v1/profile') return route.fulfill({ json: profile })
        if (path === '/api/v1/reference') return route.fulfill({ json: reference })
        return route.fulfill({ json: { items: [], nextCursor: null } })
      })
      await page.goto('/settings/profile')
      const values = page.locator('main .fselect-value')
      await expect(values.first()).toBeVisible()
      await expect(page.locator('main .fselect-value', { hasText: language === 'en' ? 'Own-right benefit' : 'Saját jogú ellátás' })).toHaveCount(1)

      const cut = await values.evaluateAll((all) => all.filter((v) => v.scrollWidth > v.clientWidth + 0.5).map((v) => v.textContent?.trim()))
      expect(cut).toEqual([])
      const labels = page.locator('main .flabel-text')
      const cutLabels = await labels.evaluateAll((all) => all.filter((l) => l.scrollWidth > l.clientWidth + 0.5).map((l) => l.textContent?.trim()))
      expect(cutLabels).toEqual([])
    })
  }
}
