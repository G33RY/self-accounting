<script setup lang="ts">
import { computed } from 'vue'

/**
 * One field in a `.form-grid`: a single-line label (badges sit right after its text), the control,
 * then a hint or error. Labels never wrap, so the inputs of a row line up; a label too long for its
 * column is cut with an ellipsis and stays complete for screen readers and on hover.
 *
 * `size`: `full` row, `half`, `third` (three per row when the form is wide), `short` (two per row even
 * on a phone: currency, rates, dates).
 */
const props = withDefaults(
  defineProps<{
    id: string
    label: string
    size?: 'full' | 'half' | 'third' | 'short'
    /** Read before the label by screen readers only, e.g. "Customer" before "Name" under a Customer heading. */
    labelPrefix?: string
    hint?: string
    error?: string
    /** More message ids the control should be described by (the caller's own messages). */
    describedby?: string
    /** The control is a group (radios), labelled by the legend-like label instead of `for`. */
    group?: boolean
  }>(),
  { size: 'half', labelPrefix: undefined, hint: undefined, error: undefined, describedby: undefined },
)

const describedBy = computed(
  () => [props.error ? `${props.id}-err` : null, props.hint ? `${props.id}-hint` : null, props.describedby].filter(Boolean).join(' ') || undefined,
)
</script>

<template>
  <div class="ffield" :class="`f-${props.size}`">
    <div class="flabel">
      <component :is="props.group ? 'span' : 'label'" :id="`${props.id}-label`" :for="props.group ? undefined : props.id" class="flabel-text" :title="props.label">
        <span v-if="props.labelPrefix" class="sr-only">{{ props.labelPrefix }} </span>{{ props.label }}
      </component>
      <slot name="badge" />
    </div>
    <slot :id="props.id" :describedby="describedBy" :invalid="!!props.error" :labelledby="`${props.id}-label`" />
    <p v-if="props.error" :id="`${props.id}-err`" class="field-error">{{ props.error }}</p>
    <p v-if="props.hint" :id="`${props.id}-hint`" class="hint">{{ props.hint }}</p>
    <slot name="after" />
  </div>
</template>

<style scoped>
.ffield {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  min-width: 0;
}

.flabel {
  display: flex;
  align-items: center;
  gap: var(--s-1);
  min-width: 0;
  height: 1.375rem;
}

.flabel-text {
  min-width: 0;
  overflow: hidden;
  font-size: var(--t-sm);
  font-weight: 500;
  color: var(--ink-2);
  white-space: nowrap;
  text-overflow: ellipsis;
}
</style>
