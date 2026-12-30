import '@testing-library/jest-dom/vitest'
import { configure } from '@testing-library/react'
import { beforeEach } from 'vitest'
import { pinToday } from '@/lib/dates'

// The signed-in screens are lazy routes: their first import in a test file takes longer than 1 s.
configure({ asyncUtilTimeout: 5_000 })

/**
 * jsdom has no matchMedia. Tests get a light, mouse-driven screen by default; a test that needs
 * another answer replaces window.matchMedia itself.
 */
if (!window.matchMedia) {
  window.matchMedia = (query: string) =>
    ({
      matches: false,
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
      dispatchEvent: () => false,
    }) as MediaQueryList
}

/**
 * A short date shows its year in any year but the current one (EXPERIENCE.md, Voice and Tone). The tests' fixtures hold
 * dates of 2026, so every test reads short dates against a day of 2026, whatever the calendar says.
 */
beforeEach(() => {
  pinToday('2026-07-01T05:00:00Z')
  // A form's local draft (the bid, the Guided Check) belongs to the test that typed it.
  window.sessionStorage.clear()
})

/** jsdom has no scrollTo. The layouts restore the scroll position on navigation; in tests there is nothing to scroll. */
window.scrollTo = () => {}
