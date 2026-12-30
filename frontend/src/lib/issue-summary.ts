import { invoicesOfIssue } from '@/api/review'
import type { Issue } from '@/api/types'
import { paths } from '@/lib/paths'

/** One line of a compact issue summary: every issue of one code, counted. */
export interface IssueGroup {
  code: string
  /** True when any issue of the code blocks. */
  blocking: boolean
  /** Items for per-item codes; otherwise distinct invoices named, plus the issues that name none. */
  count: number
  /** The invoices, when every issue of the code names some; otherwise empty, as a partial list would mislead. */
  invoiceIds: string[]
  /** The first issue, whose wording stands in when the catalog has no summary for the code. */
  first: Issue
}

/** Codes counted per item (a rate, a NAV line, a credit) rather than per invoice; their summaries say so. */
const PER_ITEM = new Set(['FX_RATE_MISSING', 'NAV_SIMPLIFIED_INVOICE', 'NAV_VAT_CONTENT', 'NAV_AMOUNT_MISMATCH', 'CREDIT_UNREVIEWED'])

/** How many issues one stands for: the backend merges repeats of a code into one with their `count`. */
function weight(issue: Issue): number {
  const merged = !!issue.key && (issue.key.endsWith('.many') || issue.key === 'REPEATED')
  const count = Number(issue.params.count)
  return merged && Number.isSafeInteger(count) && count > 0 ? count : 1
}

/**
 * Folds issues into one group per code, blocking groups first, then the larger ones. Works whether
 * the backend sends one issue per invoice (`invoiceId`) or one per code (`invoiceIds`).
 */
export function summarizeIssues(issues: readonly Issue[]): IssueGroup[] {
  const byCode = new Map<string, { first: Issue; blocking: boolean; ids: Set<string>; unnamed: number; items: number; seen: Set<string> }>()
  for (const issue of issues) {
    const group = byCode.get(issue.code) ?? { first: issue, blocking: false, ids: new Set<string>(), unnamed: 0, items: 0, seen: new Set<string>() }
    group.blocking ||= issue.blocking
    // The same issue can come from two returns (the VAT and the contributions return): it counts once.
    const identity = JSON.stringify([issue.key, issue.message, issue.params])
    if (!group.seen.has(identity)) {
      group.seen.add(identity)
      group.items += weight(issue)
      const invoices = invoicesOfIssue(issue)
      if (invoices.length) for (const inv of invoices) group.ids.add(inv.id)
      else group.unnamed += weight(issue)
    }
    byCode.set(issue.code, group)
  }
  return [...byCode.entries()]
    .map(([code, g]) => ({
      code,
      blocking: g.blocking,
      count: PER_ITEM.has(code) ? g.items : g.ids.size + g.unnamed,
      invoiceIds: g.unnamed === 0 ? [...g.ids].sort() : [],
      first: g.first,
    }))
    .sort((a, b) => Number(b.blocking) - Number(a.blocking) || b.count - a.count)
}

/** Where a group's line leads: the invoices it names, the open bank items for an uncategorised credit, else nowhere. */
export function issueGroupLink(group: IssueGroup): string | null {
  if (group.code === 'CREDIT_UNREVIEWED') return `${paths.bank}?filter=open`
  return group.invoiceIds.length ? paths.documentsOfInvoices(group.invoiceIds) : null
}
