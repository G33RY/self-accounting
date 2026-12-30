<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import AsyncState from '@/components/AsyncState.vue'
import InfoTip from '@/components/InfoTip.vue'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import { t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { toast } from '@/lib/toast'

/**
 * The owner's own adószám: it tells their invoices from others' and heads the returns. A number set on
 * the server (NAV_TAX_NUMBER) wins and is shown read-only; otherwise it is entered here, and the server
 * checks it (a whole adószám with a correct check digit).
 */
const settings = useResource(() => unwrap(api.GET('/api/v1/settings')))
const fromEnv = computed(() => settings.data.value?.ownTaxNumberSource === 'ENV')
const taxNumber = ref('')

watch(
  () => settings.data.value,
  (s) => {
    if (s) taxNumber.value = s.ownTaxNumber ?? ''
  },
  { immediate: true },
)

const save = useAction(async () => {
  const current = settings.data.value
  if (!current) return
  const value = taxNumber.value.trim()
  if (!value) {
    document.getElementById('own-tax-number')?.focus()
    throw new Error(t('settings.ownTaxNumber.required'))
  }
  settings.data.value = await unwrap(
    api.PUT('/api/v1/settings', {
      params: { header: ifMatch(current.version) },
      body: { language: current.language, ownTaxNumber: value },
    }),
  )
  toast(t('settings.ownTaxNumber.saved'))
})
</script>

<template>
  <AsyncState :loading="settings.loading.value" :error="settings.error.value" :has-data="!!settings.data.value" @retry="settings.reload">
    <form v-if="settings.data.value" class="panel panel-pad stack" novalidate @submit.prevent="save.run()">
      <p v-if="settings.data.value.ownTaxNumberSource === 'NONE'" class="notice notice-danger">{{ t('settings.ownTaxNumber.missing') }}</p>
      <div class="form-grid">
        <FormField v-if="fromEnv" id="own-tax-number" :label="t('settings.ownTaxNumber.label')" :hint="t('settings.filingStart.fromEnv')" group>
          <template #default="f">
            <output class="readonly-value mono" :aria-labelledby="f.labelledby" :aria-describedby="f.describedby" data-own-tax-number-env>{{ settings.data.value.ownTaxNumber }}</output>
          </template>
        </FormField>
        <FormField v-else id="own-tax-number" :label="t('settings.ownTaxNumber.label')" :describedby="save.error.value ? 'own-tax-number-err' : undefined">
          <template #badge>
            <InfoTip :text="t('settings.ownTaxNumber.hint')" :label="t('common.moreInfo', { label: t('settings.ownTaxNumber.label') })" />
          </template>
          <template #default="f">
            <input
              :id="f.id"
              v-model="taxNumber"
              class="input mono"
              inputmode="numeric"
              autocomplete="off"
              spellcheck="false"
              placeholder="12345678-1-42"
              :aria-describedby="f.describedby"
              :aria-invalid="!!save.error.value"
            />
          </template>
        </FormField>
      </div>
      <template v-if="!fromEnv">
        <p v-if="save.error.value" id="own-tax-number-err" class="field-error" role="alert">{{ save.error.value }}</p>
        <ReloadLatest v-if="save.stale.value" @reload="settings.reload" />
        <div>
          <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ save.pending.value ? t('common.saving') : t('common.save') }}</button>
        </div>
      </template>
    </form>
  </AsyncState>
</template>
