import { describe, expect, it } from 'vitest'
import type { Issue } from '@/api/types'
import { testId as id } from '@/test/ids'
import { issueGroupLink, summarizeIssues } from './issue-summary'

const issue = (code: string, params: Issue['params'] = {}, blocking = true): Issue => ({ code, key: `issue.${code}`, params, message: `${code} message`, blocking })

describe('summarizeIssues', () => {
  it('folds one issue per invoice into one line per code, counting distinct invoices', () => {
    const groups = summarizeIssues([
      issue('INVOICE_NOT_REVIEWED', { invoiceId: id(5), invoiceIds: [id(5)] }),
      issue('FX_RATE_MISSING', { invoice: 'A-1' }),
      issue('INVOICE_NOT_REVIEWED', { invoiceId: id(14), invoiceIds: [id(14)] }),
      issue('INVOICE_NOT_REVIEWED', { invoiceId: id(5) }),
      issue('FX_RATE_MISSING', { invoice: 'B-2' }),
    ])
    expect(groups.map((g) => [g.code, g.count, g.invoiceIds])).toEqual([
      ['INVOICE_NOT_REVIEWED', 2, [id(5), id(14)]],
      ['FX_RATE_MISSING', 2, []],
    ])
  })

  it('reads one issue per code that names its invoices in `invoiceIds`', () => {
    const [group] = summarizeIssues([issue('INVOICE_NOT_REVIEWED', { invoiceIds: [id(18), id(5), id(14)] })])
    expect(group).toMatchObject({ count: 3, invoiceIds: [id(5), id(14), id(18)] })
  })

  it('reads the backend’s merged issues: invoices from the id list, items from the count', () => {
    const groups = summarizeIssues([
      { code: 'INVOICE_NOT_REVIEWED', key: 'INVOICE_NOT_REVIEWED.many', message: '3 invoices…', blocking: true, params: { count: '3', more: '2', invoiceIds: `${id(5)},${id(14)},${id(18)}` } },
      { code: 'FX_RATE_MISSING', key: 'FX_RATE_MISSING.many', message: '2 items…', blocking: true, params: { count: '2', more: '1', invoiceIds: id(5) } },
    ])
    expect(groups.map((g) => [g.code, g.count, g.invoiceIds])).toEqual([
      ['INVOICE_NOT_REVIEWED', 3, [id(5), id(14), id(18)]],
      ['FX_RATE_MISSING', 2, [id(5)]],
    ])
  })

  it('counts the same issue from two returns once', () => {
    const repeated = issue('INVOICE_NOT_REVIEWED', { invoiceId: id(5) })
    expect(summarizeIssues([repeated, { ...repeated }])[0]?.count).toBe(1)
  })

  it('puts blocking codes first, then the larger groups', () => {
    const groups = summarizeIssues([
      issue('WARN', {}, false),
      issue('SMALL'),
      issue('BIG', { invoiceIds: [id(1), id(2), id(3)] }),
      issue('WARN', {}, false),
      issue('WARN', {}, false),
      issue('WARN', {}, false),
    ])
    expect(groups.map((g) => g.code)).toEqual(['BIG', 'SMALL', 'WARN'])
  })

  it('blocks when any issue of the code blocks, and lists no invoices when one issue names none', () => {
    const [group] = summarizeIssues([issue('MIXED', { invoiceId: id(3) }, false), issue('MIXED', {}, true)])
    expect(group).toMatchObject({ blocking: true, count: 2, invoiceIds: [] })
  })
})

describe('issueGroupLink', () => {
  it('leads to the invoices, to the open bank items for an uncategorised credit, else nowhere', () => {
    const [invoices, credit, other] = summarizeIssues([
      issue('INVOICE_NOT_REVIEWED', { invoiceIds: [id(2), id(1)] }),
      issue('CREDIT_UNREVIEWED', { transactionId: id(2) }),
      issue('RULES_MISSING', {}, false),
    ])
    expect(issueGroupLink(invoices!)).toBe(`/documents?ids=${id(1)},${id(2)}`)
    expect(issueGroupLink(credit!)).toBe('/bank?filter=open')
    expect(issueGroupLink(other!)).toBeNull()
  })
})
