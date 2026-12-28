import { useEffect, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router'
import { RETURNED_PARAM, clearLinkStart, readLinkStart, returnedMarker, type LinkStart, type Returned } from './linkReturn'

/**
 * The return from GitHub, as the one place on a Job's page that holds the link step takes it: the kept start of this
 * Job and what GitHub did (the Setup URL's `ung-dung`), read once as the place opens; then the start is forgotten and
 * the marker taken off the address. Exactly one place takes a Job's return: `RepositoryLinkPanel` while the Job is in
 * any state but Closing, and the closing choice while it is Closing.
 * @param takes `false` leaves the kept start and the marker for the other place: nothing is read, cleared or navigated
 * @param keepScroll taking the marker off leaves the page where it is, for a step that has scrolled itself into view
 */
export function useLinkReturn(jobId: string, takes: boolean, keepScroll = false): { start?: LinkStart; returned?: Returned } {
  const [params] = useSearchParams()
  const [start] = useState(() => {
    const kept = takes ? readLinkStart() : undefined
    return kept?.returned && kept.jobId === jobId ? kept : undefined
  })
  const [returned] = useState(() => (start ? returnedMarker(params.get(RETURNED_PARAM)) : undefined))
  useCleanReturn(start !== undefined, takes && params.has(RETURNED_PARAM), keepScroll)
  return { start, returned }
}

/** Takes the return's marker off the address and forgets the kept start, once the step has read them. */
function useCleanReturn(hadStart: boolean, hadMarker: boolean, keepScroll: boolean) {
  const navigate = useNavigate()
  const location = useLocation()
  useEffect(() => {
    if (hadStart) {
      clearLinkStart()
    }
    if (hadMarker) {
      const params = new URLSearchParams(location.search)
      params.delete(RETURNED_PARAM)
      const search = params.toString()
      void navigate(
        { pathname: location.pathname, search: search ? `?${search}` : '' },
        { replace: true, state: location.state, preventScrollReset: keepScroll },
      )
    }
    // Once, as the page opens after the return.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])
}
