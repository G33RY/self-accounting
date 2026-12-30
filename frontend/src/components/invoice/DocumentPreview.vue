<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { ExternalLink, FileSearch, Minus, Plus, ScanLine } from '@lucide/vue'
import { api, errorMessage, fetchBlob, unwrap } from '@/api/client'
import type { Document } from '@/api/types'
import { t } from '@/i18n'
import { paths } from '@/lib/paths'

/**
 * The invoice's original file next to the form. PDFs are drawn page by page with pdf.js into
 * images, because phones do not show PDFs inside a page and the API forbids framing anyway. The
 * view zooms with a pinch, Ctrl + wheel (a trackpad pinch) or the buttons; one finger scrolls.
 */
const props = defineProps<{ documentId: string | null | undefined }>()

const MAX_PAGES = 30
const MIN_ZOOM = 1
const MAX_ZOOM = 5
// The smallest canvas the major browsers can draw (iOS Safari's area, 32,767 pixels a side elsewhere):
// a long receipt drawn larger comes out blank, or never comes out at all.
const MAX_CANVAS_PIXELS = 16_777_216
const MAX_CANVAS_SIDE = 32_767
// pdf.js gives no time limit of its own; a draw that stalls must not leave the preview loading forever.
const RENDER_TIME_LIMIT_MS = 60_000

/** The browser drew the page but cannot turn it into an image (it is too large for its canvas). */
class PageTooLarge extends Error {}
/** Drawing the file took longer than RENDER_TIME_LIMIT_MS. */
class RenderTimedOut extends Error {}

const doc = shallowRef<Document | null>(null)
const pages = ref<string[]>([])
const state = ref<'idle' | 'loading' | 'ready' | 'failed' | 'unreadable' | 'unsupported' | 'tooLarge' | 'timedOut'>('idle')
const error = ref<string | null>(null)
const zoom = ref(1)
const viewport = ref<HTMLElement>()
let generation = 0

const fileUrl = computed(() => (props.documentId ? `/api/v1/documents/${props.documentId}/file` : null))

function release() {
  for (const url of pages.value) URL.revokeObjectURL(url)
  pages.value = []
}

/** The scale that draws a page at `targetWidth`, or smaller when that canvas would be beyond what browsers draw. */
function drawScale(width: number, height: number, targetWidth: number): number {
  return Math.min(targetWidth / width, Math.sqrt(MAX_CANVAS_PIXELS / (width * height)), MAX_CANVAS_SIDE / Math.max(width, height))
}

async function renderPdf(blob: Blob, mine: number, signal: AbortSignal): Promise<string[]> {
  const [pdfjs, worker] = await Promise.all([import('pdfjs-dist'), import('pdfjs-dist/build/pdf.worker.min.mjs?worker&url')])
  pdfjs.GlobalWorkerOptions.workerSrc = worker.default
  const task = pdfjs.getDocument({ data: new Uint8Array(await blob.arrayBuffer()) })
  const urls: string[] = []
  try {
    const pdf = await task.promise
    // Sharp enough to read small print at a few times zoom, without huge canvases on a phone.
    const targetWidth = Math.min(2400, Math.max(1200, (viewport.value?.clientWidth ?? 600) * (window.devicePixelRatio || 1) * 2))
    for (let n = 1; n <= Math.min(pdf.numPages, MAX_PAGES); n++) {
      if (mine !== generation || signal.aborted) break
      const page = await pdf.getPage(n)
      const base = page.getViewport({ scale: 1 })
      const view = page.getViewport({ scale: drawScale(base.width, base.height, targetWidth) })
      const canvas = document.createElement('canvas')
      canvas.width = Math.floor(view.width)
      canvas.height = Math.floor(view.height)
      await page.render({ canvas, viewport: view }).promise
      const png = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'))
      page.cleanup()
      if (!png) throw new PageTooLarge()
      urls.push(URL.createObjectURL(png))
    }
  } catch (e) {
    for (const url of urls) URL.revokeObjectURL(url)
    throw e
  } finally {
    void task.destroy()
  }
  return urls
}

/** Draws the PDF, giving up after RENDER_TIME_LIMIT_MS; giving up stops pdf.js too. */
async function renderPdfInTime(blob: Blob, mine: number): Promise<string[]> {
  const stop = new AbortController()
  let timer: ReturnType<typeof setTimeout> | undefined
  const timedOut = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      stop.abort()
      reject(new RenderTimedOut())
    }, RENDER_TIME_LIMIT_MS)
  })
  const drawing = renderPdf(blob, mine, stop.signal)
  // A draw that ends after the time limit has nobody waiting for it: free its pages.
  drawing.then((urls) => stop.signal.aborted && urls.forEach((url) => URL.revokeObjectURL(url))).catch(() => undefined)
  try {
    return await Promise.race([drawing, timedOut])
  } finally {
    clearTimeout(timer)
  }
}

