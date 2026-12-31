import { joinSuffixes, locale, t, type Locale } from '@/i18n'
import type { Money } from '@/api/types'

/**
 * Money, dates and periods in the chosen language: English uses British conventions ("HUF 36,000",
 * "20 January 2027"), Hungarian its own ("36 000 Ft", "2027. január 20."). Every displayed amount
 * and date goes through here so the whole app reads the same. Each function reads the current
 * language, so a render that calls it follows a language switch.
 */

const INTL_LOCALE: Record<Locale, string> = { en: 'en-GB', hu: 'hu-HU' }

interface Formatters {
  integer: Intl.NumberFormat
  decimal: Intl.NumberFormat
  longDate: Intl.DateTimeFormat
  shortDate: Intl.DateTimeFormat
  monthYear: Intl.DateTimeFormat
  monthShort: Intl.DateTimeFormat
  monthOnly: Intl.DateTimeFormat
  dateTime: Intl.DateTimeFormat
  wallDateTime: Intl.DateTimeFormat
  currencies: Map<string, Intl.NumberFormat>
}

const cache = new Map<Locale, Formatters>()

function formatters(lang: Locale = locale.value): Formatters {
  let f = cache.get(lang)
  if (!f) {
    const tag = INTL_LOCALE[lang]
    f = {
      // hu-HU leaves four-digit numbers ungrouped ("1235"); amounts sit in right-aligned columns,
      // so every amount is grouped the same way: "1 235", "36 000".
      integer: new Intl.NumberFormat(tag, { maximumFractionDigits: 0, minimumFractionDigits: 0, useGrouping: 'always' }),
      decimal: new Intl.NumberFormat(tag, { maximumFractionDigits: 2, useGrouping: 'always' }),
      longDate: new Intl.DateTimeFormat(tag, { year: 'numeric', month: 'long', day: 'numeric' }),
      shortDate: new Intl.DateTimeFormat(tag, { month: 'short', day: 'numeric' }),
      monthYear: new Intl.DateTimeFormat(tag, { year: 'numeric', month: 'long' }),
      monthShort: new Intl.DateTimeFormat(tag, { month: 'short' }),
      monthOnly: new Intl.DateTimeFormat(tag, { month: 'long' }),
      dateTime: new Intl.DateTimeFormat(tag, {
        year: 'numeric',
        month: 'short',
        day: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        timeZone: 'Europe/Budapest',
      }),
      // A wall time the server already wrote in Budapest time: read as UTC so it is shown unchanged.
      wallDateTime: new Intl.DateTimeFormat(tag, { year: 'numeric', month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZone: 'UTC' }),
      currencies: new Map(),
    }
    cache.set(lang, f)
  }
  return f
}

/**
 * Forints have no decimals here unless [filler] asks for them; other currencies show cents. Hungarian
 * writes "Ft", English "HUF".
 */
function currencyFormat(currency: string, lang: Locale, filler = false): Intl.NumberFormat {
  const f = formatters(lang)
  const key = filler ? `${currency}:filler` : currency
  let format = f.currencies.get(key)
  if (!format) {
    const whole = currency === 'HUF' && !filler
    format = new Intl.NumberFormat(INTL_LOCALE[lang], {
      style: 'currency',
      currency,
      currencyDisplay: currency === 'HUF' && lang === 'hu' ? 'symbol' : 'code',
      minimumFractionDigits: whole ? 0 : 2,
      maximumFractionDigits: whole ? 0 : 2,
      useGrouping: 'always',
    })
    f.currencies.set(key, format)
  }
  return format
}

/** A plain number, exact decimal text, or Money from the API (its amount is decimal text). */
export type Amount = number | string | Money | null | undefined

/** The amount as a number, for display, comparisons and ratios; never sent back to the API. */
export function toNumber(value: Amount): number | null {
  if (value === null || value === undefined || value === '') return null
  if (typeof value === 'object') return toNumber(value.amount)
  const n = typeof value === 'number' ? value : Number(value)
  return Number.isFinite(n) ? n : null
}

