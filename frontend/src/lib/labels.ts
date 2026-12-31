import type {
  BankAccount,
  BankCategory,
  BankTransaction,
  ClassificationStatus,
  DocumentStatus,
  Filing,
  FilingDocumentRole,
  FilingKind,
  FilingState,
  Invoice,
  Issue,
  JobRun,
  JobView,
  NavDocument,
  NavSubmissionState,
  Obligation,
  ShadowStatus,
  UpcomingObligation,
  VatTreatment,
} from '@/api/types'
import { has, t, tBackend, type MessageKey } from '@/i18n'
import { en } from '@/i18n/messages'

/** The colour family a status chip takes; one vocabulary for every status in the app. */
export type Tone = 'neutral' | 'info' | 'success' | 'warning' | 'danger' | 'accent'

/** Must match FilingService.PROVISIONAL_CONFIRMATION; the backend checks it again, in any language. */
export const PROVISIONAL_CONFIRMATION = 'ELŐZETES ADATOKKAL JÓVÁHAGYOM'

type LabelGroup = keyof typeof en.labels
export type TaxType = NonNullable<BankTransaction['taxType']>

/**
 * A record of names read from the catalog on every access, so `filingState[s].label` in a template
 * follows a language switch. Keys come from the English catalog; an unknown key is undefined, as in
 * a plain record.
 */
function names<K extends string>(group: LabelGroup): Record<K, string> {
  const out = {} as Record<K, string>
  for (const key of Object.keys(en.labels[group])) {
    Object.defineProperty(out, key, { enumerable: true, get: () => t(`labels.${group}.${key}` as MessageKey) })
  }
  return out
}

/**
 * Each access gives a new `{ label, tone }` with the label already read. A page binds it as
 * `v-bind="filingState[s]"`; a live getter there would be read again by Vue's prop diff after a
 * language switch, find old and new equal, and leave the chip in the old language.
 */
function chips<K extends string>(group: LabelGroup, tones: Record<K, Tone>): Record<K, { readonly label: string; readonly tone: Tone }> {
  const out = {} as Record<K, { label: string; tone: Tone }>
  for (const key of Object.keys(tones) as K[]) {
    Object.defineProperty(out, key, {
      enumerable: true,
      get: () => ({ label: t(`labels.${group}.${key}` as MessageKey), tone: tones[key] }),
    })
  }
  return out
}

/** A kind of return with no year, so without a form number (the code is year-specific): see [filingTitle]. */
export const filingKindLabel = names<FilingKind>('filingKind')
export const filingKindShort = names<FilingKind>('filingKindShort')

/** A filing from before the app's `managedFrom` setting is `EXTERNAL`: the accountant filed it, so it is never a task here. */
export function isExternal(state: FilingState | null | undefined): boolean {
  return state === 'EXTERNAL'
}

/** A return's amount is payable only once nothing blocks it; a blocked one shows what blocks it instead. */
export function showsPayable(state: FilingState | null | undefined): boolean {
  return state !== 'BLOCKED'
}

/** Done for the calendar: marked done, or filed by the accountant before the app took over. */
export function obligationDone(u: { done: boolean; filingState?: FilingState | null }): boolean {
  return u.done || isExternal(u.filingState)
}

export const filingState = chips<FilingState>('filingState', {
  DRAFT: 'neutral',
  BLOCKED: 'danger',
  AWAITING_APPROVAL: 'accent',
  APPROVED: 'info',
  SUBMITTED: 'info',
  ACCEPTED: 'success',
  REJECTED: 'danger',
  SUPERSEDED: 'neutral',
  EXTERNAL: 'neutral',
})

/** Where one document of a NAV submission stands; "filed" is success only once NAV has it. */
export const navState = chips<NavSubmissionState>('navState', {
  BLOCKED: 'danger',
  PREPARING: 'info',
  PROCESSING: 'info',
  READY: 'accent',
  SUBMITTING: 'info',
  SUBMITTED: 'success',
  SUBMIT_UNCONFIRMED: 'warning',
  PENDING_AUTHORIZATION: 'warning',
  EBEV_READY: 'success',
  ABORTED: 'danger',
  EXPIRED: 'warning',
  GAVE_UP: 'danger',
  SKIPPED: 'neutral',
})

export const navDocumentLabel = names<NavDocument>('navDocument')

export const documentStatus = chips<DocumentStatus>('documentStatus', {
  RECEIVED: 'neutral',
  EXTRACTED: 'info',
  NEEDS_REVIEW: 'warning',
  LINKED: 'success',
  IGNORED: 'neutral',
  EXTRACTION_FAILED: 'danger',
  FILING: 'info',
})

export const documentSource = names<string>('documentSource')

export const filingDocumentRole = names<FilingDocumentRole>('filingDocumentRole')

export const invoiceStatus = chips<Invoice['status']>('invoiceStatus', {
  NEEDS_REVIEW: 'warning',
  CONFIRMED: 'success',
  CANCELLED: 'neutral',
})

export const classificationStatus = chips<ClassificationStatus>('classificationStatus', {
  UNCLASSIFIED: 'warning',
  NEEDS_REVIEW: 'warning',
  CLASSIFIED: 'info',
  CONFIRMED: 'success',
})

export const directionLabel = names<Invoice['direction']>('direction')

const vatTreatmentNames = names<VatTreatment>('vatTreatment')
const vatTreatmentHints = names<VatTreatment>('vatTreatmentHint')
export const vatTreatment = {} as Record<VatTreatment, { readonly label: string; readonly hint: string }>
for (const key of Object.keys(en.labels.vatTreatment) as VatTreatment[]) {
  vatTreatment[key] = {
    get label() {
      return vatTreatmentNames[key]
    },
    get hint() {
      return vatTreatmentHints[key]
    },
  }
}

