<script setup lang="ts">
import { ArrowLeft } from '@lucide/vue'
import type { RouteLocationRaw } from 'vue-router'
import { t } from '@/i18n'

defineProps<{ title: string; back?: RouteLocationRaw; backLabel?: string }>()
</script>

<template>
  <header class="page-header">
    <RouterLink v-if="back" :to="back" class="back">
      <ArrowLeft :size="16" aria-hidden="true" />
      {{ backLabel ?? t('common.back') }}
    </RouterLink>
    <div class="head-row">
      <div class="head-text">
        <h1 tabindex="-1" data-page-title>{{ title }}</h1>
        <div v-if="$slots.default" class="lead"><slot /></div>
      </div>
      <div v-if="$slots.actions" class="actions"><slot name="actions" /></div>
    </div>
  </header>
</template>

<style scoped>
.page-header {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  margin-bottom: var(--s-5);
}

h1:focus {
  outline: none;
}

h1:focus-visible {
  outline: 2px solid var(--focus);
  outline-offset: 4px;
}

.back {
  display: inline-flex;
  align-items: center;
  gap: var(--s-1);
  min-height: 2rem;
  font-size: var(--t-sm);
  text-decoration: none;
  align-self: flex-start;
}

.head-row {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--s-3);
  flex-wrap: wrap;
}

.head-text {
  display: flex;
  flex-direction: column;
  gap: var(--s-1);
  min-width: 0;
}

.lead {
  color: var(--ink-2);
  font-size: var(--t-sm);
}

.actions {
  display: flex;
  gap: var(--s-2);
  flex-wrap: wrap;
}
</style>
