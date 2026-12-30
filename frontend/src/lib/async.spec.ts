import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { afterEach, describe, expect, it } from 'vitest'
import { locale, setLocale } from '@/i18n'
import type { Page } from '@/api/paging'
import { ApiError } from '@/api/client'
import { useAction, usePagedList, type PagedList } from './async'

/** Mounts a component that owns the list, as a view does, and hands the list to the test. */
function mountList<T>(fetchPage: (cursor: string | undefined) => Promise<Page<T>>, options?: { immediate?: boolean }): PagedList<T> {
  let list!: PagedList<T>
  mount(
    defineComponent({
      setup() {
        list = usePagedList(fetchPage, options)
        return () => h('div')
      },
    }),
  )
  return list
}

const pages: Record<string, Page<number>> = {
  first: { items: [1, 2], nextCursor: 'a' },
  a: { items: [3], nextCursor: null },
}
const twoPages = (cursor: string | undefined) => Promise.resolve(pages[cursor ?? 'first']!)

afterEach(() => setLocale('en'))

describe('usePagedList', () => {
  it('shows the first page and says more can be loaded', async () => {
    const list = mountList(twoPages)
    await flushPromises()
    expect(list.items.value).toEqual([1, 2])
    expect(list.hasMore.value).toBe(true)
  })

  it('appends the next page on "load more" and knows the list has ended', async () => {
    const list = mountList(twoPages)
    await flushPromises()
    await list.loadMore()
    expect(list.items.value).toEqual([1, 2, 3])
    expect(list.hasMore.value).toBe(false)
  })

  it('starts again from the first page on reload', async () => {
    const list = mountList(twoPages)
    await flushPromises()
    await list.loadMore()
    await list.reload()
    expect(list.items.value).toEqual([1, 2])
    expect(list.hasMore.value).toBe(true)
  })

  it('keeps what is shown and says why when a page fails', async () => {
    const list = mountList((cursor) => (cursor ? Promise.reject(new Error('Network down')) : Promise.resolve(pages.first!)))
    await flushPromises()
    await list.loadMore()
    expect(list.items.value).toEqual([1, 2])
    expect(list.error.value).toBe('Network down')
    expect(list.hasMore.value).toBe(true)
  })

  it('tries the failed page again, not the whole list, and keeps the pages before it', async () => {
    let down = true
    const list = mountList((cursor) => (cursor && down ? Promise.reject(new Error('Network down')) : Promise.resolve(pages[cursor ?? 'first']!)))
    await flushPromises()
    await list.loadMore()
    down = false
    await list.retry()
    expect(list.items.value).toEqual([1, 2, 3])
    expect(list.error.value).toBeNull()
  })

  it('says it has loaded only once the first page arrived, so an empty list is not shown before', async () => {
    let release!: () => void
    const list = mountList(async () => {
      await new Promise<void>((resolve) => (release = resolve))
      return { items: [], nextCursor: null }
    })
    await flushPromises()
    expect(list.loaded.value).toBe(false)
    release()
    await flushPromises()
    expect(list.loaded.value).toBe(true)
    expect(list.items.value).toEqual([])
  })

  it('drops a page that arrives after a reload started', async () => {
    let releaseSlow!: () => void
    const list = mountList(
      async (cursor) => {
        if (cursor === 'a') await new Promise<void>((resolve) => (releaseSlow = resolve))
        return pages[cursor ?? 'first']!
      },
    )
    await flushPromises()
    const slow = list.loadMore()
    await list.reload()
    releaseSlow()
    await slow
    expect(list.items.value).toEqual([1, 2])
  })

  it('loads the list again in the new language', async () => {
    let calls = 0
    const list = mountList(() => {
      calls++
      return Promise.resolve({ items: [calls], nextCursor: null })
    })
    await flushPromises()
    setLocale('hu')
    await flushPromises()
    expect(list.items.value).toEqual([2])
  })
})

describe('a language switch while the first load is still on its way', () => {
  it('loads the list again in the new language instead of keeping the answer asked in the old one', async () => {
    let answerEnglish!: (page: Page<string>) => void
    const fetchPage = () =>
      inRequestLanguage(
        () => new Promise<Page<string>>((resolve) => (answerEnglish = resolve)),
        () => Promise.resolve({ items: ['Lejárt 3 napja'], nextCursor: null }),
      )
    const list = mountList(fetchPage)

    setLocale('hu', { remember: false })
    answerEnglish({ items: ['Overdue by 3 day(s)'], nextCursor: null })
    await flushPromises()

    expect(list.items.value).toEqual(['Lejárt 3 napja'])
  })
})

/** Answers as the server does: in the language the request was sent in. */
function inRequestLanguage<T>(english: () => Promise<T>, hungarian: () => Promise<T>): Promise<T> {
  return locale.value === 'hu' ? hungarian() : english()
}

describe('useAction', () => {
  it('flags a write refused because the data changed since it was read, and clears the flag on the next run', async () => {
    let fail = true
    const action = useAction(() =>
      fail ? Promise.reject(new ApiError('It changed in the meantime.', 409, 'http', 'web.etag.version_mismatch')) : Promise.resolve('saved'),
    )
    await action.run()
    expect(action.stale.value).toBe(true)
    fail = false
    expect(await action.run()).toBe('saved')
    expect(action.stale.value).toBe(false)
  })

  it('does not flag other failures as stale data', async () => {
    const action = useAction(() => Promise.reject(new ApiError('Not allowed in this state.', 409, 'http', 'error.filing.notPayable')))
    await action.run()
    expect(action.error.value).toBe('Not allowed in this state.')
    expect(action.stale.value).toBe(false)
  })
})
