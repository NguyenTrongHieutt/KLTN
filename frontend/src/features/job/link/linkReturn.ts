/**
 * Where the link step waits while the browser is on GitHub installing the Source App (AD-10, Story 26.5). The Source
 * App's Setup URL returns to `/lien-ket-repo` (the same page for every Job), which cannot know where the Customer
 * started, so the step keeps the page and the address in `sessionStorage` before it leaves, and the return page reads
 * them back.
 */
const KEY = 'vibefix.repositoryLink'

/** The query marker the return adds to the page the Customer started from: what GitHub did. */
export const RETURNED_PARAM = 'ung-dung'

export type Returned = 'da-cai' | 'cho-duyet' | 'chua-thay'

export function returnedMarker(value: string | null): Returned | undefined {
  return value === 'da-cai' || value === 'cho-duyet' || value === 'chua-thay' ? value : undefined
}

/** What the step keeps across the GitHub round trip. */
export interface LinkStart {
  /** The page the link step was on (a Job's page or its posting form): a path inside the app. */
  path: string
  jobId: string
  /** The repository address the Customer entered, checked again on return. */
  url: string
  /** Set by the return page: only a start that GitHub returned from reopens the step. */
  returned?: boolean
}

/**
 * Only a path of a Job's own pages is trusted as a place to go back to: `/cong-viec/{...}`, never another site or a
 * protocol-relative address.
 */
export function isJobPath(path: string): boolean {
  return /^\/cong-viec\/[^/?#\s][^?#\s]*(?:[?#].*)?$/.test(path) && !path.startsWith('//')
}

export function rememberLinkStart(start: LinkStart): void {
  try {
    window.sessionStorage.setItem(KEY, JSON.stringify(start))
  } catch {
    // A blocked or full storage only loses the way back: the return page then opens the Customer's Jobs.
  }
}

export function readLinkStart(): LinkStart | undefined {
  try {
    const stored = window.sessionStorage.getItem(KEY)
    if (stored) {
      const start = JSON.parse(stored) as Partial<LinkStart>
      if (typeof start.path === 'string' && typeof start.jobId === 'string' && typeof start.url === 'string' && isJobPath(start.path)) {
        return { path: start.path, jobId: start.jobId, url: start.url, returned: start.returned === true }
      }
    }
  } catch {
    // As above.
  }
  return undefined
}

export function clearLinkStart(): void {
  try {
    window.sessionStorage.removeItem(KEY)
  } catch {
    // As above.
  }
}

/** The start a Job's step takes back once GitHub returned the Customer to it; it is taken once. */
export function takeReturnedStart(jobId: string): LinkStart | undefined {
  const start = readLinkStart()
  if (start?.returned && start.jobId === jobId) {
    clearLinkStart()
    return start
  }
  return undefined
}

/** The page the Customer started from, with what GitHub did as `ung-dung`; with no marker, the page alone. */
export function pathWithMarker(path: string, marker: Returned | undefined): string {
  if (marker === undefined) {
    return path
  }
  const url = new URL(path, 'http://localhost')
  url.searchParams.set(RETURNED_PARAM, marker)
  return `${url.pathname}${url.search}${url.hash}`
}