export const bankCategory = names<BankCategory>('bankCategory')
export const taxType = names<TaxType>('taxType')
/** "TB", "Szocho": where a table column has no room for the full name. */
export const taxTypeShort = names<TaxType>('taxTypeShort')

/** How an accountant's return compares with the app's; a difference is the one to act on. */
export const shadowStatus = chips<ShadowStatus>('shadowStatus', {
  MATCH: 'success',
  DIFFERENCE: 'danger',
  NOT_RECORDED: 'neutral',
  CANNOT_COMPUTE: 'warning',
})

export const obligationKind = names<Obligation['kind']>('obligationKind')

/** "VAT return (form 2665)": the kind's name, with the form code when the obligation has one. */
export function obligationTitle(o: Pick<Obligation, 'kind' | 'formCode'>): string {
  return withForm(obligationKind[o.kind] ?? o.kind, o.formCode)
}

/**
 * "VAT return (form 2665)": a return named with the NAV form its result was computed for, the rule
 * book's code for its period's year. Without one it has no number rather than a guessed one.
 */
export function filingTitle(f: Pick<Filing, 'kind' | 'result'>): string {
  const form = f.result.form
  return withForm(filingKindLabel[f.kind] ?? f.kind, typeof form === 'string' ? form : null)
}

function withForm(name: string, form: string | null | undefined): string {
  return form ? t('common.withForm', { name, form }) : name
}

/**
 * The kinds this app prepares a return for (FilingKind.obligation on the server), and the A60, which goes in
 * the VAT return and is done with it (ObligationService.euStatementDone); the rest are done outside it.
 */
const PREPARED_HERE: ReadonlySet<Obligation['kind']> = new Set(['VAT_RETURN', 'EU_RECAPITULATIVE_STATEMENT', 'CONTRIBUTIONS_RETURN', 'LOCAL_BUSINESS_TAX_RETURN'])

export function preparedHere(kind: Obligation['kind']): boolean {
  return PREPARED_HERE.has(kind)
}

/** A return this app prepares, not done, and not prepared yet. */
export function notPrepared(u: Pick<UpcomingObligation, 'obligation' | 'filingId' | 'done' | 'filingState'>): boolean {
  return preparedHere(u.obligation.kind) && !u.filingId && !obligationDone(u)
}

export const severity = chips<string>('severity', { CRITICAL: 'danger', WARNING: 'warning', INFO: 'info' })

export const jobStatus = chips<JobRun['outcome']>('jobStatus', {
  SUCCEEDED: 'success',
  IDLE: 'neutral',
  RUNNING: 'info',
  FAILED: 'danger',
  TIMED_OUT: 'danger',
  ABANDONED: 'warning',
  MISSED: 'warning',
})

export const jobState = chips<JobView['state']>('jobState', {
  IDLE: 'neutral',
  RUNNING: 'info',
  RETRY_PENDING: 'warning',
  GAVE_UP: 'danger',
})

export const jobName = names<string>('jobName')
export const insuranceStatus = names<string>('insuranceStatus')
export const vatStatus = names<string>('vatStatus')
export const vatFrequency = names<string>('vatFrequency')
export const incomeTaxRegime = names<string>('incomeTaxRegime')

/** Row meanings on the '65 main sheet that the VAT engine fills (2665 filing guide). */
export const vatRowLabel = names<string>('vatRow')

/** The parameters the backend sends with a code, when it sends them (`Issue.params`). */
export function paramsOf(item: object): Record<string, unknown> | null {
  const params = (item as { params?: unknown }).params
  return params && typeof params === 'object' && !Array.isArray(params) ? (params as Record<string, unknown>) : null
}

/**
 * The catalog's explanation for an issue code: what is wrong and what to do. The backend's own
 * message (already in the chosen language) stays as the detail; an unknown code shows the message.
 */
export function explainIssue(issue: Pick<Issue, 'code' | 'message'> & Partial<Pick<Issue, 'params' | 'key'>>): { title: string; action?: string; detail: string } {
  const base = `issues.${issue.code}`
  if (!has(`${base}.title`)) return { title: issue.message, detail: '' }
  const params = paramsOf(issue)
  if (isAggregated(issue)) {
    // One issue standing for several (the backend's count and wording); the code's action still applies.
    const action = has(`${base}.action`) ? tBackend(`${base}.action`, params, '') || undefined : undefined
    return { title: issue.message, action, detail: '' }
  }
  const title = tBackend(`${base}.title`, params, issue.message)
  const action = has(`${base}.action`) ? tBackend(`${base}.action`, params, '') || undefined : undefined
  return { title, action, detail: title === issue.message ? '' : issue.message }
}

/** The backend merged repeats of one code into this issue (catalog key `….many` or `REPEATED`). */
function isAggregated(issue: Partial<Pick<Issue, 'key'>>): boolean {
  return !!issue.key && (issue.key.endsWith('.many') || issue.key === 'REPEATED')
}

/**
 * "minimumWage (NGM draft)" → "minimum wage": the input's name in plain words. The bracketed rule-book
 * source is a research note kept for the record, never shown; a name this version does not know is
 * shown as it is, as the server does (core `ProvisionalInputs`).
 */
export function explainProvisional(input: string): string {
  const name = input.split('(')[0]!.trim()
  return has(`labels.provisional.${name}`) ? t(`labels.provisional.${name}` as MessageKey) : name
}

/** A bank account as the app names it everywhere: its name with its currency, unless the name says it already. */
export function bankAccountName(account: Pick<BankAccount, 'name' | 'currency'>): string {
  return account.name.includes(account.currency) ? account.name : `${account.name} (${account.currency})`
}
