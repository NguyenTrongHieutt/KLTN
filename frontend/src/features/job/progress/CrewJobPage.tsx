import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useCrewMe, type CrewMe } from '@/features/crew/crewApi'
import { DisputeSection } from '@/features/dispute/DisputeSection'
import { LeaveJob } from '@/features/crew/LeaveJob'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { isNotFound } from '@/lib/problemMessage'
import { BusyBanner } from '@/features/job/BusyBanner'
import { ClosureSection, DeletionChecklist } from '@/features/job/closure/ClosureSection'
import { useDataDeletion } from '@/features/job/closure/closureApi'
import { DriftWarning } from '@/features/job/DriftWarning'
import { JobHeaderCard } from '@/features/job/JobHeader'
import { CrewJobTabs } from '@/features/job/JobTabs'
import { SetupTracker } from '@/features/job/SetupTracker'
import { JobPortfolioSection } from '@/features/reputation/JobPortfolioSection'
import { RatingSection } from '@/features/reputation/RatingSection'
import { hasStarted } from '@/features/job/jobState'
import { ProgressOverview } from './ProgressOverview'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

/**
 * JOB-1 for a Crew member (FR-77, UX-DR68, UX-DR87, Story 21.6), in every state from their signature on, so before
 * the Job starts too: the Job header every role has, with the member's own tabs (the handovers, the Crew Chat, the
 * Agreement read-only, Story 25.1b) and "Rời công việc" until Closing among its actions, the step tracker while it has
 * anything to show (UX-DR23), and the progress overview with N-12. A former member, one whose lock counted as
 * leaving included, reads JOB-H's banner and gets their post-Job duties instead, with no way to the handovers (AD-41).
 * "Phân chia tiền"
 * (JOB-10) is a tab for a party of a split, active or former: only the party's own splits answer (Story 22.2); beside
 * it, "Thanh toán" (JOB-7) leads to their own parts of this Job (Story 22.5). Anyone else, a pick not yet signed
 * included, sees the not-found screen.
 */
export function CrewJobPage({ jobId }: { jobId: string }) {
  const crew = useCrewMe(jobId)
  usePageTitle(crew.data?.title ?? t('screen.job.title'))
  if (crew.isError && isNotFound(crew.error)) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      <RegionState query={crew} skeleton={<Skeleton className="h-24 w-full" />}>
        {crew.data && <Content me={crew.data} />}
      </RegionState>
    </Page>
  )
}

function Content({ me }: { me: CrewMe }) {
  const jobId = me.jobId
  const started = hasStarted(me.state)
  return (
    <>
      <JobHeaderCard
        title={me.title}
        state={me.state}
        meta={me.productName}
        namedStages
        actions={me.canLeave && <LeaveJob me={me} />}
      >
        <CrewJobTabs jobId={jobId} state={me.state} former={me.former} current="overview" />
      </JobHeaderCard>
      {me.former ? (
        <FormerDuties jobId={jobId} state={me.state} />
      ) : (
        <>
          {(me.state === 'ACTIVE' || me.state === 'CLOSING') && <BusyBanner jobId={jobId} />}
          {me.state === 'STARTING' && <DriftWarning jobId={jobId} />}
          {/* While Starting, and on an Assessment Job while its read invitations are out (R6, Story 23.11b). */}
          <SetupTracker jobId={jobId} required={me.state === 'STARTING'} />
          {started ? (
            <ProgressOverview jobId={jobId} audience="crew" />
          ) : me.state === 'AGREEMENT' ? (
            // Signed, and waiting for the Agreement and Milestone 1: what happens next ("Trao đổi nhóm" is a tab above).
            <Card as="section" className="flex flex-col gap-2">
              <h2 className="text-h3">{t('screen.job.detail.crewWaitingTitle')}</h2>
              <p className="text-body-sm text-muted-foreground">{t('screen.job.detail.crewWaitingBody')}</p>
            </Card>
          ) : (
            // While Starting, the step tracker above is the page.
            me.state !== 'STARTING' && <p className="text-body-sm text-muted-foreground">{t('screen.job.detail.notYet')}</p>
          )}
          {/* A Dispute may be open before the Job starts (the Customer opens one while it agrees or sets up), and a
              member of a Self-mentored Job's Crew side states there too; from Active on the progress overview holds it. */}
          {!started && (me.state === 'AGREEMENT' || me.state === 'STARTING') && <DisputeSection jobId={jobId} selfMentoredOnly />}
        </>
      )}
    </>
  )
}

/**
 * What stays for a member the Crew no longer counts (AD-41, UX spine "Crew member former"), in every state: their
 * data-deletion Checklist, which the closure section holds once the Job is Closing, and once the Job is Closed, private
 * feedback and the Portfolio summary.
 */
function FormerDuties({ jobId, state }: { jobId: string; state: string }) {
  const deletion = useDataDeletion(jobId).data
  const closure = state === 'CLOSING' || state === 'CLOSED'
  return (
    <div className="flex flex-col gap-6">
      {/* A member who left may still be on the Crew side of a Self-mentored Job's open Dispute (the to-do
          `dispute.submit_statement` leads here): the read answers only then, and the section draws nothing otherwise. */}
      <DisputeSection jobId={jobId} selfMentoredOnly />
      {closure ? (
        <ClosureSection jobId={jobId} />
      ) : (
        deletion?.mine && <DeletionChecklist jobId={jobId} deletion={deletion} />
      )}
      {state === 'CLOSED' && <RatingSection jobId={jobId} />}
      {state === 'CLOSED' && <JobPortfolioSection jobId={jobId} />}
    </div>
  )
}
