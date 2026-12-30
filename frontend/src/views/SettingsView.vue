<script setup lang="ts">
import LoadMore from '@/components/LoadMore.vue'
import { computed, ref } from 'vue'
import { Pencil } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import type { AuditDetailLine, TaxpayerProfile } from '@/api/types'
import AsyncState from '@/components/AsyncState.vue'
import EafaConnectionTest from '@/components/EafaConnectionTest.vue'
import OwnTaxNumberSettings from '@/components/OwnTaxNumberSettings.vue'
import FilingStartSettings from '@/components/FilingStartSettings.vue'
import LanguageSwitch from '@/components/LanguageSwitch.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { locale, t, type MessageKey } from '@/i18n'
import { useAction, usePagedList, useResource } from '@/lib/async'
import { startJob } from '@/lib/jobs'
import { formatDate, formatDateTime, formatPercent, keepHyphenatedWordsWhole, serverText } from '@/lib/format'
import { incomeTaxRegime, insuranceStatus, jobName, jobStatus, vatFrequency, vatStatus } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { subjectLink } from '@/lib/subjects'
import { currentProfile } from '@/lib/profile'
import { theme, type ThemeChoice } from '@/lib/theme'

const profile = useResource(currentProfile)
const history = useResource(() => unwrap(api.GET('/api/v1/profile/history')))
const health = useResource(() => unwrap(api.GET('/api/v1/operations/health')))
/** A job's name as Settings shows it: in words, never broken at the hyphen of a word ("NAV-szinkron"). */
const shownJobName = (job: string) => keepHyphenatedWordsWhole(jobName[job] ?? job)
/** Background work that needs the owner, one line each; a job that will not run by itself has its Run now button. */
const jobProblems = computed(() => {
  const jobs = health.data.value?.jobs
  if (!jobs) return []
  return [
    ...jobs.gaveUp.map((job) => ({ text: t('settings.system.jobGaveUp', { job: shownJobName(job) }), job })),
    ...jobs.missed.map((job) => ({ text: t('settings.system.jobMissed', { job: shownJobName(job) }), job })),
    ...(jobs.undeliveredEvents > 0 ? [{ text: t('settings.system.undeliveredEvents', { count: jobs.undeliveredEvents }), job: null }] : []),
  ]
})
/** The base rate the self-check surcharge uses, since when, and when MNB was last asked about it. */
const baseRateText = computed(() => {
  const rate = health.data.value?.baseRate
  if (!rate) return '–'
  const value = t('settings.system.baseRateValue', { rate: formatPercent(rate.rate), since: formatDate(rate.since) })
  const checked = rate.checkedAt ? t('settings.system.baseRateChecked', { date: formatDateTime(rate.checkedAt) }) : t('settings.system.baseRateNeverChecked')
  return `${value} · ${checked}`
})
/** Each job once, with its latest run: the table answers "how is each job doing", not the whole journal. */
const runs = usePagedList(() => unwrap(api.GET('/api/v1/job-runs', { params: { query: { latest: true } } })))
/** The latest eÁFA connection test, from the same list; undefined until the list is loaded in the current language. */
const lastEafaTest = computed(() =>
  runs.loaded.value && runs.loadedIn.value === locale.value ? (runs.items.value.find((r) => r.job === 'eafa-connection-test') ?? null) : undefined,
)
const runningJob = ref<string | null>(null)
const runJob = useAction(async (job: string) => {
  runningJob.value = job
  try {
    await startJob(api.POST('/api/v1/jobs/{name}/run', { params: { path: { name: job } } }))
  } finally {
    runningJob.value = null
    await Promise.all([health.reload(), runs.reload()])
  }
})
/** A log detail naming another subject opens it. */
const detailLink = (line: AuditDetailLine) => (line.link ? (subjectLink(line.link.type, line.link.id)?.to ?? null) : null)
const audit = usePagedList((cursor) => unwrap(api.GET('/api/v1/audit-log', { params: { query: { cursor } } })))
/** A finished eÁFA connection test is in the job list and the log at once, as the card shows it. */
const showEafaTest = () => Promise.all([runs.reload(), audit.reload()])

