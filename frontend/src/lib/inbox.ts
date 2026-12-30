import { ref } from 'vue'
import { api, unwrap } from '@/api/client'
import { allPages, MAX_PAGE_SIZE } from '@/api/paging'

/** Counts shown as badges in the navigation; refreshed on navigation and after answering. */
export const inboxCounts = ref({ questions: 0, alerts: 0, criticalAlerts: 0 })

let inFlight: Promise<void> | null = null

export function refreshInbox(): Promise<void> {
  inFlight ??= (async () => {
    try {
      const [questions, alerts] = await Promise.all([
        unwrap(api.GET('/api/v1/questions', { params: { query: { status: 'OPEN' } } })),
        allPages((cursor) => unwrap(api.GET('/api/v1/alerts', { params: { query: { includeAcked: false, cursor, size: MAX_PAGE_SIZE } } }))),
      ])
      inboxCounts.value = {
        questions: questions.length,
        alerts: alerts.length,
        criticalAlerts: alerts.filter((a) => a.severity === 'CRITICAL').length,
      }
    } catch {
      // Badges are a hint; the pages themselves show load errors with a retry.
    } finally {
      inFlight = null
    }
  })()
  return inFlight
}
