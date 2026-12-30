import { BriefcaseBusiness } from 'lucide-react'
import { TestTag } from '@/components/TestTag'
import { Link, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { useMyApplications, type Application, type ApplicationStatus } from '@/features/matching/applicationApi'
import { useMyCrewApplications, type CrewApplication } from '@/features/matching/crewApplicationApi'
import { crewApplicationStateText } from '@/features/matching/crewText'
import type { TodoItem } from '@/features/notification/api'
import { useTodos } from '@/features/notification/hooks'
import { ExternalAccessSection } from '@/features/agreement/ExternalAccessSection'
import { TeamIssueSection } from '@/features/teamIssue/TeamIssueSection'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { useEdgeFade } from '@/components/ui/useEdgeFade'
import { cn } from '@/lib/utils'
import { useJobs, type JobState, type JobSummary } from './jobApi'
import { useMyJobs, type MyJob, type RoleInJob } from './jobRoleApi'
import { JobStateBadge } from './JobStateBadge'
import { audienceOf } from './jobStateText'
import { JobSummaryList } from './JobSummaryList'
import { StageStrip } from './StageStrip'
import { jobGrid, jobTile } from './jobTile'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge } from '@/components/ui/status-badge'

/** CUS-7's segments (UX-DR86), as `?vai-tro=` keeps them: the Jobs the user posts, mentors, and joins. */
type Segment = 'dang' | 'huong-dan' | 'tham-gia'

const SEGMENTS: Segment[] = ['dang', 'huong-dan', 'tham-gia']

// A Self-mentored Job is listed with the Jobs the user posts, never with the ones they mentor (AD-47).
const SEGMENT_OF: Record<RoleInJob, Segment> = {
  CUSTOMER: 'dang',
  MENTOR: 'huong-dan',
  CUSTOMER_MENTOR: 'dang',
  CREW: 'tham-gia',
}

/** A Crew Application's few words for its pill; any other status is closed. Its full state stands under the title. */
const CREW_PILL: Partial<Record<CrewApplication['status'], MessageKey>> = {
  PENDING: 'screen.job.segments.applicationPending',
  PICKED: 'screen.job.segments.applicationPicked',
}

/** A bid still in play counts in "Việc tôi hướng dẫn" (UX-DR86): sent, picked, or on hold. */
const PENDING: ApplicationStatus[] = ['SUBMITTED', 'SELECTED', 'ON_HOLD']

/**
 * The bids listed beside the Jobs the user mentors: a chosen bid whose Job is one of them is that Job now. Its row
 * would list the Job twice, and nothing about it still waits (seen 2026-11-24), so the neutral count leaves it out too.
 */
function besideMentored(jobs: MyJob[], bids: Application[]): Application[] {
  const mentored = new Set(jobs.filter((job) => job.role === 'MENTOR').map((job) => job.jobId))
  return bids.filter((bid) => !(bid.status === 'SELECTED' && mentored.has(bid.jobId)))
}

/**
 * CUS-7 "Công việc" (`/cong-viec`, FR-9, UX-DR66, UX-DR86, Story 20.6), the one list of every Job the user holds a
 * role in, which MEN-4 and STU-4 merged into: the Toggle Group "Việc tôi đăng" · "Việc tôi hướng dẫn" · "Việc tôi
 * tham gia". Each segment counts its open to-dos in red, a to-do counting for the role it carries or else for the
 * user's role in its Job; beside it, in a neutral count, "Việc tôi hướng dẫn" shows the pending bids and "Việc tôi tham
 * gia" the pending Crew Applications (Story 21.4), which wait on someone else. A segment with nothing is hidden, and
 * so is the control when one is left; "Việc tôi hướng dẫn" shows while the user mentors a Job or has any bid, closed
 * ones included, and "Việc tôi tham gia" while they are on a Crew or have any Crew Application. The URL keeps the
 * segment (`?vai-tro=`); without one, the segment of the most urgent to-do opens, once the to-dos are read. "Việc tôi tham gia" lists the Crew Applications with their state, the
 * running Jobs and then the past ones, those left included. With no Job, no bid and no Crew Application, "Bạn chưa có
 * công việc nào." leads to "Tìm việc". Nothing shows until the Jobs, the bids and the Crew Applications are read, and
 * a failed read shows its error.
 */
