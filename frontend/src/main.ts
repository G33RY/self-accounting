import { createApp } from 'vue'
import { registerSW } from 'virtual:pwa-register'
import App from './App.vue'
import { router } from './router'
import { applyDocumentLocale, i18n } from './i18n'
import { adoptServerLanguage } from './lib/language'
import './styles/tokens.css'
import './styles/base.css'

applyDocumentLocale()
createApp(App).use(i18n).use(router).mount('#app')
adoptServerLanguage().catch((e: unknown) => {
  // Offline or signed out: the app stays in the default language until the owner picks one.
  console.warn('Could not read the language setting', e)
})

// The service worker precaches the shell and receives files from the share sheet.
if ('serviceWorker' in navigator && import.meta.env.PROD) {
  registerSW({ immediate: true })
}
