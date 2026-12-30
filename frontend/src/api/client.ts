import createClient from 'openapi-fetch'
import type { paths } from './schema'
import { locale, t } from '@/i18n'
import { ifMatch, VERSION_MISMATCH } from './etag'

/**
 * The one way the app talks to the backend. The API is same-origin under /api/v1, behind Cloudflare
 * Access: there is no login screen, so an expired Access session (401, or a redirect to the Access
 * login page) is answered by reloading the page, which lets Access sign the owner in again. A 403
 * is a missing permission, which a reload would not change.
 *
 * Every POST carries an Idempotency-Key, one per call (one user intent); a retry of the same call
 * reuses it, so the server does the work once and answers the retry with the first answer.
 */

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly kind: 'http' | 'network' | 'timeout' | 'auth',
    /** The problem's stable `code` (an error catalog key), when the server sent one. */
    readonly code: string | null = null,
    /** The problem's named parameters (e.g. the partner that already has a tax number). */
    readonly params: Record<string, unknown> = {},
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

export const IDEMPOTENCY_KEY = 'Idempotency-Key'
/** The server is still working on the first request with this key: ask again after a moment. */
const IN_PROGRESS = 'request.idempotency_in_progress'
const POST_ATTEMPTS = 3
const RETRY_DELAY_MS = 1_000

const REQUEST_TIMEOUT_MS = 30_000
const UPLOAD_TIMEOUT_MS = 120_000
const REAUTH_KEY = 'reauth-at'
const REAUTH_MIN_INTERVAL_MS = 60_000

/** Reloads once per minute at most, so a backend that always answers 403 cannot loop the page. */
export function reauthenticate(): boolean {
  let last = 0
  try {
    last = Number(sessionStorage.getItem(REAUTH_KEY) ?? 0)
    if (Date.now() - last < REAUTH_MIN_INTERVAL_MS) return false
    sessionStorage.setItem(REAUTH_KEY, String(Date.now()))
  } catch {
    // Without sessionStorage the loop guard is gone, so do not reload automatically.
    return false
  }
  window.location.reload()
  return true
}

function isAuthFailure(response: Response): boolean {
  return response.type === 'opaqueredirect' || response.status === 401
}

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

function paramsOf(body: unknown): Record<string, unknown> {
  const params = body && typeof body === 'object' ? (body as { params?: unknown }).params : undefined
  return params && typeof params === 'object' ? (params as Record<string, unknown>) : {}
}

function codeOf(body: unknown): string | null {
  const code = body && typeof body === 'object' ? (body as { code?: unknown }).code : undefined
  return typeof code === 'string' ? code : null
}

async function problemCode(response: Response): Promise<string | null> {
  try {
    return codeOf(await response.clone().json())
  } catch {
    return null
  }
}

/**
 * Sends the request, and sends a POST again with the same key when its answer was lost (network
 * failure, timeout) or the server is still working on it, so the server does the work once.
 */
async function guardedFetch(request: Request): Promise<Response> {
  const headers = new Headers(request.headers)
  // The backend words its messages (issues, questions, errors) in the language asked for here.
  headers.set('Accept-Language', locale.value)
  const isPost = request.method === 'POST'
  if (isPost && !headers.has(IDEMPOTENCY_KEY)) headers.set(IDEMPOTENCY_KEY, crypto.randomUUID())
  const keyed = new Request(request, { headers })
  for (let attempt = 1; ; attempt++) {
    const retry = isPost && attempt < POST_ATTEMPTS
    let response: Response
    try {
      // The body of a request can be sent once: each attempt sends a copy.
      response = await send(keyed.clone())
    } catch (e) {
      if (!retry || !(e instanceof ApiError) || (e.kind !== 'network' && e.kind !== 'timeout')) throw e
      await wait(RETRY_DELAY_MS * attempt)
      continue
    }
    if (!retry || response.status !== 409 || (await problemCode(response)) !== IN_PROGRESS) return response
    await wait(RETRY_DELAY_MS * attempt)
  }
}

