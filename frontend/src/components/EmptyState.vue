<script setup lang="ts">
import type { Component } from 'vue'

defineProps<{ title: string; icon?: Component }>()
</script>

<template>
  <div class="empty">
    <component :is="icon" v-if="icon" :size="28" class="empty-icon" aria-hidden="true" />
    <p class="empty-title">{{ title }}</p>
    <p v-if="$slots.default" class="empty-text"><slot /></p>
    <div v-if="$slots.action" class="empty-action"><slot name="action" /></div>
  </div>
</template>

<style scoped>
.empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: var(--s-2);
  padding: var(--s-6) var(--s-4);
}

.empty-icon {
  color: var(--accent);
  margin-bottom: var(--s-1);
}

.empty-title {
  font-weight: 600;
}

.empty-text {
  color: var(--ink-3);
  font-size: var(--t-sm);
  max-width: 36ch;
}

.empty-action {
  margin-top: var(--s-2);
}
</style>
