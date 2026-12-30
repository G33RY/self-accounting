<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ExternalLink, FileText, ReceiptText } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import AsyncState from '@/components/AsyncState.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusChip from '@/components/StatusChip.vue'
import { t } from '@/i18n'
import { useResource } from '@/lib/async'
import { formatBytes, formatDateTime, formatPeriod } from '@/lib/format'
import { documentSource, documentStatus, filingDocumentRole, filingKindLabel } from '@/lib/labels'
import { paths } from '@/lib/paths'

const props = defineProps<{ id: string }>()

const doc = useResource(() => unwrap(api.GET('/api/v1/documents/{id}', { params: { path: { id: props.id } } })))
watch(
  () => props.id,
  () => void doc.reload(),
)

/** A tax return's document (a receipt, the accountant's return) is labelled with its return and leads back to it. */
const filingId = computed(() => doc.data.value?.filingId ?? null)
const filing = useResource(
  async () => (filingId.value ? unwrap(api.GET('/api/v1/filings/{id}', { params: { path: { id: filingId.value } } })) : null),
  { immediate: false },
)
watch(filingId, () => void filing.reload())
const filingTitle = computed(() => {
  const f = filing.data.value
  return f ? t('documents.file.ofReturn', { kind: filingKindLabel[f.kind], period: formatPeriod(f.periodStart, f.periodEnd) }) : null
})
const isFilingDocument = computed(() => doc.data.value?.status === 'FILING')
const statusChip = computed(() => {
  const status = doc.data.value?.status
  if (!status) return null
  const chip = documentStatus[status]
  return status === 'FILING' && filingTitle.value ? { ...chip, label: filingTitle.value } : chip
})
const back = computed(() => {
  if (filingId.value) return { to: paths.filing(filingId.value), label: filingTitle.value ?? t('common.nav.filings') }
  if (isFilingDocument.value) return { to: paths.filings, label: t('common.nav.filings') }
  return { to: paths.incomingFiles, label: t('documents.views.files') }
})

/** The XML sent to NAV is stored under NAV's source, but the app made it. */
const source = computed(() => {
  const d = doc.data.value
  if (!d) return ''
  return d.filingRole === 'SENT_TO_NAV' ? t('documents.file.madeByApp') : (documentSource[d.source] ?? d.source)
})

const fileUrl = computed(() => `/api/v1/documents/${props.id}/file`)
const isImage = computed(() => doc.data.value?.mimeType.startsWith('image/') && doc.data.value.mimeType !== 'image/heic')
const isPdf = computed(() => doc.data.value?.mimeType === 'application/pdf')

/**
 * The API answers with X-Frame-Options: DENY, which also stops an <object> embed of the PDF. A
 * blob: URL of the same bytes carries no such header, so the preview is built from one.
 */
const pdfUrl = ref<string | null>(null)
const pdfError = ref(false)
watch(
  [isPdf, fileUrl],
  async ([pdf, url]) => {
    if (pdfUrl.value) URL.revokeObjectURL(pdfUrl.value)
    pdfUrl.value = null
    pdfError.value = false
    if (!pdf) return
    try {
      const response = await fetch(url, { redirect: 'manual' })
      if (!response.ok) throw new Error(String(response.status))
      pdfUrl.value = URL.createObjectURL(await response.blob())
    } catch {
      // The "Open file" link still works; the preview just says it is unavailable.
      pdfError.value = true
    }
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  if (pdfUrl.value) URL.revokeObjectURL(pdfUrl.value)
})
</script>

