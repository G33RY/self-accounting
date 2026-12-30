<script setup lang="ts">
import { computed, onMounted, reactive, useId } from 'vue'
import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { PartnerDetail, PartnerKind } from '@/api/types'
import ReloadLatest from '@/components/ReloadLatest.vue'
import FormCombobox from '@/components/form/FormCombobox.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import { locale, t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { countryOptions } from '@/lib/reference'
import { toast } from '@/lib/toast'

/** The owner's name, kind, country, address and note for a partner; invoices keep what they printed. */
const props = defineProps<{ partner: PartnerDetail }>()
const emit = defineEmits<{ saved: [partner: PartnerDetail]; cancel: []; reload: [] }>()

const KINDS: PartnerKind[] = ['BUSINESS', 'PRIVATE_PERSON', 'OWN_ACCOUNT', 'UNKNOWN']
const form = reactive({
  name: props.partner.displayName,
  kind: props.partner.kind,
  country: props.partner.country ?? '',
  postalCode: props.partner.address?.postalCode ?? '',
  city: props.partner.address?.city ?? '',
  street: props.partner.address?.street ?? '',
  note: props.partner.note ?? '',
})
const ids = { name: useId(), kind: useId(), country: useId(), postalCode: useId(), city: useId(), street: useId(), note: useId() }

const reference = useResource(() => unwrap(api.GET('/api/v1/reference')))
const countries = computed(() => (reference.data.value ? countryOptions(reference.data.value.countries, locale.value) : []))
const kinds = computed(() => KINDS.map((k) => ({ value: k, label: t(`partners.kind.${k}`) })))
const nameError = computed(() => (form.name.trim() ? null : t('partners.create.nameNeeded')))

onMounted(() => document.getElementById(ids.name)?.focus())

const save = useAction(async () => {
  if (nameError.value) {
    document.getElementById(ids.name)?.focus()
    throw new Error(nameError.value)
  }
  const before = props.partner.address
  const address = { countryCode: form.country || null, postalCode: form.postalCode.trim() || null, city: form.city.trim() || null, street: form.street.trim() || null }
  const addressChanged =
    (before?.postalCode ?? null) !== address.postalCode || (before?.city ?? null) !== address.city || (before?.street ?? null) !== address.street
  const updated = await unwrap(
    api.PATCH('/api/v1/partners/{id}', {
      params: { path: { id: props.partner.id }, header: ifMatch(props.partner.version) },
      body: {
        displayName: form.name.trim(),
        kind: form.kind,
        country: form.country || null,
        address: addressChanged ? address : null,
        note: form.note.trim(),
      },
    }),
  )
  toast(t('partners.edit.saved'))
  emit('saved', updated)
})
</script>

<template>
  <form class="panel panel-pad stack" :aria-label="t('partners.edit.title')" @submit.prevent="save.run()">
    <h2 class="section-title">{{ t('partners.edit.title') }}</h2>
    <div class="form-grid">
      <FormField :id="ids.name" :label="t('partners.edit.name')" size="full" :error="save.error.value && nameError ? nameError : undefined">
        <template #default="f"><input :id="f.id" v-model="form.name" class="input" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" /></template>
      </FormField>
      <FormField :id="ids.kind" :label="t('partners.edit.kind')" size="half">
        <template #default="f"><FormSelect :id="f.id" v-model="form.kind" :options="kinds" :describedby="f.describedby" /></template>
      </FormField>
      <FormField :id="ids.country" :label="t('partners.edit.country')" size="half">
        <template #default="f"><FormCombobox :id="f.id" v-model="form.country" :options="countries" :describedby="f.describedby" /></template>
      </FormField>
      <FormField :id="ids.postalCode" :label="t('partners.edit.postalCode')" size="short">
        <template #default="f"><input :id="f.id" v-model="form.postalCode" class="input" autocomplete="off" :aria-describedby="f.describedby" /></template>
      </FormField>
      <FormField :id="ids.city" :label="t('partners.edit.city')" size="half">
        <template #default="f"><input :id="f.id" v-model="form.city" class="input" autocomplete="off" :aria-describedby="f.describedby" /></template>
      </FormField>
      <FormField :id="ids.street" :label="t('partners.edit.street')" size="full">
        <template #default="f"><input :id="f.id" v-model="form.street" class="input" autocomplete="off" :aria-describedby="f.describedby" /></template>
      </FormField>
      <FormField :id="ids.note" :label="t('partners.edit.note')" size="full">
        <template #default="f"><textarea :id="f.id" v-model="form.note" class="textarea" rows="2" :aria-describedby="f.describedby" /></template>
      </FormField>
    </div>
    <p v-if="save.error.value" class="field-error" role="alert">{{ save.error.value }}</p>
    <ReloadLatest v-if="save.stale.value" @reload="emit('reload')" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ save.pending.value ? t('common.saving') : t('common.save') }}</button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('common.cancel') }}</button>
    </div>
  </form>
</template>
