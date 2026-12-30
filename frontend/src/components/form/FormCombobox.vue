<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, useId, watch } from 'vue'
import { Check, X } from '@lucide/vue'
import { t, tn } from '@/i18n'
import { belowRoom, placePopover, POPOVER_EDGE } from '@/lib/popover'

/**
 * An editable combobox with list autocomplete (WAI-ARIA APG): a text input that filters a list under
 * it. Focus stays in the input; arrows move the highlight, Enter or a click chooses, Escape closes,
 * Tab leaves. Leaving never chooses a listed option by itself: the input shows the chosen option
 * again. The model is the option's `value` (a code or an id); the input shows its `label`.
 *
 * Static mode filters `options` locally, ignoring case and accents, on the label, the value and the keywords. Async mode calls `load(query, signal)` 200 ms after the last keystroke and aborts the
 * request before it. `allowCustom` lets the owner type a value that is not listed (a foreign VAT rate).
 */
export interface ComboOption {
  value: string
  label: string
  /** A second line under the label. */
  hint?: string
  /** The group's heading; options of one group must be next to each other. */
  group?: string
  /** A command such as "+ New partner", not a result: not counted, and the list still says nothing matches. */
  action?: boolean
  /** More text a search finds the option by, not shown (e.g. an invoice's amounts as digits). */
  keywords?: string
}

const props = withDefaults(
  defineProps<{
    id: string
    modelValue: string
    /** The list (static mode). */
    options?: ComboOption[]
    /** Loads the options for what was typed (async mode); reject to show that loading failed. */
    load?: (query: string, signal: AbortSignal) => Promise<ComboOption[]>
    /** The chosen option's label when it is not among the loaded options (async mode). */
    selectedLabel?: string
    /** The text for a value that is not an option: a typed one, or a saved code the list lacks. */
    labelFor?: (value: string) => string
    /** A typed value that is not listed is accepted as the value. */
    allowCustom?: boolean
    /** What the list says when nothing matches, e.g. "No partner matches". */
    noMatchText?: string
    placeholder?: string
    invalid?: boolean
    describedby?: string
    disabled?: boolean
    inputmode?: 'search' | 'text' | 'numeric' | 'decimal'
    enterkeyhint?: 'search' | 'done' | 'enter'
    /**
     * Always open below the input, scrolling the page up to make room, for a list whose fields above
     * stay in use while it is open (opened upward, it would cover them).
     */
    openBelow?: boolean
  }>(),
  {
    options: undefined,
    load: undefined,
    selectedLabel: undefined,
    labelFor: undefined,
    noMatchText: undefined,
    placeholder: undefined,
    describedby: undefined,
    inputmode: 'search',
    enterkeyhint: 'search',
  },
)
const emit = defineEmits<{ 'update:modelValue': [value: string]; select: [option: ComboOption] }>()

const DEBOUNCE_MS = 200
/** Rendering every settlement at once would be slow on a phone; typing narrows the rest. */
const MAX_SHOWN = 200

const input = ref<HTMLInputElement>()
const root = ref<HTMLElement>()
const list = ref<HTMLElement>()
const listId = useId()
const optionId = (i: number) => `${listId}-o${i}`

const open = ref(false)
const active = ref(-1)
const upward = ref(false)
const room = ref<number | null>(null)
/** What the input shows. */
const text = ref('')
/** The owner typed since the last choice: the text is a search, not the chosen option's label. */
const editing = ref(false)

const loaded = ref<ComboOption[]>([])
const loadingAsync = ref(false)
const loadFailed = ref(false)

const normalise = (s: string) => s.normalize('NFD').replace(/\p{M}/gu, '').toLocaleLowerCase()

function labelOf(value: string): string {
  const listed = (props.load ? loaded.value : props.options)?.find((o) => o.value === value)
  if (listed) return listed.label
  if (!value) return ''
  if (props.selectedLabel !== undefined) return props.selectedLabel
  return props.labelFor ? props.labelFor(value) : value
}

watch(
  () => [props.modelValue, props.options, props.selectedLabel] as const,
  () => {
    if (!editing.value) text.value = labelOf(props.modelValue)
  },
  { immediate: true },
)

const query = computed(() => (editing.value ? text.value.trim() : ''))

