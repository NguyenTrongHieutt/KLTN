import { useState } from 'react'
import { isNotFound } from '@/lib/problemMessage'

/**
 * Whether a read whose first load failed is being tried again. Such a read has no data, so it is pending once more,
 * and a region that draws nothing while it loads would vanish under the "Thử lại" just pressed: with this it holds
 * its place until the answer. A not-found answer is no failure here; the regions that use this draw nothing for it.
 */
export function useRetrying(query: { isPending: boolean; isLoadingError: boolean; error: unknown }): boolean {
  const [failed, setFailed] = useState(false)
  const failing = query.isLoadingError && !isNotFound(query.error)
  if (failing && !failed) {
    setFailed(true)
  }
  if (failed && !failing && !query.isPending) {
    setFailed(false)
  }
  return failed && query.isPending
}
