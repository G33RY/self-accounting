import { ref } from 'vue'

export interface Toast {
  id: number
  message: string
  tone: 'success' | 'danger' | 'info'
}

/**
 * Short confirmations ("Megjelölve fizetettként"). Never the only place an error is shown. One at a
 * time: a new note takes the last one's place, so notes never pile up over the page on a phone.
 */
export const toasts = ref<Toast[]>([])
let nextId = 1

export function toast(message: string, tone: Toast['tone'] = 'success', ms = 4000): void {
  const id = nextId++
  toasts.value = [{ id, message, tone }]
  window.setTimeout(() => dismissToast(id), ms)
}

export function dismissToast(id: number): void {
  toasts.value = toasts.value.filter((t) => t.id !== id)
}
