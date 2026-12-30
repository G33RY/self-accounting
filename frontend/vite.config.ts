/// <reference types="vitest/config" />
import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { VitePWA } from 'vite-plugin-pwa'
import { devToken } from './dev-token'

// In development the API runs separately (the `local` profile); point VITE_API_TARGET at it (default:
// the backend's 8080). devToken signs every proxied request in, as Cloudflare Access does in production.
const apiTarget = process.env.VITE_API_TARGET ?? 'http://localhost:8080'

export default defineConfig({
  plugins: [
    vue(),
    devToken(apiTarget),
    VitePWA({
      strategies: 'injectManifest',
      srcDir: 'src',
      filename: 'sw.ts',
      registerType: 'autoUpdate',
      injectRegister: false,
      injectManifest: {
        globPatterns: ['**/*.{js,css,html,svg,png,woff2}'],
        // pdf.js (about 1.7 MB with its worker) only runs on the invoice review page, which needs the
        // network for the document anyway; it is fetched on first use instead of on every install.
        globIgnores: ['**/pdf-*.js', '**/pdf.worker*'],
      },
      manifest: {
        id: '/',
        name: 'Self-accounting',
        short_name: 'Self-accounting',
        description: 'Invoices, tax returns and deadlines in one place.',
        lang: 'en',
        dir: 'ltr',
        start_url: '/',
        scope: '/',
        display: 'standalone',
        background_color: '#f6f5f1',
        theme_color: '#1f5c47',
        icons: [
          { src: '/pwa-192.png', sizes: '192x192', type: 'image/png' },
          { src: '/pwa-512.png', sizes: '512x512', type: 'image/png' },
          { src: '/pwa-maskable-512.png', sizes: '512x512', type: 'image/png', purpose: 'maskable' },
        ],
        // The phone's share sheet posts the shared files here; the service worker keeps them and
        // opens the upload page, which sends them to /api/v1/documents (see src/sw.ts).
        share_target: {
          action: '/share',
          method: 'POST',
          enctype: 'multipart/form-data',
          params: {
            title: 'title',
            text: 'text',
            url: 'url',
            files: [
              {
                name: 'files',
                accept: ['application/pdf', 'image/*', 'application/xml', 'text/xml', '.pdf', '.jpg', '.jpeg', '.png', '.heic', '.webp', '.xml'],
              },
            ],
          },
        },
      },
    }),
  ],
  resolve: {
    alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
  },
  server: {
    proxy: { '/api': { target: apiTarget } },
  },
  build: { target: 'es2022', sourcemap: true },
  test: {
    environment: 'jsdom',
    // Each spec file still runs in its own fresh VM context; the pool only spares a new worker and a
    // new jsdom per file, which took more than half of the run.
    pool: 'vmThreads',
    globals: true,
    include: ['src/**/*.spec.ts', 'dev-token.spec.ts'],
    restoreMocks: true,
  },
})
