import type { ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { DisputeTrigger, FrozenBanner } from '@/features/dispute/DisputeSection'
import { t } from '@/i18n/t'
import { BusyBanner } from './BusyBanner'
import { NoCrewBanner } from '@/features/crew/NoCrew'
import { JobPhaseBadge, JobRoleLine } from './ByJobRole'
import type { Job } from './jobApi'
import { useJobRole } from './jobRoleApi'
import { hasStarted } from './jobState'
import { JobStateBadge } from './JobStateBadge'
import { audienceOf } from './jobStateText'
import { DriftWarning } from './DriftWarning'
import { SetupTracker } from './SetupTracker'
import { jobHeaderCard } from './jobFrame'
import { useJobProgress } from './progress/progressApi'
import { StageStrip } from './StageStrip'

/** The states before the Agreement, in which nothing can be disputed, so the header does not ask. */
const BEFORE_AGREEMENT = ['DRAFT', 'OPEN', 'SELECTING']

interface JobHeaderProps {
  title: string
  state: string
  meta: string
  status?: ReactNode
  /** The page's own actions, on the right of the title from 768 px (for example "Rút tin"). */
  actions?: ReactNode
  /** False where a former member still acts, so their read-only banner is left out. */
  formerNote?: boolean
  /** Tổng quan shows the seven named stages; the other tabs keep the one line and the seven segments. */
  namedStages?: boolean
  /** The tab row. */
  children: ReactNode
}

/**
 * The header card of every Job screen, for every role: the breadcrumb (on a phone only the way back, the title standing
 * right below it), the title with its state in the words of the caller's role in the Job and its phase (X6), the meta
 * line with "Bạn là: …" beside it, an optional status line such as the Crew's confirmations, the page's actions with
 * "Mở tranh chấp" after them while the server offers it (FR-52, EXPERIENCE.md "Job header"), the stage strip, and the
 * tabs along the card's bottom.
 */
export function JobHeaderCard({
  title,
  state,
  meta,
  status,
  actions,
  formerNote,
  namedStages = false,
  children,
}: JobHeaderProps) {
  const { jobId } = useParams()
  const view = useJobRole(jobId).data
  // The strip's stage 6 follows the Milestones: the same read the body under this card draws, so it is asked for once.
  const reads = state === 'ACTIVE' && view !== undefined && view.crewKind !== 'FORMER'
  const progress = useJobProgress(reads ? jobId : undefined)
  const handoverWaiting = progress.data?.milestones.some((milestone) => milestone.state === 'SUBMITTED')
  return (
    <div className={jobHeaderCard}>
      <nav aria-label={t('screen.job.detail.breadcrumb')} className="text-caption text-muted-foreground">
        <Link
          to="/cong-viec"
          className="-my-3 inline-flex min-h-tap-min items-center text-primary underline-offset-4 hover:underline md:my-0 md:min-h-6"
        >
          {t('screen.job.detail.breadcrumb')}
        </Link>
        <span className="hidden md:inline">
          {' '}
          / <span className="wrap-anywhere">{title}</span>
        </span>
      </nav>
      <div className="flex flex-wrap items-start justify-between gap-3">
        {/* A basis, so a long title wraps beside the actions and they drop below only on a narrow screen. */}
        <div className="flex min-w-0 flex-1 basis-80 flex-col gap-1">
          <div className="flex flex-wrap items-center gap-2">
            <PageHeading className="text-h2 md:text-h1">{title}</PageHeading>
            <JobStateBadge state={state as Job['state']} audience={view ? audienceOf(view.role) : undefined} />
            <JobPhaseBadge jobId={jobId} />
          </div>
          <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
            <p className="text-caption text-muted-foreground wrap-anywhere">{meta}</p>
            <JobRoleLine jobId={jobId} formerNote={formerNote} />
          </div>
          {status}
        </div>
        <div className="flex flex-wrap items-start gap-3 empty:hidden sm:justify-end">
          {actions}
          {jobId && view && !BEFORE_AGREEMENT.includes(state) && (
            // A Crew member who left, or whose Job has not started, reads only a Self-mentored Job's Dispute (AD-47).
            <DisputeTrigger
              jobId={jobId}
              selfMentoredOnly={view.role === 'CREW' && (view.crewKind === 'FORMER' || !hasStarted(state))}
            />
          )}
        </div>
      </div>
      <StageStrip state={state as Job['state']} compact={!namedStages} handoverWaiting={handoverWaiting} />
      {children}
    </div>
  )
}

/**
 * A Job tab's top (UX-DR17, UX-DR87): {@link JobHeaderCard}, and under it the Frozen line while a Dispute is open
 * (the Dispute itself is on Tổng quan), the Mentor's No-Crew banner (UX-DR104), the
 * step tracker's one line while the Job is Starting (UX-DR23; the steps themselves are on Tổng quan since 2026-11-24),
 * the busy banner while a precondition operation holds the Job (UX-DR21), and the Drift Warning from the Customer's
 * confirmation on (Starting, J7 or not, Active and Closing; Story 24.6). A former member reads the card alone, as their
 * Tổng quan does.
 */
export function JobHeader(props: Omit<JobHeaderProps, 'namedStages'>) {
  const { jobId } = useParams()
  const view = useJobRole(jobId).data
  const former = view?.crewKind === 'FORMER'
  const { state } = props
  return (
    <div className="flex flex-col gap-4">
      <JobHeaderCard {...props} />
      {/* Frozen first, for whoever the header would offer "Mở tranh chấp" to: the same rule as the button's. */}
      {jobId && view && !BEFORE_AGREEMENT.includes(state) && (
        <FrozenBanner jobId={jobId} selfMentoredOnly={view.role === 'CREW' && (former || !hasStarted(state))} />
      )}
      {jobId && !former && (
        <>
          <NoCrewBanner jobId={jobId} />
          {/* One line here: the steps themselves are Tổng quan's, so a tab's own content stays in view. */}
          {state === 'STARTING' && <SetupTracker jobId={jobId} compact />}
          {(state === 'ACTIVE' || state === 'CLOSING') && <BusyBanner jobId={jobId} />}
          {(state === 'STARTING' || state === 'ACTIVE' || state === 'CLOSING') && <DriftWarning jobId={jobId} />}
        </>
      )}
    </div>
  )
}
