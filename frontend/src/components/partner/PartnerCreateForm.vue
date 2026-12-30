<script setup lang="ts">
import { computed, onMounted, ref, useId } from 'vue'
import { api, unwrap } from '@/api/client'
import type { PartnerKind } from '@/api/types'
import FormCombobox from '@/components/form/FormCombobox.vue'
import FormField from '@/components/form/FormField.vue'
import FormSelect from '@/components/form/FormSelect.vue'
import PartnerActionError from '@/components/partner/PartnerActionError.vue'
import { locale, t } from '@/i18n'
import { useAction, useResource } from '@/lib/async'
import { countryOptions } from '@/lib/reference'
import { toast } from '@/lib/toast'

const emit = defineEmits<{ created: [id: string]; cancel: [] }>()

const KINDS: PartnerKind[] = ['BUSINESS', 'PRIVATE_PERSON', 'OWN_ACCOUNT', 'UNKNOWN']

const name = ref('')
const kind = ref<string>('BUSINESS')
const country = ref('HU')
const taxNumber = ref('')
const euVatNumber = ref('')
const nameError = ref<string | null>(null)
const ids = { name: useId(), kind: useId(), country: useId(), tax: useId(), eu: useId(), err: useId() }

const reference = useResource(() => unwrap(api.GET('/api/v1/reference')))
const countries = computed(() => (reference.data.value ? countryOptions(reference.data.value.countries, locale.value) : []))
const kinds = computed(() => KINDS.map((k) => ({ value: k, label: t(`partners.kind.${k}`) })))

onMounted(() => document.getElementById(ids.name)?.focus())

const save = useAction(async () => {
  nameError.value = name.value.trim() ? null : t('partners.create.nameNeeded')
  if (nameError.value) {
    document.getElementById(ids.name)?.focus()
    return
  }
  const identifiers = [
    ...(taxNumber.value.trim() ? [{ kind: 'HU_TAX' as const, value: taxNumber.value.trim() }] : []),
    ...(euVatNumber.value.trim() ? [{ kind: 'EU_VAT' as const, value: euVatNumber.value.trim() }] : []),
  ]
  const created = await unwrap(
    api.POST('/api/v1/partners', {
      body: { displayName: name.value.trim(), kind: kind.value as PartnerKind, country: country.value || null, identifiers },
    }),
  )
  toast(t('partners.create.created'))
  emit('created', created.id)
})
</script>

<template>
  <form class="panel panel-pad stack" :aria-label="t('partners.create.title')" @submit.prevent="save.run()">
    <h2 class="section-title">{{ t('partners.create.title') }}</h2>
    <div class="form-grid">
      <FormField :id="ids.name" :label="t('partners.create.name')" size="full" :error="nameError ?? undefined">
        <template #default="f">
          <input :id="f.id" v-model="name" class="input" autocomplete="off" :aria-describedby="f.describedby" :aria-invalid="f.invalid" />
        </template>
      </FormField>
      <FormField :id="ids.kind" :label="t('partners.create.kind')" size="half">
        <template #default="f">
          <FormSelect :id="f.id" v-model="kind" :options="kinds" :describedby="f.describedby" />
        </template>
      </FormField>
      <FormField :id="ids.country" :label="t('partners.create.country')" size="half">
        <template #default="f">
          <FormCombobox :id="f.id" v-model="country" :options="countries" :describedby="f.describedby" />
        </template>
      </FormField>
      <FormField :id="ids.tax" :label="t('partners.create.taxNumber')" size="half">
        <template #default="f">
          <input :id="f.id" v-model="taxNumber" class="input mono" autocomplete="off" inputmode="numeric" :aria-describedby="f.describedby" />
        </template>
      </FormField>
      <FormField :id="ids.eu" :label="t('partners.create.euVatNumber')" size="half">
        <template #default="f">
          <input :id="f.id" v-model="euVatNumber" class="input mono" autocomplete="off" autocapitalize="characters" :aria-describedby="f.describedby" />
        </template>
      </FormField>
    </div>
    <PartnerActionError v-if="save.error.value" :id="ids.err" :error="save.error.value" :failure="save.failure.value" />
    <div class="row">
      <button type="submit" class="btn btn-primary btn-sm" :disabled="save.pending.value">{{ save.pending.value ? t('partners.create.saving') : t('partners.create.save') }}</button>
      <button type="button" class="btn btn-sm btn-ghost" @click="emit('cancel')">{{ t('common.cancel') }}</button>
    </div>
  </form>
</template>
