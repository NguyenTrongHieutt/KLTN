import { Link, Outlet, ScrollRestoration, useLocation, useMatch } from 'react-router'
import { buttonVariants } from '@/components/ui/button-variants'
import { ownPagePath } from '@/features/identity/api'
import { useSession } from '@/features/identity/useSession'
import { useEnvironment } from '@/features/shared/useEnvironment'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { useFocusHeadingOnNavigate } from './useFocusHeadingOnNavigate'

export const MAIN_ID = 'noi-dung-chinh'

/**
 * The frame of every public screen (Accessibility Floor): the skip link, then the header, main,
 * and footer landmarks. A signed-in visitor sees "Vào trang của bạn" instead of "Đăng nhập", and the sign-in page
 * itself offers no "Đăng nhập" in the header: its own Google button is the way in. No button leads to the page it is on.
 */
export function PublicLayout() {
  useFocusHeadingOnNavigate(MAIN_ID)
  const environment = useEnvironment()
  const signedInPath = ownPagePath(useSession().data)
  const onSignIn = useMatch('/dang-nhap') !== null
  const { pathname } = useLocation()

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
        {/* Wraps instead of overflowing when the text is enlarged at narrow widths (WCAG 1.4.10). */}
        <div className="mx-auto flex w-full max-w-content-max flex-1 flex-wrap items-center gap-x-4 gap-y-2 px-gutter-mobile py-1 md:px-gutter-desktop">
          <Link to="/" className="text-h2 font-bold tracking-tight text-primary no-underline" aria-label={t('shell.home')}>
            {t('app.name')}
          </Link>
          <span className="grow" />
          {signedInPath ? (
            signedInPath !== pathname && (
              <Link to={signedInPath} className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
                {t('shell.goToApp')}
              </Link>
            )
          ) : (
            !onSignIn && (
              <Link to="/dang-nhap" className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
                {t('shell.signIn')}
              </Link>
            )
          )}
        </div>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className="grow focus:outline-none">
        <Outlet />
      </main>
      <footer className="border-t border-border bg-card">
        <div className="mx-auto flex max-w-content-max flex-wrap items-center gap-x-6 gap-y-2 px-gutter-mobile py-4 text-caption text-muted-foreground md:px-gutter-desktop">
          <nav aria-label={t('shell.footerNav')}>
            <Link
              to="/quyen-rieng-tu"
              className="inline-flex min-h-tap-min items-center text-body-sm text-primary underline-offset-4 hover:underline md:min-h-6"
            >
              {t('shell.privacy')}
            </Link>
          </nav>
          <span className="grow">{t('shell.copyright')}</span>
          {environment.data?.name === 'dev' && (
            <span>
              {t('environment.label')}: {t('environment.dev')}
            </span>
          )}
        </div>
      </footer>
      <ScrollRestoration />
    </div>
  )
}