/** The currency an amount names itself (Money), else the one given beside it. */
function currencyOf(value: Amount, currency: string | null | undefined): string | null | undefined {
  return value !== null && typeof value === 'object' ? value.currency : currency
}

/** A forint amount typed by the owner, as the API takes it: exact text, never a binary float. */
export function hufMoney(value: number): Money {
  return { amount: decimalText(value), currency: 'HUF' }
}

/**
 * A number as plain decimal text, the only form the server reads an amount in: JavaScript writes
 * very small and very large numbers with an exponent ("1e-7"), which the server refuses.
 */
export function decimalText(value: number): string {
  const text = String(value)
  const exponent = /^(-?)(\d)(?:\.(\d+))?e([+-]\d+)$/.exec(text)
  if (!exponent) return text
  const [, sign, lead, rest = '', power] = exponent
  const digits = lead + rest
  const point = 1 + Number(power)
  if (point <= 0) return `${sign}0.${'0'.repeat(-point)}${digits}`
  if (point >= digits.length) return sign + digits + '0'.repeat(point - digits.length)
  return `${sign}${digits.slice(0, point)}.${digits.slice(point)}`
}

/**
 * Intl writes a negative number with a hyphen ("-4"); shown amounts use the typographic minus sign
 * (U+2212) instead. Form fields keep the hyphen, so what is typed and parsed stays plain ASCII.
 */
function minus(text: string): string {
  return text.replace(/-/g, '\u2212')
}

/** Intl rounds half-even on some engines; NAV rounds half up (away from zero for payables). */
function roundHuf(n: number): number {
  const rounded = Math.sign(n) * Math.round(Math.abs(n))
  return rounded === 0 ? 0 : rounded
}

/** Whole forints without the unit, for tables whose header names it: 36000 → "36,000" / "36 000". */
export function formatNumberHuf(value: Amount): string {
  const n = toNumber(value)
  return n === null ? '–' : minus(formatters().integer.format(roundHuf(n)))
}

/** "HUF 36,000" / "36 000 Ft"; a negative one "−HUF 2,699" / "−2 699 Ft". */
export function formatHuf(value: Amount): string {
  return moneyText(moneyParts(toNumber(value), 'HUF'))
}

/**
 * How a forint amount is written: `whole` rounds to whole forints as NAV rounds payables; `exact` keeps
 * the fillér an amount has ("HUF 9,226.52", a whole one stays "HUF 9,226"), for invoice and payment
 * amounts a person compares with each other; `thousands` is thousand forints, as the '65 form is filed.
 * Display only: no stored or filed figure changes.
 */
export type MoneyPrecision = 'whole' | 'exact' | 'thousands'

/** An amount in its own currency: "EUR 1,234.50" / "1 234,50 EUR"; forints as formatHuf, or to the fillér when `exact`. */
export function formatMoney(value: Amount, currency?: string | null, precision: MoneyPrecision = 'whole'): string {
  return moneyText(moneyParts(value, currency, precision))
}

/** The parts written out as one text, the way <Money> shows them. */
function moneyText(parts: MoneyParts | null): string {
  if (!parts) return '–'
  return parts.sign + (parts.unitFirst ? `${parts.unit}\u00A0${parts.num}` : `${parts.num}\u00A0${parts.unit}`)
}

/**
 * An amount's sign, figure and unit, the one place money is written (formatMoney and <Money>, which
 * styles the unit quieter). The unit's place follows the language: "HUF" before the number in
 * English, "Ft" after it in Hungarian; the minus sign (U+2212) always comes first: "−HUF 2,699",
 * "−2 699 Ft", as the server's texts write it.
 */
export interface MoneyParts {
  sign: string
  num: string
  unit: string
  unitFirst: boolean
}

