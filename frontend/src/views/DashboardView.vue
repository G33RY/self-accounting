<script setup lang="ts">
import { computed } from 'vue'
import { ArrowRight, Banknote, BellRing, CircleCheck, FileUp, Inbox, Landmark, ReceiptText, Scale, ScanEye, TriangleAlert } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import type { Filing, JobView } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import IssueSummary from '@/components/IssueSummary.vue'
import Money from '@/components/Money.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t, tn } from '@/i18n'
import { useResource } from '@/lib/async'
import {
  dateTile,
  daysUntil,
  formatDate,
  formatDateInSentence,
  formatDateTime,
  formatDeadlineDay,
  formatHuf,
  formatMoney,
  formatPeriod,
  formatRelativeDay,
  formatShortDateInSentence,
  serverText,
  toNumber,
} from '@/lib/format'
import { explainProvisional, filingState, filingTitle, isExternal, jobName, jobState, jobStatus, notPrepared, obligationDone, obligationTitle, showsPayable } from '@/lib/labels'
import { paths } from '@/lib/paths'

const dashboard = useResource(() => unwrap(api.GET('/api/v1/dashboard')))
const filings = useResource(() => unwrap(api.GET('/api/v1/filings', { params: { query: { includeSuperseded: false } } })))
const system = useResource(async () => {
  const [health, jobs] = await Promise.all([unwrap(api.GET('/api/v1/operations/health')), unwrap(api.GET('/api/v1/jobs'))])
  return { health, jobs }
})

const today = computed(() => dashboard.data.value?.today)

/** Invoices waiting for the owner, each once; when AI read some, the row opens those first. */
const toCheck = computed(() => dashboard.data.value?.invoicesToCheck ?? 0)
const toCheckAiRead = computed(() => dashboard.data.value?.invoicesToCheckAiRead ?? 0)

const awaiting = computed(() => (filings.data.value ?? []).filter((f) => f.state === 'AWAITING_APPROVAL').sort(byDeadline))
const blocked = computed(() => (filings.data.value ?? []).filter((f) => f.state === 'BLOCKED').sort(byDeadline))
const unpaid = computed(() =>
  (filings.data.value ?? [])
    .filter((f) => ['APPROVED', 'SUBMITTED', 'ACCEPTED'].includes(f.state) && !f.paidAt && (toNumber(f.payableHuf) ?? 0) > 0)
    .sort(byDeadline),
)

function byDeadline(a: Filing, b: Filing) {
  return (a.deadline ?? '9999').localeCompare(b.deadline ?? '9999')
}

const criticalAlerts = computed(() => (dashboard.data.value?.alerts ?? []).filter((a) => a.severity === 'CRITICAL'))

/** This year's bank credits that wait for the owner's answer: not in the year's revenue until answered. */
const creditsAwaitingAnswer = computed(() => {
  const a = dashboard.data.value?.year?.awaitingAnswer
  return a && a.count > 0 ? a : null
})

/** Sales invoices marked paid that no bank credit covers: each one's page asks whether it was paid in cash. */
const paidWithoutBank = computed(() => dashboard.data.value?.paidWithoutBankCredit ?? [])
const paidWithoutBankLink = computed(() => {
  const list = paidWithoutBank.value
  return list.length === 1 && list[0] ? paths.invoice(list[0].invoiceId) : paths.documentsOfInvoices(list.map((i) => i.invoiceId))
})

const needsMe = computed(() => {
  const d = dashboard.data.value
  if (!d) return 0
  return (
    paidWithoutBank.value.length +
    awaiting.value.length +
    blocked.value.length +
    unpaid.value.length +
    d.openQuestions.length +
    criticalAlerts.value.length +
    toCheck.value +
    d.bankTransactionsNeedingReview
  )
})