export function JobsPage() {
  usePageTitle(t('screen.job.title'))
  const mine = useMyJobs()
  const bids = useMyApplications()
  const crew = useMyCrewApplications()
  const both = {
    isPending: mine.isPending || bids.isPending || crew.isPending,
    isError: mine.isError || bids.isError || crew.isError,
    isLoadingError: mine.isLoadingError || bids.isLoadingError || crew.isLoadingError,
    error: mine.error ?? bids.error ?? crew.error,
    refetch: () => Promise.all([mine.refetch(), bids.refetch(), crew.refetch()]),
  }
  return (
    <Page>
      <PageHeading inNavigation>{t('screen.job.heading')}</PageHeading>
      <RegionState query={both} skeleton={<Skeleton className="h-48 w-full" />}>
        {mine.data && bids.data && crew.data && <Segments jobs={mine.data} bids={bids.data} crew={crew.data} />}
      </RegionState>
    </Page>
  )
}

function Segments({ jobs, bids, crew }: { jobs: MyJob[]; bids: Application[]; crew: CrewApplication[] }) {
  const todoQuery = useTodos()
  const todos = todoQuery.data?.items ?? []
  const [params, setParams] = useSearchParams()
  const pending = besideMentored(jobs, bids).filter((bid) => PENDING.includes(bid.status))
  const shown = SEGMENTS.filter(
    (segment) =>
      jobs.some((job) => SEGMENT_OF[job.role] === segment) ||
      (segment === 'huong-dan' && bids.length > 0) ||
      (segment === 'tham-gia' && crew.length > 0),
  )
  if (shown.length === 0) {
    return (
      <EmptyState
        icon={BriefcaseBusiness}
        title={t('screen.job.empty')}
        action={
          <Link to="/tim-viec" className={buttonVariants()}>
            {t('screen.job.emptyCta')}
          </Link>
        }
      />
    )
  }
  // A to-do counts for the role it carries, or else for the user's role in its Job.
  const segmentOf = (todo: TodoItem): Segment | undefined => {
    const role = todo.role ?? jobs.find((job) => job.jobId === todo.jobId)?.role
    return role === undefined ? undefined : SEGMENT_OF[role]
  }
  // Red counts only what waits on the user (their to-dos); bids and Crew Applications that wait on someone else get a
  // neutral count, so the badge never says "việc cần làm" where Tổng quan says there is none.
  const counts = Object.fromEntries(
    SEGMENTS.map((segment) => [segment, todos.filter((todo) => segmentOf(todo) === segment).length]),
  ) as Record<Segment, number>
  const waiting: Record<Segment, number> = {
    dang: 0,
    'huong-dan': pending.length,
    'tham-gia': crew.filter((application) => application.status === 'PENDING').length,
  }
  const asked = params.get('vai-tro') as Segment | null
  const chosen = asked !== null && shown.includes(asked)
  if (!chosen && todoQuery.isPending) {
    return <Skeleton className="h-48 w-full" />
  }
  const urgent = todos.map(segmentOf).find((segment) => segment !== undefined && shown.includes(segment))
  const current: Segment = chosen ? asked : (urgent ?? shown[0])
  return (
    <>
      {shown.length > 1 && (
        <SegmentRow
          shown={shown}
          current={current}
          counts={counts}
          waiting={waiting}
          onPick={(segment) => setParams({ 'vai-tro': segment }, { replace: true })}
        />
      )}
      {current === 'dang' && (
        <PostedJobs
          selfMentored={new Set(jobs.filter((job) => job.role === 'CUSTOMER_MENTOR').map((job) => job.jobId))}
        />
      )}
      {current === 'huong-dan' && <MentoredJobs jobs={jobs.filter((job) => job.role === 'MENTOR')} bids={bids} />}
      {current === 'tham-gia' && <JoinedJobs jobs={jobs.filter((job) => job.role === 'CREW')} crew={crew} />}
    </>
  )
}

/**
 * The role segments. Where they do not fit (a phone with three), the row scrolls sideways, as EXPERIENCE.md asks of
 * CUS-7: no scroll bar, the edge that hides a segment fades, and the chosen one is kept whole in view.
 */
