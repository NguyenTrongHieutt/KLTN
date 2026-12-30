import type { ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Page } from '@/components/ui/page'
import { isAdministrator } from '@/features/identity/api'
import { useSession } from '@/features/identity/useSession'
import { t } from '@/i18n/t'
import { ShellSkeleton } from './ShellSkeleton'

/**
 * Keeps signed-in routes for signed-in accounts (AD-19): anyone else goes to PUB-2, carrying the
 * route to return to; a Google sign-in that has not accepted N-10 yet goes to PUB-3 "Chào mừng". While the session is
 * read, `pending` stands in the frame the route will have.
 */
export function RequireSignedIn({ children, pending = <ShellSkeleton /> }: { children: ReactNode; pending?: ReactNode }) {
  const session = useSession()
  const location = useLocation()

  if (session.isPending) {
    return <>{pending}</>
  }
  // Only a first load that failed: a refresh that fails later keeps the app, and what was typed, on screen.
  if (session.isLoadingError) {
    return (
      <Page>
        <Alert
          tone="danger"
          role="alert"
          action={
            <Button variant="secondary" onClick={() => session.refetch()}>
              {t('state.retry')}
            </Button>
          }
        >
          <p>{t('error.unexpected')}</p>
        </Alert>
      </Page>
    )
  }
  const current = session.data
  if (current.status === 'SIGNING_UP') {
    return <Navigate to="/bat-dau" replace />
  }
  if (current.status !== 'SIGNED_IN') {
    return <Navigate to="/dang-nhap" replace state={{ returnTo: location.pathname + location.search }} />
  }
  // Administrators, told by the account's kind (Story 20.1), work in the Admin shell only.
  if (isAdministrator(current)) {
    return <Navigate to="/quan-tri" replace />
  }
  return <>{children}</>
}
