import { Ban, ExternalLink, ShieldAlert, Users } from 'lucide-react'
import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestTag } from '@/components/TestTag'
import { useCrewMe, useMentorCrew } from '@/features/crew/crewApi'
import { CrewLine } from '@/features/crew/CrewLine'
import { FollowUpSection } from '@/features/delivery/FollowUpSection'
import { DisputeSection } from '@/features/dispute/DisputeSection'
import { DriftWarning } from '@/features/job/DriftWarning'
import { CancellationSection } from '@/features/job/cancellation/CancellationSection'
import { ClosureSection } from '@/features/job/closure/ClosureSection'
import { useClosure } from '@/features/job/closure/closureApi'
import { jobBody, jobBodyWithAside } from '@/features/job/jobFrame'
import { useJobRole } from '@/features/job/jobRoleApi'
import { milestoneStateText, milestoneStatusTone } from '@/features/job/jobStateText'
import { ownGitHubLink, ownLinkSettled, ownRow, useSetup } from '@/features/job/setupApi'
import { JobPortfolioSection } from '@/features/reputation/JobPortfolioSection'
import { RatingSection } from '@/features/reputation/RatingSection'
import { JobTeamIssues } from '@/features/teamIssue/JobTeamIssues'
import { t } from '@/i18n/t'
import { formatCalendarDayMonth, formatDayMonth } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { JobInfoCard } from './JobInfoAside'
import { hasJobInfo } from './jobInfo'
import { objectNames } from '@/features/agreement/handoverObjects'
import { useJobProgress, type JobProgress, type MilestoneProgress } from './progressApi'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge } from '@/components/ui/status-badge'

export type ProgressAudience = 'customer' | 'mentor' | 'crew'

/**
 * JOB-1 from Active on (FR-28, AD-33, UX-DR14, UX-DR19, UX-DR32, UX-DR68, UX-DR71): each Milestone's card
 * with its status text, price, and due date (the Job's most urgent to-do is the strip's, above every tab, and is
 * not said here a second time since 2026-11-24); and a side column with the next due
 * date, the people, and the Product. No card carries a progress figure: the platform no longer tracks the
 * team's tasks (Story 24.2a), and the per-criterion detail the Customer decides on is in each Delivery Report.
 * The Mentor also sees the Crew with each member's state. On an Assessment Job the Mentor and the Crew get N-12
 * and, under it, their own link to the private read-only copy they may read (FR-10, UX-DR8, R6, Story 23.11b).
 * It polls every 30 s. A cancelled Job shows it when the Job answers at all (`optional`: when it does not, only the
 * page's own cards, the `children`, are drawn).
 */
export function ProgressOverview({
  jobId,
  audience,
  optional = false,
  children,
}: {
  jobId: string
  audience: ProgressAudience
  optional?: boolean
  /** The page's own last cards, at the end of the main column so every card of it has one width. */
  children?: ReactNode
}) {
  const progress = useJobProgress(jobId)
  // A read that has never answered is pending again at each 30 s poll, so what its last try said is kept: the page's
  // own cards hold state of their own (an open gate, a dialog) and must not be unmounted by every poll.
  const [last, setLast] = useState<'none' | 'failed' | 'gone'>('none')
  const [lastError, setLastError] = useState<unknown>(null)
  const now = progress.data ? 'none' : progress.isError ? (isNotFound(progress.error) ? 'gone' : 'failed') : last
  if (now !== last) {
    setLast(now)
  }
  if (progress.isError && progress.error !== lastError) {
    setLastError(progress.error)
  }
  // While a read that failed is polled again, the failure and its "Thử lại" stay in place of the skeleton: the cards
  // under them would otherwise move down and up at every poll. A retry the reader pressed is not masked: it shows the
  // skeleton, and "Vẫn đang tải…" after 10 s, like any other region.
  const [retrying, setRetrying] = useState(false)
  const retry = () => {
    setRetrying(true)
    return progress.refetch().finally(() => setRetrying(false))
  }
  const masked = now !== 'none' && progress.isPending && !retrying
  const shown = {
    ...progress,
    ...(masked ? { isPending: false, isError: true, isLoadingError: true, error: lastError } : {}),
    refetch: retry,
  }
  return (
    <>
      {!(optional && now === 'gone') && (
        <RegionState query={shown} skeleton={<Skeleton className="h-96 w-full" />}>
          {progress.data && (
            <Content jobId={jobId} audience={audience} progress={progress.data}>
              {children}
            </Content>
          )}
        </RegionState>
      )}
      {/* A read that failed keeps the page's own cards. Before its first answer they wait, so they are mounted once. */}
      {now !== 'none' && children}
    </>
  )
}

