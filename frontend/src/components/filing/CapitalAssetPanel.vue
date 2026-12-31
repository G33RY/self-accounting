<script setup lang="ts">
import { computed } from 'vue'
import { api, unwrap } from '@/api/client'
import AsyncState from '@/components/AsyncState.vue'
import CapitalAssetQuestionCard from '@/components/filing/CapitalAssetQuestionCard.vue'
import { t } from '@/i18n'
import { useResource } from '@/lib/async'

/**
 * The capital asset questions a VAT return waits for (lines 35 and 75): shown only when the return asks one. An answer
 * recalculates the returns, so the page then shows the return's new version.
 */
const props = defineProps<{ filingId: string }>()
const emit = defineEmits<{ recalculated: [] }>()

const questions = useResource(() => unwrap(api.GET('/api/v1/filings/{id}/capital-asset-adjustments', { params: { path: { id: props.filingId } } })))
/** The return waits while a question has no answer, or changed since it was answered. */
const waiting = computed(() => (questions.data.value ?? []).some((q) => !q.answer || q.previousAnswer))
const intro = computed(() => (waiting.value ? `${t('assets.questions.waiting')} ${t('assets.questions.intro')}` : t('assets.questions.intro')))

function answered() {
  void questions.reload()
  emit('recalculated')
}
</script>

<template>
  <section v-if="questions.error.value || questions.data.value?.length" class="panel panel-pad stack" aria-labelledby="capital-asset-title" data-capital-assets>
    <h2 id="capital-asset-title">{{ t('assets.questions.title') }}</h2>
    <p class="small secondary">{{ intro }}</p>
    <AsyncState :loading="questions.loading.value" :error="questions.error.value" :has-data="!!questions.data.value" :skeleton-rows="2" @retry="questions.reload">
      <CapitalAssetQuestionCard
        v-for="q in questions.data.value ?? []"
        :key="`${q.kind}-${q.asset?.id ?? q.schemeExitDate}-${q.sale?.invoiceId ?? ''}-${q.version}`"
        :question="q"
        @answered="answered"
        @reload="questions.reload"
      />
    </AsyncState>
  </section>
</template>
