import { useEffect, useRef, useState } from 'react'

/** The width of a faded edge, which the chosen item is kept clear of. */
const FADE_PX = 40

/**
 * A row that scrolls sideways with no visible scroll bar (the tab rows' behaviour, for a row that is not one): the
 * edge that hides items fades, and the row scrolls so that the chosen item is whole and clear of the fade, again
 * whenever an item changes width (a late font, a count in a label). Only the row scrolls, never the page.
 *
 * @param chosen the selector of the chosen item inside the row
 * @param watch a value that changes when the chosen item or the number of items does
 * @returns the row's `ref` and the classes that hide its scroll bar and fade its edges
 */
export function useEdgeFade<T extends HTMLElement>(chosen: string, watch: string) {
  const ref = useRef<T>(null)
  const [fade, setFade] = useState<{ start: boolean; end: boolean }>({ start: false, end: false })

  useEffect(() => {
    const row = ref.current
    if (!row) {
      return undefined
    }
    const update = () =>
      setFade({ start: row.scrollLeft > 1, end: row.scrollLeft + row.clientWidth < row.scrollWidth - 1 })
    const reveal = () => {
      const item = row.querySelector<HTMLElement>(chosen)
      if (item) {
        const from = item.offsetLeft - FADE_PX
        const to = item.offsetLeft + item.offsetWidth + FADE_PX
        if (from < row.scrollLeft) {
          row.scrollLeft = Math.max(0, from)
        } else if (to > row.scrollLeft + row.clientWidth) {
          row.scrollLeft = to - row.clientWidth
        }
      }
      update()
    }
    reveal()
    row.addEventListener('scroll', update, { passive: true })
    const observer = typeof ResizeObserver === 'undefined' ? undefined : new ResizeObserver(reveal)
    for (const element of [row, ...Array.from(row.children)]) {
      observer?.observe(element)
    }
    let mounted = true
    void document.fonts?.ready.then(() => {
      if (mounted) {
        reveal()
      }
    })
    return () => {
      mounted = false
      row.removeEventListener('scroll', update)
      observer?.disconnect()
    }
  }, [chosen, watch])

  const className = [
    'overflow-x-auto overflow-y-hidden [scrollbar-width:none] [&::-webkit-scrollbar]:hidden',
    fade.end && !fade.start && '[mask-image:linear-gradient(to_right,black_calc(100%-40px),transparent)]',
    fade.start && !fade.end && '[mask-image:linear-gradient(to_left,black_calc(100%-40px),transparent)]',
    fade.start &&
      fade.end &&
      '[mask-image:linear-gradient(to_right,transparent,black_40px,black_calc(100%-40px),transparent)]',
  ]
    .filter(Boolean)
    .join(' ')
  return { ref, className }
}