async function load() {
  const mine = ++generation
  release()
  doc.value = null
  error.value = null
  zoom.value = 1
  if (!props.documentId) {
    state.value = 'idle'
    return
  }
  state.value = 'loading'
  try {
    const meta = await unwrap(api.GET('/api/v1/documents/{id}', { params: { path: { id: props.documentId } } }))
    if (mine !== generation) return
    doc.value = meta
    const pdf = meta.mimeType === 'application/pdf'
    const image = meta.mimeType.startsWith('image/') && meta.mimeType !== 'image/heic'
    if (!pdf && !image) {
      state.value = 'unsupported'
      return
    }
    const blob = await fetchBlob(`/api/v1/documents/${props.documentId}/file`)
    let urls: string[]
    try {
      urls = pdf ? await renderPdfInTime(blob, mine) : [URL.createObjectURL(blob)]
    } catch (e) {
      if (mine !== generation) return
      if (e instanceof PageTooLarge) state.value = 'tooLarge'
      else if (e instanceof RenderTimedOut) state.value = 'timedOut'
      // The file arrived but the PDF reader cannot draw it (damaged, or not a PDF); its own message is English only.
      else state.value = 'unreadable'
      return
    }
    if (mine !== generation) {
      for (const url of urls) URL.revokeObjectURL(url)
      return
    }
    pages.value = urls
    state.value = 'ready'
  } catch (e) {
    if (mine !== generation) return
    error.value = errorMessage(e)
    state.value = 'failed'
  }
}

watch(() => props.documentId, load, { immediate: true })
onBeforeUnmount(() => {
  generation++
  release()
})

const clamp = (z: number) => Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, z))

/** Zooms around a point of the viewport (its centre by default) so that point stays put. */
function zoomTo(next: number, cx?: number, cy?: number) {
  const el = viewport.value
  const target = clamp(next)
  if (!el || target === zoom.value) return
  const x = cx ?? el.clientWidth / 2
  const y = cy ?? el.clientHeight / 2
  const ratio = target / zoom.value
  const contentX = el.scrollLeft + x
  const contentY = el.scrollTop + y
  zoom.value = target
  void nextTick(() => {
    el.scrollLeft = contentX * ratio - x
    el.scrollTop = contentY * ratio - y
  })
}

const pointers = new Map<number, { x: number; y: number }>()
let pinchStart: { distance: number; zoom: number } | null = null

function distance(): number {
  const [a, b] = [...pointers.values()]
  return a && b ? Math.hypot(a.x - b.x, a.y - b.y) : 0
}

function onPointerDown(e: PointerEvent) {
  if (e.pointerType !== 'touch') return
  pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
  if (pointers.size === 2) pinchStart = { distance: distance(), zoom: zoom.value }
}

function onPointerMove(e: PointerEvent) {
  if (!pointers.has(e.pointerId)) return
  pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
  if (pinchStart && pointers.size === 2 && pinchStart.distance > 0 && viewport.value) {
    const [a, b] = [...pointers.values()]
    const rect = viewport.value.getBoundingClientRect()
    const cx = ((a?.x ?? 0) + (b?.x ?? 0)) / 2 - rect.left
    const cy = ((a?.y ?? 0) + (b?.y ?? 0)) / 2 - rect.top
    zoomTo(pinchStart.zoom * (distance() / pinchStart.distance), cx, cy)
  }
}

function onPointerUp(e: PointerEvent) {
  pointers.delete(e.pointerId)
  if (pointers.size < 2) pinchStart = null
}

function onWheel(e: WheelEvent) {
  if (!e.ctrlKey || !viewport.value) return
  e.preventDefault()
  const rect = viewport.value.getBoundingClientRect()
  zoomTo(zoom.value * Math.exp(-e.deltaY / 200), e.clientX - rect.left, e.clientY - rect.top)
}

const zoomPercent = computed(() => Math.round(zoom.value * 100))
</script>

