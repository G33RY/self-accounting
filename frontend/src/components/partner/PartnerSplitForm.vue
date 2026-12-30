<script setup lang="ts">
import { onMounted, ref, useId } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { Invoice, PartnerDetail } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormField from '@/components/form/FormField.vue'
import { t } from '@/i18n'
import { useAction } from '@/lib/async'
import { formatMoney, formatShortDate } from '@/lib/format'
import { partnerName } from '@/lib/partners'
import { toast } from '@/lib/toast'

/** Splits a new partner off with the chosen invoices and identifiers: the undo of a wrong merge (design §4.6). */
const props = defineProps<{ partner: PartnerDetail; invoices: Invoice[] }>()
const emit = defineEmits<{ split: [partner: PartnerDetail]; cancel: []; reload: [] }>()

const name = ref('')
const invoiceIds = ref<string[]>([])
const identifierIds = ref<string[]>([])
const ids = { name: useId() }

onMounted(() => document.getElementById(ids.name)?.focus())

const split = useAction(async () => {
  if (!name.value.trim()) {
    document.getElementById(ids.name)?.focus()
    throw new Error(t('partners.split.nameNeeded'))
  }
  if (!invoiceIds.value.length && !identifierIds.value.length) throw new Error(t('partners.split.nothingChosen'))
  const created = await unwrap(
    api.POST('/api/v1/partners/{id}/split', {
      params: { path: { id: props.partner.id }, header: ifMatch(props.partner.version) },
      body: { displayName: name.value.trim(), invoiceIds: invoiceIds.value, identifierIds: identifierIds.value },
    }),
  )
  toast(t('partners.split.done'))
  emit('split', created)
})

const invoiceLabel = (i: Invoice) =>
  [i.invoiceNumber ?? t('partners.invoices.unknownNumber'), i.issueDate ? formatShortDate(i.issueDate) : null, formatMoney(i.grossAmount, i.currency)].filter(Boolean).join(' · ')
</script>

<template>
  <form class="panel panel-pad stack" :aria-label="t('partners.split.title', { name: partnerName(props.partner) })" @submit.prevent="split.run()">
    <h2 class="section-title">{{ t('partners.split.title', { name: partnerName(props.partner) }) }}</h2>
    <div class="form-grid">
      <FormField :id="ids.name" :label="t('partners.split.name')" size="full">
        <template #default="f"><input :id="f.id" v-model="name" class="input" autocomplete="off" :aria-describedby="f.describedby" /></template>
      </FormField>
    </div>
    <fieldset v-if="props.invoices.length" class="stack-sm group">
      <legend class="small strong">{{ t('partners.split.invoices') }}</legend>
      <label v-for="i in props.invoices" :key="i.id" class="checkbox small">
        <input v-model="invoiceIds" type="checkbox" :value="i.id" />
        {{ invoiceLabel(i) }}
      </label>
    </fieldset>
    <fieldset class="stack-sm group">
      <legend class="small strong">{{ t('partners.split.identifiers') }}</legend>
      <label v-for="i in props.partner.identifiers" :key="i.id" class="checkbox small">
        <input v-model="identifierIds" type="checkbox" :value="i.id" />
        <span :class="{ mono: i.kind !== 'NAME' }">{{ i.value }}</span>
        <span class="muted">· {{ t(`partners.identifierKind.${i.kind}`) }}</span>
      </label>
    </fieldset>
    <p v-if="split.error.value" class="field-error" role="alert">{{ split.error.value }}</p>
    <ReloadLatest v-if="split.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="split.pending.value">{{ split.pending.value ? t('partners.split.splitting') : t('partners.split.confirm') }}</button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('common.cancel') }}</button>
    </div>
  </form>
</template>

<style scoped>
.group {
  margin: 0;
  padding: 0;
  border: 0;
}
</style>