/** The shadow phase, while it runs: how the accountant's returns compare, counted in one line. */
const shadowPhase = computed(() => {
  const s = dashboard.data.value?.shadowPhase
  if (!s) return null
  const parts = [
    { count: s.matching, text: tn('dashboard.shadow.match', s.matching), danger: false },
    { count: s.differing, text: tn('dashboard.shadow.difference', s.differing), danger: true },
    { count: s.notRecorded, text: tn('dashboard.shadow.notRecorded', s.notRecorded), danger: false },
    { count: s.cannotCompute, text: tn('dashboard.shadow.cannotCompute', s.cannotCompute), danger: false },
  ].filter((p) => p.count > 0)
  return {
    title: s.firstAppDeadline ? t('dashboard.shadow.title', { date: formatDateInSentence(s.firstAppDeadline) }) : t('dashboard.shadow.titleOpen'),
    parts,
    differs: s.differing > 0,
  }
})

type Upcoming = NonNullable<typeof dashboard.data.value>['upcoming'][number]
/** A period from before the app took over: the accountant's, done by definition. */
const accountants = (u: Upcoming) => isExternal(u.filingState) || !!u.doneReason?.key.endsWith('done.external')

/** Only what is still open; the done and the accountant's are counted in one line under the list. */
const nextDeadlines = computed(() => (dashboard.data.value?.upcoming ?? []).filter((u) => !obligationDone(u)).slice(0, 6))
const deadlinesClosed = computed(() => {
  const closed = (dashboard.data.value?.upcoming ?? []).filter(obligationDone)
  const external = closed.filter(accountants)
  const from = external.map((u) => u.doneReason?.params.managedFrom).find((v) => typeof v === 'string')
  return { external: external.length, done: closed.length - external.length, managedFrom: typeof from === 'string' ? from : null }
})

const capUse = computed(() => {
  const y = dashboard.data.value?.year
  const cap = toNumber(y?.revenueCap)
  if (!y || !cap) return null
  return Math.min(1, (toNumber(y.revenueYearToDate) ?? 0) / cap)
})

const reserveParts = computed(() => {
  const r = dashboard.data.value?.reserve
  if (!r) return []
  return [
    { key: 'unpaid', label: t('dashboard.reserve.unpaid'), value: r.unpaidFilingsHuf, tip: null },
    { key: 'contrib', label: t('dashboard.reserve.contributions'), value: r.currentQuarterContributionsHuf, tip: null },
    { key: 'vat', label: t('dashboard.reserve.vat'), value: r.currentVatPeriodHuf, tip: null },
    // The banded HIPA does not follow the revenue, so the row says how its amount is worked out.
    { key: 'hipa', label: t('dashboard.reserve.hipa'), value: r.localBusinessTaxHuf, tip: r.localBusinessTaxBasis ? serverText(r.localBusinessTaxBasis.message) : null },
  ]
})

const reserveTotal = computed(() => dashboard.data.value?.reserve?.totalHuf ?? 0)

function deadlineTone(deadline: string | null | undefined): 'danger' | 'warning' | 'neutral' {
  if (!deadline || !today.value) return 'neutral'
  const days = daysUntil(deadline, today.value)
  if (days < 0) return 'danger'
  if (days <= 7) return 'warning'
  return 'neutral'
}

function deadlineText(deadline: string | null | undefined): string {
  if (!deadline) return t('dashboard.deadline.none')
  // A short day, so the deadline and the amount share one line on a phone; the relative day says how near it is.
  if (daysUntil(deadline, today.value) < 0) return formatDeadlineDay(deadline, today.value, { short: true })
  return t('dashboard.deadline.due', { date: formatShortDateInSentence(deadline), relative: formatRelativeDay(deadline, today.value) })
}

/**
 * The data the owner reads, each with its last success and the scheduled job's next run. The last
 * success comes from the source itself, not the job: rates are also fetched on demand (an invoice in a
 * new currency, a backfill), and a NAV sync without NAV credentials only records a skip.
 */