<template>
  <div class="preview">
    <div v-if="!documentId" class="empty small secondary">
      <FileSearch :size="20" aria-hidden="true" />
      <p>{{ t('invoice.preview.none') }}</p>
    </div>

    <template v-else>
      <div class="toolbar">
        <div class="row zoom" role="group" :aria-label="t('invoice.preview.zoomLevel', { percent: zoomPercent })">
          <button type="button" class="btn btn-sm btn-icon" :disabled="state !== 'ready' || zoom <= MIN_ZOOM" :aria-label="t('invoice.preview.zoomOut')" @click="zoomTo(zoom / 1.25)">
            <Minus :size="16" aria-hidden="true" />
          </button>
          <span class="num small level" aria-live="polite">{{ zoomPercent }}%</span>
          <button type="button" class="btn btn-sm btn-icon" :disabled="state !== 'ready' || zoom >= MAX_ZOOM" :aria-label="t('invoice.preview.zoomIn')" @click="zoomTo(zoom * 1.25)">
            <Plus :size="16" aria-hidden="true" />
          </button>
          <button type="button" class="btn btn-sm btn-ghost" :disabled="state !== 'ready' || zoom === 1" @click="zoomTo(1)">
            <ScanLine :size="16" aria-hidden="true" />
            {{ t('invoice.preview.zoomReset') }}
          </button>
        </div>
        <div class="row">
          <RouterLink :to="paths.document(documentId)" class="btn btn-sm btn-ghost">{{ t('invoice.preview.fileDetails') }}</RouterLink>
          <a v-if="fileUrl" :href="fileUrl" target="_blank" rel="noopener" class="btn btn-sm btn-ghost">
            <ExternalLink :size="16" aria-hidden="true" />
            {{ t('invoice.preview.openFile') }}
          </a>
        </div>
      </div>

      <div
        ref="viewport"
        class="viewport"
        tabindex="0"
        :aria-label="doc?.fileName ?? t('invoice.preview.title')"
        :aria-busy="state === 'loading'"
        @pointerdown="onPointerDown"
        @pointermove="onPointerMove"
        @pointerup="onPointerUp"
        @pointercancel="onPointerUp"
        @wheel="onWheel"
      >
        <p v-if="state === 'loading'" class="status small secondary" role="status">{{ t('invoice.preview.loading') }}</p>
        <div v-else-if="state === 'failed'" class="status notice notice-warning" role="alert">
          <p>{{ t('invoice.preview.failed', { error }) }}</p>
        </div>
        <div v-else-if="state === 'tooLarge'" class="status notice notice-warning" role="alert">
          <p>{{ t('invoice.preview.tooLarge') }}</p>
        </div>
        <div v-else-if="state === 'timedOut'" class="status notice notice-warning" role="alert">
          <p>{{ t('invoice.preview.timedOut') }}</p>
        </div>
        <div v-else-if="state === 'unreadable'" class="status notice notice-warning" role="alert">
          <p>{{ t('invoice.preview.unreadable') }}</p>
        </div>
        <p v-else-if="state === 'unsupported'" class="status small secondary">{{ t('invoice.preview.unsupported') }}</p>
        <div v-else-if="state === 'ready'" class="pages" :style="{ width: `${zoomPercent}%` }">
          <img
            v-for="(src, i) in pages"
            :key="src"
            :src="src"
            :alt="pages.length > 1 ? t('invoice.preview.page', { n: i + 1, count: pages.length }) : (doc?.fileName ?? t('invoice.preview.title'))"
            draggable="false"
          />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.preview {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  min-height: 0;
  height: 100%;
}

.empty {
  display: flex;
  gap: var(--s-2);
  align-items: flex-start;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: var(--s-2);
}

.zoom {
  gap: var(--s-1);
}

.level {
  min-width: 3.5em;
  text-align: center;
}

.viewport {
  flex: 1;
  min-height: 18rem;
  max-height: 70dvh;
  overflow: auto;
  border: 1px solid var(--line);
  border-radius: var(--r-2);
  background: var(--surface-3);
  /* One finger scrolls the preview; two fingers zoom it (handled here, not by the page). */
  touch-action: pan-x pan-y;
  overscroll-behavior: contain;
}

.viewport:focus-visible {
  outline: 2px solid var(--focus);
  outline-offset: 2px;
}

.pages {
  display: flex;
  flex-direction: column;
  gap: var(--s-2);
  min-width: 100%;
  padding: var(--s-2);
}

.pages img {
  display: block;
  width: 100%;
  height: auto;
  background: #fff;
  box-shadow: var(--shadow-1);
  user-select: none;
}

.status {
  margin: var(--s-4);
}

@media (min-width: 64rem) {
  .viewport {
    max-height: none;
  }
}
</style>
