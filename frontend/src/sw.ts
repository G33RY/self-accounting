/// <reference lib="webworker" />
import { cleanupOutdatedCaches, matchPrecache, precache } from 'workbox-precaching'
import { saveShare } from './lib/share-store'

declare const self: ServiceWorkerGlobalScope

// The app shell (scripts, styles, fonts, icons, index.html) is precached so the app opens fast and
// offline. API responses are never cached: financial data must always be current.
precache(self.__WB_MANIFEST)
cleanupOutdatedCaches()

self.addEventListener('install', () => void self.skipWaiting())
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()))

const SHARE_PATH = '/share'
/** The first manifest's share target; a phone that installed that version still posts here. */
const LEGACY_SHARE_PATH = '/megosztas'

/**
 * Web Share Target: the share sheet POSTs multipart form data to /share. The worker keeps the
 * files in IndexedDB and redirects to the upload page, which sends them to /api/v1/documents with
 * progress and errors the owner can see (and Cloudflare Access re-authentication if needed).
 */
async function receiveShare(request: Request): Promise<Response> {
  const id = crypto.randomUUID()
  try {
    const form = await request.formData()
    const files = form.getAll('files').filter((f): f is File => f instanceof File && f.size > 0)
    const text = [form.get('title'), form.get('text'), form.get('url')]
      .filter((v): v is string => typeof v === 'string' && v !== '')
      .join(' ')
    await saveShare(id, { files, text: text || undefined, receivedAt: Date.now() })
    return Response.redirect(`${SHARE_PATH}?id=${encodeURIComponent(id)}`, 303)
  } catch {
    // Reading the form or IndexedDB failed; the page explains it and offers the file picker instead.
    return Response.redirect(`${SHARE_PATH}?error=1`, 303)
  }
}

/**
 * Pages come from the network first so Cloudflare Access can redirect to its login page when the
 * session has expired; the cached shell is used only when the network is unreachable.
 */
async function navigate(request: Request): Promise<Response> {
  try {
    return await fetch(request)
  } catch (e) {
    const shell = await matchPrecache('/index.html')
    if (shell) return shell
    throw e
  }
}

/** Hashed build assets: from the precache when present, else from the network. */
async function asset(request: Request): Promise<Response> {
  return (await matchPrecache(request.url)) ?? fetch(request)
}

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url)
  if (url.origin !== self.location.origin || url.pathname.startsWith('/api/')) return
  if (event.request.method === 'POST' && (url.pathname === SHARE_PATH || url.pathname === LEGACY_SHARE_PATH)) {
    event.respondWith(receiveShare(event.request))
  } else if (event.request.mode === 'navigate') {
    event.respondWith(navigate(event.request))
  } else if (event.request.method === 'GET') {
    event.respondWith(asset(event.request))
  }
})
