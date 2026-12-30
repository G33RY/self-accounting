import type { Activity, Municipality, TaxpayerProfile } from '@/api/types'
import { t } from '@/i18n'
import { isIsoDate } from './date-input'
import { amountInput, formatDate, parseAmount } from './format'

/**
 * The taxpayer profile as an editable form, and back. Every attribute is a list of dated periods;
 * a change is a new period, not an edit of history, so the form edits periods, never one value.
 */

export interface PeriodForm<V> {
  start: string
  end: string
  value: V
}

export interface ActivityForm {
  teaor: string
  costPercent: string
  needsSecondaryQualification: boolean
}

export interface MunicipalityForm {
  name: string
  kshCode: string
  hipaPercent: string
}

export interface ProfileForm {
  businessStart: string
  businessEnd: string
  insurance: PeriodForm<string>[]
  vatStatus: PeriodForm<string>[]
  vatFrequency: PeriodForm<string>[]
  incomeTaxRegime: PeriodForm<string>[]
  activities: PeriodForm<ActivityForm[]>[]
  localBusinessTax: PeriodForm<MunicipalityForm>[]
  hasEuVatNumber: PeriodForm<boolean>[]
}

export const PERIOD_KEYS = ['insurance', 'vatStatus', 'vatFrequency', 'incomeTaxRegime', 'activities', 'localBusinessTax', 'hasEuVatNumber'] as const
export type PeriodKey = (typeof PERIOD_KEYS)[number]

const percent = (ratio: number) => amountInput(Math.round(ratio * 1_000_000) / 10_000)

export function toForm(p: TaxpayerProfile | null): ProfileForm {
  if (!p) {
    return {
      businessStart: '',
      businessEnd: '',
      insurance: [],
      vatStatus: [],
      vatFrequency: [],
      incomeTaxRegime: [],
      activities: [],
      localBusinessTax: [],
      hasEuVatNumber: [],
    }
  }
  const range = (r: { start: string; end?: string | null }) => ({ start: r.start, end: r.end ?? '' })
  return {
    businessStart: p.businessStart,
    businessEnd: p.businessEnd ?? '',
    insurance: p.insurance.map((x) => ({ ...range(x.range), value: x.value })),
    vatStatus: p.vatStatus.map((x) => ({ ...range(x.range), value: x.value })),
    vatFrequency: p.vatFrequency.map((x) => ({ ...range(x.range), value: x.value })),
    incomeTaxRegime: p.incomeTaxRegime.map((x) => ({ ...range(x.range), value: x.value })),
    activities: p.activities.map((x) => ({
      ...range(x.range),
      value: x.value.map((a: Activity) => ({ teaor: a.teaor, costPercent: percent(a.costRatio), needsSecondaryQualification: a.needsSecondaryQualification })),
    })),
    localBusinessTax: p.localBusinessTax.map((x) => ({
      ...range(x.range),
      value: { name: x.value.name, kshCode: x.value.kshCode, hipaPercent: percent(x.value.hipaRate) },
    })),
    hasEuVatNumber: p.hasEuVatNumber.map((x) => ({ ...range(x.range), value: x.value })),
  }
}

export type FormErrors = Record<string, string>

/**
 * A start and an optional end, as typed: the date field holds the text itself while it is not a
 * real date, so that is an error here rather than a silently kept old value.
 */
function checkRange(errors: FormErrors, ids: { start: string; end: string }, range: { start: string; end: string }, missingStart: string) {
  if (!range.start) errors[ids.start] = missingStart
  else if (!isIsoDate(range.start)) errors[ids.start] = t('profile.errors.date')
  if (range.end && !isIsoDate(range.end)) errors[ids.end] = t('profile.errors.date')
  else if (range.end && isIsoDate(range.start) && range.end < range.start) errors[ids.end] = t('profile.errors.endBeforeStart')
}

/**
 * Checks what the backend would refuse (missing dates, overlapping periods) plus what it cannot
 * know was meant (a blank TEÁOR, a percent outside 0–100), keyed by field id so each message sits
 * next to its field. Returns the profile only when there is no error.
 */
