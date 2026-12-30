// Renders the PWA icons from public/favicon.svg: node scripts/icons.mjs public/favicon.svg public
import { chromium } from '@playwright/test'
import { readFileSync } from 'node:fs'
const [svgPath, outDir] = process.argv.slice(2)
const svg = readFileSync(svgPath, 'utf8')
// System Chrome; set PW_CHANNEL= (empty) to use Playwright's own Chromium.
const browser = await chromium.launch({ channel: process.env.PW_CHANNEL ?? 'chrome' })
const page = await browser.newPage()
async function render(size, file, pad = 0, bg = 'transparent') {
  await page.setViewportSize({ width: size, height: size })
  const inner = size - pad * 2
  await page.setContent(`<html><body style="margin:0;background:${bg}"><div style="width:${size}px;height:${size}px;display:grid;place-items:center">${svg.replace('<svg', `<svg width="${inner}" height="${inner}"`)}</div></body></html>`)
  await page.screenshot({ path: `${outDir}/${file}`, omitBackground: bg === 'transparent' })
}
await render(192, 'pwa-192.png')
await render(512, 'pwa-512.png')
await render(180, 'apple-touch-icon.png', 0, '#1f5c47')
// Maskable: the safe zone is the inner 80%; fill the rest with the brand colour.
await render(512, 'pwa-maskable-512.png', 56, '#1f5c47')
await browser.close()