function SegmentRow({
  shown,
  current,
  counts,
  waiting,
  onPick,
}: {
  shown: Segment[]
  current: Segment
  counts: Record<Segment, number>
  waiting: Record<Segment, number>
  onPick: (segment: Segment) => void
}) {
  const { ref, className } = useEdgeFade<HTMLDivElement>('[aria-pressed="true"]', `${current}:${shown.length}`)
  return (
    // The card is not the scrolling row: a faded edge would take the card's shadow and corner with it.
    <div className="max-w-full self-start rounded-lg bg-card p-1 shadow-card">
      <div
        ref={ref}
        role="group"
        aria-label={t('screen.job.segments.label')}
        className={cn('relative flex gap-1', className)}
      >
        {shown.map((segment) => (
          <button
            key={segment}
            type="button"
            aria-pressed={segment === current}
            onClick={() => onPick(segment)}
            className={cn(
              'inline-flex min-h-tap-min shrink-0 scroll-mx-10 items-center gap-2 rounded-md px-3 text-label whitespace-nowrap focus-visible:-outline-offset-2 md:min-h-control-compact',
              segment === current
                ? 'bg-primary-soft font-semibold text-primary'
                : 'text-muted-foreground hover:bg-muted hover:text-foreground',
            )}
          >
            {t(`screen.job.segments.${segment}` as MessageKey)}
            {counts[segment] > 0 && (
              <span className="rounded-full bg-destructive px-1.5 text-tag text-destructive-foreground">
                <span className="sr-only">{t('screen.job.segments.todos', { n: counts[segment] })}</span>
                <span aria-hidden="true">{counts[segment]}</span>
              </span>
            )}
            {waiting[segment] > 0 && (
              <span className="rounded-full bg-border px-1.5 text-tag text-muted-foreground">
                <span className="sr-only">{t('screen.job.segments.waiting', { n: waiting[segment] })}</span>
                <span aria-hidden="true">{waiting[segment]}</span>
              </span>
            )}
          </button>
        ))}
      </div>
    </div>
  )
}

type Group = 'Decide' | 'Active' | 'Open' | 'Draft' | 'Ended'

/** CUS-7's groups of the posted Jobs (UX-DR66). */
const GROUPS: Group[] = ['Decide', 'Active', 'Open', 'Draft', 'Ended']

const GROUP_OF: Record<JobState, Group> = {
  DRAFT: 'Draft',
  OPEN: 'Open',
  SELECTING: 'Decide',
  AGREEMENT: 'Decide',
  STARTING: 'Active',
  ACTIVE: 'Active',
  CLOSING: 'Active',
  CLOSED: 'Ended',
  CANCELLED: 'Ended',
}

/**
 * "Việc tôi đăng": the Jobs the user posted, grouped as Cần bạn quyết định · Đang thực hiện · Đang tìm người
 * hướng dẫn · Bản nháp · Đã kết thúc, a Draft linking to its form.
 */
function PostedJobs({ selfMentored }: { selfMentored: ReadonlySet<string> }) {
  const jobs = useJobs()
  const items = jobs.data ?? []
  return (
    <RegionState query={jobs} skeleton={<Skeleton className="h-48 w-full" />}>
      {/* Only the groups that hold a Job (2026-11-23): empty groups no longer stack above the real ones. */}
      {items.length === 0 ? (
        <p className="text-body-sm text-muted-foreground">{t('screen.job.groupEmpty')}</p>
      ) : (
        GROUPS.filter((group) => items.some((job) => GROUP_OF[job.state] === group)).map((group) => (
          <JobGroup
            key={group}
            group={group}
            jobs={items.filter((job) => GROUP_OF[job.state] === group)}
            selfMentored={selfMentored}
          />
        ))
      )}
    </RegionState>
  )
}

