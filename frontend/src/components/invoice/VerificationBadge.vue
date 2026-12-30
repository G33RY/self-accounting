<script setup lang="ts">
import { computed } from 'vue'
import { BadgeCheck, Landmark, ScanEye } from '@lucide/vue'
import type { Verification } from '@/api/types'
import { t } from '@/i18n'

/**
 * Who stands behind an invoice's data. AI-read and unchecked is loud (warning colours, an icon and
 * words, never colour alone); NAV data and the owner's own confirmation are quiet. Manual entries
 * get no badge: the owner typed them.
 */
const props = defineProps<{ invoice?: { verification: Verification }; verification?: Verification | null; size?: 'sm' | 'md' }>()

const value = computed(() => props.verification ?? props.invoice?.verification ?? null)

const look = computed(() => {
  switch (value.value) {
    case 'AI_UNVERIFIED':
      return { cls: 'unverified', icon: ScanEye, label: t('invoice.verification.AI_UNVERIFIED'), title: t('invoice.verification.aiUnverifiedLong') }
    case 'NAV_VERIFIED':
      return { cls: 'quiet', icon: Landmark, label: t('invoice.verification.NAV_VERIFIED'), title: t('invoice.verification.navVerifiedLong') }
    case 'OWNER_VERIFIED':
      return { cls: 'verified', icon: BadgeCheck, label: t('invoice.verification.OWNER_VERIFIED'), title: t('invoice.verification.ownerVerifiedLong') }
    default:
      return null
  }
})
</script>

<template>
  <span v-if="look" class="vbadge" :class="[look.cls, size ?? 'sm']" :title="look.title" data-verification>
    <component :is="look.icon" :size="size === 'md' ? 16 : 14" aria-hidden="true" />
    <span>{{ look.label }}</span>
  </span>
</template>

<style scoped>
.vbadge {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  padding: 0.125rem var(--s-2);
  border: 1px solid transparent;
  border-radius: var(--r-pill);
  font-size: var(--t-xs);
  font-weight: 600;
  line-height: 1.4;
  white-space: nowrap;
}

.vbadge.md {
  padding: var(--s-1) var(--s-3);
  font-size: var(--t-sm);
}

.unverified {
  background: var(--warning-soft);
  color: var(--warning-soft-ink);
  border-color: color-mix(in srgb, var(--warning-soft-ink) 35%, transparent);
}

.quiet {
  background: transparent;
  color: var(--ink-3);
  border-color: var(--line);
  font-weight: 500;
}

.verified {
  background: var(--success-soft);
  color: var(--success-soft-ink);
}
</style>
