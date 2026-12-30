import type { Plugin } from 'vite'

/** Fetch a new token this long before the current one expires. */
const REFRESH_MARGIN_MS = 60_000
const FETCH_TIMEOUT_MS = 5_000

/** The `exp` claim of a JWT, in milliseconds. */
function expiresAt(token: string): number {
  const payload = JSON.parse(Buffer.from(token.split('.')[1] ?? '', 'base64url').toString('utf8')) as { exp?: number }
  if (typeof payload.exp !== 'number') throw new Error('The dev token has no exp claim')
  return payload.exp * 1000
}

/**
 * In development every API request needs a token, as behind Cloudflare Access. The backend's `local`
 * profile hands one out at /api/v1/dev/token; this plugin fetches it, renews it before it expires,
 * and adds it to every proxied /api request. The backend signs it with a key it makes at each start,
 * so a token it refuses (401) is dropped and the next request fetches one from the restarted backend.
 */
export function devToken(apiTarget: string): Plugin {
  let current: { value: string; expiresAt: number } | null = null

  async function token(): Promise<string> {
    if (current && current.expiresAt - REFRESH_MARGIN_MS > Date.now()) return current.value
    const response = await fetch(`${apiTarget}/api/v1/dev/token`, { signal: AbortSignal.timeout(FETCH_TIMEOUT_MS) })
    if (!response.ok) {
      throw new Error(`GET ${apiTarget}/api/v1/dev/token answered ${response.status}: start the backend with the local profile`)
    }
    const { token: value } = (await response.json()) as { token: string }
    current = { value, expiresAt: expiresAt(value) }
    return value
  }

  return {
    name: 'dev-token',
    apply: 'serve',
    configureServer(server) {
      // Registered here, not returned, so it runs before Vite's proxy.
      server.middlewares.use((req, res, next) => {
        if (!req.url?.startsWith('/api/') || req.url.startsWith('/api/v1/dev/token')) return next()
        token().then(
          (value) => {
            req.headers.authorization = `Bearer ${value}`
            res.on('finish', () => {
              if (res.statusCode === 401 && current?.value === value) current = null
            })
            next()
          },
          (error: unknown) => {
            server.config.logger.error(String(error))
            res.statusCode = 502
            res.setHeader('Content-Type', 'text/plain; charset=utf-8')
            res.end(String(error))
          },
        )
      })
    },
  }
}
