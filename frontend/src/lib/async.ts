import { onMounted, ref, shallowRef, watch, type Ref, type ShallowRef } from 'vue'
import { errorMessage } from '@/api/client'
import { VERSION_MISMATCH } from '@/api/etag'
import type { Page } from '@/api/paging'
import { locale, type Locale } from '@/i18n'

export interface Resource<T> {
  data: ShallowRef<T | undefined>
  error: Ref<string | null>
  loading: Ref<boolean>
  /** Loads again; the last data stays visible while it runs. */
  reload: () => Promise<void>
}

/**
 * One loaded value with its loading and error state. Every screen reads its data through this, so
 * every screen has the same loading, error-with-retry and empty behaviour.
 */
export function useResource<T>(load: () => Promise<T>, options: { immediate?: boolean } = {}): Resource<T> {
  const data = shallowRef<T>()
  const error = ref<string | null>(null)
  const loading = ref(false)
  let generation = 0

  async function reload() {
    const mine = ++generation
    loading.value = true
    error.value = null
    try {
      const value = await load()
      if (mine === generation) data.value = value
    } catch (e) {
      if (mine === generation) error.value = errorMessage(e)
    } finally {
      if (mine === generation) loading.value = false
    }
  }

  if (options.immediate !== false) onMounted(() => void reload())
  // The server words its texts (issues, alerts, questions) in the requested language: after a
  // switch, whatever is on screen or still on its way is fetched again so it does not stay in the
  // old language. A switch during the first load happens at start-up, when a device without its
  // own language takes the server's; the answer asked in the old language is then dropped.
  watch(locale, () => {
    if (data.value !== undefined || loading.value) void reload()
  })
  return { data, error, loading, reload }
}

export interface PagedList<T> {
  /** The pages loaded so far, in order. */
  items: ShallowRef<T[]>
  /** Another page follows the ones loaded. */
  hasMore: Ref<boolean>
  error: Ref<string | null>
  loading: Ref<boolean>
  /** The first page has arrived: until then an empty `items` means "not loaded", not "no items". */
  loaded: Ref<boolean>
  /**
   * The language the shown items were asked in. Right after a language switch it is still the old
   * one, until the reload arrives: a page shows no server-worded text while it differs from `locale`.
   */
  loadedIn: Ref<Locale | null>
  /** Starts again from the first page (after a filter change or a write); the old items stay visible while it runs. */
  reload: () => Promise<void>
  /** Appends the next page; does nothing while a page is loading or after the last one. */
  loadMore: () => Promise<void>
  /** Repeats the load that failed: the next page when the pages before it are shown, else the first. */
  retry: () => Promise<void>
}

/**
 * A paged list (D5) with "load more": the same loading, error-with-retry and language behaviour as
 * [useResource]. A page that arrives after a reload started is dropped, so pages never mix.
 */
export function usePagedList<T>(fetchPage: (cursor: string | undefined) => Promise<Page<T>>, options: { immediate?: boolean } = {}): PagedList<T> {
  const items = shallowRef<T[]>([])
  const error = ref<string | null>(null)
  const loading = ref(false)
  const loaded = ref(false)
  const hasMore = ref(false)
  const loadedIn = ref<Locale | null>(null)
  let cursor: string | undefined
  let failedAppend = false
  let generation = 0

  async function load(from: string | undefined, append: boolean) {
    const mine = ++generation
    const askedIn = locale.value
    loading.value = true
    error.value = null
    try {
      const page = await fetchPage(from)
      if (mine !== generation) return
      items.value = append ? [...items.value, ...page.items] : page.items
      loadedIn.value = askedIn
      cursor = page.nextCursor ?? undefined
      hasMore.value = cursor !== undefined
      loaded.value = true
    } catch (e) {
      if (mine !== generation) return
      error.value = errorMessage(e)
      failedAppend = append
    } finally {
      if (mine === generation) loading.value = false
    }
  }

  const reload = () => load(undefined, false)
  async function loadMore() {
    if (loading.value || !hasMore.value) return
    await load(cursor, true)
  }
  const retry = () => (failedAppend ? loadMore() : reload())

  if (options.immediate !== false) onMounted(() => void reload())
  watch(locale, () => {
    if (items.value.length > 0 || hasMore.value || loading.value) void reload()
  })
  return { items, hasMore, error, loading, loaded, loadedIn, reload, loadMore, retry }
}

export interface Action<A extends unknown[], R> {
  run: (...args: A) => Promise<R | undefined>
  pending: Ref<boolean>
  error: Ref<string | null>
  /** What the last run failed with, for a refusal the page acts on (see `partnerHolding`). */
  failure: Ref<unknown>
  /** The last run failed because the data changed since it was read: show the latest, then let the owner redo it. */
  stale: Ref<boolean>
}

/** A button's work: pending while it runs (so it cannot be pressed twice) and its error message. */
export function useAction<A extends unknown[], R>(fn: (...args: A) => Promise<R>): Action<A, R> {
  const pending = ref(false)
  const error = ref<string | null>(null)
  const failure = shallowRef<unknown>(null)
  const stale = ref(false)
  async function run(...args: A): Promise<R | undefined> {
    if (pending.value) return undefined
    pending.value = true
    error.value = null
    failure.value = null
    stale.value = false
    try {
      return await fn(...args)
    } catch (e) {
      error.value = errorMessage(e)
      failure.value = e
      stale.value = (e as { code?: unknown } | null)?.code === VERSION_MISMATCH
      return undefined
    } finally {
      pending.value = false
    }
  }
  return { run, pending, error, failure, stale }
}
