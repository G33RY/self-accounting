import { describe, expect, it } from 'vitest'
import { formatDateInput, isIsoDate, maskDateInput, monthGrid, parseDateInput, shiftDate } from './date-input'

describe('typed dates', () => {
  it('shows an ISO date the way each language writes it', () => {
    expect(formatDateInput('2026-12-07', 'en')).toBe('2026-12-07')
    expect(formatDateInput('2026-12-07', 'hu')).toBe('2026. 12. 07.')
    expect(formatDateInput('half typed', 'en')).toBe('half typed')
  })

  it('reads year, month, day with any separators in either language', () => {
    expect(parseDateInput('2026-12-7')).toBe('2026-12-07')
    expect(parseDateInput('2026/12/07')).toBe('2026-12-07')
    expect(parseDateInput('2026. 12. 7.')).toBe('2026-12-07')
  })

  it('refuses a day-first date instead of guessing which is the month', () => {
    expect(parseDateInput('12/11/2026')).toBeNull()
  })

  it('refuses dates that do not exist or are not complete', () => {
    expect(parseDateInput('2026-02-31')).toBeNull()
    expect(parseDateInput('2026-12')).toBeNull()
    expect(parseDateInput('26. 12. 07.')).toBeNull()
    expect(isIsoDate('2026-02-29')).toBe(false)
    expect(isIsoDate('2028-02-29')).toBe(true)
  })

  it('puts the separators in while digits are typed', () => {
    expect(maskDateInput('202612', 'en')).toBe('2026-12')
    expect(maskDateInput('20261227', 'en')).toBe('2026-12-27')
    expect(maskDateInput('202612', 'hu')).toBe('2026. 12')
    expect(maskDateInput('20261227', 'hu')).toBe('2026. 12. 27.')
  })
})

describe('the calendar', () => {
  it('starts each page on a Monday and covers six weeks', () => {
    const days = monthGrid(2026, 12)
    expect(days).toHaveLength(42)
    expect(days[0]).toEqual({ iso: '2026-11-30', day: 30, inMonth: false })
    expect(days[1]).toEqual({ iso: '2026-12-01', day: 1, inMonth: true })
  })

  it('moves by days and months, keeping the day where the month allows', () => {
    expect(shiftDate('2026-12-31', { days: 1 })).toBe('2027-01-01')
    expect(shiftDate('2026-01-31', { months: 1 })).toBe('2026-02-28')
    expect(shiftDate('2026-01-15', { months: -1 })).toBe('2025-12-15')
  })
})
