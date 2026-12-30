import { test as base } from '@playwright/test'

export { expect } from '@playwright/test'

/**
 * The `test` every e2e spec uses. Its browser context takes the app's own files and API answers through
 * Playwright, not through Chromium's network stack: Chromium fails every request in flight, localhost
 * included, with `net::ERR_NETWORK_CHANGED` whenever an address on the machine changes
 * (net/http/http_stream_pool.cc flushes all streams on an IP address change), and a Docker network or
 * container starting or stopping beside the test run is such a change. A page whose scripts were cut
 * off that way never showed its content, so a random test failed. Fetched here, a request no longer
 * depends on what else the machine does, and a spec's own `page.route` still answers first.
 */
export const test = base.extend({
  context: async ({ context, baseURL }, use) => {
    const app = new URL(baseURL ?? '').origin
    // Redirects are handed back to the browser, so it follows them (and routes the next request) itself.
    await context.route(
      (url) => url.origin === app,
      async (route) => route.fulfill({ response: await route.fetch({ maxRedirects: 0 }) }),
    )
    // Vite's live-reload socket: a socket cut by the same change makes Vite's client reload the page
    // under the test. Answered here, it stays open and silent.
    await context.routeWebSocket((url) => url.origin === app.replace(/^http/, 'ws'), () => {})
    await use(context)
    // A request still in flight when the test ends has nobody left to answer.
    await context.unrouteAll({ behavior: 'ignoreErrors' })
  },
})
