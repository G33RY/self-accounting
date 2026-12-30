import { t } from '@/i18n'

/** One page of a list as the API sends it (D5); `nextCursor` is null on the last page. */
export interface Page<T> {
  items: T[]
  nextCursor?: string | null
}

/** The largest page the server sends (Pages.MAX_SIZE): screens that need a whole list ask for it in as few calls as possible. */
export const MAX_PAGE_SIZE = 200

/** The most pages one call reads: far beyond what the owner's data needs, so a server bug cannot loop forever. */
export const MAX_PAGES = 100

/**
 * Every item of a list, page by page, for screens that need all of it (a picker, a count). Stops
 * with an error rather than showing a cut list when the list is longer than [maxPages] pages.
 */
export async function allPages<T>(fetchPage: (cursor: string | undefined) => Promise<Page<T>>, maxPages = MAX_PAGES): Promise<T[]> {
  const items: T[] = []
  let cursor: string | undefined
  for (let read = 0; read < maxPages; read++) {
    const page = await fetchPage(cursor)
    items.push(...page.items)
    if (!page.nextCursor) return items
    cursor = page.nextCursor
  }
  throw new Error(t('common.errors.tooManyPages'))
}
