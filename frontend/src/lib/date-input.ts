import type { Locale } from '@/i18n'

/**
 * Dates as the owner types them, always year first so day and month cannot be swapped: "2026-12-27"
 * in English, "2026. 12. 27." in Hungarian. The model is always ISO (`2026-12-27`) or empty; text that is not (yet) a real date stays as typed
 * so the form can flag it instead of silently keeping the old value.
 */

const ISO = /^(\d{4})-(\d{2})-(\d{2})$/

function isRealDate(y: number, m: number, d: number): boolean {
  if (y < 1900 || y > 2200 || m < 1 || m > 12 || d < 1) return false
  return d <= new Date(Date.UTC(y, m, 0)).getUTCDate()
}

function iso(y: number, m: number, d: number): string {
  return `${String(y).padStart(4, '0')}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`
}

/** True for a real calendar date in ISO form. */
export function isIsoDate(value: string): boolean {
  const m = ISO.exec(value)
  return !!m && isRealDate(Number(m[1]), Number(m[2]), Number(m[3]))
}

/** ISO → the language's typed form; anything else is returned as it is. */
export function formatDateInput(value: string, lang: Locale): string {
  const m = ISO.exec(value)
  if (!m) return value
  const [, y, mo, d] = m
  return lang === 'hu' ? `${y}. ${mo}. ${d}.` : `${y}-${mo}-${d}`
}

/**
 * Typed text → ISO, or null when it is not a complete real date: year, month, day with any
 * separators, in either language. A day-first date ("12/11/2026") is refused rather than guessed.
 */
export function parseDateInput(text: string): string | null {
  const parts = text.trim().split(/\D+/).filter(Boolean)
  if (parts.length !== 3 || parts[0]?.length !== 4) return null
  const [y, m, d] = parts.map(Number) as [number, number, number]
  return isRealDate(y, m, d) ? iso(y, m, d) : null
}

/**
 * While typing at the end of the field: the digits so far with the separators put in, so "20261227"
 * reads "2026-12-27" in English and "2026. 12. 27." in Hungarian.
 */
export function maskDateInput(text: string, lang: Locale): string {
  const digits = text.replace(/\D/g, '').slice(0, 8)
  const y = digits.slice(0, 4)
  const m = digits.slice(4, 6)
  const d = digits.slice(6, 8)
  if (digits.length <= 4) return y
  if (lang === 'en') return digits.length <= 6 ? `${y}-${m}` : `${y}-${m}-${d}`
  if (digits.length <= 6) return `${y}. ${m}`
  return digits.length < 8 ? `${y}. ${m}. ${d}` : `${y}. ${m}. ${d}.`
}

/** The typing pattern shown while the field is focused and empty. */
export function datePattern(lang: Locale): string {
  return lang === 'hu' ? 'éééé. hh. nn.' : 'yyyy-mm-dd'
}

/** The days of a month's calendar page, Monday first, with the leading and trailing days of the neighbours. */
export function monthGrid(year: number, month: number): { iso: string; day: number; inMonth: boolean }[] {
  const first = new Date(Date.UTC(year, month - 1, 1))
  const lead = (first.getUTCDay() + 6) % 7
  const start = Date.UTC(year, month - 1, 1 - lead)
  const days: { iso: string; day: number; inMonth: boolean }[] = []
  for (let i = 0; i < 42; i++) {
    const date = new Date(start + i * 86_400_000)
    days.push({
      iso: iso(date.getUTCFullYear(), date.getUTCMonth() + 1, date.getUTCDate()),
      day: date.getUTCDate(),
      inMonth: date.getUTCMonth() === month - 1,
    })
  }
  return days
}

/** An ISO date moved by whole days or months (a month move keeps the day where the month allows). */
export function shiftDate(value: string, by: { days?: number; months?: number }): string {
  const m = ISO.exec(value)
  if (!m) return value
  let [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])]
  if (by.months) {
    const total = y * 12 + (mo - 1) + by.months
    y = Math.floor(total / 12)
    mo = (total % 12) + 1
    d = Math.min(d, new Date(Date.UTC(y, mo, 0)).getUTCDate())
  }
  const date = new Date(Date.UTC(y, mo - 1, d + (by.days ?? 0)))
  return iso(date.getUTCFullYear(), date.getUTCMonth() + 1, date.getUTCDate())
}
