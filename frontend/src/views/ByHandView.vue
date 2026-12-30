<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { CircleAlert, Info } from '@lucide/vue'
import { errorMessage, postForm } from '@/api/client'
import type { ByHandDraft } from '@/api/types'
import FileDrop from '@/components/FileDrop.vue'
import PageHeader from '@/components/PageHeader.vue'
import { t } from '@/i18n'
import { paths } from '@/lib/paths'
import { ACCEPTED_TYPES, MAX_FILE_BYTES } from '@/lib/upload'

/**
 * Starts an invoice by hand from its file: the server stores the file without reading it and makes an
 * empty draft of it, which opens to be filled in. The same file again opens the draft already made.
 */
const router = useRouter()
const busy = ref(false)
const error = ref<string | null>(null)

async function start(files: File[]) {
  const file = files[0]
  if (!file || busy.value) return
  error.value = null
  if (file.size > MAX_FILE_BYTES) {
    error.value = t('common.errors.tooLarge')
    return
  }
  busy.value = true
  try {
    const form = new FormData()
    form.append('file', file, file.name)
    const draft = await postForm<ByHandDraft>('/api/v1/invoices/by-hand', form)
    await router.push(paths.invoice(draft.invoiceId))
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div>
    <PageHeader :title="t('documents.byHand.title')" :back="paths.documents" :back-label="t('common.nav.documents')" />

    <div class="stack-lg">
      <p class="notice notice-info">
        <Info :size="18" aria-hidden="true" />
        <span>{{ t('documents.byHand.intro') }}</span>
      </p>

      <FileDrop :accept="ACCEPTED_TYPES" :multiple="false" :disabled="busy" :title="t('documents.byHand.dropTitle')" :hint="t('documents.byHand.dropHint')" @files="start" />

      <p v-if="busy" class="small secondary" role="status">{{ t('documents.byHand.starting') }}</p>
      <p v-if="error" class="notice notice-danger" role="alert">
        <CircleAlert :size="18" aria-hidden="true" />
        <span>{{ error }}</span>
      </p>
    </div>
  </div>
</template>
