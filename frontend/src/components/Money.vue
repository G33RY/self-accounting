<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { moneyParts, type Amount } from '@/lib/format'

const props = defineProps<{
  value: Amount
  /** For a plain number or text; Money names its own currency. */
  currency?: string | null
  /** Thousand forints, as the '65 form is filed. */
  thousands?: boolean
  /** Forints to the fillér an amount has, for invoice and payment amounts a person compares (MoneyPrecision). */
  exact?: boolean
}>()

const parts = computed(() => moneyParts(props.value, props.currency, props.thousands ? 'thousands' : props.exact ? 'exact' : 'whole'))
</script>

<template>
  <span v-if="parts" class="money num"
    >{{ parts.sign }}<template v-if="parts.unitFirst"><span class="money-unit">{{ parts.unit }}&nbsp;</span><span class="money-num">{{ parts.num }}</span></template
    ><template v-else><span class="money-num">{{ parts.num }}</span><span class="money-unit">&nbsp;{{ parts.unit }}</span></template></span
  >
  <span v-else class="money num muted" :aria-label="t('common.noData')">–</span>
</template>

<style scoped>
.money {
  white-space: nowrap;
}

.money-unit {
  color: var(--ink-3);
  font-size: 0.82em;
  font-weight: 450;
}
</style>
