<script setup lang="ts">
import { ref } from 'vue'
import { Check, Copy } from '@lucide/vue'
import { t } from '@/i18n'

const props = defineProps<{
  label: string
  /** What goes to the clipboard (e.g. digits only for an amount). */
  value: string
  /** What is shown, when it differs from the copied value. */
  display?: string
}>()

const copied = ref(false)
const failed = ref(false)
let timer: number | undefined

async function copy() {
  failed.value = false
  try {
    await navigator.clipboard.writeText(props.value)
    copied.value = true
    window.clearTimeout(timer)
    timer = window.setTimeout(() => (copied.value = false), 2000)
  } catch {
    // Clipboard access can be denied; the value stays selectable on screen.
    failed.value = true
  }
}
</script>

<template>
  <div class="copy">
    <div class="copy-text">
      <span class="copy-label">{{ label }}</span>
      <span class="copy-value num break">{{ display ?? value }}</span>
    </div>
    <button type="button" class="btn btn-sm" :aria-label="t('common.copy.label', { label })" @click="copy">
      <Check v-if="copied" :size="16" aria-hidden="true" />
      <Copy v-else :size="16" aria-hidden="true" />
      <span aria-hidden="true">{{ copied ? t('common.copy.done') : t('common.copy.action') }}</span>
    </button>
    <span class="sr-only" role="status">{{ copied ? t('common.copy.copied', { label }) : failed ? t('common.copy.failed') : '' }}</span>
  </div>
</template>

<style scoped>
.copy {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  padding: var(--s-3) 0;
  border-top: 1px solid var(--line);
}

.copy:first-child {
  border-top: 0;
}

.copy-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.copy-label {
  font-size: var(--t-xs);
  color: var(--ink-3);
}

.copy-value {
  font-weight: 600;
  font-size: var(--t-md);
  -webkit-user-select: all;
  user-select: all;
}
</style>
