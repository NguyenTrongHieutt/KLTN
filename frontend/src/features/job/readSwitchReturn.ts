/**
 * Where the read switch waits while the browser is on GitHub linking the Customer's account (Story 26.6, R84): turning
 * "Xem mã trên GitHub" on without a linked account shows the GitHub gate first, and once the Customer comes back linked
 * the read invitation is sent once. The switch keeps the Job in `sessionStorage` before it leaves; the page takes it
 * back as it opens.
 */
const KEY = 'vibefix.intermediaryReadSwitch'

export function rememberReadSwitch(jobId: string): void {
  try {
    window.sessionStorage.setItem(KEY, jobId)
  } catch {
    // A blocked or full storage only loses the one-time turn-on: the Customer turns the switch on again.
  }
}

/** Whether the Customer left this Job's page to link GitHub for the switch; it is taken once, so a reload sends nothing. */
export function takeReadSwitch(jobId: string): boolean {
  try {
    const kept = window.sessionStorage.getItem(KEY)
    if (kept === null) {
      return false
    }
    window.sessionStorage.removeItem(KEY)
    return kept === jobId
  } catch {
    return false
  }
}