/** The matching options, grouped as given; within a group, labels starting with the query come first. */
const matches = computed<ComboOption[]>(() => {
  if (props.load) return loaded.value
  const all = props.options ?? []
  const tokens = normalise(query.value).split(/\s+/).filter(Boolean)
  if (!tokens.length) return all
  const q = normalise(query.value)
  const groups = new Map<string | undefined, number>()
  const found = all
    .filter((o) => {
      const hay = normalise(`${o.label} ${o.value} ${o.keywords ?? ''}`)
      return tokens.every((token) => hay.includes(token))
    })
    .map((o, i) => {
      if (!groups.has(o.group)) groups.set(o.group, groups.size)
      const first = normalise(o.label).startsWith(q) || normalise(o.value) === q ? 0 : 1
      return { o, i, group: groups.get(o.group) ?? 0, first }
    })
  return found.sort((a, b) => a.group - b.group || a.first - b.first || a.i - b.i).map((x) => x.o)
})

/** The typed value, offered last when custom values are allowed and no option has that label or value. */
const customOption = computed<ComboOption | null>(() => {
  const typed = query.value
  if (!props.allowCustom || !typed) return null
  const n = normalise(typed)
  if (matches.value.some((o) => normalise(o.label) === n || normalise(o.value) === n)) return null
  return { value: typed, label: t('form.combobox.useTyped', { value: typed }) }
})

/**
 * The options rendered: at most MAX_SHOWN. Before anything is typed the slice holds the chosen option
 * (a town deep in the list opens on that town); a search shows its best matches first.
 */
const shown = computed(() => {
  const all = matches.value
  const chosen = editing.value ? -1 : all.findIndex((o) => o.value === props.modelValue)
  const start = chosen < MAX_SHOWN ? 0 : Math.min(chosen - MAX_SHOWN / 2, all.length - MAX_SHOWN)
  const slice = all.slice(start, start + MAX_SHOWN)
  return customOption.value ? [...slice, customOption.value] : slice
})
const hiddenCount = computed(() => Math.max(0, matches.value.length - MAX_SHOWN))
/** The results shown, leaving out commands. */
const hasResults = computed(() => shown.value.some((o) => !o.action))

/** Consecutive options of one group, each with its flat index (for ids and the highlight). */
const runs = computed(() => {
  const out: { group?: string; items: { o: ComboOption; i: number }[] }[] = []
  shown.value.forEach((o, i) => {
    const last = out[out.length - 1]
    if (last && last.group === o.group) last.items.push({ o, i })
    else out.push({ group: o.group, items: [{ o, i }] })
  })
  return out
})


/** Read out by screen readers as the list changes; also shown in the list when there is nothing to choose. */
const status = computed(() => {
  if (!open.value) return ''
  if (loadingAsync.value || searchWaiting.value) return t('form.combobox.loading')
  if (loadFailed.value) return t('form.combobox.loadFailed')
  if (!hasResults.value) return props.noMatchText ?? t('form.combobox.noMatch')
  return editing.value ? tn('form.combobox.results', matches.value.filter((o) => !o.action).length) : ''
})

watch(shown, () => {
  if (!open.value) return
  active.value = shown.value.length ? 0 : -1
  scrollActive()
})

// ---- async loading -------------------------------------------------------------------------------

let timer: ReturnType<typeof setTimeout> | undefined
let controller: AbortController | undefined
/** A typed search waiting out the debounce: the list says loading, not "no match", meanwhile. */
const searchWaiting = ref(false)

function scheduleLoad() {
  if (!props.load) return
  clearTimeout(timer)
  searchWaiting.value = true
  timer = setTimeout(() => {
    searchWaiting.value = false
    void runLoad(query.value)
  }, DEBOUNCE_MS)
}

async function runLoad(q: string) {
  const load = props.load
  if (!load) return
  controller?.abort()
  const mine = new AbortController()
  controller = mine
  loadingAsync.value = true
  loadFailed.value = false
  try {
    const result = await load(q, mine.signal)
    if (!mine.signal.aborted) loaded.value = result
  } catch (e) {
    if (!mine.signal.aborted) {
      loaded.value = []
      loadFailed.value = true
      // The list says loading failed; the console keeps the cause for whoever debugs it.
      console.warn('Combobox options failed to load', e)
    }
  } finally {
    if (controller === mine) loadingAsync.value = false
  }
}

onBeforeUnmount(() => {
  clearTimeout(timer)
  controller?.abort()
})

// ---- open, close, choose ------------------------------------------------------------------------