<template>
  <div>
    <PageHeader
      :title="doc.data.value?.fileName ?? t('documents.fileNumber')"
      :back="back.to"
      :back-label="back.label"
    />

    <AsyncState :loading="doc.loading.value" :error="doc.error.value" :has-data="!!doc.data.value" @retry="doc.reload">
      <div v-if="doc.data.value" class="layout">
        <section class="panel panel-pad stack" aria-labelledby="doc-info">
          <h2 id="doc-info" class="sr-only">{{ t('documents.file.details') }}</h2>
          <div class="row">
            <StatusChip v-if="statusChip" v-bind="statusChip" />
            <strong v-if="doc.data.value.filingRole" data-filing-role>{{ filingDocumentRole[doc.data.value.filingRole] }}</strong>
          </div>
          <p v-if="doc.data.value.status === 'RECEIVED'" class="small secondary">
            {{ t('documents.file.waiting') }}
          </p>
          <p v-if="doc.data.value.lastError" class="notice notice-danger">
            <span><strong>{{ t('documents.file.readError') }}</strong><template v-if="doc.data.value.extractionAttempts > 0"> {{ t('documents.file.attempt', { count: doc.data.value.extractionAttempts }) }}</template>: {{ doc.data.value.lastError }}</span>
          </p>
          <dl class="kv">
            <dt>{{ t('documents.file.source') }}</dt>
            <dd>{{ source }}</dd>
            <dt>{{ doc.data.value.filingRole === 'SENT_TO_NAV' ? t('documents.file.sent') : t('documents.file.received') }}</dt>
            <dd>{{ formatDateTime(doc.data.value.receivedAt) }}</dd>
            <dt>{{ t('documents.file.typeSize') }}</dt>
            <dd>{{ doc.data.value.mimeType }}, {{ formatBytes(doc.data.value.sizeBytes) }}</dd>
            <template v-if="doc.data.value.emailFrom">
              <dt>{{ t('documents.file.from') }}</dt>
              <dd>{{ doc.data.value.emailFrom }}</dd>
            </template>
            <template v-if="doc.data.value.emailSubject">
              <dt>{{ t('documents.file.subject') }}</dt>
              <dd>{{ doc.data.value.emailSubject }}</dd>
            </template>
            <dt>SHA-256</dt>
            <dd class="token mono xs">{{ doc.data.value.sha256 }}</dd>
          </dl>
          <div class="row">
            <a :href="fileUrl" target="_blank" rel="noopener" class="btn">
              <ExternalLink :size="16" aria-hidden="true" />
              {{ t('documents.file.openFile') }}
              <span class="sr-only">{{ t('documents.file.newTab') }}</span>
            </a>
            <RouterLink v-if="filingId" :to="paths.filing(filingId)" class="btn btn-primary">
              <FileText :size="16" aria-hidden="true" />
              {{ t('documents.file.openReturn') }}
            </RouterLink>
            <RouterLink v-if="doc.data.value.invoiceId" :to="paths.invoice(doc.data.value.invoiceId)" class="btn btn-primary">
              <ReceiptText :size="16" aria-hidden="true" />
              {{ t('documents.file.readInvoice') }}
            </RouterLink>
          </div>
        </section>

        <section class="panel preview" :aria-label="t('documents.file.preview')">
          <img v-if="isImage" :src="fileUrl" :alt="t('documents.file.previewOf', { name: doc.data.value.fileName ?? t('documents.file.unnamed') })" />
          <template v-else-if="isPdf">
            <object v-if="pdfUrl" :data="pdfUrl" type="application/pdf" :aria-label="t('documents.file.previewOf', { name: doc.data.value.fileName ?? 'PDF' })">
              <p class="panel-pad small secondary">
                {{ t('documents.file.noEmbed') }} <a :href="fileUrl" target="_blank" rel="noopener">{{ t('documents.file.openInNewTab') }}</a>
              </p>
            </object>
            <p v-else-if="pdfError" class="panel-pad small secondary">
              {{ t('documents.file.previewFailed') }} <a :href="fileUrl" target="_blank" rel="noopener">{{ t('documents.file.openInNewTab') }}</a>
            </p>
            <div v-else class="panel-pad" role="status"><span class="skeleton" style="height: 12rem"></span><span class="sr-only">{{ t('documents.file.previewLoading') }}</span></div>
          </template>
          <p v-else class="panel-pad small secondary">{{ t('documents.file.noPreview') }}</p>
        </section>
      </div>
    </AsyncState>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  gap: var(--s-5);
}

@media (min-width: 72rem) {
  .layout {
    grid-template-columns: minmax(18rem, 1fr) minmax(0, 1.4fr);
    align-items: start;
  }
}

.preview {
  overflow: hidden;
}

.preview img {
  width: 100%;
  height: auto;
}

.preview object {
  display: block;
  width: 100%;
  height: min(80vh, 60rem);
  border: 0;
}
</style>
