<script setup lang="ts">
import { t } from '@/i18n'
import type { PagedList } from '@/lib/async'

/** The "show more" button under a paged list; hidden after the last page. */
defineProps<{ list: PagedList<unknown>; label?: string }>()
</script>

<template>
  <div v-if="list.hasMore.value">
    <button type="button" class="btn btn-sm" :disabled="list.loading.value" @click="list.loadMore()">
      {{ list.loading.value ? t('common.loading') : (label ?? t('common.loadMore')) }}
    </button>
  </div>
</template>
