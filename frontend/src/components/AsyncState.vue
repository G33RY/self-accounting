<script setup lang="ts">
import { CircleAlert, RotateCw } from '@lucide/vue'
import { t } from '@/i18n'

/**
 * The loading / error / empty frame around every loaded block. The first load shows a skeleton;
 * a reload keeps the old content visible; an error always offers a retry.
 */
withDefaults(
  defineProps<{
    loading: boolean
    error: string | null
    hasData: boolean
    empty?: boolean
    skeletonRows?: number
    label?: string
  }>(),
  { empty: false, skeletonRows: 3, label: undefined },
)

defineEmits<{ retry: [] }>()

</script>

<template>
  <div class="async" :aria-busy="loading">
    <div v-if="error" class="notice notice-danger async-error" role="alert">
      <CircleAlert :size="18" aria-hidden="true" />
      <div class="stack-sm">
        <p><strong>{{ t('common.loadFailed') }}</strong> {{ error }}</p>
        <div>
          <button type="button" class="btn btn-sm" :disabled="loading" @click="$emit('retry')">
            <RotateCw :size="16" aria-hidden="true" />
            {{ t('common.retry') }}
          </button>
        </div>
      </div>
    </div>
    <template v-if="!hasData && loading && !error">
      <slot name="skeleton">
        <div class="skeleton-block" role="status">
          <span class="sr-only">{{ label ?? t('common.loading') }}</span>
          <div v-for="i in skeletonRows" :key="i" class="skeleton-row" aria-hidden="true">
            <span class="skeleton" style="width: 55%"></span>
            <span class="skeleton" style="width: 30%; height: 0.8em"></span>
          </div>
        </div>
      </slot>
    </template>
    <template v-else-if="hasData">
      <slot v-if="empty" name="empty" />
      <slot v-else />
    </template>
  </div>
</template>

<style scoped>
.async-error {
  margin-bottom: var(--s-3);
}

.skeleton-block {
  display: flex;
  flex-direction: column;
  gap: var(--s-4);
  padding: var(--s-4);
}

.skeleton-row {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
}
</style>