function JobGroup({
  group,
  jobs,
  selfMentored,
}: {
  group: Group
  jobs: JobSummary[]
  selfMentored: ReadonlySet<string>
}) {
  const id = `jobs-${group}`
  return (
    <section aria-labelledby={id} className="flex flex-col gap-3">
      <h2 id={id} className="text-h2">
        {t(`screen.job.group${group}` as MessageKey)}{' '}
        <span className="font-normal text-muted-foreground">{t('screen.job.groupCount', { n: jobs.length })}</span>
      </h2>
      {jobs.length === 0 ? (
        <p className="text-body-sm text-muted-foreground">{t('screen.job.groupEmpty')}</p>
      ) : (
        <JobSummaryList jobs={jobs} selfMentored={selfMentored} />
      )}
    </section>
  )
}

type BidGroup = 'waiting' | 'held' | 'ended'

const BID_GROUP_OF: Record<ApplicationStatus, BidGroup> = {
  SUBMITTED: 'waiting',
  SELECTED: 'waiting',
  ON_HOLD: 'held',
  CLOSED: 'ended',
  WITHDRAWN: 'ended',
}

/**
 * "Việc tôi hướng dẫn" (formerly MEN-4, UX-DR78): the Jobs the user mentors, in the Mentor's words, the running ones
 * first and then the past ones, and their bids by where they stand (waiting, on hold, ended), each linking to its Job
 * Post.
 */
function MentoredJobs({ jobs, bids }: { jobs: MyJob[]; bids: Application[] }) {
  const open = besideMentored(jobs, bids)
  const running = jobs.filter((job) => GROUP_OF[job.state] !== 'Ended')
  const past = jobs.filter((job) => GROUP_OF[job.state] === 'Ended')
  return (
    <>
      {(running.length > 0 || jobs.length === 0) && (
        <section aria-labelledby="mentor-jobs" className="flex flex-col gap-3">
          <h2 id="mentor-jobs" className="text-h2">
            {t('screen.matching.mentor.jobs')}
          </h2>
          {jobs.length === 0 ? (
            <EmptyState compact icon={BriefcaseBusiness} title={t('screen.matching.mentor.noJobs')} />
          ) : (
            <JobRows jobs={running} />
          )}
        </section>
      )}
      {past.length > 0 && (
        <section aria-labelledby="mentor-past" className="flex flex-col gap-3">
          <h2 id="mentor-past" className="text-h2">
            {t('screen.job.segments.pastTitle')}
          </h2>
          <JobRows jobs={past} />
        </section>
      )}
      {(['waiting', 'held', 'ended'] as const).map((group) => (
        <BidGroupSection key={group} group={group} items={open.filter((bid) => BID_GROUP_OF[bid.status] === group)} />
      ))}
    </>
  )
}

function BidGroupSection({ group, items }: { group: BidGroup; items: Application[] }) {
  if (items.length === 0) {
    return null
  }
  const id = `applications-${group}`
  return (
    <section aria-labelledby={id} className="flex flex-col gap-3">
      <h2 id={id} className="text-h2">
        {t(`screen.matching.mentor.group_${group}` as MessageKey)}{' '}
        <span className="font-normal text-muted-foreground">· {items.length}</span>
      </h2>
      <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
        {items.map((application) => (
          <li key={application.id}>
            <Link
              to={`/tim-viec/${application.jobId}`}
              className="flex flex-wrap items-center gap-3 px-4 py-3 text-inherit no-underline hover:bg-muted/50"
            >
              <span className="flex min-w-60 grow flex-col gap-0.5">
                <span className="text-label font-semibold wrap-anywhere">{application.jobTitle}</span>
                <span className="text-caption text-muted-foreground">
                  {formatVnd(application.priceVnd)} <TestTag /> ·{' '}
                  {t('screen.matching.days', { n: application.timelineDays })} ·{' '}
                  {t('screen.matching.list.sent', { date: formatDayMonth(application.submittedAt) })}
                </span>
              </span>
              <StatusBadge tone="neutral" className="whitespace-normal">
                {t(
                  application.endReason
                    ? (`screen.matching.mentor.end_${application.endReason}` as MessageKey)
                    : (`screen.matching.mentor.status_${application.status}` as MessageKey),
                )}
              </StatusBadge>
            </Link>
          </li>
        ))}
      </Card>
    </section>
  )
}

