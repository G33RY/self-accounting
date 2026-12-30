import { defineConfig, devices } from '@playwright/test'

/**
 * Smoke tests against a running backend.
 *
 * - E2E_BASE_URL set (e.g. http://localhost:8080): test the built app the backend jar serves.
 * - Otherwise: start the Vite dev server here, proxying /api to VITE_API_TARGET.
 *
 * PW_CHANNEL=chrome uses the installed Google Chrome instead of Playwright's own Chromium.
 */
const external = process.env.E2E_BASE_URL
const port = Number(process.env.E2E_PORT ?? 5173)
const baseURL = external ?? `http://localhost:${port}`
const channel = process.env.PW_CHANNEL || undefined

export default defineConfig({
  testDir: 'e2e',
  timeout: 30_000,
  retries: 0,
  reporter: 'list',
  use: { baseURL, trace: 'retain-on-failure', locale: 'en-GB', timezoneId: 'Europe/Budapest' },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'], channel } },
    { name: 'mobile', use: { ...devices['Pixel 7'], channel } },
  ],
  webServer: external
    ? undefined
    : { command: `pnpm dev --port ${port} --strictPort`, url: baseURL, reuseExistingServer: false, timeout: 60_000 },
})
