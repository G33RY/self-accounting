<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { CircleAlert, RotateCw, WifiOff } from '@lucide/vue'
import AppNav from '@/components/AppNav.vue'
import AsyncState from '@/components/AsyncState.vue'
import ToastRegion from '@/components/ToastRegion.vue'
import { locale, t } from '@/i18n'
import { refreshInbox } from '@/lib/inbox'
import { applyDocumentTitle, pageLoadFailed } from '@/router'

const router = useRouter()
const online = ref(navigator.onLine)
const setOnline = () => (online.value = navigator.onLine)

router.afterEach(() => void refreshInbox())
// The tab title is set on navigation; a language switch renames it in place.
watch(locale, applyDocumentTitle)

/** A page whose code did not arrive is loaded whole again, so the browser fetches the app's current files. */
function reloadFailedPage() {
  if (pageLoadFailed.value) window.location.assign(pageLoadFailed.value)
}

onMounted(() => {
  window.addEventListener('online', setOnline)
  window.addEventListener('offline', setOnline)
})
onUnmounted(() => {
  window.removeEventListener('online', setOnline)
  window.removeEventListener('offline', setOnline)
})
</script>

<template>
  <a href="#main" class="skip">{{ t('common.skipToContent') }}</a>
  <div class="shell">
    <AppNav />
    <main id="main" tabindex="-1">
      <div v-if="!online" class="notice notice-warning offline" role="status">
        <WifiOff :size="18" aria-hidden="true" />
        <p>{{ t('common.offline') }}</p>
      </div>
      <div v-if="pageLoadFailed" class="notice notice-danger page-failed">
        <CircleAlert :size="18" aria-hidden="true" />
        <div class="stack-sm">
          <p role="alert">{{ t('common.pageLoadFailed') }}</p>
          <div>
            <button type="button" class="btn btn-sm" @click="reloadFailedPage">
              <RotateCw :size="16" aria-hidden="true" />
              {{ t('common.retry') }}
            </button>
          </div>
        </div>
      </div>
      <!-- Until the first page's own code has arrived there is nothing to show but that it is loading. -->
      <RouterView v-slot="{ Component }">
        <component :is="Component" v-if="Component" />
        <AsyncState v-else-if="!pageLoadFailed" :loading="true" :error="null" :has-data="false" />
      </RouterView>
    </main>
  </div>
  <ToastRegion />
</template>

<style scoped>
.skip {
  position: absolute;
  z-index: 100;
  left: var(--s-3);
  top: -4rem;
  padding: var(--s-2) var(--s-4);
  border-radius: var(--r-2);
  background: var(--accent);
  color: var(--accent-ink);
  font-weight: 600;
}

.skip:focus {
  top: var(--s-3);
}

.shell {
  min-height: 100dvh;
}

main {
  width: 100%;
  max-width: var(--content);
  margin: 0 auto;
  padding: var(--s-5) var(--s-4) calc(6rem + env(safe-area-inset-bottom));
}

main:focus {
  outline: none;
}

.offline,
.page-failed {
  margin-bottom: var(--s-4);
}

@media (min-width: 40rem) {
  main {
    padding-left: var(--s-5);
    padding-right: var(--s-5);
  }
}

@media (min-width: 60rem) {
  .shell {
    display: grid;
    grid-template-columns: var(--sidebar) 1fr;
  }

  main {
    padding: var(--s-6) var(--s-6) var(--s-7);
  }
}
</style>
