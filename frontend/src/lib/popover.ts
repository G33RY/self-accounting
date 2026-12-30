import { bottomCovered } from './bottom-bars'

/**
 * Where a popover (a list, a calendar) fits next to its anchor. The space the bottom bars cover
 * (`bottom-bars.ts`) does not count, so a popover near them opens upwards instead of sliding under
 * them. The visible height is the visual viewport's, so a phone's on-screen keyboard counts as
 * covered too.
 */
const EDGE = 8
/** The gap a popover keeps to the screen's edges. */
export const POPOVER_EDGE = EDGE

function visibleHeight(): number {
  return window.visualViewport?.height ?? window.innerHeight
}

/** The pixels free below [anchor], above the bottom bars and the on-screen keyboard. */
export function belowRoom(anchor: HTMLElement): number {
  const bottom = Math.min(visibleHeight(), window.innerHeight - bottomCovered())
  return Math.max(0, bottom - anchor.getBoundingClientRect().bottom - EDGE)
}

/**
 * `upward`: open above the anchor. `shift`: pixels to move the popover sideways from its CSS place
 * (aligned to the anchor's `align` edge) so it stays `EDGE` pixels inside the screen. `room`: the
 * pixels free on the chosen side, for a popover that can shrink to fit.
 */
export function placePopover(
  anchor: HTMLElement,
  size: { width: number; height: number },
  align: 'start' | 'end' = 'start',
): { upward: boolean; shift: number; room: number } {
  const rect = anchor.getBoundingClientRect()
  const below = belowRoom(anchor) + EDGE
  const upward = below < size.height + EDGE && rect.top > below
  const left = align === 'start' ? rect.left : rect.right - size.width
  const maxLeft = window.innerWidth - EDGE - size.width
  const shift = left < EDGE ? EDGE - left : left > maxLeft ? Math.max(EDGE - left, maxLeft - left) : 0
  return { upward, shift, room: Math.max(0, (upward ? rect.top : below) - EDGE) }
}