/** Titles and values are read at render time, so they follow a language switch. */
type Section = { key: keyof TaxpayerProfile; title: MessageKey; render: (v: unknown) => string }
const sections: Section[] = [
  { key: 'insurance', title: 'profile.fields.insurance.title', render: (v) => insuranceStatus[v as string] ?? String(v) },
  { key: 'vatStatus', title: 'profile.fields.vatStatus.title', render: (v) => vatStatus[v as string] ?? String(v) },
  { key: 'vatFrequency', title: 'profile.fields.vatFrequency.title', render: (v) => vatFrequency[v as string] ?? String(v) },
  { key: 'incomeTaxRegime', title: 'profile.fields.incomeTaxRegime.title', render: (v) => incomeTaxRegime[v as string] ?? String(v) },
  {
    key: 'activities',
    title: 'profile.fields.activities.title',
    render: (v) =>
      (v as { teaor: string; costRatio: number; needsSecondaryQualification: boolean }[])
        .map((a) => t('settings.profile.activity', { teaor: a.teaor, ratio: formatPercent(a.costRatio) }))
        .join('; ') || t('settings.profile.none'),
  },
  {
    key: 'localBusinessTax',
    title: 'profile.fields.localBusinessTax.title',
    render: (v) => {
      const m = v as { name: string; kshCode: string; hipaRate: number }
      return t('settings.profile.municipality', { name: m.name, ksh: m.kshCode, rate: formatPercent(m.hipaRate) })
    },
  },
  { key: 'hasEuVatNumber', title: 'profile.fields.hasEuVatNumber.title', render: (v) => (v ? t('settings.profile.euVatYes') : t('settings.profile.euVatNo')) },
]

type Period = { range: { start: string; end?: string | null }; value: unknown }

function periods(p: TaxpayerProfile, key: keyof TaxpayerProfile) {
  return p[key] as unknown as Period[]
}

/** A lone period running from the business start until now adds nothing to its value, so its range is left out. */
function showsRange(p: TaxpayerProfile, list: Period[], period: Period): boolean {
  return list.length > 1 || !!period.range.end || period.range.start !== p.businessStart
}

const themes: { value: ThemeChoice; label: MessageKey }[] = [
  { value: 'system', label: 'settings.appearance.system' },
  { value: 'light', label: 'settings.appearance.light' },
  { value: 'dark', label: 'settings.appearance.dark' },
]

const current = computed(() => profile.data.value)
</script>

