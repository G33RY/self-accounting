import { testId } from '@/test/ids'
import { describe, expect, it } from 'vitest'
import { invoiceDetailFixture, invoiceFixture } from '@/test/invoice'
import { auditChanges, invoicesOfIssue, needsFix, reviewOf } from './review'
import { setLocale } from '@/i18n'

const issue = { code: 'X', key: 'issue.X', params: {}, message: 'Something', blocking: true }

describe('the review data on an invoice', () => {
  it('reads provenance into form paths and types, and flags a low-confidence reading by Claude', () => {
    const review = reviewOf(
      invoiceDetailFixture({
        provenance: {
          supplierTaxNumber: { value: '12345678-2-41', source: 'CLAUDE', confidence: 0.4, navValue: '87654321-2-41' },
          'lines[0].netAmount': { value: '10000', source: 'OWNER', originalValue: '9000' },
          invoiceNumber: { value: 'A-1', source: 'NAV', confidence: 0.4 },
          customerName: { value: null, source: null },
        },
      }),
    )
    expect(review.provenance).toEqual({
      supplierTaxNumber: { source: 'CLAUDE', lowConfidence: true, nav: '87654321-2-41' },
      'lines.0.netAmount': { source: 'OWNER', lowConfidence: false, original: 9000 },
      invoiceNumber: { source: 'NAV', lowConfidence: false },
      customerName: { source: null, lowConfidence: false },
    })
  })

  it('keeps failed checks apart from other findings, with line paths in form notation', () => {
    const review = reviewOf(
      invoiceDetailFixture({
        checks: [{ field: 'lines[0].vatAmount', code: 'LINE_VAT_NOT_RATE_TIMES_NET', level: 'BLOCKING', blocking: true, key: 'k', params: {}, message: 'VAT is off' }],
        findings: [{ code: 'BANK_PAYMENT_MATCHES_GROSS', level: 'INFO', blocking: false, key: 'k', params: {}, message: 'Paid' }],
      }),
    )
    expect(review.checks).toEqual([{ field: 'lines.0.vatAmount', code: 'LINE_VAT_NOT_RATE_TIMES_NET', level: 'BLOCKING', blocking: true, message: 'VAT is off' }])
    expect(review.findings[0]).toMatchObject({ field: null, level: 'INFO' })
    expect(review.verification).toBe('AI_UNVERIFIED')
  })
})

it('marks an invoice whose source reported problems as needing a fix, unless it is cancelled', () => {
  expect(needsFix(invoiceFixture())).toBe(false)
  expect(needsFix(invoiceFixture({ sourceIssues: [issue] }))).toBe(true)
  expect(needsFix(invoiceFixture({ sourceIssues: [issue], status: 'CANCELLED' }))).toBe(false)
})

describe('an issue about invoices', () => {
  const [one, two, four, five, fourteen] = [testId(1), testId(2), testId(4), testId(5), testId(14)]

  it('lists the invoice of `invoiceId` with its number, and every id of an `…Ids` array', () => {
    expect(invoicesOfIssue({ params: { invoiceId: four, number: 'B-9' } })).toEqual([{ id: four, number: 'B-9' }])
    expect(invoicesOfIssue({ params: { invoiceIds: [one, 'x', two] } })).toEqual([
      { id: one, number: null },
      { id: two, number: null },
    ])
    expect(invoicesOfIssue({ params: { invoiceId: five, number: '–' } })).toEqual([{ id: five, number: null }])
    expect(invoicesOfIssue({ params: { bankTransactionIds: [testId(3)] } })).toEqual([])
  })

  it('reads an `invoiceId` once even when `invoiceIds` repeats it, and ignores anything not an id', () => {
    expect(invoicesOfIssue({ params: { invoiceId: five, invoiceIds: [five], number: 'A-1' } })).toEqual([{ id: five, number: 'A-1' }])
    expect(invoicesOfIssue({ params: { invoiceId: 'x5' } })).toEqual([])
    expect(invoicesOfIssue({ params: { invoiceId: '5' } })).toEqual([])
  })

  it('reads a merged issue’s `invoiceIds` sent as one comma-separated string', () => {
    expect(invoicesOfIssue({ params: { invoiceIds: `${one},${five},${fourteen}` } }).map((i) => i.id)).toEqual([one, five, fourteen])
    expect(invoicesOfIssue({ params: { invoiceIds: `${one},x` } }).map((i) => i.id)).toEqual([one])
  })
})

