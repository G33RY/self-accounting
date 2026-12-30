import { afterEach, describe, expect, it } from 'vitest'
import { setLocale } from '@/i18n'
import { cancellationChip } from './invoice-chain'

const storno = { invoiceId: 's1', number: 'SZ-2026-0105-S', issueDate: '2026-02-03', operation: 'STORNO' as const, modificationIndex: 1 }

afterEach(() => setLocale('en'))

describe('the list chip of an original with a storno', () => {
  it('says "Cancelled by storno" only once the storno is confirmed', () => {
    expect(cancellationChip({ ...storno, status: 'CONFIRMED' })).toEqual({ label: 'Cancelled by storno', tone: 'warning' })
  })

  it('says the storno waits for review while it does', () => {
    expect(cancellationChip({ ...storno, status: 'NEEDS_REVIEW' })).toEqual({ label: 'Storno waiting for review', tone: 'info' })
  })

  it('reads the same way in Hungarian', () => {
    setLocale('hu')
    expect(cancellationChip({ ...storno, status: 'CONFIRMED' })?.label).toBe('Sztornózva')
    expect(cancellationChip({ ...storno, status: 'NEEDS_REVIEW' })?.label).toBe('Sztornó ellenőrzésre vár')
  })

  it('shows nothing for an invoice no storno cancels', () => {
    expect(cancellationChip(null)).toBeNull()
  })
})
