<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Ban, RefreshCw, Send, Undo2 } from '@lucide/vue'
import { ifMatch } from '@/api/etag'
import { api, unwrap } from '@/api/client'
import type { Filing, NavSubmissionDocument, NavSubmissionView } from '@/api/types'
import IssueList from '@/components/IssueList.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import StatusChip from '@/components/StatusChip.vue'
import { has, t, type MessageKey } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { downloadFile } from '@/lib/download'
import { formatDate, formatDateTime, formatHuf, formatPeriod, serverText } from '@/lib/format'
import { filingTitle, navDocumentLabel, navState } from '@/lib/labels'
import { paths } from '@/lib/paths'
import { toast } from '@/lib/toast'

const props = defineProps<{ filing: Filing }>()
/**
 * The filing may have changed (submitted, or its version moved): the page reads it again. `filed` says
 * whether NAV filed the return, so the page drops what only filing by hand needs.
 */
const emit = defineEmits<{ changed: []; reload: []; filed: [filed: boolean] }>()

/** The XML the app sent to NAV, saved as a file; the click goes through the API client so a refusal is shown, not saved. */
const xmlUrl = (d: NavSubmissionDocument) => `/api/v1/documents/${d.xmlDocumentId}/file`
const xmlFileName = (d: NavSubmissionDocument) => `${d.document.toLowerCase()}-${props.filing.periodStart}-v${d.navVersion ?? 1}.xml`
const downloading = ref<NavSubmissionDocument['document'] | null>(null)
const downloadXml = useAction(async (d: NavSubmissionDocument) => {
  downloading.value = d.document
  try {
    await downloadFile(xmlUrl(d), xmlFileName(d))
  } finally {
    downloading.value = null
  }
  toast(t('filings.nav.xmlStarted', { name: xmlFileName(d) }))
})
const xmlLinkText = (d: NavSubmissionDocument) => (downloading.value === d.document ? t('filings.nav.xmlDownloading') : t('filings.nav.xmlLink'))

/** While NAV is still working on a document the panel asks again this often; NAV is polled every 5 minutes. */
const REFRESH_MS = 30_000
/** NAV's bar code on a letter asking for a correction (barCodeReference, [0-9]{10}). */
const BAR_CODE = /^\d{10}$/
const MOVING = new Set(['PREPARING', 'PROCESSING', 'SUBMITTING', 'SUBMIT_UNCONFIRMED'])
/** NAV filed the document: eBEV may still be on its way, but nothing is left to file. */
const FILED = new Set(['SUBMITTED', 'EBEV_READY', 'PENDING_AUTHORIZATION'])

const view = useResource(() => unwrap(api.GET('/api/v1/filings/{id}/nav-submission', { params: { path: { id: props.filing.id } } })))
const v = computed<NavSubmissionView | undefined>(() => view.data.value)
const documents = computed(() => v.value?.documents ?? [])
const vat = computed(() => documents.value.find((d) => d.document === 'VAT_DECLARATION'))
const moving = computed(() => documents.value.some((d) => MOVING.has(d.state)))
const vatFiled = computed(() => !!vat.value && FILED.has(vat.value.state))
/** Reported once NAV's state is in (or failed to load, when filing by hand must stay possible), never guessed. */
const filedReport = computed(() => (v.value ? vatFiled.value : view.error.value ? false : null))
watch(
  filedReport,
  (filed) => {
    if (filed !== null) emit('filed', filed)
  },
  { immediate: true },
)

watch(
  () => props.filing.rowVersion,
  () => void view.reload(),
)

let timer: ReturnType<typeof setInterval> | undefined
watch(
  moving,
  (now) => {
    clearInterval(timer)
    timer = now ? setInterval(() => void view.reload(), REFRESH_MS) : undefined
  },
  { immediate: true },
)
onBeforeUnmount(() => clearInterval(timer))

const confirming = ref<'all' | 'a60' | null>(null)
const confirmTitle = useId()
const cancelButton = ref<HTMLButtonElement | null>(null)
const period = computed(() => formatPeriod(props.filing.periodStart, props.filing.periodEnd))
/** The documents the command files: both when both are checked, or the A60 alone after the VAT return. */
const toSubmit = computed(() => documents.value.filter((d) => d.state === 'READY' && (confirming.value !== 'a60' || d.document === 'A60')))
const notices = computed(() =>
  toSubmit.value.flatMap((d) => d.messages.filter((m) => m.level !== 'ERROR').map((m) => ({ ...m, document: d.document }))),
)

/** Filing cannot be undone, so the keyboard starts on the least destructive action (WAI-ARIA APG, alert dialog). */
async function startConfirm(which: 'all' | 'a60') {
  confirming.value = which
  await nextTick()
  cancelButton.value?.focus()
}