export function moneyParts(value: Amount, currency: string | null | undefined, precision: MoneyPrecision = 'whole'): MoneyParts | null {
  const n = toNumber(value)
  if (n === null) return null
  const lang = locale.value
  const code = currencyOf(value, currency) || 'HUF'
  const thousands = precision === 'thousands'
  const filler = precision === 'exact' && code === 'HUF' && Math.round(Math.abs(n) * 100) % 100 !== 0
  const shown = thousands || (code === 'HUF' && !filler) ? roundHuf(n) : n
  const sign = shown < 0 ? '\u2212' : ''
  const magnitude = Math.abs(shown)
  if (thousands) return { sign, num: formatters(lang).integer.format(magnitude), unit: t('common.units.thousandHuf'), unitFirst: false }
  let parts: Intl.NumberFormatPart[]
  try {
    parts = currencyFormat(code, lang, filler).formatToParts(magnitude)
  } catch {
    // Not an ISO currency code (a typo on an invoice): number first, the code as written.
    return { sign, num: formatters(lang).decimal.format(magnitude), unit: code, unitFirst: false }
  }
  const unitIndex = parts.findIndex((p) => p.type === 'currency')
  const firstNumber = parts.findIndex((p) => p.type === 'integer')
  const num = parts
    .filter((p) => p.type !== 'currency' && p.type !== 'literal')
    .map((p) => p.value)
    .join('')
  return { sign, num, unit: parts[unitIndex]?.value ?? code, unitFirst: unitIndex >= 0 && unitIndex < firstNumber }
}

/** Plain number with the language's separators, up to two decimals: 0.45 → "0.45" / "0,45". */
export function formatDecimal(value: Amount): string {
  const n = toNumber(value)
  return n === null ? '–' : minus(formatters().decimal.format(n))
}

/** A share as percent: 0.27 → "27%". */
export function formatPercent(value: Amount): string {
  const n = toNumber(value)
  return n === null ? '–' : `${minus(formatters().decimal.format(n * 100))}%`
}

/** "2026-01-20" is a calendar day, not an instant: parse it in local time so it never shifts a day. */
export function parseDay(iso: string): Date {
  const [y, m, d] = iso.slice(0, 10).split('-').map(Number)
  return new Date(y ?? 1970, (m ?? 1) - 1, d ?? 1)
}

/** "20 January 2027" / "2027. január 20." */
export function formatDate(iso: string | null | undefined): string {
  if (!iso) return '–'
  return formatters().longDate.format(parseDay(iso))
}

/** A day inside a sentence, held together with no-break spaces so a narrow screen never splits it. */
export function formatDateInSentence(iso: string | null | undefined): string {
  return keepWhole(formatDate(iso))
}

/**
 * A server text with its ISO dates ("2026-12-05") written the way the language writes a day, a
 * period it writes "2026-11-01..2026-11-30" as the period ("November 2026"), a month "2026-11" as
 * "November 2026", and a Budapest wall time ("2026-12-29T08:00") as "29 December 2026 at 08:00"; each
 * is kept whole, as in [formatDateInSentence]. A month joined to a hyphen or a word (an invoice number
 * such as "SZ-2026-0105") is not a month and stays as it is.
 */
