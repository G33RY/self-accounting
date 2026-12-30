<script setup lang="ts">
import { ref, watch } from 'vue'
import { X } from '@lucide/vue'
import { t } from '@/i18n'
import { bottomCovered } from '@/lib/bottom-bars'
import { dismissToast, toasts } from '@/lib/toast'

/** Measured before a toast shows, so it sits above whatever bars the page has at the bottom then. */
const covered = ref(0)
watch(
  () => toasts.value.length,
  () => (covered.value = bottomCovered()),
)
</script>

<template>
  <div class="toasts" role="status" aria-live="polite" :style="{ '--covered': `${covered}px` }">
    <TransitionGroup name="toast">
      <div v-for="toast in toasts" :key="toast.id" class="toast" :class="`toast-${toast.tone}`">
        <span>{{ toast.message }}</span>
        <button type="button" class="close" :aria-label="t('common.closeNotification')" @click="dismissToast(toast.id)">
          <X :size="16" aria-hidden="true" />
        </button>
      </div>
    </TransitionGroup>
  </div>
</template>

<style scoped>
.toasts {
  position: fixed;
  z-index: 50;
  left: 50%;
  bottom: calc(var(--covered) + var(--s-5));
  transform: translateX(-50%);
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  width: min(28rem, calc(100vw - 2rem));
  pointer-events: none;
}

/*
 * On a wide screen the note sits at the foot of the sidebar, over no content: as wide as the sidebar
 * and the empty margin beside the page's centred column, so a longer note still reads in a few lines.
 */
@media (min-width: 60rem) {
  .toasts {
    left: var(--s-3);
    bottom: var(--s-5);
    transform: none;
    width: calc(var(--sidebar) + max(0px, (100vw - var(--sidebar) - var(--content)) / 2) - 2 * var(--s-3));
  }
}

.toast {
  pointer-events: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-3);
  padding: var(--s-2) var(--s-2) var(--s-2) var(--s-4);
  border-radius: var(--r-2);
  background: var(--ink);
  color: var(--ground);
  box-shadow: var(--shadow-2);
  font-size: var(--t-sm);
  font-weight: 500;
}

.toast-danger {
  background: var(--danger);
  color: var(--danger-ink);
}

.close {
  flex: none;
  display: grid;
  place-items: center;
  width: 2.75rem;
  height: 2.75rem;
  border: 0;
  border-radius: var(--r-1);
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.toast-enter-active,
.toast-leave-active {
  transition:
    opacity 200ms var(--ease-out),
    transform 200ms var(--ease-out);
}

.toast-enter-from,
.toast-leave-to {
  opacity: 0;
  transform: translateY(8px);
}
</style>