const sources = computed(() => {
  const s = system.data.value
  if (!s) return []
  const next = (name: string) => s.jobs.find((j) => j.name === name)?.nextFireAt
  return [
    {
      name: 'nav-sync',
      label: t('dashboard.sources.navSync'),
      text: s.health.navConnected ? sourceText(s.health.lastNavSyncAt, next('nav-sync')) : t('dashboard.sources.notSetUp'),
    },
    { name: 'mnb-rates', label: t('dashboard.sources.mnbRates'), text: sourceText(s.health.lastMnbFetchAt, next('mnb-rates')) },
  ]
})

/** Jobs that need the owner to know: a retry pending, given up, or a missed run not yet covered. */
const troubledJobs = computed(() =>
  (system.data.value?.jobs ?? []).filter((j) => j.state === 'RETRY_PENDING' || j.state === 'GAVE_UP' || j.missedRunAt),
)

function sourceText(last: string | null | undefined, next: string | null | undefined): string {
  if (!last) return t('dashboard.sources.neverRan')
  return t('dashboard.sources.lastNext', { last: formatDateTime(last), next: formatDateTime(next) })
}

function troubleText(job: JobView): string {
  if (job.state === 'RETRY_PENDING' && job.nextAttemptAt) return t('dashboard.sources.retryAt', { at: formatDateTime(job.nextAttemptAt) })
  if (job.missedRunAt) return t('dashboard.sources.missedAt', { at: formatDateTime(job.missedRunAt) })
  return ''
}

/** "Approve: VAT return (form 2665), Q3 2026" and its siblings. */
function needTitle(key: 'approve' | 'pay' | 'blocked', f: Filing): string {
  return t(`dashboard.needs.${key}`, { kind: filingTitle(f), period: formatPeriod(f.periodStart, f.periodEnd) })
}

