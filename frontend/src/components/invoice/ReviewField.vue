<script setup lang="ts">
import { computed } from 'vue'
import { CircleAlert, Landmark, TriangleAlert } from '@lucide/vue'
import type { Check, FieldReview as Provenance } from '@/api/review'
import FormField from '@/components/form/FormField.vue'
import { t } from '@/i18n'
import SourceBadge from './SourceBadge.vue'
import { serverText } from '@/lib/format'

/**
 * One editable invoice field with what the owner needs to judge it: where the value came from (only
 * when it is not the invoice's usual source, or Claude was unsure), failed checks, sums that do not
 * add up, and NAV's value when it differs. The control comes through the slot, wired with `describedby`.
 */
export interface FieldReview {
  provenance?: Provenance
  checks: Check[]
  /** Arithmetic hints, already worded. */
  hints: string[]
  /** NAV's value, formatted, when it differs from the form. */
  nav?: string
  /** What the source originally said, formatted, when it was changed since. */
  original?: string
  error?: string
}

const props = withDefaults(
  defineProps<{
    id: string
    label: string
    review: FieldReview
    size?: 'full' | 'half' | 'third' | 'short'
    labelPrefix?: string
    usualSource?: Provenance['source']
    /** A plain remark on the value, e.g. that the invoice does not print it. */
    note?: string
  }>(),
  { size: 'half', labelPrefix: undefined, usualSource: undefined, note: undefined },
)
defineEmits<{ 'take-nav': [] }>()

const messageIds = computed(() => {
  const ids = []
  if (props.review.checks.length) ids.push(`${props.id}-checks`)
  if (props.review.hints.length) ids.push(`${props.id}-hints`)
  if (props.review.nav !== undefined) ids.push(`${props.id}-nav`)
  if (props.review.original !== undefined) ids.push(`${props.id}-orig`)
  if (props.note) ids.push(`${props.id}-note`)
  return ids.join(' ') || undefined
})

const tone = computed(() => {
  if (props.review.error || props.review.checks.some((c) => c.blocking)) return 'danger'
  if (props.review.checks.length || props.review.hints.length || props.review.provenance?.lowConfidence || props.review.nav !== undefined) return 'warning'
  return null
})
const showBadge = computed(() => {
  const p = props.review.provenance
  return !!p?.source && (p.source !== props.usualSource || p.lowConfidence)
})
</script>

<template>
  <FormField
    :id="id"
    :label="label"
    :size="size"
    :label-prefix="labelPrefix"
    :error="review.error"
    :describedby="messageIds"
    class="rfield"
    :class="tone && `is-${tone}`"
    :data-field="id"
  >
    <template #badge>
      <SourceBadge v-if="showBadge && review.provenance?.source" :provenance="{ ...review.provenance, source: review.provenance.source }" :usual="usualSource" />
    </template>
    <template #default="f">
      <slot :id="f.id" :describedby="f.describedby" :invalid="tone === 'danger'" />
    </template>
    <template #after>
      <ul v-if="review.checks.length" :id="`${id}-checks`" class="msgs">
        <li v-for="c in review.checks" :key="c.code" :class="c.blocking ? 'msg-danger' : 'msg-warning'">
          <CircleAlert v-if="c.blocking" :size="14" aria-hidden="true" />
          <TriangleAlert v-else :size="14" aria-hidden="true" />
          <span><span class="sr-only">{{ c.blocking ? t('invoice.checks.blocking') : t('invoice.checks.warning') }}: </span>{{ serverText(c.message) }}</span>
        </li>
      </ul>
      <ul v-if="review.hints.length" :id="`${id}-hints`" class="msgs">
        <li v-for="h in review.hints" :key="h" class="msg-warning">
          <TriangleAlert :size="14" aria-hidden="true" />
          <span>{{ h }}</span>
        </li>
      </ul>
      <div v-if="review.nav !== undefined" class="nav-row">
        <span :id="`${id}-nav`" class="small">
          <Landmark :size="14" aria-hidden="true" />
          {{ t('invoice.nav.value', { value: review.nav }) }}
        </span>
        <button type="button" class="btn btn-sm" @click="$emit('take-nav')">{{ t('invoice.nav.take') }}</button>
      </div>
      <p v-if="review.original !== undefined" :id="`${id}-orig`" class="xs muted">{{ t('invoice.original', { value: review.original }) }}</p>
      <p v-if="note" :id="`${id}-note`" class="xs muted">{{ note }}</p>
    </template>
  </FormField>
</template>

<style scoped>
.rfield {
  position: relative;
}

.is-danger :deep(.input) {
  border-color: var(--danger);
  box-shadow: 0 0 0 1px var(--danger);
}

.is-warning :deep(.input) {
  border-color: color-mix(in srgb, var(--warning) 70%, var(--line));
  background: color-mix(in srgb, var(--warning-soft) 45%, var(--surface));
}

.msgs {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
}

.msgs li {
  display: flex;
  gap: var(--s-1);
  align-items: flex-start;
  list-style: none;
  font-size: var(--t-xs);
  line-height: 1.4;
}

.msgs svg {
  flex-shrink: 0;
  margin-top: 0.15em;
}

.msg-danger {
  color: var(--danger);
  font-weight: 500;
}

.msg-warning {
  color: var(--warning-soft-ink);
}

.nav-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--s-1) var(--s-2);
  padding: var(--s-1) var(--s-2);
  border-radius: var(--r-1);
  background: var(--info-soft);
  color: var(--info-soft-ink);
}

.nav-row span {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  min-width: 0;
  overflow-wrap: anywhere;
}
</style>
