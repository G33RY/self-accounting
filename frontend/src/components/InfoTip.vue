<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Info } from '@lucide/vue'

/**
 * A small "i" button that shows an explanation in a popover, so the page itself carries only the
 * short text. Opens on click or tap (hover alone does not work on phones), closes on Escape, a click
 * elsewhere or a second click. The text is also the button's description for screen readers.
 */
const props = defineProps<{ text: string; label: string }>()

const open = ref(false)
const root = ref<HTMLElement>()
const button = ref<HTMLButtonElement>()
const tipId = useId()
const tip = ref<HTMLElement>()
/** Pixels the popover moves sideways so it stays on screen near an edge. */
const shift = ref(0)
/** True while the popover is measured, hidden at the screen's corner. */
const measuring = ref(false)

function onOutside(event: PointerEvent) {
  if (!root.value?.contains(event.target as Node)) open.value = false
}

function onKey(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !open.value) return
  event.stopPropagation()
  open.value = false
  button.value?.focus()
}

watch(open, async (isOpen) => {
  if (!isOpen) {
    document.removeEventListener('pointerdown', onOutside)
    return
  }
  document.addEventListener('pointerdown', onOutside)
  // Measured out of the way first: placed where it would stick out, even for a moment, a phone's
  // browser widens the page for good, which no later shift undoes.
  measuring.value = true
  await nextTick()
  const width = tip.value?.getBoundingClientRect().width
  const anchor = root.value?.getBoundingClientRect()
  measuring.value = false
  if (width === undefined || !anchor) return
  const centre = anchor.left + anchor.width / 2
  const margin = 8
  const page = document.documentElement.clientWidth
  const left = centre - width / 2
  const right = centre + width / 2
  if (left < margin) shift.value = margin - left
  else if (right > page - margin) shift.value = page - margin - right
  else shift.value = 0
})
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))
</script>

<template>
  <span ref="root" class="infotip" @keydown="onKey">
    <button
      ref="button"
      type="button"
      class="tip-button"
      :aria-label="props.label"
      :aria-expanded="open"
      :aria-describedby="tipId"
      @click="open = !open"
    >
      <Info :size="16" aria-hidden="true" />
    </button>
    <span :id="tipId" ref="tip" class="tip" :class="{ open, measuring }" role="tooltip" :style="{ '--shift': `${shift}px` }">{{ props.text }}</span>
  </span>
</template>

<style scoped>
.infotip {
  position: relative;
  display: inline-flex;
  vertical-align: middle;
}

.tip-button {
  display: inline-grid;
  place-items: center;
  width: 1.75rem;
  height: 1.75rem;
  /* The visible circle is small; the hit area still meets the touch size through the margin trick. */
  margin: calc((1.75rem - var(--touch)) / 2);
  padding: calc((var(--touch) - 1.75rem) / 2);
  box-sizing: content-box;
  border: 0;
  border-radius: var(--r-pill);
  background: none;
  color: var(--ink-3);
  cursor: pointer;
}

.tip-button:hover,
.tip-button[aria-expanded='true'] {
  color: var(--accent);
}

.tip {
  position: absolute;
  top: calc(100% + var(--s-1));
  left: 50%;
  z-index: 60;
  display: none;
  width: max-content;
  max-width: min(18rem, calc(100vw - 2 * var(--s-4)));
  padding: var(--s-2) var(--s-3);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface);
  box-shadow: var(--shadow-2);
  color: var(--ink);
  font-size: var(--t-sm);
  font-weight: 400;
  line-height: 1.45;
  text-align: left;
  white-space: normal;
  transform: translateX(calc(-50% + var(--shift, 0px)));
}

.tip.open {
  display: block;
}

.tip.measuring {
  position: fixed;
  top: 0;
  left: 0;
  visibility: hidden;
  transform: none;
}
</style>
