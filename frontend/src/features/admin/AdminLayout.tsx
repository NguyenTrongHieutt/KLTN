import { Dialog } from '@base-ui/react/dialog'
import { Menu } from '@base-ui/react/menu'
import { Menu as MenuIcon, X } from 'lucide-react'
import { useState, type ReactNode } from 'react'
import { Link, matchPath, Navigate, Outlet, ScrollRestoration, useLocation, useNavigate } from 'react-router'
import { MAIN_ID } from '@/app/PublicLayout'
import { useFocusHeadingOnNavigate } from '@/app/useFocusHeadingOnNavigate'
import { Toaster } from '@/components/Toaster'
import { buttonVariants } from '@/components/ui/button-variants'
import { ownPagePath, type Session } from '@/features/identity/api'
import { SessionExpiredDialog } from '@/features/identity/SessionExpiredDialog'
import { useSession, useSignOut } from '@/features/identity/useSession'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { useAdminOverview } from './adminApi'
import { ADMIN_DESTINATIONS } from './adminNavigation'
import { AdminSessionWatcher } from './AdminSessionWatcher'
import { DialogBackdrop } from '@/components/ui/dialog'

/**
 * The Admin shell (UX-DR13, SG-10), at `/quan-tri`: a 240 px sidebar from 1024 px and a sheet below
 * it, the account menu, and the session watcher. Anyone not signed in goes to PUB-6; another role
 * finds nothing here.
 */
export function AdminLayout() {
  const session = useSession()
  if (session.isPending) {
    return <p className="p-gutter-mobile text-body-sm text-muted-foreground">{t('state.loading')}</p>
  }
  if (session.isError) {
    return (
      <div className="flex flex-col items-start gap-2 p-gutter-mobile" role="alert">
        <p>{t('error.unexpected')}</p>
        <button type="button" className="text-primary underline" onClick={() => session.refetch()}>
          {t('state.retry')}
        </button>
      </div>
    )
  }
  if (session.data.status !== 'SIGNED_IN') {
    return <Navigate to="/quan-tri/dang-nhap" replace />
  }
  if (session.data.account?.kind !== 'ADMINISTRATOR') {
    return <NotAdministrator session={session.data} />
  }
  return <AdminShell session={session.data} />
}

/**
 * What another role finds here: the not-found screen in the frame of the public pages, so the platform's name and the
 * way back to the person's own page show.
 */
function NotAdministrator({ session }: { session: Session }) {
  const own = ownPagePath(session)
  return (
    <div className="flex min-h-dvh flex-col">
      <a
        href={`#${MAIN_ID}`}
        className={cn(
          buttonVariants({ variant: 'secondary', size: 'compact' }),
          'sr-only focus:not-sr-only focus:absolute focus:top-2 focus:left-2 focus:z-50',
        )}
      >
        {t('shell.skipToContent')}
      </a>
      <header className="sticky top-0 z-40 flex min-h-header-height flex-col border-b border-border bg-card">
        <div className="mx-auto flex w-full max-w-content-max flex-1 flex-wrap items-center gap-x-4 gap-y-2 px-gutter-mobile py-1 md:px-gutter-desktop">
          <Link to="/" className="text-h2 font-bold tracking-tight text-primary no-underline" aria-label={t('shell.home')}>
            {t('app.name')}
          </Link>
          <span className="grow" />
          {own && (
            <Link to={own} className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
              {t('shell.goToApp')}
            </Link>
          )}
        </div>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className="grow focus:outline-none">
        <NotFoundScreen />
      </main>
    </div>
  )
}

function AdminShell({ session }: { session: Session }) {
  useFocusHeadingOnNavigate(MAIN_ID)
  const [sheet, setSheet] = useState(false)
  const name = session.administrator?.displayName ?? session.administrator?.email ?? ''
  // The sidebar's queue counts are out of sight below 1024 px, so the menu button carries their sum there.
  const overview = useAdminOverview()
  const waiting = ADMIN_DESTINATIONS.reduce(
    (sum, destination) => sum + ((destination.count && overview.data?.[destination.count]?.count) || 0),
    0,
  )

  return (
    <Toaster>
      <div className="flex min-h-dvh bg-background">
        <a
          href={`#${MAIN_ID}`}
          className={cn(
            buttonVariants({ variant: 'secondary', size: 'compact' }),
            'sr-only focus:not-sr-only focus:absolute focus:top-2 focus:left-2 focus:z-50',
          )}
        >
          {t('shell.skipToContent')}
        </a>
        <aside className="sticky top-0 hidden h-dvh w-60 shrink-0 self-start overflow-y-auto border-r border-border bg-card lg:block">
          <Sidebar />
        </aside>
        <div className="flex min-w-0 grow flex-col">
          <header className="sticky top-0 z-40 flex min-h-header-height items-center gap-3 border-b border-border bg-card px-gutter-mobile md:px-gutter-desktop">
            <Dialog.Root open={sheet} onOpenChange={setSheet}>
              <Dialog.Trigger
                aria-label={
                  waiting ? t('screen.admin.shell.openMenuWaiting', { n: waiting }) : t('screen.admin.shell.openMenu')
                }
                className={cn(
                  buttonVariants({ variant: 'ghost', size: 'compact' }),
                  'relative min-w-tap-min px-2 md:min-w-0 lg:hidden',
                )}
              >
                <MenuIcon aria-hidden="true" />
                {waiting > 0 && (
                  <span
                    aria-hidden="true"
                    className="absolute top-0 right-0 rounded-full bg-destructive px-1.5 text-caption font-semibold text-destructive-foreground"
                  >
                    {waiting}
                  </span>
                )}
              </Dialog.Trigger>
              <Dialog.Portal>
                <DialogBackdrop className="lg:hidden" />
                <Dialog.Popup className="fixed inset-y-0 left-0 z-50 w-60 overflow-y-auto overscroll-contain border-r border-border bg-card lg:hidden">
                  <Dialog.Title className="sr-only">{t('screen.admin.shell.navLabel')}</Dialog.Title>
                  <Sidebar
                    onNavigate={() => setSheet(false)}
                    close={
                      <Dialog.Close
                        aria-label={t('screen.admin.shell.closeMenu')}
                        className={cn(
                          buttonVariants({ variant: 'ghost', size: 'compact' }),
                          'min-w-tap-min shrink-0 px-2 md:min-w-0',
                        )}
                      >
                        <X aria-hidden="true" />
                      </Dialog.Close>
                    }
                  />
                </Dialog.Popup>
              </Dialog.Portal>
            </Dialog.Root>
            {/* From 1024 px the sidebar shows both. */}
            <p className="flex min-w-0 flex-wrap items-center gap-x-2 lg:hidden">
              <span className="text-h3 font-bold tracking-tight text-primary">{t('app.name')}</span>
              <span className="whitespace-nowrap rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">{t('screen.admin.badge')}</span>
            </p>
            <span className="grow" />
            <AdminAccountMenu name={name} />
          </header>
          <main id={MAIN_ID} tabIndex={-1} className="grow focus:outline-none">
            <Outlet />
          </main>
        </div>
        <AdminSessionWatcher />
        <SessionExpiredDialog />
        <ScrollRestoration />
      </div>
    </Toaster>
  )
}