function Content({
  jobId,
  audience,
  progress,
  children,
}: {
  jobId: string
  audience: ProgressAudience
  progress: JobProgress
  children?: ReactNode
}) {
  const role = useJobRole(jobId).data?.role
  // Only a Crew member's own read says their Job is self-mentored (the same read the side card makes).
  const me = useCrewMe(jobId, role === 'CREW')
  const selfMentored = role === 'CUSTOMER_MENTOR' || me.data?.selfMentored === true
  // The Customer of a Self-mentored Job runs the Crew too, and this read gives a Customer no member (DESIGN.md, Crew
  // line). Only while the Job runs: every Crew row is released when it ends.
  const ownCrew =
    audience === 'customer' && role === 'CUSTOMER_MENTOR' && (progress.state === 'ACTIVE' || progress.state === 'CLOSING')
  const nextToFund = progress.milestones.find((milestone) => milestone.state === 'PLANNED')?.milestoneId
  return (
    <div className={cn(jobBody, hasJobInfo(progress, selfMentored) && jobBodyWithAside)}>
      <div className="flex min-w-0 flex-col gap-6">
        {progress.repositories !== false && (audience === 'crew' || (audience === 'mentor' && progress.assessment)) && (
          <p role="note" className="flex gap-2 rounded-md border-l-4 border-warning bg-warning-soft p-4 text-body-sm">
            <ShieldAlert aria-hidden="true" className="size-5 shrink-0 text-warning" />
            {t('screen.progress.n12')}
          </p>
        )}
        {/* N-36 (R87, Story 26.3): a Job with no repositories gets what the Customer has outside GitHub, whose cleaning
            is theirs; the Customer of a Self-mentored Job reads it too. */}
        {progress.repositories === false && (audience === 'customer' || progress.audience === 'CUSTOMER') && (
          <p role="note" className="flex gap-2 rounded-md border-l-4 border-warning bg-warning-soft p-4 text-body-sm">
            <ShieldAlert aria-hidden="true" className="size-5 shrink-0 text-warning" />
            {t('screen.job.form.noCodeDuty')}
          </p>
        )}
        {audience !== 'customer' && progress.assessment && progress.repositories !== false && <AssessmentCopyLink jobId={jobId} />}
        {!progress.assessment && <DriftWarning jobId={jobId} />}
        <DisputeSection jobId={jobId} />
        {audience === 'mentor' && <JobTeamIssues jobId={jobId} />}
        {/* While Closing the closure is the next decision; otherwise the Milestones lead and the closure follows. */}
        {progress.state === 'CLOSING' && <ClosingSection jobId={jobId} />}
        {/* FR-11: the Customer answers the follow-ups here, and `assessment` is false for them by design, so the
            section decides for itself -- it renders nothing for a Mentor with none to send and a Customer with none
            to answer. */}
        <FollowUpSection jobId={jobId} />
        {/* A Job cancelled before it started has no Milestone, and nothing else says so in this column. */}
        {progress.state === 'CANCELLED' && progress.milestones.length === 0 && (
          <EmptyState compact icon={Ban} title={t('screen.progress.cancelledBeforeStart')} />
        )}
        {progress.milestones.length > 0 && (
          <section aria-labelledby="progress-milestones" className="flex flex-col gap-3">
            <h2 id="progress-milestones" className="text-h2">
              {t('screen.progress.milestones')}
            </h2>
            <ul className="flex flex-col gap-3">
              {progress.milestones.map((milestone) => (
                <MilestoneCard
                  key={milestone.milestoneId}
                  jobId={jobId}
                  milestone={milestone}
                  audience={audience}
                  nextToFund={milestone.milestoneId === nextToFund}
                />
              ))}
            </ul>
          </section>
        )}
        {progress.state !== 'CLOSING' && <ClosureSection jobId={jobId} cancelled={progress.state === 'CANCELLED'} />}
        <CancellationSection jobId={jobId} />
        {progress.state === 'CLOSED' && <RatingSection jobId={jobId} />}
        {progress.state === 'CLOSED' && <JobPortfolioSection jobId={jobId} />}
        {audience === 'mentor' && (
          <section aria-labelledby="progress-crew" className="flex flex-col gap-3">
            <h2 id="progress-crew" className="text-h2">
              {t('screen.progress.crew')}
            </h2>
            {progress.crew.length === 0 ? (
              <EmptyState
                compact
                icon={Users}
                title={t(progress.state === 'CLOSED' || progress.state === 'CANCELLED' ? 'screen.crew.emptyEnded' : 'screen.crew.empty')}
              />
            ) : (
              <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
                {progress.crew.map((member) => (
                  <li key={member.accountId} className="px-4 py-3">
                    <CrewLine name={member.name} state={member.state} />
                  </li>
                ))}
              </Card>
            )}
          </section>
        )}
        {ownCrew && <OwnCrewSection jobId={jobId} />}
        {children}
      </div>
      <JobInfoCard jobId={jobId} progress={progress} audience={audience} />
    </div>
  )
}