describe('audit details', () => {
  it('reads the server’s before → after map, turning amounts back into numbers', () => {
    expect(auditChanges('{"changes":{"lines[1].netAmount":{"before":"1","after":"2.5"},"invoiceNumber":{"before":"A","after":"B"}},"reason":"typo"}')).toEqual({
      changes: [
        { field: 'lines.1.netAmount', before: 1, after: 2.5, hasValues: true },
        { field: 'invoiceNumber', before: 'A', after: 'B', hasValues: true },
      ],
      other: { reason: 'typo' },
    })
    expect(auditChanges('{"fields":["currency"]}').changes).toEqual([{ field: 'currency', hasValues: false }])
  })

  it('keeps details that are not JSON as text', () => {
    expect(auditChanges('plain words')).toEqual({ changes: [], other: { details: 'plain words' } })
  })
})

describe('the checks of a supply date that waits for the owner', () => {
  const waiting = (field: string) => ({
    field,
    code: 'SUPPLY_DATE_UNKNOWN',
    level: 'WARNING' as const,
    blocking: false,
    key: 'issue.SUPPLY_DATE_UNKNOWN.period',
    params: {},
    message: 'Invoice EP-1120 bills a period, but not which one …',
  })
  const other = { field: 'supplierEuVatNumber', code: 'EU_VAT_FORMAT', level: 'WARNING' as const, blocking: false, key: 'k', params: {}, message: 'Format' }

  // The owner's request (2026-12-30): the supply date's question is shown once per invoice, not three times.
  // The fields it asks for sit under the question itself, so they repeat nothing; the problems list points there once.
  it('are one problem pointing to the full text under “Supply date”, and repeat nothing under the fields it asks for', () => {
    const review = reviewOf(invoiceDetailFixture({ checks: [waiting('billingPeriodStart'), other, waiting('billingPeriodEnd')] }))
    const pointer = 'The supply date waits for this: what is missing and why is explained at the top of “Supply date”.'

    expect(review.checks.map((c) => c.code)).toEqual(['EU_VAT_FORMAT'])
    expect(review.problems.map((c) => [c.field, c.message])).toEqual([
      ['billingPeriodStart', pointer],
      ['supplierEuVatNumber', 'Format'],
    ])
  })

  it('read the same way in Hungarian', () => {
    setLocale('hu')
    try {
      const review = reviewOf(invoiceDetailFixture({ checks: [waiting('billingKind')] }))
      expect(review.problems.map((c) => c.message)).toEqual(['A teljesítés napja erre az adatra vár. Hogy mi hiányzik és miért, a „Teljesítés napja az áfában” rész elején olvasható.'])
    } finally {
      setLocale('en')
    }
  })
})

describe('the checks of a storno that does not mirror its original', () => {
  const mirror = (field: string) => ({
    field: null,
    code: 'STORNO_NOT_MIRROR',
    level: 'BLOCKING' as const,
    blocking: true,
    key: `issue.STORNO_NOT_MIRROR.${field}`,
    params: {},
    message: `Storno SZ-2026-0301-S does not reverse invoice SZ-2026-0301 exactly … ${field}`,
  })
  const chain = {
    role: 'STORNO' as const,
    baseNumber: 'SZ-2026-0301',
    base: { invoiceId: 'a1', number: 'SZ-2026-0301', issueDate: '2026-03-10', operation: 'CREATE' as const, modificationIndex: null, status: 'CONFIRMED' as const },
    cancelledBy: null,
    members: [],
    reversesExactly: false,
    differences: [],
    correction: null,
  }

  it('are one line pointing to the storno box, which already shows the figures', () => {
    const review = reviewOf(invoiceDetailFixture({ chain, checks: [mirror('VAT'), mirror('NET')] }))
    expect(review.checks.map((c) => c.message)).toEqual(['It does not reverse the original exactly: the figures are under “Storno and modifications”.'])
    expect(review.checks[0]?.blocking).toBe(true)
  })

  it('read the same way in Hungarian', () => {
    setLocale('hu')
    try {
      const review = reviewOf(invoiceDetailFixture({ chain, checks: [mirror('VAT')] }))
      expect(review.checks.map((c) => c.message)).toEqual(['Nem fordítja vissza pontosan az eredetit: a számokat a „Sztornó és módosítások” rész mutatja.'])
    } finally {
      setLocale('en')
    }
  })
})
