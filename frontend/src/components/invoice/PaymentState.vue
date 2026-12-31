<script setup lang="ts">
import { computed } from 'vue'
import type { Invoice } from '@/api/types'
import StatusChip from '@/components/StatusChip.vue'
import { paymentState } from '@/lib/invoicePayment'

/** The invoice's payment state as a chip (paymentState); nothing for a cancelled invoice or a draft. */
const props = defineProps<{ invoice: Pick<Invoice, 'status' | 'payment' | 'paidDate'> }>()
const chip = computed(() => paymentState(props.invoice))
</script>

<template>
  <StatusChip v-if="chip" class="payment-state" :label="chip.label" :tone="chip.tone" wrap />
</template>
