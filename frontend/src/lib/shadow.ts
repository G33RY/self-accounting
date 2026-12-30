import type { FilingKind, ShadowComparison } from '@/api/types'
import { t, type MessageKey } from '@/i18n'
import { parseAmount } from '@/lib/format'
import { taxType, taxTypeShort, vatRowLabel } from '@/lib/labels'

/**
 * The shadow phase: the accountant's returns from before the app took over, next to the app's own
 * figures for the same period. Keys are the backend's (`ReturnFigures`): VAT `<row>.base` /
 * `<row>.tax` in thousand forints, 2658 `TB`, `SZOCHO`, `SZJA` and HIPA `tax` in forints.
 */

export interface FigureRow {
  key: string
  /** The app's figure; a figure the app does not list is a zero it computed. */
  app: number
  /** The accountant's, or null while it is not recorded. */
  accountant: number | null
  /** Accountant minus app, from the backend's comparison; null while the accountant's is missing. */
  difference: number | null
  /** A figure every recording must hold that is not recorded yet. */
  missing: boolean
}

const CONTRIBUTION_ORDER = ['TB', 'SZOCHO', 'SZJA']

/** Return order: VAT rows by number, base before tax; 2658 as on the form. */
export function compareKeys(a: string, b: string): number {
  const ia = CONTRIBUTION_ORDER.indexOf(a)
  const ib = CONTRIBUTION_ORDER.indexOf(b)
  if (ia >= 0 || ib >= 0) return (ia < 0 ? 99 : ia) - (ib < 0 ? 99 : ib)
  return a.localeCompare(b, 'en', { numeric: true })
}

/** Every figure either side has, in return order. */
export function comparisonRows(c: ShadowComparison): FigureRow[] {
  const filed = c.accountant?.figures ?? {}
  const differences = new Map(c.differences.map((d) => [d.key, d.difference]))
  const missing = new Set(c.missingFigures)
  const keys = new Set([...Object.keys(c.appFigures), ...Object.keys(filed), ...c.missingFigures])
  return [...keys].sort(compareKeys).map((key) => {
    const accountant = filed[key] ?? null
    return {
      key,
      app: c.appFigures[key] ?? 0,
      accountant,
      difference: accountant === null ? null : (differences.get(key) ?? 0),
      missing: missing.has(key),
    }
  })
}

/** Shown before "show all": a row with a figure on either side, a difference, or one still missing. */
export function isNotable(row: FigureRow): boolean {
  return row.app !== 0 || (row.accountant ?? 0) !== 0 || (row.difference ?? 0) !== 0 || row.missing
}

/**
 * "07 · Domestic sales, 27% — base", "84 · Payable" (rows 82–86 have a tax column only), or
 * "Social security contribution (TB)". VAT row names are the ones "Lines of the return" shows.
 */
export function figureLabel(key: string, kind: FilingKind): string {
  if (kind === 'VAT_RETURN') {
    const [row = key, part] = key.split('.')
    const name = vatRowName(row)
    const partLabel = part === 'base' ? t('filings.shadow.base') : t('filings.shadow.tax')
    if (!name) return t('filings.shadow.vatFigure', { row, part: partLabel })
    return vatRowKeys(row).length === 1 ? vatRowTitle(row) : t('filings.shadow.vatFigureNamed', { row, name, part: partLabel })
  }
  if (kind === 'HIPA') return taxType.HIPA
  return (taxType as Record<string, string | undefined>)[key] ?? key
}

function vatRowName(row: string): string | undefined {
  return (vatRowLabel as Record<string, string | undefined>)[row]
}

/** "18 · EU services received (reverse charge)", or just "03" for a row the app has no name for. */
function vatRowTitle(row: string): string {
  const name = vatRowName(row)
  return name ? t('filings.shadow.vatRowNamed', { row, name }) : row
}

