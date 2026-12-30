<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { paths } from '@/lib/paths'
import { partnerHolding } from '@/lib/partners'

/**
 * A partner write's refusal, with a link to the partner that already has the identifier when that
 * is why (the owner opens it, or merges the two from there).
 */
const props = defineProps<{ id?: string; error: string; failure: unknown }>()

const holder = computed(() => partnerHolding(props.failure))
</script>

<template>
  <p :id="props.id" class="field-error" role="alert">
    {{ props.error }}
    <RouterLink v-if="holder" :to="paths.partner(holder.id)">{{ t('partners.taken.open', { name: holder.name }) }}</RouterLink>
  </p>
</template>