/** While Closing the closure leads the page, so its place is held until its read answers. */
function ClosingSection({ jobId }: { jobId: string }) {
  const closure = useClosure(jobId)
  return closure.isPending ? <Skeleton className="h-48 w-full" /> : <ClosureSection jobId={jobId} />
}

/** A Self-mentored Job's Crew, by name, for its Customer: the active members, as the Mentor's own list reads them. */
function OwnCrewSection({ jobId }: { jobId: string }) {
  const crew = useMentorCrew(jobId)
  if (!crew.data) {
    return null
  }
  return (
    <section aria-labelledby="progress-crew" className="flex flex-col gap-3">
      <h2 id="progress-crew" className="text-h2">
        {t('screen.progress.crew')}
      </h2>
      {crew.data.members.length === 0 ? (
        <EmptyState compact icon={Users} title={t('screen.crew.empty')} />
      ) : (
        <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
          {crew.data.members.map((member) => (
            <li key={member.rowId} className="px-4 py-3">
              <CrewLine name={member.name} state="ACTIVE" githubLogin={member.githubLogin} joinedAt={member.joinedAt} />
            </li>
          ))}
        </Card>
      )}
    </section>
  )
}

/**
 * The Mentor's and the Crew's own way into an Assessment Job's private read-only copy (R6, Story 23.11b), under the
 * N-12 notice: their pending invitation on GitHub while it waits for them, the copy itself once they accepted. The
 * link is each viewer's own row of the Setup, which the server builds and nobody else's row carries; while the
 * invitation is still being sent the page says so, and with no row of their own -- before the copy, or once it is
 * gone -- there is no link at all. Nothing here names the Customer's Source Repository: a private Source would not
 * serve the team.
 */
function AssessmentCopyLink({ jobId }: { jobId: string }) {
  const setup = useSetup(jobId, ownLinkSettled)
  const own = setup.data ? ownGitHubLink(setup.data) : undefined
  if (!own) {
    const inviting = setup.data !== undefined && ownRow(setup.data)?.state === 'INVITING'
    return inviting ? (
      <p className="text-body-sm text-muted-foreground">{t('screen.progress.assessmentCopyInviting')}</p>
    ) : null
  }
  return (
    <a
      href={own.url}
      target="_blank"
      rel="noopener noreferrer nofollow"
      className="flex min-h-tap-min w-fit flex-wrap items-center gap-2 text-body-sm text-primary underline-offset-4 hover:underline md:min-h-6"
    >
      {t(own.accepted ? 'screen.progress.assessmentCopy' : 'screen.progress.assessmentCopyInvitation')}
      <span className="text-caption text-muted-foreground">{t('screen.job.setup.githubDomain')}</span>
      <ExternalLink aria-hidden="true" className="size-4 shrink-0" />
      <span className="sr-only"> ({t('screen.progress.externalLink')})</span>
    </a>
  )
}

