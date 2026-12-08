/**
 * Where the read switch waits while the browser is on GitHub linking the Customer's account (Story 26.6, R84): turning
 * "Xem mã trên GitHub" on without a linked account shows the GitHub gate first, and once the Customer comes back linked
 * the read invitation is sent once. The switch keeps the Job in `sessionStorage` before it leaves; the page takes it
 * back as it opens.
 */
const KEY = 'vibefix.intermediaryReadSwitch'

/** How long the marker stays good: the round trip through GitHub is minutes at most, so an older one is forgotten. */
export const READ_SWITCH_MARKER_MS = 10 * 60 * 1000

export function rememberReadSwitch(jobId: string, now = Date.now()): void {
  try {
    window.sessionStorage.setItem(KEY, JSON.stringify({ jobId, at: now }))
  } catch {
    // A blocked or full storage only loses the one-time turn-on: the Customer turns the switch on again.
  }
}

/**
 * Whether the Customer left this Job's page to link GitHub for the switch a few minutes ago; it is taken once, so a
 * reload sends nothing, and one of another Job or one that is too old is dropped without sending.
 */
export function takeReadSwitch(jobId: string, now = Date.now()): boolean {
  try {
    const kept = window.sessionStorage.getItem(KEY)
    if (kept === null) {
      return false
    }
    window.sessionStorage.removeItem(KEY)
    const marker = JSON.parse(kept) as Partial<{ jobId: string; at: number }>
    return marker.jobId === jobId && typeof marker.at === 'number' && now - marker.at >= 0 && now - marker.at <= READ_SWITCH_MARKER_MS
  } catch {
    return false
  }
}