export function formatDatesIn(text: string): string {
  return joinSuffixes(
    text
      .replace(/\b(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?\b/g, (_, y: string, mo: string, d: string, h: string, mi: string) =>
        keepWhole(formatters().wallDateTime.format(new Date(Date.UTC(+y, +mo - 1, +d, +h, +mi)))),
      )
      .replace(/\b(\d{4}-\d{2}-\d{2})\.\.(\d{4}-\d{2}-\d{2})\b(\.?)/g, (_, start: string, end: string, stop: string) =>
        endSentence(keepWhole(formatPeriod(start, end)), stop),
      )
      .replace(/\b(\d{4}-\d{2}-\d{2})\b(\.?)/g, (_, iso: string, stop: string) => endSentence(formatDateInSentence(iso), stop))
      .replace(/(?<![\w-])(\d{4}-(?:0[1-9]|1[0-2]))(?![\w-])/g, (_, yearMonth: string) => keepWhole(formatters().monthYear.format(parseDay(`${yearMonth}-01`)))),
  )
}

/**
 * "ÁFA-bevallás és -befizetés" with no line ending on a hyphen: a word joiner (U+2060, never drawn)
 * after each hyphen inside or at the start of a word. A non-breaking hyphen would do the same but
 * draws as a dot in the app's font. Hyphens between digits (dates, ranges) are left alone.
 */
export function keepHyphenatedWordsWhole(text: string): string {
  return text.replace(/(^|[\p{L}\s])-(?=\p{L})/gu, '$1-\u2060')
}

/**
 * A text the server wrote, as every page shows it: its dates in the app's format ([formatDatesIn]) and
 * no line ending on the hyphen of a word ([keepHyphenatedWordsWhole]). The one way server texts reach
 * the screen.
 */
export function serverText(text: string): string {
  return keepHyphenatedWordsWhole(formatDatesIn(text))
}

/** No-break spaces inside each date; a range may still break around its dash. */
function keepWhole(dates: string): string {
  return dates
    .split(' – ')
    .map((date) => date.replace(/ /g, '\u00A0'))
    .join(' – ')
}

/** One full stop where a Hungarian date's own ("április 5.") meets the sentence's. */
function endSentence(date: string, stop: string): string {
  return date.endsWith('.') ? date : date + stop
}

/** "20 Jan" / "jan. 20." for dense lists. */
export function formatShortDate(iso: string | null | undefined): string {
  if (!iso) return '–'
  return formatters().shortDate.format(parseDay(iso))
}

/** A short day ("20 Jan" / "jan. 20.") inside a sentence, held together like [formatDateInSentence]. */
export function formatShortDateInSentence(iso: string | null | undefined): string {
  return keepWhole(formatShortDate(iso))
}

/** "20 Jan 2027, 14:05" / "2027. jan. 20. 14:05" in Budapest time, for timestamps. */
export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '–'
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : formatters().dateTime.format(d)
}

export function todayIso(now: Date = new Date()): string {
  const y = now.getFullYear()
  const m = String(now.getMonth() + 1).padStart(2, '0')
  const d = String(now.getDate()).padStart(2, '0')
  return `${y}-${m}-${d}`
}

/** Whole days from [today] to [iso]; negative when it is in the past. */
export function daysUntil(iso: string, today: string = todayIso()): number {
  const ms = parseDay(iso).getTime() - parseDay(today).getTime()
  return Math.round(ms / 86_400_000)
}

/** "today", "tomorrow", "in 5 days", "yesterday", "3 days ago". */
export function formatRelativeDay(iso: string, today: string = todayIso()): string {
  const days = daysUntil(iso, today)
  if (days === 0) return t('common.time.today')
  if (days === 1) return t('common.time.tomorrow')
  if (days === -1) return t('common.time.yesterday')
  if (days > 1) return t('common.time.inDays', { count: days })
  return t('common.time.daysAgo', { count: -days })
}

/**
 * How near a deadline still to be met is: as [formatRelativeDay], but once it has passed it says it is
 * overdue and names the day ("overdue, the deadline was 21 December 2026"), worded as the overdue
 * alert is, since a red "8 days ago" alone does not say so. [sentenceStart] for its own sentence; [short]
 * names the day short ("6 Apr"), where a phone row has little room.
 */
export function formatDeadlineDay(iso: string, today: string = todayIso(), options: { sentenceStart?: boolean; short?: boolean } = {}): string {
  if (daysUntil(iso, today) >= 0) return formatRelativeDay(iso, today)
  const text = t('common.time.overdueSince', { date: options.short ? formatShortDateInSentence(iso) : formatDateInSentence(iso) })
  return options.sentenceStart ? text.charAt(0).toLocaleUpperCase(locale.value) + text.slice(1) : text
}

const ROMAN = ['I.', 'II.', 'III.', 'IV.']

/**
 * A filing period in words: a month "November 2026", a quarter "Q3 2026" / "2026. III. negyedév",
 * a year "2026", anything else as a date range.
 */
