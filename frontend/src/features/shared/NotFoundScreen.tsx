import { SearchX } from 'lucide-react'
import { useContext } from 'react'
import { Link } from 'react-router'
import { FocusedFrame } from '@/app/focusedFrame'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { buttonVariants } from '@/components/ui/button-variants'
import { EmptyState } from '@/components/ui/empty-state'
import { landingPath } from '@/features/identity/api'
import { useSession } from '@/features/identity/useSession'
import { t } from '@/i18n/t'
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
      <EmptyState
        icon={SearchX}
        titleAs="div"
        title={<PageHeading className="text-h3">{t('screen.shared.notFound.heading')}</PageHeading>}
        description={t('screen.shared.notFound.detail')}
        action={
          <Link to={home} className={buttonVariants()}>
            {t('screen.shared.notFound.home')}
          </Link>
        }
      />
    </Page>
  )
}
