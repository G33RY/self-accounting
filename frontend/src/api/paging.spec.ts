import { describe, expect, it, vi } from 'vitest'
import { allPages, type Page } from './paging'

describe('allPages', () => {
  it('reads page after page until the last one and keeps the order', async () => {
    const pages: Record<string, Page<number>> = {
      first: { items: [1, 2], nextCursor: 'a' },
      a: { items: [3, 4], nextCursor: 'b' },
      b: { items: [5], nextCursor: null },
    }
    const fetchPage = vi.fn((cursor: string | undefined) => Promise.resolve(pages[cursor ?? 'first']!))
    expect(await allPages(fetchPage)).toEqual([1, 2, 3, 4, 5])
    expect(fetchPage.mock.calls.map((c) => c[0])).toEqual([undefined, 'a', 'b'])
  })

  it('stops with an error instead of showing a cut list when a list never ends', async () => {
    const endless = () => Promise.resolve({ items: [1], nextCursor: 'again' })
    await expect(allPages(endless, 3)).rejects.toThrow(/longer than this screen/)
  })
})
