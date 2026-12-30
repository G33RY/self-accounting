<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import type { JobRun } from '@/api/types'
import { locale, t, type MessageKey } from '@/i18n'
import { useAction } from '@/lib/async'
import { formatDateTime, serverText } from '@/lib/format'
import { followRun } from '@/lib/jobs'

/**
 * "Test the eÁFA connection": runs the server's read-only eÁFA query (one list of returns, nothing
 * sent or changed) and shows NAV's answer in words. [lastRun] is this test's latest run from the job
 * list; undefined while that list is still loading in the current language.
 */
const props = defineProps<{ lastRun: JobRun | null | undefined }>()
const emit = defineEmits<{ tested: [] }>()

const JOB = 'eafa-connection-test'
const CONNECTED = 'job.result.eafaConnection.connected'
const NOT_SET_UP = 'job.result.eafaConnection.notSetUp'
const UNREACHABLE = 'job.result.eafaConnection.unreachable'

/** The run this page started, read in the language it was started in; the list's run after a language switch. */
const fresh = ref<JobRun | null>(null)
watch(locale, () => (fresh.value = null))
const shown = computed(() => fresh.value ?? props.lastRun)

const test = useAction(async () => {
  const { runId } = await unwrap(api.POST('/api/v1/jobs/{name}/run', { params: { path: { name: JOB } } }))
  // followRun throws once the run has failed; the run read next says how, and when it tries again.
  await followRun(runId).catch(() => undefined)
  fresh.value = await unwrap(api.GET('/api/v1/job-runs/{id}', { params: { path: { id: runId } } }))
  emit('tested')
})

type Result = { tone: 'success' | 'warning' | 'danger' | 'info'; title: MessageKey; text: string; retryAt: string | null }

const result = computed<Result | null>(() => {
  const run = shown.value
  if (!run) return null
  const key = run.summary?.key
  const text = run.summary ? serverText(run.summary.message) : ''
  if (run.outcome === 'RUNNING') return { tone: 'info', title: 'settings.eafa.running', text: '', retryAt: null }
  if (run.outcome === 'SUCCEEDED' && key === CONNECTED) return { tone: 'success', title: 'settings.eafa.connected', text, retryAt: null }
  if (key === NOT_SET_UP) return { tone: 'warning', title: 'settings.eafa.notSetUp', text, retryAt: null }
  // Any other end is a failed test: refused (final), or NAV did not answer and the app tries again until its retries run out.
  return {
    tone: run.nextAttemptAt ? 'warning' : 'danger',
    title: key === UNREACHABLE ? 'settings.eafa.unreachable' : 'settings.eafa.failed',
    text: text || t('settings.eafa.stopped'),
    retryAt: run.nextAttemptAt ?? null,
  }
})
</script>

<template>
  <div class="panel panel-pad stack-sm">
    <p class="small secondary">{{ t('settings.eafa.intro') }}</p>
    <div
      v-if="result && !test.pending.value"
      data-eafa-result
      class="notice"
      :class="`notice-${result.tone}`"
      role="status"
    >
      <div class="stack-xs">
        <p><strong>{{ t(result.title) }}</strong></p>
        <p v-if="result.text" class="break">{{ result.text }}</p>
        <p v-if="result.retryAt">{{ t('settings.eafa.retrying', { at: formatDateTime(result.retryAt) }) }}</p>
        <p v-if="shown?.finishedAt" class="small muted">{{ t('settings.eafa.tested', { date: formatDateTime(shown.finishedAt) }) }}</p>
      </div>
    </div>
    <p v-else-if="shown === null && !test.pending.value" class="small muted">{{ t('settings.eafa.never') }}</p>
    <p v-if="test.pending.value" class="small muted" role="status">{{ t('settings.eafa.waiting') }}</p>
    <p v-if="test.error.value" class="notice notice-danger" role="alert">{{ test.error.value }}</p>
    <div>
      <button type="button" class="btn" :disabled="test.pending.value" @click="test.run()">
        {{ test.pending.value ? t('settings.eafa.testing') : t('settings.eafa.test') }}
      </button>
    </div>
  </div>
</template>
