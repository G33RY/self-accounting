<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import FormSelect from '@/components/form/FormSelect.vue'
import { t } from '@/i18n'
import { formatMonthName } from '@/lib/format'

/**
 * A month as `yyyy-MM` ("2026-07"): a month list and a year field, which every browser shows the same way (a
 * native month input does not). The value is "" until both are filled in, so the form can say what is missing.
 */
const props = defineProps<{ id: string; modelValue: string; invalid?: boolean; describedby?: string }>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const month = ref('')
const year = ref('')
watch(
  () => props.modelValue,
  (value) => {
    const match = /^(\d{4})-(\d{2})$/.exec(value)
    if (match) {
      year.value = match[1] ?? ''
      month.value = match[2] ?? ''
    }
  },
  { immediate: true },
)

const months = computed(() =>
  Array.from({ length: 12 }, (_, i) => {
    const mm = String(i + 1).padStart(2, '0')
    return { value: mm, label: formatMonthName(`2000-${mm}`) }
  }),
)

function changed() {
  emit('update:modelValue', /^\d{4}$/.test(year.value.trim()) && month.value ? `${year.value.trim()}-${month.value}` : '')
}
</script>

<template>
  <span class="month-input">
    <FormSelect
      :id="id"
      v-model="month"
      :options="months"
      :placeholder="t('assets.month.month')"
      :invalid="invalid"
      :describedby="describedby"
      @update:model-value="changed"
    />
    <label :for="`${id}-year`" class="sr-only">{{ t('assets.month.year') }}</label>
    <input
      :id="`${id}-year`"
      v-model="year"
      class="input year"
      inputmode="numeric"
      autocomplete="off"
      maxlength="4"
      :placeholder="t('assets.month.year')"
      :aria-invalid="invalid || undefined"
      :aria-describedby="describedby"
      @input="changed"
    />
  </span>
</template>

<style scoped>
.month-input {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 6rem;
  gap: var(--s-2);
}
</style>
