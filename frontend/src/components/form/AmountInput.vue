<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import { locale } from '@/i18n'

/**
 * A number field: right-aligned tabular figures with its unit (a currency, "%") inside the field.
 * The unit is read out with the field through `aria-describedby`. Away from the keyboard the figure
 * is grouped like the rest of the app ("36 000", "36,000"); while typing it is left as typed.
 */
const props = defineProps<{
  id: string
  modelValue: string
  suffix?: string
  invalid?: boolean
  describedby?: string
  placeholder?: string
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const focused = ref(false)
const shown = computed(() => {
  const m = /^(-?)(\d+)([.,]\d+)?$/.exec(props.modelValue.trim())
  if (focused.value || !m) return props.modelValue
  const separator = locale.value === 'hu' ? '\u00a0' : ','
  return `${m[1]}${(m[2] ?? '').replace(/\B(?=(\d{3})+$)/g, separator)}${m[3] ?? ''}`
})

/**
 * Swaps the grouped figure for the typed one inside the focus event and selects it, as tabbing into
 * a field does; a click places its caret after this, so clicking still puts the caret where it lands.
 */
function onFocus(event: FocusEvent) {
  const input = event.target as HTMLInputElement
  focused.value = true
  if (input.value === props.modelValue) return
  input.value = props.modelValue
  input.select()
}

const suffixId = useId()
const describedBy = computed(() => [props.suffix ? suffixId : null, props.describedby].filter(Boolean).join(' ') || undefined)
</script>

<template>
  <div class="input affix" :class="{ invalid: props.invalid }">
    <input
      :id="props.id"
      class="affix-field num"
      inputmode="decimal"
      autocomplete="off"
      :value="shown"
      :placeholder="props.placeholder"
      :aria-invalid="props.invalid || undefined"
      :aria-describedby="describedBy"
      @focus="onFocus"
      @blur="focused = false"
      @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)"
    />
    <span v-if="props.suffix" :id="suffixId" class="affix-suffix">{{ props.suffix }}</span>
  </div>
</template>
