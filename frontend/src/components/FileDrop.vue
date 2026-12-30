<script setup lang="ts">
import { ref, useId } from 'vue'
import { Camera, FileUp } from '@lucide/vue'
import { t } from '@/i18n'

/**
 * Drag & drop, file picker and (on phones) the camera, all emitting the same list of files.
 * The drop zone is a convenience for desktop; the buttons are the accessible path everywhere.
 */
const props = withDefaults(
  defineProps<{
    accept: string
    multiple?: boolean
    camera?: boolean
    disabled?: boolean
    title?: string
    hint?: string
  }>(),
  { multiple: true, camera: true, disabled: false, title: undefined, hint: '' },
)

const emit = defineEmits<{ files: [files: File[]] }>()

const dragging = ref(false)
const picker = ref<HTMLInputElement>()
const cameraInput = ref<HTMLInputElement>()
const hintId = useId()
let depth = 0

function pick(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (files.length) emit('files', files)
}

function onDragEnter(e: DragEvent) {
  if (props.disabled || !e.dataTransfer?.types.includes('Files')) return
  depth++
  dragging.value = true
}

function onDragLeave() {
  depth = Math.max(0, depth - 1)
  if (depth === 0) dragging.value = false
}

function onDrop(e: DragEvent) {
  depth = 0
  dragging.value = false
  if (props.disabled) return
  const files = Array.from(e.dataTransfer?.files ?? [])
  if (files.length) emit('files', props.multiple ? files : files.slice(0, 1))
}
</script>

<template>
  <div
    class="drop"
    :class="{ dragging, disabled }"
    @dragenter.prevent="onDragEnter"
    @dragover.prevent
    @dragleave.prevent="onDragLeave"
    @drop.prevent="onDrop"
  >
    <FileUp :size="28" class="drop-icon" aria-hidden="true" />
    <p class="drop-title">{{ title ?? t('common.fileDrop.title') }}</p>
    <p :id="hintId" class="hint">{{ hint }}</p>
    <div class="drop-actions">
      <button type="button" class="btn btn-primary" :disabled="disabled" :aria-describedby="hintId" @click="picker?.click()">
        <FileUp :size="18" aria-hidden="true" />
        {{ t('common.fileDrop.choose') }}
      </button>
      <button v-if="camera" type="button" class="btn camera" :disabled="disabled" @click="cameraInput?.click()">
        <Camera :size="18" aria-hidden="true" />
        {{ t('common.fileDrop.photo') }}
      </button>
    </div>
    <input ref="picker" type="file" class="sr-only" tabindex="-1" aria-hidden="true" :accept="accept" :multiple="multiple" @change="pick" />
    <input v-if="camera" ref="cameraInput" type="file" class="sr-only" tabindex="-1" aria-hidden="true" accept="image/*" capture="environment" @change="pick" />
  </div>
</template>

<style scoped>
.drop {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--s-2);
  padding: var(--s-6) var(--s-4);
  border: 1.5px dashed var(--line-strong);
  border-radius: var(--r-3);
  background: var(--surface);
  text-align: center;
  transition:
    border-color var(--dur) var(--ease-out),
    background-color var(--dur) var(--ease-out);
}

.drop.dragging {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.drop.disabled {
  opacity: 0.7;
}

.drop-icon {
  color: var(--accent);
}

.drop-title {
  font-weight: 600;
}

.drop-actions {
  display: flex;
  gap: var(--s-2);
  flex-wrap: wrap;
  justify-content: center;
  margin-top: var(--s-2);
}

/* Desktops rarely have a useful rear camera; the picker covers them. */
@media (pointer: fine) {
  .camera {
    display: none;
  }
}
</style>
