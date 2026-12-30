import type { ActivityCode, CostRatios, CountryChoice, CurrencyChoice, ReferenceLists, Settlement } from '@/api/types'
import type { ComboOption } from '@/components/form/FormCombobox.vue'
import { t, type Locale } from '@/i18n'
import { amountInput } from './format'

/**
 * The fixed lists of `GET /api/v1/reference` as form options. The server sends codes in its order;
 * names come from the browser (`Intl.DisplayNames`) and the catalogs, in the owner's language.
 * Rates and ratios are fractions from the server ("0.27") and percents in the forms ("27").
 */

const percent = (fraction: string, lang: Locale) => amountInput(Math.round(Number(fraction) * 1_000_000) / 10_000, lang)

/** Hungary, then the EU member states, then the rest; within a group by name in the language. */
export function countryOptions(countries: CountryChoice[], lang: Locale): ComboOption[] {
  const names = new Intl.DisplayNames(lang, { type: 'region' })
  const order = new Intl.Collator(lang)
  const nameOf = (code: string) => names.of(code) ?? code
  const groups = [...new Set(countries.map((c) => c.group))]
  return groups.flatMap((group) =>
    countries
      .filter((c) => c.group === group)
      .sort((a, b) => order.compare(nameOf(a.code), nameOf(b.code)))
      .map((c) => ({ value: c.code, label: `${nameOf(c.code)} (${c.code})`, group: t(`reference.countryGroup.${group}`) })),
  )
}

/** In the server's order (most used, MNB-quoted, the rest by code). */
export function currencyOptions(currencies: CurrencyChoice[], lang: Locale): ComboOption[] {
  const names = new Intl.DisplayNames(lang, { type: 'currency' })
  return currencies.map((c) => ({
    value: c.code,
    label: `${c.code} — ${names.of(c.code) ?? c.code}`,
    group: t(`reference.currencyGroup.${c.group}`),
    hint: c.mnbQuoted ? undefined : t('reference.noMnbRate'),
  }))
}

/** The Hungarian rates as percents, then "no rate" (null in the API, an empty field in the form). */
export function vatRateOptions(rates: ReferenceLists['vatRates'], lang: Locale): ComboOption[] {
  return rates.options.flatMap((o): ComboOption[] => {
    if (o.kind === 'RATE' && o.value) {
      const value = percent(o.value, lang)
      return [{ value, label: `${value} %` }]
    }
    if (o.kind === 'NO_RATE') return [{ value: '', label: t('reference.noVatRate'), hint: t('reference.noVatRateHint') }]
    // OTHER: a typed rate, which the combobox accepts with `allowCustom`.
    return []
  })
}

/**
 * The cost ratios allowed in the year an activity period starts. A saved ratio the list lacks is
 * kept as an option, so opening the form never changes it; a year the rule book lacks offers no
 * other ratio than that.
 */
export function costRatioOptions(ratios: CostRatios[], periodStart: string, current: string, lang: Locale): ComboOption[] {
  const year = Number(periodStart.slice(0, 4))
  const values = (ratios.find((r) => r.year === year)?.values ?? []).map((v) => percent(v, lang))
  const all = current && !values.includes(current) ? [...values, current] : values
  return all.map((value) => ({ value, label: `${value} %` }))
}

export function activityOptions(items: ActivityCode[], lang: Locale): ComboOption[] {
  return items.map((a) => ({ value: a.code, label: `${a.code} — ${lang === 'hu' ? a.nameHu : a.nameEn}` }))
}

/** Budapest is one entry, "főváros" in the gazetteer's county column. */
export function settlementOptions(items: Settlement[]): ComboOption[] {
  return items.map((s) => ({
    value: s.kshCode,
    label: `${s.name} (KSH ${s.kshCode})`,
    hint: s.county === 'főváros' ? t('reference.capital') : t('reference.county', { county: s.county }),
  }))
}
