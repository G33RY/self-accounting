<script setup lang="ts">
import type { Tone } from '@/lib/labels'

/** `wrap` lets a long label break onto more lines instead of overflowing a narrow card. */
defineProps<{ label: string; tone?: Tone; wrap?: boolean }>()
</script>

<template>
  <span class="chip" :class="[`chip-${tone ?? 'neutral'}`, { 'chip-wrap': wrap }]">{{ label }}</span>
</template>

<style scoped>
.chip {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  padding: 0.125rem var(--s-2);
  border-radius: var(--r-pill);
  font-size: var(--t-xs);
  font-weight: 600;
  line-height: 1.4;
  white-space: nowrap;
  background: var(--neutral-soft);
  color: var(--neutral-soft-ink);
}

.chip-wrap {
  white-space: normal;
  border-radius: var(--r-2);
}

.chip::before {
  content: '';
  width: 0.4rem;
  height: 0.4rem;
  border-radius: 50%;
  flex-shrink: 0;
  background: currentColor;
  opacity: 0.85;
}

.chip-accent {
  background: var(--accent-soft);
  color: var(--accent-soft-ink);
}

.chip-success {
  background: var(--success-soft);
  color: var(--success-soft-ink);
}

.chip-warning {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
}

.chip-danger {
  background: var(--danger-soft);
  color: var(--danger-soft-ink);
}

.chip-info {
  background: var(--info-soft);
  color: var(--info-soft-ink);
}
</style>