/** FR-48: the Customer's options on an overdue Milestone; nothing happens by itself. */
function OverdueOptions({ jobId }: { jobId: string }) {
  const link = 'text-primary underline-offset-4 hover:underline'
  return (
    <p className="text-body-sm">
      {t('screen.progress.overdueOptions')} {t('screen.progress.overdueWait')},{' '}
      <Link to={`/cong-viec/${jobId}/thoa-thuan#doi-han`} className={link}>
        {t('screen.progress.overdueNewDate')}
      </Link>
      ,{' '}
      <a href="#huy-cong-viec" className={link}>
        {t('screen.progress.overdueCancel')}
      </a>
      ,{' '}
      <a href="#tranh-chap" className={link}>
        {t('screen.progress.overdueDispute')}
      </a>
      .
    </p>
  )
}

function MilestoneCard({
  jobId,
  milestone,
  audience,
  nextToFund,
}: {
  jobId: string
  milestone: MilestoneProgress
  audience: ProgressAudience
  nextToFund: boolean
}) {
  const textAudience = audience === 'customer' ? 'customer' : 'mentor'
  const text = milestoneStateText(milestone.state, textAudience, {
    nextToFund,
    // The due date has its own line in this card, so the badge does not say it a second time.
    roundsLeft: milestone.roundsLeft,
    revisionCriteria: milestone.revisionCriteria,
    autoAccepted: milestone.autoAccepted,
    refunded: milestone.refunded,
  })
  return (
    <Card as="li" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <h3 className="min-w-0 text-h3 wrap-anywhere">{t('screen.progress.milestone', { n: milestone.number, title: milestone.title })}</h3>
        <span className="flex flex-wrap gap-2">
          {milestone.overdueSince && (
            <StatusBadge tone="problem">
              {t('screen.progress.overdue', { date: formatDayMonth(milestone.overdueSince) })}
            </StatusBadge>
          )}
          <StatusBadge tone={milestoneStatusTone(milestone.state, textAudience, nextToFund)} className="whitespace-normal">
            {text}
          </StatusBadge>
        </span>
      </div>
      <p className="flex flex-wrap gap-x-5 gap-y-1 text-body-sm tabular-nums">
        {milestone.priceVnd != null && (
          <span>
            {formatVnd(milestone.priceVnd)} <TestTag />
          </span>
        )}
        {milestone.dueOn && (
          <span>
            {t('screen.progress.due', { date: formatCalendarDayMonth(milestone.dueOn) })}
            {/* FR-87: the date in force leads; the agreed date follows only when a rework or late funding moved it. */}
            {milestone.agreedDueOn && (
              <span className="text-muted-foreground">
                {' · '}
                {t('screen.progress.agreedDue', { date: formatCalendarDayMonth(milestone.agreedDueOn) })}
              </span>
            )}
          </span>
        )}
        {/* FR-28, AD-50: what the Milestone is to deliver, as the Agreement in force names it. */}
        {(milestone.objects ?? []).length > 0 && (
          <span>{t('screen.agreement.delivers', { list: objectNames(milestone.objects) })}</span>
        )}
        {/* FR-87, UX-DR129: a record of the current handover, never a problem colour, and nothing when on time. */}
        {milestone.daysLate != null && milestone.daysLate > 0 && (
          <span className="text-muted-foreground">{t('screen.progress.daysLate', { n: milestone.daysLate })}</span>
        )}
      </p>
      {milestone.overdueSince && audience === 'customer' && <OverdueOptions jobId={jobId} />}
    </Card>
  )
}
