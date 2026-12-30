import { useEffect, useRef } from 'react'
import { useLocation } from 'react-router'

/** How long focus waits for a page's heading; a page slower than this keeps the focus where it is. */
const HEADING_WAIT_MS = 5000

/**
 * After a route change, focus moves to the new page's `h1` inside `main`, so a screen reader starts
 * at the new content (Accessibility Floor). The first load keeps the browser's own focus. A page that reads before it
 * can name itself shows its `h1` a moment later: focus moves when it appears, unless the user has by then put it into
 * the new page or into a field they type in. A focus left on the shell moves: the link just pressed, or a popup's
 * trigger, which gets the focus back by itself when its popup closes.
 */
export function useFocusHeadingOnNavigate(mainId: string) {
  const { pathname } = useLocation()
  const firstPath = useRef(pathname)

  useEffect(() => {
    if (pathname === firstPath.current) {
      return
    }
    firstPath.current = ''
    const main = document.getElementById(mainId)
    const focusHeading = () => {
      const heading = main?.querySelector<HTMLElement>('h1')
      // A link that leads to a place on the new page ("Xem tranh chấp" to #tranh-chap) was scrolled there by the
      // router: the focus still moves to the heading, without scrolling the page back to its top. This holds for a
      // place that is on the page when the route changes; one the page draws later, after a read, is not scrolled to.
      const target = window.location.hash.slice(1)
      heading?.focus({ preventScroll: target !== '' && document.getElementById(target) !== null })
      return heading != null
    }
    if (!main || focusHeading() || typeof MutationObserver === 'undefined') {
      return
    }
    const userHasFocus = () => {
      const active = document.activeElement
      return (
        active instanceof HTMLElement &&
        (main.contains(active) || active.matches('input, textarea, select, [contenteditable]'))
      )
    }
    const observer = new MutationObserver(() => {
      if (userHasFocus() || focusHeading()) {
        observer.disconnect()
      }
    })
    observer.observe(main, { childList: true, subtree: true })
    const giveUp = window.setTimeout(() => observer.disconnect(), HEADING_WAIT_MS)
    return () => {
      observer.disconnect()
      window.clearTimeout(giveUp)
    }
  }, [pathname, mainId])
}
