import { ref, watch } from 'vue'

export type ThemeChoice = 'system' | 'light' | 'dark'

function read(): ThemeChoice {
  try {
    const t = localStorage.getItem('theme')
    return t === 'light' || t === 'dark' ? t : 'system'
  } catch {
    // Blocked storage: follow the system theme.
    return 'system'
  }
}

export const theme = ref<ThemeChoice>(read())

watch(theme, (value) => {
  const root = document.documentElement
  if (value === 'system') delete root.dataset.theme
  else root.dataset.theme = value
  try {
    if (value === 'system') localStorage.removeItem('theme')
    else localStorage.setItem('theme', value)
  } catch {
    // The choice still applies for this visit; it just is not remembered.
  }
})