/**
 * "Việc tôi tham gia" (formerly STU-4, FR-75, AD-41, UX-DR60, UX-DR86): the user's Crew Applications, each with its
 * state and a link to its Job Post (Story 21.4), a pick reading "Bạn được chọn · ký cam kết trước {date}", which the
 * user signs on MEN-3 (Story 21.5); then the Jobs they joined; then the past Jobs, those left included, a Job they
 * left marked "· đã rời"; then the internal complaints (FR-79).
 */
function JoinedJobs({ jobs, crew }: { jobs: MyJob[]; crew: CrewApplication[] }) {
  const active = jobs.filter((job) => job.crewKind === 'ACTIVE')
  const past = jobs.filter((job) => job.crewKind === 'FORMER')
  // An application that ended in joining is the Job under "Đang tham gia" now: listed here too, the Job stood twice
  // on the page (seen 2026-11-24).
  const joined = new Set(active.map((job) => job.jobId))
  const applications = crew.filter((application) => !joined.has(application.jobId))
  return (
    <>
      {applications.length > 0 && (
        <section aria-labelledby="crew-applications" className="flex flex-col gap-3">
          <h2 id="crew-applications" className="text-h2">
            {t('screen.job.segments.applicationsTitle')}{' '}
            <span className="font-normal text-muted-foreground">· {applications.length}</span>
          </h2>
          <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
            {applications.map((application) => (
              <li key={application.id}>
                <Link
                  to={`/tim-viec/${application.jobId}`}
                  className="flex flex-wrap items-center gap-3 px-4 py-3 text-inherit no-underline hover:bg-muted/50"
                >
                  <span className="flex min-w-60 grow flex-col gap-0.5">
                    <span className="text-label font-semibold wrap-anywhere">{application.jobTitle}</span>
                    <span className="text-caption text-muted-foreground">
                      {t('screen.matching.list.sent', { date: formatDayMonth(application.submittedAt) })}
                    </span>
                    <span className="text-caption text-muted-foreground">{crewApplicationStateText(application)}</span>
                  </span>
                  <StatusBadge tone={application.status === 'PICKED' ? 'waiting' : 'neutral'}>
                    {t(CREW_PILL[application.status] ?? 'screen.job.segments.applicationClosed')}
                  </StatusBadge>
                </Link>
              </li>
            ))}
          </Card>
        </section>
      )}
      {active.length > 0 && (
        <section aria-labelledby="jobs-joined" className="flex flex-col gap-3">
          <h2 id="jobs-joined" className="text-h2">
            {t('screen.crew.student.activeTitle')}
          </h2>
          <JobRows jobs={active} />
          {/* FR-66: the account for the Customer's invitations is given here, under the tile. A member is on at most
              one running Crew, so the section needs no Job name of its own. */}
          {active.map((job) => (
            <ExternalAccessSection key={job.jobId} jobId={job.jobId} level={3} />
          ))}
        </section>
      )}
      {past.length > 0 && (
        <section aria-labelledby="jobs-past" className="flex flex-col gap-3">
          <h2 id="jobs-past" className="text-h2">
            {t('screen.job.segments.pastTitle')}
          </h2>
          <JobRows jobs={past} />
        </section>
      )}
      <TeamIssueSection />
    </>
  )
}

/** Jobs as tiles to their JOB-1, in the words of the caller's role in each; one the user left marked "· đã rời". */
function JobRows({ jobs }: { jobs: MyJob[] }) {
  return (
    <ul className={jobGrid}>
      {jobs.map((job) => (
        <li key={job.jobId}>
          <Link to={`/cong-viec/${job.jobId}`} className={jobTile}>
            <span className="flex min-w-0 flex-col gap-1">
              {/* Not clamped once left: "· đã rời" ends the title, and a clamp would hide it. */}
              <span
                title={job.title}
                className={cn('text-label font-semibold wrap-anywhere', !job.left && 'line-clamp-2')}
              >
                {job.left ? t('screen.job.segments.left', { job: job.title }) : job.title}
              </span>
              <span className="line-clamp-2 text-caption text-muted-foreground wrap-anywhere">{job.productName}</span>
            </span>
            <span className="mt-auto flex flex-col gap-3">
              <span>
                <JobStateBadge state={job.state} audience={audienceOf(job.role)} short />
              </span>
              <StageStrip state={job.state} compact />
            </span>
          </Link>
        </li>
      ))}
    </ul>
  )
}