export function fromForm(form: ProfileForm): { profile?: TaxpayerProfile; errors: FormErrors } {
  const errors: FormErrors = {}
  checkRange(errors, { start: 'businessStart', end: 'businessEnd' }, { start: form.businessStart, end: form.businessEnd }, t('profile.errors.businessStart'))

  for (const key of PERIOD_KEYS) {
    const list = form[key] as PeriodForm<unknown>[]
    list.forEach((p, i) => {
      checkRange(errors, { start: `${key}.${i}.start`, end: `${key}.${i}.end` }, p, t('profile.errors.start'))
      if (p.value === '' || p.value === null || p.value === undefined) errors[`${key}.${i}.value`] = t('profile.errors.chooseValue')
    })
    const sorted = list.map((p, i) => ({ p, i })).filter((x) => isIsoDate(x.p.start)).sort((a, b) => a.p.start.localeCompare(b.p.start))
    for (let j = 1; j < sorted.length; j++) {
      const prev = sorted[j - 1]!
      const cur = sorted[j]!
      if (!prev.p.end || prev.p.end >= cur.p.start) {
        errors[`${key}.${cur.i}.start`] = t('profile.errors.overlap', { date: formatDate(prev.p.start) })
      }
    }
  }

  form.activities.forEach((p, i) => {
    if (p.value.length === 0) errors[`activities.${i}.value`] = t('profile.errors.noActivity')
    p.value.forEach((a, j) => {
      if (!/^\d{4}$/.test(a.teaor.trim())) errors[`activities.${i}.${j}.teaor`] = t('profile.errors.teaor')
      const n = parseAmount(a.costPercent)
      if (n === null || Number.isNaN(n) || n < 0 || n > 100) errors[`activities.${i}.${j}.cost`] = t('profile.errors.percent')
    })
  })
  form.localBusinessTax.forEach((p, i) => {
    // One choice fills both: a missing name or code means the municipality was not chosen.
    if (!p.value.name.trim() || !p.value.kshCode.trim()) errors[`localBusinessTax.${i}.name`] = t('profile.errors.municipality')
    const n = parseAmount(p.value.hipaPercent)
    if (n === null || Number.isNaN(n) || n < 0 || n > 100) errors[`localBusinessTax.${i}.rate`] = t('profile.errors.percent')
  })

  if (Object.keys(errors).length) return { errors }

  const range = (p: PeriodForm<unknown>) => ({ start: p.start, end: p.end || null })
  const profile: TaxpayerProfile = {
    businessStart: form.businessStart,
    businessEnd: form.businessEnd || null,
    insurance: form.insurance.map((p) => ({ range: range(p), value: p.value as TaxpayerProfile['insurance'][number]['value'] })),
    vatStatus: form.vatStatus.map((p) => ({ range: range(p), value: p.value as TaxpayerProfile['vatStatus'][number]['value'] })),
    vatFrequency: form.vatFrequency.map((p) => ({ range: range(p), value: p.value as TaxpayerProfile['vatFrequency'][number]['value'] })),
    incomeTaxRegime: form.incomeTaxRegime.map((p) => ({ range: range(p), value: p.value as TaxpayerProfile['incomeTaxRegime'][number]['value'] })),
    activities: form.activities.map((p) => ({
      range: range(p),
      value: p.value.map((a) => ({
        teaor: a.teaor.trim(),
        costRatio: (parseAmount(a.costPercent) ?? 0) / 100,
        needsSecondaryQualification: a.needsSecondaryQualification,
      })),
    })),
    localBusinessTax: form.localBusinessTax.map((p) => ({
      range: range(p),
      value: { name: p.value.name.trim(), kshCode: p.value.kshCode.trim(), hipaRate: (parseAmount(p.value.hipaPercent) ?? 0) / 100 } satisfies Municipality,
    })),
    hasEuVatNumber: form.hasEuVatNumber.map((p) => ({ range: range(p), value: p.value })),
  }
  return { profile, errors }
}

/** The empty value a new period of each attribute starts with. */
export function blankValue(key: PeriodKey): unknown {
  switch (key) {
    case 'activities':
      return [{ teaor: '', costPercent: '', needsSecondaryQualification: false }]
    case 'localBusinessTax':
      return { name: '', kshCode: '', hipaPercent: '' }
    case 'hasEuVatNumber':
      return false
    default:
      return ''
  }
}