/** A field of the typing form; a VAT row with base and tax gets one heading over its two fields. */
export interface EntryItem {
  key: string
  label: string
  /** Read before the label by screen readers, so "Base" is heard as the row's base. */
  labelPrefix?: string
  /** The row's title, on the first of its fields. */
  heading?: string
}

export function entryItems(keys: readonly string[], kind: FilingKind): EntryItem[] {
  return keys.map((key, i) => {
    const [row = key, part] = key.split('.')
    if (kind !== 'VAT_RETURN' || vatRowKeys(row).length === 1) return { key, label: figureLabel(key, kind) }
    const title = vatRowTitle(row)
    return {
      key,
      label: part === 'base' ? t('filings.shadow.entry.base') : t('filings.shadow.entry.tax'),
      labelPrefix: title,
      heading: keys[i - 1]?.startsWith(`${row}.`) ? undefined : title,
    }
  })
}

/** The label where a table has little room: the VAT label in full (it may wrap), "TB", "HIPA". */
export function figureShort(key: string, kind: FilingKind): string {
  if (kind === 'VAT_RETURN') return figureLabel(key, kind)
  if (kind === 'HIPA') return taxTypeShort.HIPA
  return (taxTypeShort as Record<string, string | undefined>)[key] ?? key
}

/** What an abbreviated label stands for ("TB" → its full name); a VAT label is already complete. */
export function figureHint(key: string, kind: FilingKind): string | null {
  return kind === 'VAT_RETURN' ? null : figureLabel(key, kind)
}

/** VAT rows 82–86 (carry-over, balance, payable, claim, carried forward) have a tax column only. */
export function vatRowKeys(row: string): string[] {
  return Number(row) >= 82 ? [`${row}.tax`] : [`${row}.base`, `${row}.tax`]
}

export function unitLabel(unit: ShadowComparison['unit']): string {
  return unit === 'THOUSAND_HUF' ? t('filings.shadow.thousandFt') : t('filings.shadow.ft')
}

/**
 * The figures to type the accountant's return into: the required ones, every figure the app computed as
 * non-zero, and whatever is recorded already (so a correction keeps the rest). A VAT row gets both
 * its base and tax, as on the form, so the two sit side by side.
 */
export function entryKeys(c: ShadowComparison): string[] {
  const nonZero = Object.entries(c.appFigures)
    .filter(([, v]) => v !== 0)
    .map(([k]) => k)
  const keys = new Set([...c.requiredFigures, ...nonZero, ...Object.keys(c.accountant?.figures ?? {})])
  if (c.kind === 'VAT_RETURN') for (const k of [...keys]) for (const pair of vatRowKeys(k.split('.')[0] ?? '')) keys.add(pair)
  return [...keys].sort(compareKeys)
}

/** A payable, a claim or a total cannot be negative (ReturnFigures.isNonNegative). */
function nonNegative(key: string, kind: FilingKind): boolean {
  return kind !== 'VAT_RETURN' || ['84.tax', '85.tax', '86.tax'].includes(key)
}

export type EntryErrors = Record<string, string>

/**
 * The typed figures as the request's map. An empty optional field is left out; an empty required
 * one, a fraction or a negative payable is an error on that field, so the server is asked only with
 * figures it can take.
 */
export function readEntry(
  values: Record<string, string>,
  required: readonly string[],
  kind: FilingKind,
): { figures: Record<string, number>; errors: EntryErrors } {
  const figures: Record<string, number> = {}
  const errors: EntryErrors = {}
  const fail = (key: string, message: MessageKey) => (errors[key] = t(message))
  for (const [key, text] of Object.entries(values)) {
    const value = parseAmount(text)
    if (value === null) {
      if (required.includes(key)) fail(key, 'filings.shadow.entry.required')
    } else if (!Number.isFinite(value) || !Number.isInteger(value)) fail(key, 'filings.shadow.entry.whole')
    else if (value < 0 && nonNegative(key, kind)) fail(key, 'filings.shadow.entry.negative')
    else figures[key] = value
  }
  return { figures, errors }
}
