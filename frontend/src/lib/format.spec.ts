import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import {
  amountInput,
  daysUntil,
  formatBytes,
  formatDate,
  formatDatesIn,
  keepHyphenatedWordsWhole,
  formatHuf,
  formatMoney,
  formatNumberHuf,
  formatPercent,
  formatPeriod,
  formatRelativeDay,
  hufMoney,
  parseAmount,
} from './format'

/** Intl separates groups and units with no-break spaces; compare with plain spaces. */
const plain = (s: string) => s.replace(/[  ]/g, ' ')

afterEach(() => setLocale('en'))

describe('in English (en-GB)', () => {
  it('shows forints with the code first and comma grouping', () => {
    expect(plain(formatHuf(36000))).toBe('HUF 36,000')
    expect(plain(formatHuf('1234567'))).toBe('HUF 1,234,567')
  })

  it('rounds half up like NAV payables, also for negative amounts', () => {
    expect(plain(formatHuf(1234.5))).toBe('HUF 1,235')
    expect(plain(formatHuf(-1234.5))).toBe('\u2212HUF 1,235')
    expect(plain(formatHuf(-0.4))).toBe('HUF 0')
  })

  it('writes a shown negative amount with the minus sign, but a form field’s with a hyphen', () => {
    expect(formatNumberHuf(-4)).toBe('\u22124')
    expect(plain(formatMoney(-12.5, 'EUR'))).toBe('\u2212EUR 12.50')
    expect(amountInput(-4)).toBe('-4')
    expect(parseAmount(amountInput(-4))).toBe(-4)
  })

  it('shows a dash for a missing amount instead of 0', () => {
    expect(formatHuf(null)).toBe('–')
    expect(formatHuf('')).toBe('–')
    expect(formatHuf('abc')).toBe('–')
  })

  it('keeps foreign currencies with two decimals', () => {
    expect(plain(formatMoney(1234.5, 'EUR'))).toBe('EUR 1,234.50')
    expect(plain(formatMoney(1000, 'HUF'))).toBe('HUF 1,000')
  })

  it('writes shares with a decimal point', () => {
    expect(formatPercent(0.27)).toBe('27%')
    expect(formatPercent(0.025)).toBe('2.5%')
  })

  it('writes days, periods and quarters the British way', () => {
    expect(formatDate('2027-01-20')).toBe('20 January 2027')
    expect(formatPeriod('2026-11-01', '2026-11-30')).toBe('November 2026')
    expect(formatPeriod('2026-07-01', '2026-09-30')).toBe('Q3 2026')
    expect(formatPeriod('2026-01-01', '2026-12-31')).toBe('2026')
    expect(formatPeriod('2026-06-15', '2026-06-30')).toBe('15 June 2026 – 30 June 2026')
  })

  it('says when a deadline is in everyday words', () => {
    expect(formatRelativeDay('2026-12-27', '2026-12-27')).toBe('today')
    expect(formatRelativeDay('2026-12-28', '2026-12-27')).toBe('tomorrow')
    expect(formatRelativeDay('2027-01-20', '2026-12-27')).toBe('in 24 days')
    expect(formatRelativeDay('2026-12-24', '2026-12-27')).toBe('3 days ago')
  })

  it('reads commas as thousands separators in typed amounts', () => {
    expect(parseAmount('1,234.56')).toBe(1234.56)
    expect(parseAmount('HUF 36,000')).toBe(36000)
    expect(parseAmount('1234.56')).toBe(1234.56)
    expect(amountInput(1234.5)).toBe('1234.5')
  })

  it('shows file sizes with a decimal point', () => {
    expect(formatBytes(1.5 * 1024 * 1024)).toBe('1.5 MB')
  })
})

