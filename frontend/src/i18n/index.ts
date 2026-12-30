import { computed } from 'vue'
import { createI18n } from 'vue-i18n'
import type { Leaves } from './catalog'
import { en, hu } from './messages'

/**
 * The app speaks English by default and Hungarian on request. The choice is remembered in
 * localStorage and never guessed from the browser. Every UI string comes from the catalogs in
 * `messages/` through `t` below, whose key type is the catalog's paths: a typo or a missing key fails
 * the typecheck. (vue-i18n's own `t` and `$t` accept any string, so components do not use them.)
 *
 * Message syntax is vue-i18n's: `{name}` is filled from the params, `a | b` are plural forms picked
 * by `tn`, and a literal `@`, `{`, `}` or `|` is written `{'@'}`.
 */

export type Locale = 'en' | 'hu'
export const LOCALES: readonly Locale[] = ['en', 'hu']
export type MessageKey = Leaves<typeof en>

const STORAGE_KEY = 'locale'

function readStored(): Locale | null {
  try {
    const value = localStorage.getItem(STORAGE_KEY)
    return value === 'hu' || value === 'en' ? value : null
  } catch {
    // Blocked storage: no choice on this device, so the default or the server's setting applies.
    return null
  }
}

/** True when the owner picked a language on this device; it then wins over the server's setting. */
export function hasStoredLocale(): boolean {
  return readStored() !== null
}

function storedLocale(): Locale {
  return readStored() ?? 'en'
}

export const i18n = createI18n({
  legacy: false,
  locale: storedLocale(),
  fallbackLocale: 'en',
  messages: { en, hu },
  // Keys are checked by the typecheck; dynamic ones (backend codes) are checked with `has` first.
  missingWarn: false,
  fallbackWarn: false,
})

/** The chosen language; reading it in a render makes the render follow a switch. */
export const locale = computed<Locale>(() => (i18n.global.locale.value === 'hu' ? 'hu' : 'en'))

/**
 * Switches the language and sets `<html lang>` so screen readers pronounce it right. With `remember`
 * (the default) the choice is kept on this device; the server's setting applied at start-up is not.
 */
export function setLocale(next: Locale, { remember = true }: { remember?: boolean } = {}): void {
  i18n.global.locale.value = next
  document.documentElement.lang = next
  if (!remember) return
  try {
    localStorage.setItem(STORAGE_KEY, next)
  } catch {
    // The choice still applies for this visit; it just is not remembered.
  }
}

/** Called once at start-up: `<html lang>` follows the stored choice. */
export function applyDocumentLocale(): void {
  document.documentElement.lang = locale.value
}

type Params = Record<string, unknown>

/**
 * A Hungarian number written with its ordinal period ("január 11.") drops the period when a suffix
 * joins it with a hyphen: "január 11-ig" (AkH. 12. kiadás, 295.). A message writes "{date}-ig" and
 * the date arrives with its period, so the join is made here, once for every message.
 */
export function joinSuffixes(text: string): string {
  return text.replace(/(\d)\.(?=-\p{L})/gu, '$1')
}

export function t(key: MessageKey, params?: Params): string {
  return joinSuffixes(i18n.global.t(key, params ?? {}))
}

/** A message with plural forms (`no file | one file | {count} files`); `count` is also a param. */
export function tn(key: MessageKey, count: number, params?: Params): string {
  return joinSuffixes(i18n.global.t(key, { count, ...params }, count))
}

/** True when the catalog has a message for a key built at runtime, such as a backend issue code. */
export function has(key: string): key is MessageKey {
  return i18n.global.te(key, 'en')
}

/** The placeholders a message expects: `{name}` → `name`. */
function placeholders(key: MessageKey): string[] {
  const source = i18n.global.getLocaleMessage(locale.value)
  const raw = key.split('.').reduce<unknown>((node, part) => (node && typeof node === 'object' ? (node as Params)[part] : undefined), source)
  if (typeof raw !== 'string') return []
  return [...raw.matchAll(/\{\s*(\w+)\s*\}/g)].map((m) => m[1] ?? '')
}

/**
 * Text for something the backend names by a stable code: the catalog's message for `key` when it
 * exists and every value it needs is in `params`, else the backend's own (already localised) message.
 * A half-filled sentence would be worse than the server's wording.
 */
export function tBackend(key: string, params: Params | null | undefined, fallback: string): string {
  if (!has(key)) return fallback
  const values = params ?? {}
  if (placeholders(key).some((name) => values[name] === undefined || values[name] === null)) return fallback
  return t(key, values)
}
