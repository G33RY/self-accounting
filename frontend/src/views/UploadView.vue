<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { CircleAlert, CircleCheck, Copy, LoaderCircle, Mail } from '@lucide/vue'
import { errorMessage } from '@/api/client'
import FileDrop from '@/components/FileDrop.vue'
import PageHeader from '@/components/PageHeader.vue'
import { t, tn, type MessageKey } from '@/i18n'
import { formatBytes } from '@/lib/format'
import { paths } from '@/lib/paths'
import { deleteShare, loadShare } from '@/lib/share-store'
import { ACCEPTED_TYPES, uploadDocuments, type FileOutcome } from '@/lib/upload'

const route = useRoute()
const isShare = computed(() => route.name === 'share')

interface Item {
  key: string
  file: File
  state: 'waiting' | 'uploading' | 'stored' | 'duplicate' | 'rejected'
  documentId?: string
  reason?: string
}

const items = ref<Item[]>([])
const busy = ref(false)
const batchError = ref<string | null>(null)
/** Kept as a message key so the notice follows a language switch. */
const shareProblem = ref<{ key: MessageKey; params?: Record<string, unknown> } | null>(null)
let seq = 0

async function upload(files: File[], intent?: string) {
  batchError.value = null
  const fresh: Item[] = files.map((file) => ({ key: `${seq++}`, file, state: 'uploading' }))
  items.value = [...fresh, ...items.value]
  busy.value = true
  try {
    const outcomes = await uploadDocuments(files, intent)
    apply(fresh, outcomes)
  } catch (e) {
    batchError.value = errorMessage(e)
    for (const item of fresh) if (item.state === 'uploading') item.state = 'waiting'
  } finally {
    busy.value = false
    items.value = [...items.value]
  }
}

function apply(fresh: Item[], outcomes: FileOutcome[]) {
  for (const item of fresh) {
    const o = outcomes.find((x) => x.file === item.file)
    if (!o) continue
    item.state = o.state
    if (o.state === 'rejected') item.reason = o.reason
    else item.documentId = o.documentId
  }
}

function retry() {
  const waiting = items.value.filter((i) => i.state === 'waiting')
  items.value = items.value.filter((i) => i.state !== 'waiting')
  if (waiting.length) void upload(waiting.map((i) => i.file))
}

const summary = computed(() => {
  const done = items.value.filter((i) => i.state === 'stored').length
  const dup = items.value.filter((i) => i.state === 'duplicate').length
  const bad = items.value.filter((i) => i.state === 'rejected').length
  const parts = []
  if (done) parts.push(tn('upload.summary.stored', done))
  if (dup) parts.push(tn('upload.summary.duplicate', dup))
  if (bad) parts.push(tn('upload.summary.rejected', bad))
  return parts.join(', ')
})

onMounted(async () => {
  if (!isShare.value) return
  // The service worker reports a failed share with ?error=1; older workers used ?hiba=1.
  if (route.query.error || route.query.hiba) {
    shareProblem.value = { key: 'upload.share.failed' }
    return
  }
  const id = typeof route.query.id === 'string' ? route.query.id : null
  if (!id) return
  try {
    const batch = await loadShare(id)
    if (!batch || batch.files.length === 0) {
      shareProblem.value = { key: 'upload.share.nothing' }
      return
    }
    // The share's id names the intent: opening the same share again uploads it once.
    await upload(batch.files, `share-${id}`)
    // Keep the batch when the upload failed as a whole, so "Try again" still has the files.
    if (!batchError.value) await deleteShare(id)
  } catch (e) {
    shareProblem.value = { key: 'upload.share.unreadable', params: { error: errorMessage(e) } }
  }
})

function stateLabel(state: Item['state']): string {
  return t(`upload.state.${state}`)
}
</script>

<template>
  <div>
    <PageHeader :title="isShare ? t('common.routes.share') : t('upload.title')" :back="paths.documents" :back-label="t('common.nav.documents')" />

    <div class="stack-lg">
      <p v-if="shareProblem" class="notice notice-warning" role="alert">
        <CircleAlert :size="18" aria-hidden="true" />
        <span>{{ t(shareProblem.key, shareProblem.params) }}</span>
      </p>

      <FileDrop
        :accept="ACCEPTED_TYPES"
        :disabled="busy"
        :title="t('upload.dropTitle')"
        :hint="t('upload.dropHint')"
        @files="upload"
      />

      <section v-if="items.length" aria-labelledby="results-title" class="stack-sm">
        <div class="row-between">
          <h2 id="results-title">{{ t('upload.results') }}</h2>
          <RouterLink :to="paths.incomingFiles" class="small">{{ t('upload.allFiles') }}</RouterLink>
        </div>
        <p class="sr-only" role="status" aria-live="polite">{{ busy ? t('upload.inProgress') : summary }}</p>
        <div v-if="batchError" class="notice notice-danger" role="alert">
          <CircleAlert :size="18" aria-hidden="true" />
          <div class="stack-sm">
            <p><strong>{{ t('upload.failed') }}</strong> {{ batchError }}</p>
            <div><button type="button" class="btn btn-sm" :disabled="busy" @click="retry">{{ t('common.retry') }}</button></div>
          </div>
        </div>
        <ul class="panel rows">
          <li v-for="item in items" :key="item.key" class="item">
            <span class="state-icon" :class="`st-${item.state}`" aria-hidden="true">
              <LoaderCircle v-if="item.state === 'uploading'" :size="20" class="spin" />
              <CircleCheck v-else-if="item.state === 'stored'" :size="20" />
              <Copy v-else-if="item.state === 'duplicate'" :size="20" />
              <CircleAlert v-else :size="20" />
            </span>
            <div class="row-main">
              <div class="row-title break">{{ item.file.name || t('upload.unnamed') }}</div>
              <div class="row-meta">
                {{ formatBytes(item.file.size) }} · {{ stateLabel(item.state) }}<template v-if="item.reason">: {{ item.reason }}</template>
              </div>
            </div>
            <RouterLink v-if="item.documentId" :to="paths.document(item.documentId)" class="btn btn-sm btn-ghost">{{ t('common.open') }}</RouterLink>
          </li>
        </ul>
      </section>

      <aside class="notice notice-info">
        <Mail :size="18" aria-hidden="true" />
        <p>{{ t('upload.tip', { app: t('common.appName') }) }}</p>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.item {
  display: flex;
  align-items: center;
  gap: var(--s-3);
  padding: var(--s-3) var(--s-4);
}

.state-icon {
  flex-shrink: 0;
  color: var(--ink-3);
}

.st-stored {
  color: var(--success);
}

.st-rejected,
.st-waiting {
  color: var(--danger);
}
</style>
