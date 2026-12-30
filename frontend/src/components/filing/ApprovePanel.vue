<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { ifMatch } from '@/api/etag'
import { toNumber } from '@/lib/format'
import { computed, ref, useId } from 'vue'
import { CircleCheck } from '@lucide/vue'
import { api, unwrap } from '@/api/client'
import type { Filing } from '@/api/types'
import Money from '@/components/Money.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { explainProvisional, PROVISIONAL_CONFIRMATION } from '@/lib/labels'

const props = defineProps<{ filing: Filing }>()
const emit = defineEmits<{ approved: [filing: Filing]; /** The filing changed since the page read it. */ reload: [] }>()

const typed = ref('')
const inputId = useId()
const helpId = useId()
const reasonId = useId()

const provisional = computed(() => props.filing.provisionalInputs.length > 0)
const confirmed = computed(() => !provisional.value || typed.value.trim().toLocaleUpperCase('hu-HU') === PROVISIONAL_CONFIRMATION)

const approve = useAction(async () => {
  const filing = await unwrap(
    api.POST('/api/v1/filings/{id}/approve', {
      params: { path: { id: props.filing.id }, header: ifMatch(props.filing.rowVersion) },
      body: { confirmation: provisional.value ? typed.value.trim() : null },
    }),
  )
  emit('approved', filing)
})
</script>

<template>
  <section class="panel panel-pad approve stack" aria-labelledby="approve-title">
    <div class="stack-sm">
      <h2 id="approve-title">{{ t('filings.approve.title') }}</h2>
      <p v-if="toNumber(filing.payableHuf)" class="secondary small">{{ t('filings.approve.payable') }} <Money :value="filing.payableHuf" class="strong" /></p>
    </div>

    <div v-if="provisional" class="stack-sm">
      <div :id="reasonId" class="notice notice-warning">
        <p>
          <strong>{{ t('filings.provisionalLabel') }}</strong> {{ filing.provisionalInputs.map(explainProvisional).join('; ') }}.
          {{ t('filings.approve.mayChange') }}
        </p>
      </div>
      <div class="field">
        <!-- The phrase stays Hungarian in every language: the backend checks it word for word. -->
        <label :for="inputId">{{ t('filings.approve.typePhrase') }} <span class="phrase" lang="hu">{{ PROVISIONAL_CONFIRMATION }}</span></label>
        <input
          :id="inputId"
          v-model="typed"
          class="input"
          autocomplete="off"
          autocapitalize="characters"
          spellcheck="false"
          :aria-describedby="`${helpId} ${reasonId}`"
          :aria-invalid="typed.length > 0 && !confirmed"
          @keydown.enter.prevent="confirmed && approve.run()"
        />
        <p :id="helpId" class="hint">{{ t('filings.approve.typeHint') }}</p>
      </div>
    </div>

    <p v-if="approve.error.value" class="notice notice-danger" role="alert">{{ approve.error.value }}</p>
    <ReloadLatest v-if="approve.stale.value" @reload="emit('reload')" />

    <div>
      <button
        type="button"
        class="btn btn-primary approve-btn"
        :aria-disabled="!confirmed || approve.pending.value"
        :aria-describedby="!confirmed ? helpId : undefined"
        @click="confirmed && approve.run()"
      >
        <CircleCheck :size="18" aria-hidden="true" />
        {{ approve.pending.value ? t('filings.approve.approving') : t('filings.approve.approve') }}
      </button>
    </div>
  </section>
</template>

<style scoped>
.approve {
  border-color: color-mix(in srgb, var(--accent) 40%, var(--line));
}

.phrase {
  font-weight: 700;
  color: var(--ink);
  letter-spacing: 0.01em;
}

.approve-btn {
  min-width: 14rem;
}
</style>