function cancelConfirm() {
  confirming.value = null
  submit.error.value = null
}

function written(next: NavSubmissionView, message: string) {
  view.data.value = next
  confirming.value = null
  toast(message)
  emit('changed')
}

const submit = useAction(async () => {
  const next = await unwrap(
    api.POST('/api/v1/filings/{id}/nav-submission/submit', {
      params: { path: { id: props.filing.id }, header: ifMatch(props.filing.rowVersion) },
      body: { confirm: 'SUBMIT' },
    }),
  )
  written(next, t('filings.nav.submitted'))
})

type Change = 'skip' | 'unskip' | 'recheck'
const CHANGE_PATHS = {
  skip: '/api/v1/filings/{id}/nav-submission/skip',
  unskip: '/api/v1/filings/{id}/nav-submission/unskip',
  recheck: '/api/v1/filings/{id}/nav-submission/recheck',
} as const
const change = useAction(async (which: Change) => {
  const next = await unwrap(api.POST(CHANGE_PATHS[which], { params: { path: { id: props.filing.id }, header: ifMatch(props.filing.rowVersion) } }))
  written(next, t(`filings.nav.done.${which}` as MessageKey))
})

const barCode = ref('')
const barCodeError = ref<string | null>(null)
const barCodeId = useId()
const barCodeHelp = useId()
const barCodeErrorId = useId()
const canCorrect = computed(() => props.filing.state === 'APPROVED' && !!props.filing.revisesFilingId && !!v.value?.enabled && !v.value?.notOffered)
const correction = useAction(async () => {
  const value = barCode.value.replace(/\s/g, '')
  barCodeError.value = BAR_CODE.test(value) ? null : t('filings.nav.correction.invalid')
  if (barCodeError.value) return
  const next = await unwrap(
    api.POST('/api/v1/filings/{id}/nav-submission/nav-correction', {
      params: { path: { id: props.filing.id }, header: ifMatch(props.filing.rowVersion) },
      body: { barCode: value },
    }),
  )
  barCode.value = ''
  written(next, t('filings.nav.done.correction'))
})

const anyError = computed(() => change.error.value ?? correction.error.value)
const stale = computed(() => submit.stale.value || change.stale.value || correction.stale.value)

/** NAV's return figures are whole thousand forints; shown in the app's money format, as on the rest of the page. */
function thousandsAsHuf(value: number | null | undefined): string {
  return formatHuf((value ?? 0) * 1000)
}

/** NAV's long-run check in plain words; a code NAV adds later shows as it is. */
function longRun(code: string): string {
  const key = `filings.nav.longRunState.${code}`
  return has(key) ? t(key) : code
}

function nextStep(d: NavSubmissionDocument): string {
  return t(`filings.nav.next.${d.state}` as MessageKey, { date: d.expiresAt ? formatDate(d.expiresAt) : '' })
}

function level(code: string): string {
  const key = `filings.nav.level.${code}`
  return has(key) ? t(key) : code
}

function commandText(d: NavSubmissionDocument): string {
  const when = d.commandedAt ? formatDateTime(d.commandedAt) : ''
  return d.commandChannel === 'TELEGRAM' ? t('filings.nav.timeline.commandTelegram', { when }) : t('filings.nav.timeline.commandWeb', { when })
}
</script>