async function show() {
  if (props.disabled || open.value) return
  if (input.value) {
    const rem = parseFloat(getComputedStyle(document.documentElement).fontSize) || 16
    const size = { width: 0, height: 17 * rem }
    let place = placePopover(input.value, size)
    if (props.openBelow && place.upward) {
      // Scroll just enough for the list to fit below, keeping the input itself on screen.
      const { top } = input.value.getBoundingClientRect()
      const shortfall = size.height - belowRoom(input.value)
      window.scrollBy({ top: Math.max(0, Math.min(shortfall, top - POPOVER_EDGE)), behavior: 'instant' })
      place = { ...placePopover(input.value, size), upward: false }
      place.room = belowRoom(input.value)
    }
    upward.value = place.upward
    room.value = place.room
  }
  open.value = true
  if (props.load && !loaded.value.length && !loadingAsync.value) scheduleLoad()
  const selected = shown.value.findIndex((o) => o.value === props.modelValue)
  active.value = selected >= 0 ? selected : shown.value.length ? 0 : -1
  await nextTick()
  scrollActive()
}

function close() {
  open.value = false
  active.value = -1
}

/** Shows the chosen option again and forgets what was typed. */
function revert() {
  editing.value = false
  text.value = labelOf(props.modelValue)
}

function choose(option: ComboOption) {
  const custom = option === customOption.value
  editing.value = false
  text.value = custom ? (props.labelFor ? props.labelFor(option.value) : option.value) : option.label
  emit('update:modelValue', option.value)
  emit('select', custom ? { value: option.value, label: text.value } : option)
  close()
}

/** Leaving with typed text: a custom value is kept (it is the value, not a choice); anything else reverts. */
function commitTyped() {
  if (!editing.value) return
  if (!props.allowCustom) return revert()
  const typed = text.value.trim()
  if (!typed) {
    editing.value = false
    emit('update:modelValue', '')
    return
  }
  const n = normalise(typed)
  const listed = (props.options ?? []).find((o) => normalise(o.label) === n || normalise(o.value) === n)
  choose(listed ?? { value: typed, label: typed })
}

function clear() {
  editing.value = false
  text.value = ''
  emit('update:modelValue', '')
  close()
  input.value?.focus()
}

function scrollActive() {
  if (active.value < 0) return
  void nextTick(() => list.value?.querySelector(`#${CSS.escape(optionId(active.value))}`)?.scrollIntoView({ block: 'nearest' }))
}

function onInput(event: Event) {
  text.value = (event.target as HTMLInputElement).value
  editing.value = true
  loadFailed.value = false
  scheduleLoad()
  void show()
}

function onKey(event: KeyboardEvent) {
  const n = shown.value.length
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault()
    if (!open.value) return void show()
    if (!n) return
    active.value = event.key === 'ArrowDown' ? Math.min(n - 1, active.value + 1) : Math.max(0, active.value - 1)
    scrollActive()
  } else if ((event.key === 'PageDown' || event.key === 'PageUp') && open.value && n) {
    event.preventDefault()
    active.value = Math.min(n - 1, Math.max(0, active.value + (event.key === 'PageDown' ? 8 : -8)))
    scrollActive()
  } else if (event.key === 'Enter') {
    if (open.value) {
      event.preventDefault()
      const option = shown.value[active.value]
      if (option) choose(option)
    } else if (editing.value) {
      event.preventDefault()
      commitTyped()
    }
  } else if (event.key === 'Escape') {
    if (open.value) {
      event.preventDefault()
      event.stopPropagation()
      close()
    } else if (editing.value) {
      event.preventDefault()
      revert()
    }
  } else if (event.key === 'Tab') {
    close()
  }
}

function onBlur() {
  close()
  commitTyped()
}

function onOutside(event: PointerEvent) {
  if (!root.value?.contains(event.target as Node)) close()
}

watch(open, (isOpen) => {
  if (isOpen) document.addEventListener('pointerdown', onOutside)
  else document.removeEventListener('pointerdown', onOutside)
})
onBeforeUnmount(() => document.removeEventListener('pointerdown', onOutside))

const listStyle = computed(() => (room.value ? { maxHeight: `min(17rem, ${Math.max(room.value, 120)}px)` } : undefined))
</script>

