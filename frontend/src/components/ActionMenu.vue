<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Ellipsis } from '@lucide/vue'

/**
 * A "More" button that opens a short list of actions (WAI-ARIA menu button): arrow keys move
 * between items, Escape or a click elsewhere closes it and focus returns to the button.
 */
export interface MenuAction {
  key: string
  label: string
  disabled?: boolean
  run: () => void
}

const props = defineProps<{ label: string; actions: MenuAction[]; disabled?: boolean }>()

const open = ref(false)
const root = ref<HTMLElement>()
const button = ref<HTMLButtonElement>()
const menuId = useId()

function items(): HTMLButtonElement[] {
  return [...(root.value?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)') ?? [])]
}

async function show(focus: 'first' | 'last' = 'first') {
  open.value = true
  await nextTick()
  const list = items()
  ;(focus === 'first' ? list[0] : list.at(-1))?.focus()
}

function close(returnFocus = true) {
  open.value = false
  if (returnFocus) button.value?.focus()
}

function choose(action: MenuAction) {
  close()
  action.run()
}

function onMenuKey(event: KeyboardEvent) {
  const list = items()
  const at = list.indexOf(document.activeElement as HTMLButtonElement)
  const move: Record<string, number | undefined> = { ArrowDown: at + 1, ArrowUp: at - 1, Home: 0, End: list.length - 1 }
  if (event.key === 'Escape') {
    event.preventDefault()
    close()
  } else if (event.key === 'Tab') {
    close(false)
  } else if (move[event.key] !== undefined && list.length) {
    event.preventDefault()
    list[((move[event.key] ?? 0) + list.length) % list.length]?.focus()
  }
}

function onOutside(event: PointerEvent) {
  if (!root.value?.contains(event.target as Node)) close(false)
}

watch(open, (isOpen) => {
  if (isOpen) document.addEventListener('pointerdown', onOutside)
  else document.removeEventListener('pointerdown', onOutside)
})
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))
</script>

<template>
  <div ref="root" class="action-menu">
    <button
      ref="button"
      type="button"
      class="btn btn-icon"
      aria-haspopup="menu"
      :aria-expanded="open"
      :aria-controls="open ? menuId : undefined"
      :aria-label="props.label"
      :title="props.label"
      :disabled="props.disabled"
      @click="open ? close() : show()"
      @keydown.down.prevent="show('first')"
      @keydown.up.prevent="show('last')"
    >
      <Ellipsis :size="20" aria-hidden="true" />
    </button>
    <div v-if="open" :id="menuId" class="menu" role="menu" :aria-label="props.label" @keydown="onMenuKey">
      <button v-for="a in props.actions" :key="a.key" type="button" role="menuitem" class="item" :disabled="a.disabled" @click="choose(a)">
        {{ a.label }}
      </button>
    </div>
  </div>
</template>

<style scoped>
.action-menu {
  position: relative;
}

.menu {
  position: absolute;
  right: 0;
  bottom: calc(100% + var(--s-2));
  z-index: 50;
  display: flex;
  flex-direction: column;
  min-width: 15rem;
  max-width: min(22rem, calc(100vw - 2 * var(--s-4)));
  padding: var(--s-1);
  border: 1px solid var(--line);
  border-radius: var(--r-3);
  background: var(--surface);
  box-shadow: var(--shadow-2);
}

.item {
  min-height: var(--touch);
  padding: var(--s-2) var(--s-3);
  border: 0;
  border-radius: var(--r-2);
  background: none;
  color: var(--ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.item:hover:not(:disabled),
.item:focus-visible {
  background: var(--surface-2);
}

.item:disabled {
  color: var(--ink-3);
  cursor: default;
}
</style>
