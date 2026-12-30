<script setup lang="ts">
import { t } from '@/i18n'

/** Asks the owner to confirm a cash day before the invoice's issue date, which is only right for an advance payment. */
defineProps<{
  /** The question in words, with both days. */
  text: string
  busy: boolean
  pending: boolean
  error: string | null
}>()
defineEmits<{ confirm: []; change: [] }>()
</script>

<template>
  <div class="notice notice-warning stack-sm" role="alert" data-cash-before-issue>
    <p>{{ text }}</p>
    <p v-if="error" class="field-error">{{ error }}</p>
    <div class="row">
      <button type="button" class="btn btn-primary btn-sm" :disabled="busy" @click="$emit('confirm')">
        {{ pending ? t('common.saving') : t('invoice.cash.beforeIssueConfirm') }}
      </button>
      <button type="button" class="btn btn-ghost btn-sm" :disabled="pending" @click="$emit('change')">{{ t('invoice.cash.beforeIssueChange') }}</button>
    </div>
  </div>
</template>
