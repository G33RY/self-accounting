<script setup lang="ts">
import { ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import { locale, t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { amountInput, formatHuf, hufMoney, parseAmount } from '@/lib/format'
import { startJob } from '@/lib/jobs'
import { toast } from '@/lib/toast'

/**
 * The HIPA advance the owner paid for the return's year: the yearly HIPA return subtracts it from the
 * year's tax and waits for it (HIPA_ADVANCE_PAID_UNKNOWN). Saving it recalculates the returns.
 */
const props = defineProps<{ year: number }>()
const emit = defineEmits<{ recalculated: [] }>()

const advance = useResource(() => unwrap(api.GET('/api/v1/filings/hipa-advance/{year}', { params: { path: { year: props.year } } })))
const amount = ref('')
const error = ref<string | null>(null)

watch(
  () => advance.data.value,
  (a) => {
    if (a) amount.value = a.amountHuf ? amountInput(a.amountHuf) : ''
  },
  { immediate: true },
)

const save = useAction(async () => {
  const current = advance.data.value
  if (!current) return
  const value = parseAmount(amount.value, locale.value)
  error.value = value === null || !Number.isInteger(value) || value < 0 ? t('filings.hipaAdvance.invalid') : null
  if (error.value || value === null) {
    document.getElementById('hipa-advance-amount')?.focus()
    return
  }
  advance.data.value = await unwrap(
    api.PUT('/api/v1/filings/hipa-advance/{year}', {
      params: { path: { year: props.year }, header: ifMatch(current.version) },
      body: { amountHuf: hufMoney(value) },
    }),
  )
  await startJob(api.POST('/api/v1/filings/refresh'))
  toast(t('filings.hipaAdvance.saved'))
  emit('recalculated')
})
</script>

<template>
  <section class="panel panel-pad stack" aria-labelledby="hipa-advance-title" data-hipa-advance>
    <h2 id="hipa-advance-title" class="with-tip">
      {{ t('filings.hipaAdvance.title', { year }) }}
      <InfoTip :text="t('filings.hipaAdvance.help', { year })" :label="t('common.moreInfo', { label: t('filings.hipaAdvance.title', { year }) })" />
    </h2>
    <AsyncState :loading="advance.loading.value" :error="advance.error.value" :has-data="!!advance.data.value" :skeleton-rows="1" @retry="advance.reload">
      <form v-if="advance.data.value" class="stack" novalidate @submit.prevent="save.run()">
        <p v-if="!advance.data.value.amountHuf" class="small secondary">{{ t('filings.hipaAdvance.none') }}</p>
        <p v-else class="small" data-hipa-recorded>{{ t('filings.hipaAdvance.recorded', { amount: formatHuf(advance.data.value.amountHuf) }) }}</p>
        <div class="form-grid">
          <FormField id="hipa-advance-amount" :label="t('filings.hipaAdvance.amount')" :error="error ?? undefined">
            <template #default="f">
              <AmountInput :id="f.id" v-model="amount" :suffix="t('filings.hipaAdvance.unit')" :describedby="f.describedby" :invalid="f.invalid" />
            </template>
          </FormField>
        </div>
        <p v-if="save.error.value" class="field-error" role="alert">{{ save.error.value }}</p>
        <ReloadLatest v-if="save.stale.value" @reload="advance.reload" />
        <div>
          <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">
            {{ save.pending.value ? t('filings.hipaAdvance.saving') : t('common.save') }}
          </button>
        </div>
      </form>
    </AsyncState>
  </section>
</template>