<template>
  <div ref="root" class="fcombo">
    <input
      :id="props.id"
      ref="input"
      type="text"
      role="combobox"
      class="input fcombo-input"
      :class="{ clearable: props.modelValue && !props.disabled }"
      aria-autocomplete="list"
      :aria-expanded="open"
      :aria-controls="listId"
      :aria-activedescendant="open && active >= 0 ? optionId(active) : undefined"
      :aria-invalid="props.invalid || undefined"
      :aria-describedby="props.describedby"
      :aria-busy="loadingAsync || undefined"
      :value="text"
      :placeholder="props.placeholder"
      :disabled="props.disabled"
      :inputmode="props.inputmode"
      :enterkeyhint="props.enterkeyhint"
      autocomplete="off"
      autocapitalize="off"
      spellcheck="false"
      @input="onInput"
      @keydown="onKey"
      @click="show()"
      @focus="input?.select()"
      @blur="onBlur"
    />
    <button v-if="props.modelValue && !props.disabled" type="button" class="fcombo-clear" :aria-label="t('form.combobox.clear')" :title="t('form.combobox.clear')" @pointerdown.prevent @click="clear">
      <X :size="16" aria-hidden="true" />
    </button>
    <span role="status" class="sr-only">{{ status }}</span>
    <div v-show="open" class="fcombo-pop" :class="{ upward }" :style="listStyle">
      <div :id="listId" ref="list" role="listbox" class="fcombo-list" :aria-busy="loadingAsync || undefined" :aria-labelledby="`${props.id}-label`">
        <ul
          v-for="(run, r) in runs"
          :key="`${run.group ?? ''}-${r}`"
          :role="run.group ? 'group' : 'presentation'"
          :aria-labelledby="run.group ? `${listId}-g${r}` : undefined"
          class="fcombo-run"
        >
          <li v-if="run.group" :id="`${listId}-g${r}`" role="presentation" class="fcombo-group">{{ run.group }}</li>
          <li
            v-for="{ o, i } in run.items"
            :id="optionId(i)"
            :key="`${o.value}-${i}`"
            role="option"
            class="fcombo-option"
            :class="{ active: i === active }"
            :aria-selected="o.value === props.modelValue"
            @pointerenter="active = i"
            @pointerdown.prevent
            @click="choose(o)"
          >
            <Check :size="16" class="tick" aria-hidden="true" />
            <span class="opt-text">
              <span class="opt-label">{{ o.label }}</span>
              <span v-if="o.hint" class="opt-hint">{{ o.hint }}</span>
            </span>
          </li>
        </ul>
      </div>
      <p v-if="!hasResults && status" class="fcombo-note" aria-hidden="true">{{ status }}</p>
      <p v-else-if="hiddenCount" class="fcombo-note" aria-hidden="true">{{ t('form.combobox.narrow', { shown: MAX_SHOWN, count: matches.length }) }}</p>
    </div>
  </div>
</template>

<style scoped>
.fcombo {
  position: relative;
  min-width: 0;
}

.fcombo-input {
  width: 100%;
  text-overflow: ellipsis;
}

.fcombo-input.clearable {
  padding-right: var(--touch);
}

.fcombo-clear {
  position: absolute;
  top: 0;
  right: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--touch);
  height: 100%;
  min-height: var(--touch);
  padding: 0;
  border: 0;
  background: none;
  color: var(--ink-3);
  cursor: pointer;
}

.fcombo-clear:hover {
  color: var(--ink);
}

.fcombo-pop {
  position: absolute;
  top: calc(100% + var(--s-1));
  left: 0;
  right: 0;
  z-index: 50;
  display: flex;
  flex-direction: column;
  min-width: min(16rem, calc(100vw - 2 * var(--s-4)));
  max-height: 17rem;
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface);
  box-shadow: var(--shadow-2);
}

.fcombo-pop.upward {
  top: auto;
  bottom: calc(100% + var(--s-1));
}

.fcombo-list {
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: var(--s-1);
}

.fcombo-run {
  margin: 0;
  padding: 0;
}

.fcombo-group {
  position: sticky;
  top: calc(-1 * var(--s-1));
  padding: var(--s-2) var(--s-2) var(--s-1);
  background: var(--surface);
  color: var(--ink-3);
  font-size: var(--t-xs);
  font-weight: 600;
  list-style: none;
  text-transform: uppercase;
  letter-spacing: 0.04em;
}

.fcombo-option {
  display: flex;
  align-items: center;
  gap: var(--s-2);
  min-height: var(--touch);
  padding: var(--s-1) var(--s-2);
  border-radius: var(--r-1);
  list-style: none;
  cursor: pointer;
}

.fcombo-option.active {
  background: var(--surface-2);
}

.tick {
  flex-shrink: 0;
  visibility: hidden;
  color: var(--accent);
}

.fcombo-option[aria-selected='true'] .tick {
  visibility: visible;
}

.fcombo-option[aria-selected='true'] {
  font-weight: 600;
}

.opt-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
  overflow-wrap: anywhere;
}

.opt-hint {
  font-size: var(--t-xs);
  font-weight: 400;
  color: var(--ink-3);
}

.fcombo-note {
  padding: var(--s-2) var(--s-3);
  border-top: 1px solid var(--line);
  color: var(--ink-3);
  font-size: var(--t-sm);
}

.fcombo-list:empty + .fcombo-note {
  border-top: 0;
}
</style>
