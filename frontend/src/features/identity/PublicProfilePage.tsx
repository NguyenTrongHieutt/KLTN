import { Navigate } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { ReadSessionAgain } from '@/features/job/FindWorkGate'
import { t } from '@/i18n/t'
import { GitHubGate } from './GitHubGate'
import { personPath } from './personText'
import { useSession } from './useSession'
import { Page } from '@/components/ui/page'

/**
 * "Hồ sơ công khai" (`/ho-so/cong-khai`, UX-DR85): the avatar menu's way to the user's own PUB-4 (Story 21.3), which
 * is addressed by their GitHub username. With GitHub linked it redirects to `/nguoi-dung/{username}`; without, the
 * GitHub gate alone says why and is the one way forward.
 */
export function PublicProfilePage() {
  usePageTitle(t('screen.profile.public.title'))
  const login = useSession().data?.githubLogin
  if (login) {
    return <Navigate to={personPath(login)} replace />
  }
  return (
    <Page width="reading">
      <PageHeading>{t('screen.profile.public.heading')}</PageHeading>
      <GitHubGate
        action={t('screen.githubGate.action.publicProfile')}
        reason={t('screen.profile.public.gateReason')}
        returnTo="/ho-so/cong-khai"
        keepsInput={false}
        onLeave={() => undefined}
      >
        <ReadSessionAgain />
      </GitHubGate>
    </Page>
  )
}
