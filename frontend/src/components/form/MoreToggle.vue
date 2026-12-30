<script setup lang="ts">
import { ChevronDown } from '@lucide/vue'
import { t } from '@/i18n'

/**
 * "More details": shows the empty optional fields of a `.form-grid` (it spans the whole row). Shown
 * only while there are such fields; the fields themselves stay in the grid's normal tab order.
 */
const props = defineProps<{ expanded: boolean; hidden: number }>()
defineEmits<{ toggle: [] }>()
</script>

<template>
  <div v-if="props.hidden > 0 || props.expanded" class="more-row">
    <button type="button" class="btn btn-sm btn-ghost more-toggle" :aria-expanded="props.expanded" @click="$emit('toggle')">
      <ChevronDown :size="16" class="chev" :class="{ flip: props.expanded }" aria-hidden="true" />
      {{ props.expanded ? t('form.fewerDetails') : t('form.moreDetails') }}
      <span v-if="!props.expanded" class="muted num">({{ props.hidden }})</span>
    </button>
  </div>
</template>

<style scoped>
.more-row {
  grid-column: 1 / -1;
}

.more-toggle {
  margin-left: calc(-1 * var(--s-2));
}

.chev {
  transition: transform var(--dur) var(--ease-out);
}

.chev.flip {
  transform: rotate(180deg);
}
</style>