function reloadAll() {
  void dashboard.reload()
  void filings.reload()
  void system.reload()
}
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.dashboard')">
      <template v-if="today">{{ formatDate(today) }}</template>
      <template #actions>
        <RouterLink :to="paths.upload" class="btn btn-primary">
          <FileUp :size="18" aria-hidden="true" />
          {{ t('dashboard.uploadInvoice') }}
        </RouterLink>
      </template>
    </PageHeader>

    <AsyncState :loading="dashboard.loading.value" :error="dashboard.error.value" :has-data="!!dashboard.data.value" :skeleton-rows="5" @retry="reloadAll">
      <template v-if="dashboard.data.value">
        <div v-if="dashboard.data.value.profileMissing" class="notice notice-warning profile-missing">
          <TriangleAlert :size="18" aria-hidden="true" />
          <p>
            <strong>{{ t('dashboard.profileMissing.title') }}</strong>
            <InfoTip :text="t('dashboard.profileMissing.body')" :label="t('dashboard.profileMissing.bodyLabel')" />
            <RouterLink :to="paths.profileEdit">{{ t('dashboard.profileMissing.action') }}</RouterLink>
          </p>
        </div>

        <div class="grid">
          <div class="col-main stack-lg">
            <section aria-labelledby="needs-title">
              <div class="section-title">
                <h2 id="needs-title">{{ t('dashboard.needs.title') }}</h2>
                <span v-if="needsMe" class="muted small num">{{ tn('dashboard.needs.count', needsMe) }}</span>
              </div>
              <div class="panel">
                <div v-if="filings.error.value" class="panel-pad">
                  <AsyncState :loading="filings.loading.value" :error="filings.error.value" :has-data="false" @retry="filings.reload" />
                </div>
                <ul v-if="needsMe" class="rows needs">
                  <li v-if="toCheck">
                    <RouterLink :to="paths.documentsToCheck" class="row-link">
                      <ScanEye v-if="toCheckAiRead" :size="20" class="row-icon icon-warning" aria-hidden="true" />
                      <ReceiptText v-else :size="20" class="row-icon icon-accent" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ tn('dashboard.needs.invoicesToCheck', toCheck) }}</div>
                        <div v-if="toCheckAiRead && toCheckAiRead < toCheck" class="row-meta">{{ tn('dashboard.needs.invoicesToCheckAi', toCheckAiRead) }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                  <li v-for="f in awaiting" :key="`a${f.id}`">
                    <RouterLink :to="paths.filing(f.id)" class="row-link with-amount">
                      <CircleCheck :size="20" class="row-icon icon-accent" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ needTitle('approve', f) }}</div>
                        <div class="row-meta" :class="`tone-${deadlineTone(f.deadline)}`">{{ deadlineText(f.deadline) }}</div>
                      </div>
                      <div class="row-end">
                        <Money :value="f.payableHuf" class="strong" />
                      </div>
                    </RouterLink>
                  </li>
                  <li v-for="f in unpaid" :key="`p${f.id}`">
                    <RouterLink :to="paths.filingPayment(f.id)" class="row-link with-amount">
                      <Landmark :size="20" class="row-icon icon-accent" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ needTitle('pay', f) }}</div>
                        <div class="row-meta" :class="`tone-${deadlineTone(f.deadline)}`">{{ deadlineText(f.deadline) }}</div>
                      </div>
                      <div class="row-end"><Money :value="f.payableHuf" class="strong" /></div>
                    </RouterLink>
                  </li>
                  <li v-for="f in blocked" :key="`b${f.id}`">
                    <RouterLink :to="paths.filing(f.id)" class="row-link">
                      <TriangleAlert :size="20" class="row-icon icon-danger" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ needTitle('blocked', f) }}</div>
                        <div class="row-meta">{{ tn('dashboard.needs.blockers', f.issues.filter((i) => i.blocking).length) }} · {{ deadlineText(f.deadline) }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                  <li v-if="dashboard.data.value.openQuestions.length">
                    <RouterLink :to="paths.questions" class="row-link">
                      <Inbox :size="20" class="row-icon icon-accent" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ tn('dashboard.needs.questions', dashboard.data.value.openQuestions.length) }}</div>
                        <div class="row-meta one-line">{{ serverText(dashboard.data.value.openQuestions[0]?.text.message ?? '') }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                  <li v-for="a in criticalAlerts" :key="`al${a.id}`">
                    <RouterLink :to="paths.alert(a.id)" class="row-link">
                      <BellRing :size="20" class="row-icon icon-danger" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title clamp">{{ serverText(a.text.message) }}</div>
                        <div class="row-meta">{{ t('dashboard.needs.criticalAlert') }} · {{ formatDateTime(a.createdAt) }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                  <li v-if="paidWithoutBank.length" data-paid-without-bank>
                    <RouterLink :to="paidWithoutBankLink" class="row-link">
                      <Banknote :size="20" class="row-icon icon-warning" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ tn('dashboard.needs.paidWithoutBankCredit', paidWithoutBank.length) }}</div>
                        <div class="row-meta">{{ paidWithoutBank.length === 1 && paidWithoutBank[0] ? serverText(paidWithoutBank[0].message) : tn('dashboard.needs.paidWithoutBankCreditMeta', paidWithoutBank.length) }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                  <li v-if="dashboard.data.value.bankTransactionsNeedingReview">
                    <RouterLink :to="`${paths.bank}?filter=open`" class="row-link">
                      <Landmark :size="20" class="row-icon icon-accent" aria-hidden="true" />
                      <div class="row-main">
                        <div class="row-title">{{ tn('dashboard.needs.bankReview', dashboard.data.value.bankTransactionsNeedingReview) }}</div>
                      </div>
                      <ArrowRight :size="18" class="muted" aria-hidden="true" />
                    </RouterLink>
                  </li>
                </ul>
                <div v-else-if="!filings.loading.value && !filings.error.value" class="all-clear">
                  <CircleCheck :size="22" aria-hidden="true" />
                  <p class="strong">{{ t('dashboard.needs.allClearTitle') }}</p>
                </div>
              </div>
            </section>

            <RouterLink v-if="shadowPhase" :to="paths.filings" class="panel row-link" data-shadow-phase>
              <Scale :size="20" :class="shadowPhase.differs ? 'icon-danger' : 'icon-accent'" aria-hidden="true" />
              <div class="row-main">
                <div class="row-title">{{ shadowPhase.title }}</div>
                <div class="row-meta">
                  <template v-for="(p, i) in shadowPhase.parts" :key="i"><template v-if="i"> · </template><span :class="{ 'tone-danger': p.danger }">{{ p.text }}</span></template>
                  <template v-if="!shadowPhase.parts.length">{{ t('dashboard.shadow.none') }}</template>
                </div>
              </div>
              <ArrowRight :size="18" class="muted" aria-hidden="true" />
            </RouterLink>

            <section aria-labelledby="deadlines-title">
              <div class="section-title">
                <h2 id="deadlines-title">{{ t('dashboard.deadlines.title') }}</h2>
                <RouterLink :to="paths.calendar">{{ t('common.nav.calendar') }}</RouterLink>
              </div>
              <div class="panel">
                <ul v-if="nextDeadlines.length" class="rows">
                  <li v-for="u in nextDeadlines" :key="u.key">
                    <component
                      :is="u.filingId ? 'RouterLink' : 'div'"
                      :to="u.filingId ? paths.filing(u.filingId) : undefined"
                      class="row-link deadline"
                    >
                      <div class="date-block" :class="`tone-${obligationDone(u) ? 'neutral' : deadlineTone(u.obligation.deadline)}`">
                        <span class="date-day num">{{ dateTile(u.obligation.deadline).day }}</span>
                        <span class="date-month">{{ dateTile(u.obligation.deadline).month }}</span>
                      </div>
                      <div class="row-main">
                        <div class="row-title">{{ obligationTitle(u.obligation) }}</div>
                        <div class="row-meta">
                          {{ formatPeriod(u.obligation.period.start, u.obligation.period.end ?? u.obligation.period.start) }} ·
                          {{ formatDeadlineDay(u.obligation.deadline, today) }}
                          <template v-if="u.obligation.provisional"> · {{ t('dashboard.deadlines.provisional') }}</template>
                        </div>
                      </div>
                      <div class="row-end stack-sm">
                        <StatusChip v-if="u.filingState" v-bind="filingState[u.filingState]" />
                        <StatusChip v-else-if="notPrepared(u)" :label="t('dashboard.deadlines.notPrepared')" tone="neutral" />
                        <Money v-if="toNumber(u.payableHuf) && showsPayable(u.filingState)" :value="u.payableHuf" class="small" />
                      </div>
                    </component>
                  </li>
                </ul>
                <p v-else class="panel-pad muted small">{{ t('dashboard.deadlines.empty') }}</p>
              </div>
              <p v-if="deadlinesClosed.external || deadlinesClosed.done" class="closed small muted">
                <RouterLink :to="paths.calendar" class="closed-link">
                  {{
                    [
                      deadlinesClosed.external ? tn('dashboard.deadlines.external', deadlinesClosed.external) : null,
                      deadlinesClosed.done ? tn('dashboard.deadlines.doneCount', deadlinesClosed.done) : null,
                    ]
                      .filter(Boolean)
                      .join(' · ')
                  }}
                </RouterLink>
                <InfoTip
                  v-if="deadlinesClosed.external && deadlinesClosed.managedFrom"
                  :text="t('dashboard.deadlines.externalInfo', { date: formatDateInSentence(deadlinesClosed.managedFrom) })"
                  :label="t('common.moreInfo', { label: tn('dashboard.deadlines.external', deadlinesClosed.external) })"
                />
              </p>
            </section>
          </div>

          <div class="col-side stack-lg">
            <section v-if="dashboard.data.value.reserve" aria-labelledby="reserve-title">
              <div class="section-title">
                <h2 id="reserve-title" class="with-tip">
                  {{ t('dashboard.reserve.title') }}
                  <InfoTip :text="t('dashboard.reserve.about')" :label="t('dashboard.reserve.aboutLabel')" />
                </h2>
              </div>
              <div class="panel panel-pad stack">
                <p class="reserve-total"><Money :value="reserveTotal" /></p>
                <div v-if="(toNumber(reserveTotal) ?? 0) > 0" class="bar" aria-hidden="true">
                  <span
                    v-for="(p, i) in reserveParts"
                    :key="p.key"
                    class="bar-seg"
                    :class="`seg-${i}`"
                    :style="{ flexGrow: Math.max(0, toNumber(p.value) ?? 0) }"
                  ></span>
                </div>
                <dl class="legend">
                  <div v-for="(p, i) in reserveParts" :key="p.key" class="legend-row">
                    <dt>
                      <span class="swatch" :class="`seg-${i}`" aria-hidden="true"></span>{{ p.label }}
                      <InfoTip v-if="p.tip" :text="p.tip" :label="t('dashboard.reserve.hipaBasisLabel')" />
                    </dt>
                    <dd><Money :value="p.value" /></dd>
                  </div>
                </dl>
                <IssueSummary v-if="dashboard.data.value.reserve.estimateIssues.length" :issues="dashboard.data.value.reserve.estimateIssues" />
              </div>
            </section>

            <section v-if="dashboard.data.value.year" aria-labelledby="year-title">
              <div class="section-title"><h2 id="year-title">{{ t('dashboard.year.title', { year: dashboard.data.value.year.year }) }}</h2></div>
              <div class="panel panel-pad stack">
                <dl class="figures">
                  <div>
                    <dt>{{ t('dashboard.year.revenueYearToDate') }}</dt>
                    <dd><Money :value="dashboard.data.value.year.revenueYearToDate" /></dd>
                  </div>
                  <div>
                    <dt>{{ t('dashboard.year.taxFreeLeft') }}</dt>
                    <dd><Money :value="dashboard.data.value.year.revenueLeftTaxFree" /></dd>
                  </div>
                </dl>
                <div v-if="capUse !== null" class="stack-sm">
                  <div class="row-between small">
                    <span id="cap-label" class="secondary">{{ t('dashboard.year.capLabel') }}</span>
                    <span class="num">{{ Math.round(capUse * 100) }}%</span>
                  </div>
                  <div
                    class="meter"
                    role="meter"
                    aria-labelledby="cap-label"
                    :aria-valuenow="Math.round(capUse * 100)"
                    aria-valuemin="0"
                    aria-valuemax="100"
                    :aria-valuetext="t('dashboard.year.capValueText', { percent: Math.round(capUse * 100), cap: formatHuf(dashboard.data.value.year.revenueCap) })"
                  >
                    <span class="meter-fill" :class="{ hot: capUse > 0.85 }" :style="{ width: `${capUse * 100}%` }"></span>
                  </div>
                  <p class="xs muted num">
                    {{ t('dashboard.year.capOf', { used: formatHuf(dashboard.data.value.year.revenueYearToDate), cap: formatHuf(dashboard.data.value.year.revenueCap) }) }}
                  </p>
                </div>
                <div v-if="creditsAwaitingAnswer" class="notice notice-info" data-awaiting-answer>
                  <div class="stack-sm">
                    <p>{{ tn('dashboard.year.awaitingAnswer', creditsAwaitingAnswer.count, { amounts: creditsAwaitingAnswer.amounts.map((m) => formatMoney(m)).join(' + ') }) }}</p>
                    <RouterLink :to="`${paths.bank}?filter=open`">{{ t('dashboard.year.awaitingAnswerLink') }}</RouterLink>
                  </div>
                </div>
                <p v-if="dashboard.data.value.year.provisionalInputs.length" class="notice notice-info">
                  {{ t('dashboard.year.provisional', { inputs: dashboard.data.value.year.provisionalInputs.map(explainProvisional).join(', ') }) }}
                </p>
                <IssueSummary v-if="dashboard.data.value.year.issues.length" :issues="dashboard.data.value.year.issues" />
              </div>
            </section>

            <section aria-labelledby="sync-title">
              <div class="section-title">
                <h2 id="sync-title">{{ t('dashboard.sources.title') }}</h2>
                <RouterLink :to="`${paths.settings}#system`">{{ t('dashboard.sources.system') }}</RouterLink>
              </div>
              <div class="panel">
                <AsyncState :loading="system.loading.value" :error="system.error.value" :has-data="!!system.data.value" :skeleton-rows="2" @retry="system.reload">
                  <ul v-if="system.data.value" class="rows sync">
                    <li class="sync-row">
                      <span>{{ t('dashboard.sources.system') }}</span>
                      <StatusChip
                        :label="system.data.value.health.status === 'UP' ? t('dashboard.sources.up') : t('dashboard.sources.down')"
                        :tone="system.data.value.health.status === 'UP' ? 'success' : 'danger'"
                      />
                    </li>
                    <li v-for="s in sources" :key="s.name" class="sync-row">
                      <span>{{ s.label }}</span>
                      <span class="small secondary">{{ s.text }}</span>
                    </li>
                    <li v-for="job in troubledJobs" :key="job.name" class="sync-row job-row">
                      <span>{{ jobName[job.name] ?? job.name }}</span>
                      <span class="small secondary">{{ troubleText(job) }}</span>
                      <StatusChip v-bind="job.state === 'IDLE' && job.missedRunAt ? jobStatus.MISSED : jobState[job.state]" />
                    </li>
                  </ul>
                </AsyncState>
              </div>
            </section>
          </div>
        </div>
      </template>
    </AsyncState>
  </div>
</template>

<style scoped>
.profile-missing {
  margin-bottom: var(--s-5);
}

.grid {
  display: grid;
  gap: var(--s-6);
}

@media (min-width: 72rem) {
  .grid {
    grid-template-columns: minmax(0, 1.6fr) minmax(0, 1fr);
    align-items: start;
  }
}

/* On phones the money to set aside matters right after the to-do list. */
@media (max-width: 71.99rem) {
  .grid {
    display: flex;
    flex-direction: column;
  }

  .col-main,
  .col-side {
    display: contents;
  }

  .col-main > section:first-child {
    order: 0;
  }

  .col-side > section:first-child {
    order: 1;
  }

  .col-main > section:nth-child(2) {
    order: 2;
  }

  .col-side > section:nth-child(n + 2) {
    order: 3;
  }
}

/*
 * On a phone a row's title takes the whole width, starting beside its icon and running on under it,
 * and its deadline shares the next line with the amount: a row stays within three lines. An urgent
 * alert's title shows two lines; the alert's page has it whole.
 */
@media (max-width: 39.99rem) {
  .needs .row-link {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-content: center;
    align-items: center;
    column-gap: var(--s-3);
  }

  .needs .row-main {
    display: contents;
  }

  .needs .row-icon {
    grid-area: 1 / 1;
    align-self: start;
    margin-top: 0.125rem;
  }

  .needs .row-title {
    grid-area: 1 / 1;
    text-indent: calc(20px + var(--s-3));
  }

  .needs .with-amount .row-title {
    grid-column: 1 / -1;
  }

  .needs .row-meta {
    grid-area: 2 / 1;
  }

  .needs .row-end {
    grid-area: 2 / 2;
  }

  .needs .row-link > :last-child:not(.row-end) {
    grid-area: 1 / 2 / span 2;
  }

  .needs .clamp {
    display: -webkit-box;
    overflow: hidden;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
  }

  .deadline {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr) auto;
    align-content: center;
    column-gap: var(--s-3);
  }

  .deadline .date-block {
    grid-row: 1 / span 2;
  }

  .deadline .row-main {
    display: contents;
  }

  .deadline .row-title {
    grid-column: 2 / -1;
  }

  .deadline .row-meta {
    grid-area: 2 / 2;
    align-self: start;
  }

  .deadline .row-end {
    grid-area: 2 / 3;
  }
}