<template>
  <section id="nav-submission" class="panel panel-pad stack" aria-labelledby="nav-title" data-nav-submission>
    <h2 id="nav-title">{{ t('filings.nav.title') }}</h2>

    <p v-if="view.error.value" class="notice notice-danger" role="alert">
      {{ view.error.value }}
      <button type="button" class="btn btn-sm" @click="view.reload()">{{ t('common.retry') }}</button>
    </p>
    <p v-else-if="!v" class="small secondary">{{ t('common.loading') }}</p>

    <template v-else>
      <p v-if="v.notOffered" class="notice notice-info" data-not-offered>{{ serverText(v.notOffered.message) }}</p>

      <ul v-if="documents.length" class="docs">
        <li v-for="d in documents" :key="d.document" class="doc stack-sm" :data-document="d.document">
          <div class="row doc-head">
            <h3>{{ navDocumentLabel[d.document] }}</h3>
            <StatusChip v-bind="navState[d.state]" />
          </div>
          <p class="small">
            {{ nextStep(d) }}
          </p>
          <IssueList v-if="d.issues.length" :issues="d.issues" />
          <ul v-if="d.messages.length" class="messages small" :aria-label="t('filings.nav.messagesLabel')">
            <li v-for="(m, i) in d.messages" :key="i" :class="`message-${m.level.toLowerCase()}`">
              <strong>{{ level(m.level) }}</strong>{{ ' ' }}<span v-if="m.code" class="mono">{{ m.code }}</span>: {{ serverText(m.text ?? '') }}
              <RouterLink v-if="m.invoiceId" :to="paths.invoice(m.invoiceId)">{{ t('common.invoiceRef', { number: m.invoiceNumber ?? '' }) }}</RouterLink>
            </li>
          </ul>
          <p v-if="d.lastError && !FILED.has(d.state)" class="small secondary">
            {{ t('filings.nav.lastError', { error: d.lastError }) }}
          </p>
          <dl class="kv small">
            <template v-if="d.processingId">
              <dt>{{ t('filings.nav.processingId') }}</dt>
              <dd class="token mono">{{ d.processingId }}</dd>
            </template>
            <template v-if="d.longRunWarning">
              <dt>{{ t('filings.nav.longRun') }}</dt>
              <dd>{{ longRun(d.longRunWarning) }}</dd>
            </template>
            <template v-if="d.xmlDocumentId">
              <dt>{{ t('filings.nav.xml') }}</dt>
              <dd class="links">
                <RouterLink :to="paths.document(d.xmlDocumentId)">{{ t('filings.nav.xmlPage') }}</RouterLink>
                <a :href="xmlUrl(d)" :download="xmlFileName(d)" @click.prevent="downloadXml.run(d)">{{ xmlLinkText(d) }}</a>
              </dd>
            </template>
            <template v-if="d.receiptDocumentId">
              <dt>{{ t('filings.nav.receipt') }}</dt>
              <dd>
                <RouterLink :to="paths.document(d.receiptDocumentId)">{{ t('filings.nav.receiptLink') }}</RouterLink>
              </dd>
            </template>
          </dl>
          <ol class="timeline small" :aria-label="t('filings.nav.timeline.label')">
            <li v-if="d.navVersion">{{ t('filings.nav.timeline.sent', { version: d.navVersion }) }}</li>
            <li v-if="d.readyAt">{{ t('filings.nav.timeline.checked', { when: formatDateTime(d.readyAt) }) }}</li>
            <li v-if="d.commandedAt">{{ commandText(d) }}</li>
            <li v-if="d.submittedAt">{{ t('filings.nav.timeline.filed', { when: formatDateTime(d.submittedAt) }) }}</li>
          </ol>
        </li>
      </ul>
      <p v-if="downloadXml.error.value" class="notice notice-danger" role="alert">{{ t('filings.nav.xmlFailed', { error: downloadXml.error.value }) }}</p>

      <div v-if="confirming" class="confirm stack-sm" role="group" :aria-labelledby="confirmTitle" data-nav-confirm @keydown.esc="!submit.pending.value && cancelConfirm()">
        <h3 :id="confirmTitle">
          {{ t('filings.nav.confirm.title', { kind: filingTitle(filing), period }) }}
        </h3>
        <dl class="kv small">
          <template v-for="d in toSubmit" :key="d.document">
            <dt>{{ navDocumentLabel[d.document] }}</dt>
            <dd>
              <template v-if="d.summary">
                {{ t('filings.nav.confirm.payable', { amount: thousandsAsHuf(d.summary.payableTax) }) }}<br />
                {{ t('filings.nav.confirm.carry', { amount: thousandsAsHuf(d.summary.transferableTax) }) }}<br />
                {{ t('filings.nav.confirm.accounted', { amount: thousandsAsHuf(d.summary.accountedTax) }) }}<br />
                {{ t('filings.nav.confirm.lines', { count: d.lineCount }) }}<br />
              </template>
              <template v-else>{{ t('filings.nav.confirm.a60Lines') }}<br /></template>
              <template v-if="d.xmlSha3"><span class="mono break" data-xml-hash>{{ t('filings.nav.confirm.hash', { hash: d.xmlSha3 }) }}</span><br /></template>
              <a v-if="d.xmlDocumentId" :href="xmlUrl(d)" :download="xmlFileName(d)" @click.prevent="downloadXml.run(d)">{{ xmlLinkText(d) }}</a>
              <template v-if="d.longRunWarning"><br />{{ t('filings.nav.longRun') }}: {{ longRun(d.longRunWarning) }}</template>
            </dd>
          </template>
        </dl>
        <ul v-if="notices.length" class="messages small">
          <li v-for="(m, i) in notices" :key="i">
            <strong>{{ level(m.level) }}</strong>: {{ serverText(m.text ?? '') }}
            <RouterLink v-if="m.invoiceId" :to="paths.invoice(m.invoiceId)">{{ t('common.invoiceRef', { number: m.invoiceNumber ?? '' }) }}</RouterLink>
          </li>
        </ul>
        <p class="notice notice-warning">{{ t('filings.nav.irreversible') }}</p>
        <p v-if="submit.error.value" class="notice notice-danger" role="alert">{{ submit.error.value }}</p>
        <div class="row actions">
          <button type="button" class="btn btn-primary" :disabled="submit.pending.value" data-nav-submit-confirm @click="submit.run()">
            <Send :size="18" aria-hidden="true" />
            {{ submit.pending.value ? t('filings.nav.submitting') : t('filings.nav.submit') }}
          </button>
          <button ref="cancelButton" type="button" class="btn" :disabled="submit.pending.value" @click="cancelConfirm">{{ t('common.cancel') }}</button>
        </div>
      </div>

      <div v-else class="row actions">
        <button v-if="v.canSubmit" type="button" class="btn btn-primary" data-nav-submit @click="startConfirm('all')">
          <Send :size="18" aria-hidden="true" />
          {{ t('filings.nav.submitStart') }}
        </button>
        <button v-if="v.canSubmitA60Only" type="button" class="btn btn-primary" data-nav-submit-a60 @click="startConfirm('a60')">
          <Send :size="18" aria-hidden="true" />
          {{ t('filings.nav.submitA60') }}
        </button>
        <button v-if="v.canRecheck" type="button" class="btn" :disabled="change.pending.value" data-nav-recheck @click="change.run('recheck')">
          <RefreshCw :size="18" aria-hidden="true" />
          {{ t('filings.nav.recheck') }}
        </button>
        <button v-if="v.canUndoSkip" type="button" class="btn" :disabled="change.pending.value" data-nav-unskip @click="change.run('unskip')">
          <Undo2 :size="18" aria-hidden="true" />
          {{ t('filings.nav.unskip') }}
        </button>
        <button v-if="v.canSkip" type="button" class="btn btn-ghost" :disabled="change.pending.value" data-nav-skip @click="change.run('skip')">
          <Ban :size="18" aria-hidden="true" />
          {{ t('filings.nav.skip') }}
        </button>
      </div>
      <p v-if="v.canRecheck && !confirming" class="hint">{{ t('filings.nav.recheckHint') }}</p>
      <p v-if="v.canSkip && !confirming" class="hint">{{ t('filings.nav.skipHint') }}</p>
      <p v-if="moving" class="hint" aria-live="polite">{{ t('filings.nav.autoRefresh') }}</p>

      <p v-if="anyError" class="notice notice-danger" role="alert">{{ anyError }}</p>
      <ReloadLatest v-if="stale" @reload="emit('reload')" />

      <details v-if="canCorrect && vat && !vatFiled" class="correction">
        <summary class="small">{{ t('filings.nav.correction.title') }}</summary>
        <form class="stack-sm" novalidate @submit.prevent="correction.run()">
          <div class="field">
            <label :for="barCodeId">{{ t('filings.nav.correction.barCode') }}</label>
            <input
              :id="barCodeId"
              v-model="barCode"
              class="input mono"
              inputmode="numeric"
              autocomplete="off"
              maxlength="12"
              :aria-invalid="!!barCodeError"
              :aria-describedby="barCodeError ? `${barCodeErrorId} ${barCodeHelp}` : barCodeHelp"
              @input="barCodeError = null"
            />
            <p v-if="barCodeError" :id="barCodeErrorId" class="field-error" role="alert">{{ barCodeError }}</p>
            <p :id="barCodeHelp" class="hint">{{ t('filings.nav.correction.hint') }}</p>
          </div>
          <div>
            <button type="submit" class="btn" :disabled="correction.pending.value">{{ t('filings.nav.correction.save') }}</button>
          </div>
        </form>
      </details>
    </template>
  </section>
</template>

<style scoped>
.docs {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: var(--s-4);
}

.doc + .doc {
  padding-top: var(--s-4);
  border-top: 1px solid var(--line);
}

.doc-head {
  justify-content: space-between;
  gap: var(--s-2);
}

.doc-head h3,
.confirm h3 {
  font-size: var(--t-sm);
}

.messages {
  margin: 0;
  padding-left: var(--s-4);
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
}

.message-error {
  color: var(--danger);
}

.timeline {
  margin: 0;
  padding-left: var(--s-4);
  color: var(--ink-2);
}

.confirm {
  padding: var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface-2);
}

.actions {
  flex-wrap: wrap;
  gap: var(--s-2);
}

.break {
  overflow-wrap: anywhere;
}

.links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--s-1) var(--s-4);
}

.correction summary {
  cursor: pointer;
  color: var(--ink-3);
  min-height: 2rem;
  display: flex;
  align-items: center;
}
</style>