<template>
  <div>
    <PageHeader :title="t('common.nav.settings')" />

    <div class="stack-lg">
      <section id="profile" class="stack-sm" aria-labelledby="profile-title">
        <div class="section-title">
          <h2 id="profile-title">{{ t('settings.profile.title') }}</h2>
          <RouterLink :to="paths.profileEdit" class="btn btn-sm">
            <Pencil :size="14" aria-hidden="true" />
            {{ current ? t('common.edit') : t('settings.profile.fillIn') }}
          </RouterLink>
        </div>
        <AsyncState :loading="profile.loading.value" :error="profile.error.value" :has-data="profile.data.value !== undefined" @retry="profile.reload">
          <div v-if="current" class="panel panel-pad stack">
            <p class="small secondary">
              {{ t('settings.profile.version', { version: current.version, date: formatDateTime(current.createdAt), reason: current.reason }) }}
            </p>
            <dl class="kv">
              <dt>{{ t('settings.profile.businessStart') }}</dt>
              <dd>{{ formatDate(current.profile.businessStart) }}</dd>
              <template v-if="current.profile.businessEnd">
                <dt>{{ t('settings.profile.businessEnd') }}</dt>
                <dd>{{ formatDate(current.profile.businessEnd) }}</dd>
              </template>
            </dl>
            <div class="periods">
              <div v-for="s in sections" :key="s.key" class="period-group">
                <h3>{{ t(s.title) }}</h3>
                <ul>
                  <li v-for="(p, i) in periods(current.profile, s.key)" :key="i" class="period">
                    <span>{{ s.render(p.value) }}</span>
                    <span v-if="showsRange(current.profile, periods(current.profile, s.key), p)" class="small muted">
                      {{ formatDate(p.range.start) }} – {{ p.range.end ? formatDate(p.range.end) : t('settings.profile.untilRevoked') }}
                    </span>
                  </li>
                  <li v-if="periods(current.profile, s.key).length === 0" class="period small field-error">{{ t('settings.profile.notSet') }}</li>
                </ul>
              </div>
            </div>
          </div>
          <div v-else class="notice notice-warning">
            <p>
              <strong>{{ t('settings.profile.missingTitle') }}</strong> {{ t('settings.profile.missingBody') }}
              <RouterLink :to="paths.profileEdit">{{ t('settings.profile.fillIn') }}</RouterLink>
            </p>
          </div>
        </AsyncState>

        <details v-if="(history.data.value ?? []).length > 1" class="history">
          <summary>{{ t('settings.profile.history', { count: (history.data.value ?? []).length - 1 }) }}</summary>
          <ol class="panel rows">
            <li v-for="v in [...(history.data.value ?? [])].sort((a, b) => b.version - a.version)" :key="v.version" class="hist-row">
              <span class="strong num">{{ t('settings.profile.versionNumber', { version: v.version }) }}</span>
              <span class="row-main">{{ v.reason }}</span>
              <span class="small muted">{{ formatDateTime(v.createdAt) }} · {{ v.createdBy }}</span>
            </li>
          </ol>
        </details>
      </section>

      <section id="tax-number" aria-labelledby="tax-number-title" class="stack-sm">
        <div class="section-title"><h2 id="tax-number-title">{{ t('settings.ownTaxNumber.title') }}</h2></div>
        <OwnTaxNumberSettings />
      </section>

      <section id="filing-start" aria-labelledby="filing-start-title" class="stack-sm">
        <div class="section-title"><h2 id="filing-start-title">{{ t('settings.filingStart.title') }}</h2></div>
        <FilingStartSettings />
      </section>

      <section id="appearance" aria-labelledby="look-title" class="stack-sm">
        <div class="section-title"><h2 id="look-title">{{ t('settings.appearance.title') }}</h2></div>
        <fieldset class="segmented">
          <legend class="sr-only">{{ t('settings.appearance.theme') }}</legend>
          <label v-for="option in themes" :key="option.value" class="seg" :class="{ on: theme === option.value }">
            <input v-model="theme" type="radio" name="theme" :value="option.value" class="sr-only" />
            {{ t(option.label) }}
          </label>
        </fieldset>
        <h3 class="sub">{{ t('common.language.label') }}</h3>
        <LanguageSwitch />
      </section>

      <section id="eafa" aria-labelledby="eafa-title" class="stack-sm">
        <div class="section-title"><h2 id="eafa-title">{{ t('settings.eafa.title') }}</h2></div>
        <EafaConnectionTest :last-run="lastEafaTest" @tested="showEafaTest" />
      </section>

      <section id="system" aria-labelledby="system-title" class="stack-sm">
        <div class="section-title"><h2 id="system-title">{{ t('settings.system.title') }}</h2></div>
        <AsyncState :loading="health.loading.value" :error="health.error.value" :has-data="!!health.data.value" :skeleton-rows="2" @retry="health.reload">
          <div v-if="health.data.value" class="panel panel-pad stack-sm">
            <div class="row">
              <StatusChip :label="health.data.value.status === 'UP' ? t('settings.system.up') : t('settings.system.down')" :tone="health.data.value.status === 'UP' ? 'success' : 'danger'" />
            </div>
            <dl class="kv small">
              <dt>{{ t('settings.system.database') }}</dt>
              <dd>{{ health.data.value.database ? t('settings.system.available') : t('settings.system.unavailable') }}</dd>
              <dt>{{ t('settings.system.lastNavSync') }}</dt>
              <dd>
                <template v-if="!health.data.value.navConnected">{{ t('settings.system.notConfigured') }}</template>
                <template v-else>{{ health.data.value.lastNavSyncAt ? formatDateTime(health.data.value.lastNavSyncAt) : t('settings.system.neverRan') }}</template>
              </dd>
              <dt>{{ t('settings.system.lastMnbFetch') }}</dt>
              <dd>{{ health.data.value.lastMnbFetchAt ? formatDateTime(health.data.value.lastMnbFetchAt) : t('settings.system.neverRan') }}</dd>
              <dt class="base-rate-term">{{ shownJobName('mnb-base-rate') }}</dt>
              <dd class="base-rate">
                <span>{{ baseRateText }}</span>
                <button type="button" class="btn btn-sm" :disabled="runJob.pending.value" @click="runJob.run('mnb-base-rate')">
                  {{ runningJob === 'mnb-base-rate' ? t('settings.system.runningNow') : t('settings.system.runNow') }}
                </button>
              </dd>
              <dt>{{ t('settings.system.telegram') }}</dt>
              <dd>
                <template v-if="!health.data.value.telegram.enabled">{{ t('settings.system.notConfigured') }}</template>
                <template v-else-if="health.data.value.telegram.lastPollAt">
                  {{ t(health.data.value.telegram.alive ? 'settings.system.runningAt' : 'settings.system.stoppedAt', { date: formatDateTime(health.data.value.telegram.lastPollAt) }) }}
                </template>
                <template v-else>{{ health.data.value.telegram.alive ? t('settings.system.running') : t('settings.system.stopped') }}</template>
              </dd>
            </dl>
            <ul v-if="jobProblems.length" class="stack-sm">
              <li v-for="p in jobProblems" :key="p.text" class="notice notice-danger job-problem">
                <p>{{ p.text }}</p>
                <button v-if="p.job" type="button" class="btn btn-sm" :disabled="runJob.pending.value" @click="runJob.run(p.job)">
                  {{ runningJob === p.job ? t('settings.system.runningNow') : t('settings.system.runNow') }}
                </button>
              </li>
            </ul>
            <p v-if="runJob.error.value" class="notice notice-danger" role="alert">{{ runJob.error.value }}</p>
          </div>
        </AsyncState>

        <h3 class="sub">{{ t('settings.jobs.title') }}</h3>
        <AsyncState
          :loading="runs.loading.value"
          :error="runs.error.value"
          :has-data="runs.loaded.value"
          :empty="runs.items.value.length === 0"
          :skeleton-rows="3"
          @retry="runs.retry"
        >
          <template #empty><p class="small muted">{{ t('settings.jobs.empty') }}</p></template>
          <div class="panel table-wrap">
            <table class="table runs">
              <thead>
                <tr>
                  <th scope="col">{{ t('settings.jobs.job') }}</th>
                  <th scope="col">{{ t('settings.jobs.started') }}</th>
                  <th scope="col">{{ t('settings.jobs.status') }}</th>
                  <th scope="col">{{ t('settings.jobs.result') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in runs.items.value" :key="r.id">
                  <td>{{ shownJobName(r.job) }}</td>
                  <td class="nowrap small">{{ formatDateTime(r.startedAt) }}</td>
                  <td><StatusChip v-bind="jobStatus[r.outcome]" /></td>
                  <td class="small break">
                    <template v-if="runs.loadedIn.value === locale">
                      {{ serverText(r.summary?.message ?? r.error ?? '') }}<template v-if="r.attempt > 1">{{ ' ' }}<span class="muted">{{ t('settings.jobs.attempt', { count: r.attempt }) }}</span></template>
                    </template>
                    <span v-else class="muted">{{ t('common.loading') }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </AsyncState>
      </section>

      <section id="log" aria-labelledby="audit-title" class="stack-sm">
        <div class="section-title"><h2 id="audit-title">{{ t('settings.log.title') }}</h2></div>
        <AsyncState
          :loading="audit.loading.value"
          :error="audit.error.value"
          :has-data="audit.loaded.value"
          :empty="audit.items.value.length === 0"
          :skeleton-rows="4"
          @retry="audit.retry"
        >
          <template #empty><p class="small muted">{{ t('settings.log.empty') }}</p></template>
          <div class="panel table-wrap">
            <table class="table log">
              <thead>
                <tr>
                  <th scope="col">{{ t('settings.log.when') }}</th>
                  <th scope="col">{{ t('settings.log.who') }}</th>
                  <th scope="col">{{ t('settings.log.what') }}</th>
                  <th scope="col">{{ t('settings.log.details') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="e in audit.items.value" :key="e.id">
                  <td class="nowrap small">{{ formatDateTime(e.at) }}</td>
                  <template v-if="audit.loadedIn.value === locale">
                    <td class="nowrap small">{{ serverText(e.actorLabel.message) }}</td>
                    <td class="small">
                      {{ serverText(e.actionLabel.message) }}<span v-if="e.subjectLabel" class="muted"> · {{ serverText(e.subjectLabel.message) }}</span>
                    </td>
                    <td class="small break details">
                      <ul v-if="e.detailLines.length">
                        <li v-for="(line, i) in e.detailLines" :key="i">
                          <RouterLink v-if="detailLink(line)" :to="detailLink(line)!">{{ serverText(line.text.message) }}</RouterLink>
                          <template v-else>{{ serverText(line.text.message) }}</template>
                        </li>
                      </ul>
                    </td>
                  </template>
                  <td v-else colspan="3" class="small muted">{{ t('common.loading') }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <LoadMore :list="audit" :label="t('settings.log.older')" />
        </AsyncState>
      </section>
    </div>
  </div>
</template>

<style scoped>
/* The notice's text takes the room and its Run now button wraps below it when the line is narrow. */
/* The label lines up with the rate's text, not with the taller Run now button beside it. */
.base-rate-term {
  align-self: baseline;
}

.base-rate {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  align-self: baseline;
  gap: var(--s-2);
}

.job-problem {
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
}

.job-problem p {
  flex: 1 1 16rem;
  margin: 0;
}

/*
 * A phone: four columns do not fit, and the longest (a run's result, a log entry's details) was cut
 * off at the side. Each row stacks into its own block instead: a run's job and status, when it
 * started, then its result; a log entry's time and who made it, what happened, then its details.
 */
@media (max-width: 30rem) {
  .runs,
  .runs tbody,
  .log,
  .log tbody {
    display: block;
  }

  .runs thead,
  .log thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
    white-space: nowrap;
  }

  .runs tr,
  .log tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: var(--s-1) var(--s-3);
    padding: var(--s-3);
    border-bottom: 1px solid var(--line);
  }

  .runs tbody tr:last-child,
  .log tbody tr:last-child {
    border-bottom: 0;
  }

  .runs td,
  .log td {
    padding: 0;
    border: 0;
  }

  .log td:nth-child(n + 3) {
    grid-column: 1 / -1;
  }

  .log td:nth-child(4):not(:has(li)) {
    display: none;
  }

  .runs td:nth-child(2) {
    grid-row: 2;
    grid-column: 1 / -1;
  }

  .runs td:nth-child(4) {
    grid-column: 1 / -1;
  }

  .runs td:nth-child(4):empty {
    display: none;
  }
}

/* A change line starts with the field's name, which the server writes as it reads mid-sentence ("what it bills: – → One supply"). */
.log .details li::first-letter {
  text-transform: uppercase;
}

.periods {
  display: grid;
  gap: var(--s-4);
}

@media (min-width: 48rem) {
  .periods {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.period-group h3 {
  font-size: var(--t-sm);
  color: var(--ink-2);
  margin-bottom: var(--s-1);
}

.period {
  list-style: none;
  display: flex;
  flex-direction: column;
  padding: var(--s-1) 0;
}

.history summary {
  cursor: pointer;
  min-height: var(--touch);
  display: flex;
  align-items: center;
  color: var(--ink-2);
  font-weight: 500;
}

.hist-row {
  display: flex;
  gap: var(--s-3);
  align-items: baseline;
  flex-wrap: wrap;
  padding: var(--s-3) var(--s-4);
}

.sub {
  margin-top: var(--s-3);
  font-size: var(--t-sm);
  color: var(--ink-2);
}

.nowrap {
  white-space: nowrap;
}

.details {
  max-width: 28rem;
}

.details ul {
  margin: 0;
  padding: 0;
  list-style: none;
}
</style>
