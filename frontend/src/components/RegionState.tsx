import { useEffect, useState, type ReactNode } from 'react'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'

/** After this long, a first load says "Vẫn đang tải…" and offers Retry (UX-DR26). */
export const STILL_LOADING_MS = 10_000

interface RegionQuery {
  isPending: boolean
  isError: boolean
  /** TanStack Query's own flag: the error came with no data to show. Without it, `isError` decides. */
  isLoadingError?: boolean
  error: unknown
  refetch: () => unknown
}

/**
 * One region of a screen (UX-DR18, UX-DR26): its Skeleton on the first load, "Vẫn đang tải…" with
 * Retry after 10 s, its own inline error with Retry when the first load fails, and its content
 * otherwise. Polled refreshes after the first load stay silent; the rest of the screen keeps working. A refresh that
 * fails after the first load keeps the content too (`isLoadingError`), so a list or a half-filled form never gives way
 * to the error line while its data is still there.
 */
export function RegionState({
  query,
  skeleton,
  children,
}: {
  query: RegionQuery
  skeleton: ReactNode
  children: ReactNode
}) {
  const slow = useStillLoading(query.isPending)
  if (query.isPending) {
    return (
      <div aria-busy="true">
        {skeleton}
        {slow && (
          <div className="mt-3 flex flex-wrap items-center gap-3" role="status">
            <span className="text-body-sm text-muted-foreground">{t('state.stillLoading')}</span>
            <Button variant="secondary" size="compact" onClick={() => query.refetch()}>
              {t('state.retry')}
            </Button>
          </div>
        )}
      </div>
    )
  }
  if (query.isLoadingError ?? query.isError) {
    return (
      <Alert
        tone="danger"
        role="alert"
        action={
          <Button variant="secondary" size="compact" onClick={() => query.refetch()}>
            {t('state.retry')}
          </Button>
        }
      >
        <p className="wrap-anywhere">{problemMessage(query.error).text}</p>
      </Alert>
    )
  }
  return <>{children}</>
}

function useStillLoading(pending: boolean): boolean {
  const [slow, setSlow] = useState(false)
  useEffect(() => {
    if (!pending) {
      return undefined
    }
    const timer = window.setTimeout(() => setSlow(true), STILL_LOADING_MS)
    return () => window.clearTimeout(timer)
  }, [pending])
  return pending && slow
}