async function send(request: Request): Promise<Response> {
  const timeout = request.method === 'GET' ? REQUEST_TIMEOUT_MS : UPLOAD_TIMEOUT_MS
  let response: Response
  try {
    // 'manual' turns Access's redirect to its login page into an opaque response we can detect,
    // instead of a CORS failure on the cross-origin login URL.
    response = await fetch(new Request(request, { redirect: 'manual', signal: AbortSignal.any([request.signal, AbortSignal.timeout(timeout)]) }))
  } catch (e) {
    if (e instanceof DOMException && e.name === 'TimeoutError') {
      throw new ApiError(t('common.errors.timeout'), 0, 'timeout')
    }
    if (e instanceof DOMException && e.name === 'AbortError') throw e
    throw new ApiError(navigator.onLine ? t('common.errors.network') : t('common.errors.offline'), 0, 'network')
  }
  if (isAuthFailure(response)) {
    reauthenticate()
    throw new ApiError(t('common.errors.authExpired'), response.status, 'auth')
  }
  return response
}

export const api = createClient<paths>({ baseUrl: '', fetch: guardedFetch })

/**
 * The backend answers errors as RFC 9457 problem details with a `detail` already in the chosen
 * language; without one, a message by the problem's `code`, else by status.
 */
export function messageFor(status: number, body: unknown): string {
  const code = codeOf(body)
  // The page's data is older than the server's: say how to go on, which the server cannot know.
  if (code === VERSION_MISMATCH) return t('common.errors.conflict')
  if (body && typeof body === 'object') {
    const detail = (body as { detail?: unknown }).detail
    if (typeof detail === 'string' && detail.trim()) return detail
  }
  if (code === 'request.payload_too_large' || status === 413) return t('common.errors.tooLarge')
  if (status === 409) return t('common.errors.conflict')
  if (status === 404) return t('common.errors.notFound')
  if (status >= 500) return t('common.errors.server')
  return t('common.errors.status', { status })
}

/** A refusal that only a bug in the app can cause: the owner is asked to report it, not to retry. */
const BUG_CODES = new Set(['request.idempotency_payload_mismatch', 'request.idempotency_key_required', 'web.etag.if_match_required'])

function apiError(status: number, body: unknown): ApiError {
  const code = codeOf(body)
  const message = code && BUG_CODES.has(code) ? t('common.errors.bug', { code }) : messageFor(status, body)
  return new ApiError(message, status, 'http', code, paramsOf(body))
}

type Result<T> = { data?: T; error?: unknown; response: Response }

/** Returns the data of an openapi-fetch call or throws an ApiError with a readable message. */
export async function unwrap<T>(call: Promise<Result<T>>): Promise<T> {
  const { data, error, response } = await call
  if (!response.ok || error !== undefined) throw apiError(response.status, error)
  return data as T
}

/**
 * Multipart POST. openapi-fetch serialises JSON bodies; uploads go through the same guarded fetch
 * with a FormData body so the browser sets the multipart boundary. `idempotencyKey` names the
 * intent when it outlives the page (a shared batch); otherwise each call gets a fresh one.
 * `ifMatch` is the version a conditional write is based on (D6).
 */
export async function postForm<T>(url: string, form: FormData, options: { idempotencyKey?: string; ifMatch?: number | string } = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (options.idempotencyKey) headers[IDEMPOTENCY_KEY] = options.idempotencyKey
  if (options.ifMatch !== undefined) Object.assign(headers, ifMatch(options.ifMatch))
  const response = await guardedFetch(new Request(url, { method: 'POST', body: form, headers }))
  return readBody<T>(response)
}

/** A file's bytes (a document preview), through the same guarded fetch as every other call. */
export async function fetchBlob(url: string): Promise<Blob> {
  const response = await guardedFetch(new Request(url))
  // A refusal (e.g. no XML for this form) carries the server's reason as JSON; readBody throws it.
  if (!response.ok) await readBody(response)
  return response.blob()
}

async function readBody<T>(response: Response): Promise<T> {
  const text = await response.text()
  let body: unknown = undefined
  try {
    body = text ? JSON.parse(text) : undefined
  } catch {
    // A non-JSON error body (e.g. a proxy's HTML page) has no detail to show; the status message is used.
  }
  if (!response.ok) throw apiError(response.status, body)
  return body as T
}

export function errorMessage(e: unknown): string {
  if (e instanceof ApiError) return e.message
  if (e instanceof Error && e.message) return e.message
  return t('common.errors.unknown')
}