export function formatPeriod(start: string, end: string): string {
  const s = parseDay(start)
  const e = parseDay(end)
  const startsMonth = s.getDate() === 1
  const endsMonth = new Date(e.getFullYear(), e.getMonth(), e.getDate() + 1).getDate() === 1
  if (startsMonth && endsMonth && s.getFullYear() === e.getFullYear()) {
    const months = e.getMonth() - s.getMonth() + 1
    if (months === 1) return formatters().monthYear.format(s)
    if (months === 3 && s.getMonth() % 3 === 0) {
      const quarter = s.getMonth() / 3 + 1
      return t('common.time.quarter', { year: s.getFullYear(), quarter, roman: ROMAN[quarter - 1] })
    }
    if (months === 12) return `${s.getFullYear()}`
  }
  return `${formatDate(start)} – ${formatDate(end)}`
}

/** For a calendar tile: "2027-01-20" → { day: "20", month: "Jan" / "jan." }. */
export function dateTile(iso: string): { day: string; month: string } {
  const d = parseDay(iso)
  return { day: String(d.getDate()), month: formatters().monthShort.format(d) }
}

/** "2026-07" → "July 2026" / "2026. július". */
export function formatMonth(yearMonth: string): string {
  return formatters().monthYear.format(parseDay(`${yearMonth}-01`))
}

/** [formatMonth] kept on one line inside a sentence, as [formatDateInSentence] keeps a day. */
export function formatMonthInSentence(yearMonth: string): string {
  return keepWhole(formatMonth(yearMonth))
}

/** "2026-07" → "July" / "július", where the year is already on screen. */
export function formatMonthName(yearMonth: string): string {
  return formatters().monthOnly.format(parseDay(`${yearMonth}-01`))
}

/**
 * Reads an amount as typed in the chosen language. English: "1,234.56" (commas group). Hungarian:
 * "1 234,56" or "1234.56" (spaces group, comma or point for decimals). A trailing "Ft"/"HUF" is
 * ignored. Empty → null; anything that is not a number → NaN, so the form can say so instead of
 * saving a guess.
 */
export function parseAmount(text: string | null | undefined, lang: Locale = locale.value): number | null {
  let cleaned = (text ?? '').replace(/[\s  ]/g, '').replace(/(Ft|HUF)$/i, '').replace(/^HUF/i, '')
  if (cleaned === '') return null
  cleaned = lang === 'en' ? cleaned.replace(/,(?=\d{3}(\D|$))/g, '') : cleaned.replace(',', '.')
  if (!/^-?\d+(\.\d+)?$/.test(cleaned)) return Number.NaN
  return Number(cleaned)
}

/** The inverse for form fields: 1234.5 → "1234.5" / "1234,5" (no grouping, so it parses back unchanged). */
export function amountInput(value: Amount, lang: Locale = locale.value): string {
  if (value === null || value === undefined) return ''
  const text = typeof value === 'object' ? value.amount : String(value)
  return lang === 'hu' ? text.replace('.', ',') : text
}

export function formatBytes(bytes: number): string {
  const decimal = formatters().decimal
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${decimal.format(bytes / 1024)} KB`
  return `${decimal.format(bytes / 1024 / 1024)} MB`
}

/**
 * A file name cut after each separator ("_", ".", a space, or a "-" that does not join two digits, so a
 * date like 2026-11-01 stays one part), for a narrow screen to break a long name between its parts
 * rather than inside a word, a number or a date.
 */
export function fileNameParts(name: string): string[] {
  const parts: string[] = []
  let current = ''
  for (let i = 0; i < name.length; i++) {
    const c = name[i]!
    current += c
    const next = name[i + 1]
    const separator = c === '_' || c === '.' || c === ' ' || (c === '-' && !(/\d/.test(name[i - 1] ?? '') && /\d/.test(next ?? '')))
    if (separator && next !== undefined && !/[_. -]/.test(next)) {
      parts.push(current)
      current = ''
    }
  }
  if (current) parts.push(current)
  return parts
}