.icon-accent {
  color: var(--accent);
  flex-shrink: 0;
}

.icon-warning {
  color: var(--warning-soft-ink);
  flex-shrink: 0;
}

.icon-danger {
  color: var(--danger);
  flex-shrink: 0;
}

.tone-danger {
  color: var(--danger);
}

.tone-warning {
  color: var(--warning);
}

.all-clear {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  padding: var(--s-5) var(--s-4);
  color: var(--success);
}

.all-clear p {
  color: var(--ink);
}

.one-line {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.with-tip {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
}

.closed {
  display: flex;
  align-items: center;
  gap: var(--s-1);
  margin-top: var(--s-2);
  padding: 0 var(--s-1);
}

.closed-link {
  color: inherit;
}

.deadline {
  align-items: center;
}

.date-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 3rem;
  height: 3rem;
  flex-shrink: 0;
  border-radius: var(--r-2);
  background: var(--surface-2);
  line-height: 1;
}

.date-block.tone-danger {
  background: var(--danger-soft);
  color: var(--danger-soft-ink);
}

.date-block.tone-warning {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
}

.date-day {
  font-size: var(--t-md);
  font-weight: 650;
}

.date-month {
  font-size: 0.625rem;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  margin-top: 2px;
}

.row-end.stack-sm {
  align-items: flex-end;
  gap: var(--s-1);
}

