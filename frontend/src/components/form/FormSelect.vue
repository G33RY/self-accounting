<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Check, ChevronDown } from '@lucide/vue'
import { placePopover } from '@/lib/popover'

/**
 * A select-only combobox (WAI-ARIA APG): a button showing the choice and a listbox under it. Focus
 * stays on the button; arrows move the highlight, Enter/Space choose, Escape closes, typing a letter
 * jumps to the next option starting with it (open or closed, like a native select).
 */
export interface SelectOption {
  value: string
  label: string
  /** A second line under the label, e.g. what a VAT treatment means. */
  hint?: string
}

const props = defineProps<{
  id: string
  modelValue: string
  options: SelectOption[]
  placeholder?: string
  invalid?: boolean
  describedby?: string
  disabled?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

const open = ref(false)
const active = ref(0)
const upward = ref(false)
const root = ref<HTMLElement>()
const trigger = ref<HTMLButtonElement>()
const list = ref<HTMLElement>()
const listId = useId()
const optionId = (i: number) => `${listId}-o${i}`

const selectedIndex = computed(() => props.options.findIndex((o) => o.value === props.modelValue))
const selected = computed(() => props.options[selectedIndex.value])

async function show() {
  if (props.disabled || open.value) return
  active.value = Math.max(0, selectedIndex.value)
  // The list is at most 17rem tall; an option is about 2.75rem, 3.75rem with a hint line.
  const rem = parseFloat(getComputedStyle(document.documentElement).fontSize)
  const height = Math.min(17, props.options.reduce((sum, o) => sum + (o.hint ? 3.75 : 2.75), 0.5))
  if (trigger.value) upward.value = placePopover(trigger.value, { width: 0, height: height * rem }).upward
  open.value = true
  await nextTick()
  scrollActive()
}

function close() {
  open.value = false
}

function choose(i: number) {
  const option = props.options[i]
  if (option) emit('update:modelValue', option.value)
  close()
  trigger.value?.focus()
}

function scrollActive() {
  list.value?.querySelector(`#${CSS.escape(optionId(active.value))}`)?.scrollIntoView({ block: 'nearest' })
}

let typed = ''
let typedAt = 0
function typeahead(char: string): number | null {
  const now = Date.now()
  typed = now - typedAt > 700 ? char : typed + char
  typedAt = now
  const from = open.value ? active.value : Math.max(0, selectedIndex.value)
  const n = props.options.length
  for (let step = typed.length > 1 ? 0 : 1; step <= n; step++) {
    const i = (from + step) % n
    if (props.options[i]?.label.toLocaleLowerCase().startsWith(typed.toLocaleLowerCase())) return i
  }
  return null
}

function onKey(event: KeyboardEvent) {
  const n = props.options.length
  if (!n) return
  if (!open.value) {
    if (['ArrowDown', 'ArrowUp', 'Enter', ' '].includes(event.key)) {
      event.preventDefault()
      void show()
    } else if (event.key.length === 1 && !event.ctrlKey && !event.metaKey && !event.altKey) {
      const i = typeahead(event.key)
      if (i !== null) emit('update:modelValue', props.options[i]?.value ?? '')
    }
    return
  }
  const moves: Record<string, number> = { ArrowDown: active.value + 1, ArrowUp: active.value - 1, Home: 0, End: n - 1, PageDown: active.value + 8, PageUp: active.value - 8 }
  if (event.key in moves) {
    event.preventDefault()
    active.value = Math.min(n - 1, Math.max(0, moves[event.key] ?? 0))
    scrollActive()
  } else if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault()
    choose(active.value)
  } else if (event.key === 'Escape') {
    event.preventDefault()
    event.stopPropagation()
    close()
  } else if (event.key === 'Tab') {
    close()
  } else if (event.key.length === 1 && !event.ctrlKey && !event.metaKey && !event.altKey) {
    const i = typeahead(event.key)
    if (i !== null) {
      active.value = i
      scrollActive()
    }
  }
}

function onOutside(event: PointerEvent) {
  if (!root.value?.contains(event.target as Node)) close()
}

watch(open, (isOpen) => {
  if (isOpen) document.addEventListener('pointerdown', onOutside)
  else document.removeEventListener('pointerdown', onOutside)
})
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))
</script>

<template>
  <div ref="root" class="fselect">
    <button
      :id="props.id"
      ref="trigger"
      type="button"
      role="combobox"
      class="input fselect-trigger"
      aria-haspopup="listbox"
      :aria-expanded="open"
      :aria-controls="listId"
      :aria-activedescendant="open ? optionId(active) : undefined"
      :aria-invalid="props.invalid || undefined"
      :aria-describedby="props.describedby"
      :disabled="props.disabled"
      @click="open ? close() : show()"
      @keydown="onKey"
    >
      <span class="fselect-value" :class="{ placeholder: !selected }">{{ selected?.label ?? props.placeholder ?? '' }}</span>
      <ChevronDown :size="18" class="chev" :class="{ flip: open }" aria-hidden="true" />
    </button>
    <ul v-show="open" :id="listId" ref="list" role="listbox" class="fselect-list" :class="{ upward }" tabindex="-1">
      <li
        v-for="(o, i) in props.options"
        :id="optionId(i)"
        :key="o.value"
        role="option"
        class="fselect-option"
        :class="{ active: i === active }"
        :aria-selected="o.value === props.modelValue"
        @pointerenter="active = i"
        @pointerdown.prevent
        @click="choose(i)"
      >
        <Check :size="16" class="tick" aria-hidden="true" />
        <span class="opt-text">
          <span>{{ o.label }}</span>
          <span v-if="o.hint" class="opt-hint">{{ o.hint }}</span>
        </span>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.fselect {
  position: relative;
  min-width: 0;
}

.fselect-trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--s-2);
  text-align: left;
  cursor: pointer;
}

.fselect-trigger:disabled {
  cursor: default;
  opacity: 0.6;
}

/* A long choice ("Own-right benefit (sick pay, CSED, GYED…)") wraps onto a second line rather than being cut off. */
.fselect-value {
  min-width: 0;
  overflow-wrap: anywhere;
}

.placeholder {
  color: var(--ink-3);
}

.chev {
  flex-shrink: 0;
  color: var(--ink-3);
  transition: transform var(--dur) var(--ease-out);
}

.chev.flip {
  transform: rotate(180deg);
}

.fselect-list {
  position: absolute;
  top: calc(100% + var(--s-1));
  left: 0;
  right: 0;
  z-index: 50;
  min-width: 12rem;
  max-height: 17rem;
  overflow-y: auto;
  padding: var(--s-1);
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface);
  box-shadow: var(--shadow-2);
}

.fselect-list.upward {
  top: auto;
  bottom: calc(100% + var(--s-1));
}

.fselect-option {
  display: flex;
  align-items: flex-start;
  gap: var(--s-2);
  padding: var(--s-2);
  border-radius: var(--r-1);
  list-style: none;
  cursor: pointer;
}

.fselect-option.active {
  background: var(--surface-2);
}

.tick {
  flex-shrink: 0;
  margin-top: 0.15em;
  visibility: hidden;
  color: var(--accent);
}

.fselect-option[aria-selected='true'] .tick {
  visibility: visible;
}

.fselect-option[aria-selected='true'] {
  font-weight: 600;
}

.opt-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.opt-hint {
  font-size: var(--t-xs);
  font-weight: 400;
  color: var(--ink-3);
}
</style>
