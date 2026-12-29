import { SearchX } from 'lucide-react'
import { useContext } from 'react'
import { Link } from 'react-router'
import { FocusedFrame } from '@/app/focusedFrame'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { buttonVariants } from '@/components/ui/button-variants'
import { landingPath } from '@/features/identity/api'
import { useSession } from '@/features/identity/useSession'
import { t } from '@/i18n/t'
import { Card } from '@/components/ui/card'
import { Page } from '@/components/ui/page'

/**
 * The one screen for an unknown route and for an object the API answers `NOT_FOUND` for, which
 * also covers what the caller may not see (SG-31, UX-DR26). "Về trang chính" leads a signed-in user to their own
 * first page, as the shell's wordmark does, and anyone else to the landing page.
 */
export function NotFoundScreen() {
  const focused = useContext(FocusedFrame)
  const session = useSession().data
  const home = session?.status === 'SIGNED_IN' ? landingPath(session) : '/'
  usePageTitle(t('screen.shared.notFound.title'))

  return (
    <Page width={focused ? 'focused' : 'content'}>
      <Card as="section" padding="none" className="flex flex-col items-center gap-2 px-4 py-10 text-center">
        <SearchX aria-hidden="true" className="size-12 text-muted-foreground" strokeWidth={1.5} />
        <PageHeading className="text-h2">{t('screen.shared.notFound.heading')}</PageHeading>
        <p className="text-body-sm text-muted-foreground">{t('screen.shared.notFound.detail')}</p>
        <Link to={home} className={buttonVariants()}>
          {t('screen.shared.notFound.home')}
        </Link>
      </Card>
    </Page>
  )
}