describe('in Hungarian (hu-HU)', () => {
  it('shows forints grouped by spaces with Ft after', () => {
    setLocale('hu')
    expect(plain(formatHuf(36000))).toBe('36 000 Ft')
    expect(plain(formatHuf(-1234.5))).toBe('\u22121 235 Ft')
    expect(plain(formatMoney(1234.5, 'EUR'))).toBe('1 234,50 EUR')
    expect(formatPercent(0.025)).toBe('2,5%')
  })

  it('writes days, periods and quarters the Hungarian way', () => {
    setLocale('hu')
    expect(formatDate('2027-01-20')).toBe('2027. január 20.')
    expect(plain(formatDatesIn('2026-12-05: a fizetési határidő (2026-10-01 – 2026-10-31)'))).toBe(
      '2026. december 5.: a fizetési határidő (2026. október 1. – 2026. október 31.)',
    )
    // A job's time in a server text is Budapest wall time to the minute, as the server writes it.
    expect(plain(formatDatesIn('nem futott le 2026-12-29T08:00-kor: az alkalmazás nem futott'))).toBe(
      'nem futott le 2026. december 29. 08:00-kor: az alkalmazás nem futott',
    )
    // A suffix joins a day without its period (AkH. 12. kiadás, 295.): "január 11-ig".
    expect(plain(formatDatesIn('A gomb 2027-01-11-ig működik.'))).toBe('A gomb 2027. január 11-ig működik.')
    expect(formatPeriod('2026-11-01', '2026-11-30')).toBe('2026. november')
    expect(plain(formatDatesIn('Hiányzik a(z) Revolut Pro (HUF) 2026-11 havi kivonata: töltsd fel'))).toBe(
      'Hiányzik a(z) Revolut Pro (HUF) 2026. november havi kivonata: töltsd fel',
    )
    expect(formatPeriod('2026-07-01', '2026-09-30')).toBe('2026. III. negyedév')
    expect(formatPeriod('2026-06-15', '2026-06-30')).toBe('2026. június 15. – 2026. június 30.')
    expect(formatRelativeDay('2026-12-28', '2026-12-27')).toBe('holnap')
    expect(formatRelativeDay('2027-01-20', '2026-12-27')).toBe('24 nap múlva')
  })

  it('reads a decimal comma in typed amounts', () => {
    setLocale('hu')
    expect(parseAmount('1 234,56')).toBe(1234.56)
    expect(parseAmount('36 000 Ft')).toBe(36000)
    expect(amountInput(1234.5)).toBe('1234,5')
    expect(formatBytes(1.5 * 1024 * 1024)).toBe('1,5 MB')
  })
})

describe('in any language', () => {
  it('writes a wall time in a server text as the app writes a day, with its time unchanged', () => {
    expect(plain(formatDatesIn('The job did not run on 2026-12-29T08:00: the app was down.'))).toBe(
      'The job did not run on 29 December 2026 at 08:00: the app was down.',
    )
  })

  it('writes a month in a server text as the app writes a month, and leaves ids and numbers alone', () => {
    expect(plain(formatDatesIn('The 2026-11 statement of Revolut Pro (HUF) is missing: upload it.'))).toBe(
      'The November 2026 statement of Revolut Pro (HUF) is missing: upload it.',
    )
    for (const untouched of ['originalId: 01a2c2d8-8799-7021-bb4b-51c0ff7a93b8', 'invoice SZ-2026-0105', 'row 2026-13']) {
      expect(formatDatesIn(untouched)).toBe(untouched)
    }
  })

  it('never shifts a calendar day by time zone', () => {
    expect(formatDate('2026-12-31')).toBe('31 December 2026')
  })

  it('counts days to a deadline across a DST change', () => {
    expect(daysUntil('2027-04-01', '2027-03-20')).toBe(12)
    expect(daysUntil('2026-12-20', '2026-12-27')).toBe(-7)
  })

  it('tells empty apart from not-a-number', () => {
    for (const lang of ['en', 'hu'] as const) {
      expect(parseAmount('', lang)).toBeNull()
      expect(parseAmount('  ', lang)).toBeNull()
      expect(parseAmount('12a', lang)).toBeNaN()
      expect(parseAmount('1,2,3', lang)).toBeNaN()
    }
  })

  it('sends a typed forint amount as exact text, and fills a field from an API amount', () => {
    expect(hufMoney(10000.5)).toEqual({ amount: '10000.5', currency: 'HUF' })
    expect(amountInput({ amount: '10000.50', currency: 'HUF' }, 'hu')).toBe('10000,50')
  })

  it('sends a tiny or a huge typed forint amount as plain decimal text, which the server reads', () => {
    expect(hufMoney(parseAmount('0.0000001', 'en')!)).toEqual({ amount: '0.0000001', currency: 'HUF' })
    expect(hufMoney(parseAmount('-0,00000125', 'hu')!)).toEqual({ amount: '-0.00000125', currency: 'HUF' })
    expect(hufMoney(1e21)).toEqual({ amount: '1000000000000000000000', currency: 'HUF' })
  })

  it('round-trips a stored value through the form field in either language', () => {
    for (const lang of ['en', 'hu'] as const) expect(parseAmount(amountInput(1234.5, lang), lang)).toBe(1234.5)
    expect(amountInput(null)).toBe('')
  })

  it('shows small file sizes without decimals', () => {
    expect(formatBytes(512)).toBe('512 B')
    expect(formatBytes(2048)).toBe('2 KB')
  })
})

describe('keepHyphenatedWordsWhole', () => {
  // U+2060 (word joiner) has no width and is never drawn; it only forbids a line break after the hyphen.
  it('lets no line end on the hyphen of ÁFA-bevallás or of a word starting with one', () => {
    expect(keepHyphenatedWordsWhole('Lejárt 8 napja: ÁFA-bevallás és -befizetés (nyomtatvány: 2665)')).toBe(
      'Lejárt 8 napja: ÁFA-\u2060bevallás és -\u2060befizetés (nyomtatvány: 2665)',
    )
  })

  it('leaves the hyphens of numbers and dates alone', () => {
    expect(keepHyphenatedWordsWhole('2026-11-01..2026-11-30, 1-2 napja')).toBe('2026-11-01..2026-11-30, 1-2 napja')
  })
})
