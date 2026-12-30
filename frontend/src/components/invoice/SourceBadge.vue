<script setup lang="ts">
import { computed } from 'vue'
import type { FieldReview } from '@/api/review'
import { t } from '@/i18n'

/** Where one field's value came from: Claude, NAV, the owner or a matched bank payment; and whether Claude was unsure. */
const props = defineProps<{
  provenance: FieldReview & { source: NonNullable<FieldReview['source']> }
  /** The invoice's usual source (e.g. Claude for an uploaded one): no badge for it, only for the exceptions. */
  usual?: FieldReview['source']
}>()

const source = computed(() => {
  switch (props.provenance.source) {
    case 'CLAUDE':
      return { label: t('invoice.source.CLAUDE'), title: t('invoice.source.claudeLong') }
    case 'NAV':
      return { label: t('invoice.source.NAV'), title: t('invoice.source.navLong') }
    case 'BANK':
      return { label: t('invoice.source.BANK'), title: t('invoice.source.bankLong') }
    default:
      return { label: t('invoice.source.OWNER'), title: t('invoice.source.ownerLong') }
  }
})
</script>

<template>
  <span class="sources">
    <span v-if="provenance.source !== usual" class="src" :class="provenance.source.toLowerCase()" :title="source.title">
      <span class="sr-only">{{ source.title }}</span>
      <span aria-hidden="true">{{ source.label }}</span>
    </span>
    <span v-if="provenance.lowConfidence" class="src unsure" :title="t('invoice.source.lowConfidenceLong')">
      <span class="sr-only">{{ t('invoice.source.lowConfidenceLong') }}</span>
      <span aria-hidden="true">? {{ t('invoice.source.lowConfidence') }}</span>
    </span>
  </span>
</template>

<style scoped>
.sources {
  display: inline-flex;
  flex-shrink: 0;
  gap: var(--s-1);
}

.src {
  padding: 0 var(--s-1);
  border: 1px solid var(--line);
  border-radius: var(--r-1);
  color: var(--ink-3);
  font-size: 0.6875rem;
  font-weight: 600;
  line-height: 1.5;
  letter-spacing: 0.02em;
  white-space: nowrap;
}

.src.claude {
  color: var(--info-soft-ink);
  border-color: color-mix(in srgb, var(--info-soft-ink) 30%, transparent);
}

.src.unsure {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
  border-color: color-mix(in srgb, var(--warning-soft-ink) 35%, transparent);
}
</style>
