<script setup lang="ts">
import { computed } from 'vue'
import FormCombobox, { type ComboOption } from '@/components/form/FormCombobox.vue'
import { t } from '@/i18n'
import { loadPartnerOptions } from '@/lib/partners'

/**
 * The partner an invoice or bank row is with: a server search on FormCombobox (async `load`). The
 * model is the partner's id, `''` for none. With `newOption`, the list starts with a choice to make
 * a new partner, reported by `create-new` instead of a model change.
 */
const props = defineProps<{
  id: string
  modelValue: string
  /** The chosen partner's name, shown before the list has loaded. */
  selectedLabel?: string
  /** The first option's text, e.g. "+ New partner from this invoice". */
  newOption?: { label: string; hint?: string }
  invalid?: boolean
  describedby?: string
  disabled?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string]; 'create-new': []; select: [option: ComboOption] }>()

/** Not a partner id (ids are UUIDs), so it cannot clash with one. */
const NEW = 'new-partner'

async function load(query: string, signal: AbortSignal): Promise<ComboOption[]> {
  const options = await loadPartnerOptions(query, signal)
  return props.newOption ? [{ value: NEW, label: props.newOption.label, hint: props.newOption.hint, action: true }, ...options] : options
}

const model = computed({
  get: () => props.modelValue,
  set: (value: string) => {
    if (value === NEW) emit('create-new')
    else emit('update:modelValue', value)
  },
})

function onSelect(option: ComboOption) {
  if (option.value !== NEW) emit('select', option)
}
</script>

<template>
  <FormCombobox
    :id="props.id"
    v-model="model"
    :load="load"
    :selected-label="props.selectedLabel"
    :no-match-text="t('partners.pick.noMatch')"
    :placeholder="t('partners.pick.placeholder')"
    :invalid="props.invalid"
    :describedby="props.describedby"
    :disabled="props.disabled"
    @select="onSelect"
  />
</template>
