import { X } from 'lucide-react'
import { Link, Outlet, ScrollRestoration, useParams, type Params } from 'react-router'
import { Toaster } from '@/components/Toaster'
import { buttonVariants } from '@/components/ui/button-variants'
import { SessionExpiredDialog } from '@/features/identity/SessionExpiredDialog'
import { useUnreadCount } from '@/features/notification/hooks'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { FocusedFrame } from './focusedFrame'
import { OfflineLine } from './OfflineLine'
import { MAIN_ID } from './PublicLayout'
import { RequireSignedIn } from './RequireSignedIn'
import { FrameSkeleton } from './ShellSkeleton'
import { useAccountTheme } from './useAccountTheme'
import { useFocusHeadingOnNavigate } from './useFocusHeadingOnNavigate'
import { usePollHealth } from './usePollHealth'

/**
 * A focused task route (UX-DR8), such as CUS-3: signed in, but without the navigation, so
 * the task is all there is; "Đóng" goes back to where the task belongs, which may depend on the
 * route's parameters. It keeps what every signed-in screen has: the account's theme, the offline line and the
 * session-expired dialog.
 */
export function FocusedLayout({ title, closeTo }: { title: string; closeTo: string | ((params: Params) => string) }) {
  useFocusHeadingOnNavigate(MAIN_ID)
  const params = useParams()
  return (
    <RequireSignedIn pending={<FrameSkeleton />}>
      <FocusedShell title={title} closeTo={typeof closeTo === 'string' ? closeTo : closeTo(params)} />
    </RequireSignedIn>
  )
}

function FocusedShell({ title, closeTo }: { title: string; closeTo: string }) {
  useAccountTheme()
  // One polled read, as the signed-in shell has several: with none, nothing here would notice an unreachable server.
  useUnreadCount()
  const { offline } = usePollHealth()
  return (
    <Toaster>
      <div className="flex min-h-dvh flex-col">
        <header className="sticky top-0 z-40 flex min-h-header-height flex-col border-b border-border bg-card">
          <div className="mx-auto flex w-full max-w-reading-frame flex-1 items-center gap-3 px-gutter-mobile py-1 md:px-gutter-desktop">
            <span className="text-h2 font-bold tracking-tight text-primary">{t('app.name')}</span>
            <span className="min-w-0 grow truncate text-label text-muted-foreground">{title}</span>
            <Link to={closeTo} className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'gap-1')}>
              <X aria-hidden="true" className="size-4" />
              {t('screen.product.wizard.close')}
            </Link>
          </div>
        </header>
        {offline && <OfflineLine />}
        <main id={MAIN_ID} tabIndex={-1} className="grow focus:outline-none">
          <FocusedFrame value={true}>
            <Outlet />
          </FocusedFrame>
        </main>
        <SessionExpiredDialog />
        <ScrollRestoration />
      </div>
    </Toaster>
  )
}