function Sidebar({ onNavigate, close }: { onNavigate?: () => void; close?: ReactNode }) {
  const overview = useAdminOverview()
  const { pathname } = useLocation()
  return (
    <nav aria-label={t('screen.admin.shell.navLabel')} className="flex flex-col gap-0.5 px-3 py-4">
      {/* In the sheet the close button stands in the title's row, so it covers nothing. */}
      <div className="flex items-start justify-between gap-2 pb-4">
        <p className="flex min-w-0 flex-wrap items-center gap-2 px-3">
          <span className="text-h3 font-bold tracking-tight text-primary">{t('app.name')}</span>
          <span className="whitespace-nowrap rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">{t('screen.admin.badge')}</span>
        </p>
        {close}
      </div>
      {ADMIN_DESTINATIONS.map((destination) => {
        // A chosen account or case keeps its destination lit; only "Tổng quan" is the exact path alone. Team Issues
        // are a tab of "Tranh chấp" under a path of their own, which NavLink would not announce as current.
        const active =
          matchPath({ path: destination.to, end: destination.to === '/quan-tri' }, pathname) !== null ||
          (destination.to === '/quan-tri/tranh-chap' && pathname.startsWith('/quan-tri/khieu-nai-noi-bo'))
        return (
          <Link
            key={destination.to}
            to={destination.to}
            aria-current={active ? 'page' : undefined}
            onClick={onNavigate}
            className={cn(
              'flex min-h-tap-min lg:min-h-10 items-center gap-3 rounded-lg px-3 text-label no-underline',
              active ? 'bg-primary-soft font-semibold text-primary' : 'text-foreground hover:bg-muted',
            )}
          >
            <destination.icon aria-hidden="true" className="size-4.5 shrink-0" />
            {t(destination.label)}
            {destination.count && <QueueCount count={overview.data?.[destination.count]?.count} />}
          </Link>
        )
      })}
    </nav>
  )
}

/** A queue's waiting count beside its sidebar label, while there is one (UX-DR13). */
function QueueCount({ count }: { count?: number }) {
  if (!count) {
    return null
  }
  return (
    <span className="ml-auto rounded-full bg-destructive px-2 text-caption font-semibold text-destructive-foreground">
      <span aria-hidden="true">{count}</span>
      <span className="sr-only">{t('screen.admin.nav.pendingCount', { n: count })}</span>
    </span>
  )
}

function AdminAccountMenu({ name }: { name: string }) {
  const signOut = useSignOut()
  const navigate = useNavigate()
  const initials = name
    .split(/\s+/)
    .filter(Boolean)
    .map((part) => part[0])
    .join('')
    .slice(-2)
    .toUpperCase()

  return (
    <Menu.Root>
      <Menu.Trigger
        aria-label={t('screen.admin.shell.account', { name })}
        className="flex size-11 md:size-9 items-center justify-center rounded-full bg-primary-soft text-label text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
      >
        {initials}
      </Menu.Trigger>
      <Menu.Portal>
        <Menu.Positioner align="end" sideOffset={8} className="z-50">
          <Menu.Popup className="min-w-48 rounded-md border border-border bg-popover p-1 text-popover-foreground shadow-float">
            <p className="px-3 py-2 text-caption text-muted-foreground">{name}</p>
            <Menu.Item
              onClick={() => signOut.mutate(undefined, { onSettled: () => navigate('/quan-tri/dang-nhap', { replace: true }) })}
              className="flex min-h-control-compact cursor-pointer items-center rounded-sm px-3 text-body-sm data-highlighted:bg-muted"
            >
              {t('screen.admin.shell.signOut')}
            </Menu.Item>
          </Menu.Popup>
        </Menu.Positioner>
      </Menu.Portal>
    </Menu.Root>
  )
}
