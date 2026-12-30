/**
 * Bars fixed or stuck to the bottom of the screen (the phone tab bar, the invoice action bar) carry
 * `data-bottom-bar`. A bar covers the screen from its top down when it touches the bottom edge or
 * rests on a bar that does, so the invoice action bar stuck above the tab bar counts too.
 */
const TOUCHING = 2

/** How many pixels at the bottom of the layout viewport the bottom bars cover. */
export function bottomCovered(): number {
  const height = window.innerHeight
  const bars = [...document.querySelectorAll<HTMLElement>('[data-bottom-bar]')]
    .map((bar) => bar.getBoundingClientRect())
    .filter((rect) => rect.height > 0 && rect.top < height)
    .sort((a, b) => b.bottom - a.bottom)
  let covered = 0
  for (const rect of bars) if (rect.bottom >= height - covered - TOUCHING) covered = Math.max(covered, height - rect.top)
  return covered
}