.reserve-total {
  font-size: var(--t-2xl);
  font-weight: 600;
  letter-spacing: -0.02em;
  line-height: 1.1;
}

.bar {
  display: flex;
  height: 0.625rem;
  border-radius: var(--r-pill);
  overflow: hidden;
  background: var(--surface-2);
  gap: 2px;
}

.bar-seg {
  flex-basis: 0;
  min-width: 0;
}

.seg-0 {
  background: var(--accent);
}

.seg-1 {
  background: color-mix(in srgb, var(--accent) 55%, var(--surface));
}

.seg-2 {
  background: color-mix(in srgb, var(--accent) 28%, var(--surface));
}

.seg-3 {
  background: color-mix(in srgb, var(--accent) 12%, var(--surface));
}

.legend {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}

.legend-row {
  display: flex;
  justify-content: space-between;
  gap: var(--s-3);
  font-size: var(--t-sm);
}

.legend-row dt {
  display: flex;
  align-items: baseline;
  gap: var(--s-2);
  color: var(--ink-2);
}

.swatch {
  display: inline-block;
  width: 0.625rem;
  height: 0.625rem;
  border-radius: 3px;
  flex-shrink: 0;
  transform: translateY(1px);
}

.figures {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--s-4);
}

/* A label that wraps to more lines must not push its figure below the other one. */
.figures > div {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
}

.figures dt {
  font-size: var(--t-xs);
  color: var(--ink-3);
}

.figures dd {
  font-size: var(--t-lg);
  font-weight: 600;
}

.meter {
  height: 0.5rem;
  border-radius: var(--r-pill);
  background: var(--surface-2);
  overflow: hidden;
}

.meter-fill {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--accent);
  transition: width 400ms var(--ease-out);
}

.meter-fill.hot {
  background: var(--danger);
}

.sync-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
  min-height: 3rem;
}

/* The source's name keeps its width on a phone; the times beside it wrap instead. */
.sync-row > :first-child {
  flex-shrink: 0;
  white-space: nowrap;
}

.sync-row > :nth-child(2) {
  min-width: 0;
  text-align: right;
}

/* A job's name can be long (Checking storno invoices against their originals): it wraps, so its status stays in the card. */
.job-row > :first-child {
  flex-shrink: 1;
  min-width: 0;
  white-space: normal;
}

.job-row > :last-child {
  flex-shrink: 0;
}
</style>
