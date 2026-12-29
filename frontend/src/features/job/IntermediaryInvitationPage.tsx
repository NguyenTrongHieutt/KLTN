import { ExternalLink, FolderGit2 } from 'lucide-react'
import { useEffect } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { t, type MessageKey } from '@/i18n/t'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { redirectTo } from '@/lib/redirect'
import { useMyJobs } from './jobRoleApi'
import { useSetup } from './setupApi'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'

const STANDALONE_LINK = 'inline-flex min-h-tap-min items-center text-primary underline-offset-4 hover:underline md:min-h-6'

/**
 * Where the Customer's read invitation to-do and notification lead (R5, UX-DR118, Story 23.7):
 * `/cong-viec/{jobId}/kho-trung-gian`. To-dos and notifications link only inside vibefix, so this page sends the
 * Customer on to their invitation to the Intermediary Repository on GitHub, or to the repository once they accepted,
 * from their own row of the Setup, whose link the server builds. With no live read of theirs it says so, and with
 * "Xem mã trên GitHub" off (Story 26.6) that the switch is off, and leads to the Job's page where it is turned on; with it
 * on and the invitation not sent yet, that it is on its way. A read that fails says so with a retry, and only a
 * not-found read (a Job with no Setup) says there is no invitation.
 */
export function IntermediaryInvitationPage() {
  usePageTitle(t('screen.job.intermediary.title'))
  const { jobId } = useParams()
  const setup = useSetup(jobId)
  const title = useMyJobs().data?.find((job) => job.jobId === jobId)?.title
  const url = setup.data?.people.find((person) => person.role === 'CUSTOMER' && person.githubUrl)?.githubUrl
  useEffect(() => {
    if (url) {
      redirectTo(url)
    }
  }, [url])
  // A Job with no Setup answers not-found: there is no invitation, and nothing to read again.
  const noSetup = setup.data === undefined && setup.isError && isNotFound(setup.error)
  const settled = noSetup || (setup.data !== undefined && !url)
  // R84: with the switch off there is no read to wait for; it is turned on from the Job's page.
  const switchedOff = settled && setup.data?.intermediaryRead?.on === false
  // With the switch on, a row that is not there yet or is `INVITING` is an invitation on its way, not one that is missing.
  const row = setup.data?.people.find((person) => person.role === 'CUSTOMER')
  const sending = settled && setup.data?.intermediaryRead?.on === true && (row === undefined || row.state === 'INVITING')
  const none = switchedOff ? 'off' : sending ? 'sending' : 'none'
  const noInvitation = (
    <EmptyState
      icon={FolderGit2}
      title={t(`screen.job.intermediary.${none}` as MessageKey)}
      action={
        <Link to={`/cong-viec/${jobId ?? ''}`} className={cn(STANDALONE_LINK, 'text-body-sm')}>
          {t(switchedOff ? 'screen.job.intermediary.offBack' : 'screen.job.intermediary.back')}
        </Link>
      }
    />
  )
  return (
    <Page width="reading">
      <nav aria-label={t('screen.job.form.breadcrumbJobs')} className="flex items-center gap-1 text-caption text-muted-foreground">
        <Link to="/cong-viec" className={cn(STANDALONE_LINK, 'shrink-0')}>
          {t('screen.job.form.breadcrumbJobs')}
        </Link>
        {title && (
          <>
            <span>/</span>
            <Link to={`/cong-viec/${jobId ?? ''}`} className={cn(STANDALONE_LINK, 'min-w-0 wrap-anywhere')}>
              {title}
            </Link>
          </>
        )}
      </nav>
      <PageHeading>{t('screen.job.intermediary.title')}</PageHeading>
      {noSetup ? (
        noInvitation
      ) : (
        <RegionState query={setup} skeleton={<Skeleton className="h-48 w-full" />}>
          {url ? (
            <Card padding="none" className="flex flex-col items-center gap-2.5 text-center px-4 py-10">
              <FolderGit2 aria-hidden="true" className="size-12 text-muted-foreground" />
              <p className="text-body-sm">{t('screen.job.intermediary.opening')}</p>
              <a
                href={url}
                className="inline-flex items-center gap-1 text-body-sm text-primary underline-offset-4 hover:underline"
              >
                {t('screen.job.intermediary.open')}
                <ExternalLink aria-hidden="true" className="size-3.5" />
              </a>
            </Card>
          ) : (
            noInvitation
          )}
        </RegionState>
      )}
    </Page>
  )
}
