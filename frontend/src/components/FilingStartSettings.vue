<script setup lang="ts">
import ReloadLatest from '@/components/ReloadLatest.vue'
import { ifMatch } from '@/api/etag'
import { computed, ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import AmountInput from '@/components/form/AmountInput.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect, { type SelectOption } from '@/components/form/FormSelect.vue'
import { locale, t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { parseAmount } from '@/lib/format'
import { toast } from '@/lib/toast'

/**
 * From which month the app files the returns. Earlier periods were the accountant's: never a task,
 * never overdue. The accountant's last VAT return's row 86 is the first managed VAT period's row 82.
 * When the server sets the month (MANAGED_FROM), it is shown here but not changed.
 */
const settings = useResource(() => unwrap(api.GET('/api/v1/settings')))
const fromEnv = computed(() => settings.data.value?.managedFromSource === 'ENV')
const month = ref('')
const carry = ref('')

watch(
  () => settings.data.value,
  (s) => {
    if (!s) return
    month.value = s.managedFrom?.slice(0, 7) ?? ''
    carry.value = s.openingVatCarryForward == null ? '' : String(s.openingVatCarryForward)
  },
  { immediate: true },
)

/** The months from three years back to the end of next year, newest first, plus the saved one if older. */
const months = computed<SelectOption[]>(() => {
  const year = new Date().getFullYear()
  const values: string[] = []
  for (let y = year + 1; y >= year - 3; y--) for (let m = 12; m >= 1; m--) values.push(`${y}-${String(m).padStart(2, '0')}`)
  if (month.value && !values.includes(month.value)) values.push(month.value)
  const format = new Intl.DateTimeFormat(locale.value === 'hu' ? 'hu-HU' : 'en-GB', { year: 'numeric', month: 'long', timeZone: 'UTC' })
  return values.map((v) => ({ value: v, label: format.format(new Date(`${v}-01T00:00:00Z`)) }))
})

const monthLabel = computed(() => months.value.find((o) => o.value === month.value)?.label ?? t('settings.filingStart.notSet'))

const save = useAction(async () => {
  const current = settings.data.value
  if (!current) return
  if (!fromEnv.value && !/^\d{4}-\d{2}$/.test(month.value)) throw new Error(t('settings.filingStart.monthRequired'))
  const carryValue = parseAmount(carry.value, locale.value)
  if (carryValue !== null && (!Number.isInteger(carryValue) || carryValue < 0)) throw new Error(t('settings.filingStart.carryInvalid'))
  // The server's own month is left as it is: null leaves managedFrom unchanged.
  const managedFrom = fromEnv.value ? null : `${month.value}-01`
  await unwrap(
    api.PUT('/api/v1/settings', {
      params: { header: ifMatch(current.version) },
      body: { language: current.language, managedFrom, openingVatCarryForward: carryValue },
    }),
  )
  await settings.reload()
  toast(t('settings.filingStart.saved'))
})
</script>

<template>
  <AsyncState :loading="settings.loading.value" :error="settings.error.value" :has-data="!!settings.data.value" @retry="settings.reload">
    <form v-if="settings.data.value" class="panel panel-pad stack" @submit.prevent="save.run()">
      <p v-if="settings.data.value.managedFromSource === 'NONE'" class="notice notice-danger">{{ t('settings.filingStart.missing') }}</p>
      <div class="form-grid">
        <FormField v-if="fromEnv" id="filing-start-month" :label="t('settings.filingStart.month')" :hint="t('settings.filingStart.fromEnv')" group>
          <template #default="f">
            <output class="readonly-value" :aria-labelledby="f.labelledby" :aria-describedby="f.describedby" data-managed-from-env>{{ monthLabel }}</output>
          </template>
        </FormField>
        <FormField v-else id="filing-start-month" :label="t('settings.filingStart.month')" :describedby="save.error.value ? 'filing-start-err' : undefined">
          <template #badge>
            <InfoTip :text="t('settings.filingStart.monthHint')" :label="t('common.moreInfo', { label: t('settings.filingStart.month') })" />
          </template>
          <template #default="f">
            <FormSelect :id="f.id" v-model="month" :options="months" :placeholder="t('settings.filingStart.choose')" :describedby="f.describedby" />
          </template>
        </FormField>
        <FormField id="filing-start-carry" :label="t('settings.filingStart.carry')" :describedby="save.error.value ? 'filing-start-err' : undefined">
          <template #badge>
            <InfoTip :text="t('settings.filingStart.carryHint')" :label="t('common.moreInfo', { label: t('settings.filingStart.carry') })" />
          </template>
          <template #default="f">
            <AmountInput :id="f.id" v-model="carry" :suffix="t('settings.filingStart.carryUnit')" :describedby="f.describedby" />
          </template>
        </FormField>
      </div>
      <p v-if="save.error.value" id="filing-start-err" class="field-error" role="alert">{{ save.error.value }}</p>
      <ReloadLatest v-if="save.stale.value" @reload="settings.reload" />
      <div>
        <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ t('common.save') }}</button>
      </div>
    </form>
  </AsyncState>
</template>
