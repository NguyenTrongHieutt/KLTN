import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Card } from '@/components/ui/card'
import { DescriptionList, type DescriptionItem } from '@/components/ui/description-list'
import { useCrewMe } from '@/features/crew/crewApi'
import type { Job, JobState } from '@/features/job/jobApi'
import { jobBody, jobBodyWithAside } from '@/features/job/jobFrame'
import { useJobRole } from '@/features/job/jobRoleApi'
import { hasStarted } from '@/features/job/jobState'
import { t } from '@/i18n/t'
import { formatCalendarDayMonth, formatDayMonth } from '@/lib/dates'
import { cn } from '@/lib/utils'
import type { ProgressAudience } from './ProgressOverview'
import { hasJobInfo } from './jobInfo'
import { useJobProgress, type JobProgress } from './progressApi'

/** Where the side column sticks under the sticky top bar from 1024 px. */
const STICKY = 'lg:sticky lg:top-[calc(var(--spacing-header-height)+1.5rem)] lg:self-start'

/**
 * Every Job tab's body (UX-DR17): the tab's content in the main column and, from 1024 px, the side column
 * "Thông tin công việc" once the Job has started, and on a Cancelled Job that had, so the main column keeps one width
 * from tab to tab. With no side column to draw (a progress read that answers nothing, a card with nothing to say) the
 * content takes the whole width. `aside` is the side column of a tab whose Job has not started (Open to Starting): the
 * overview's, and the Customer's other tabs through `asideBeforeStart`.
 */
export function JobTabBody({
  jobId,
  state,
  aside,
  sideColumn = true,
  children,
}: {
  jobId: string
  state?: JobState
  aside?: ReactNode
  /**
   * False on a tab that is two panes itself (the handover list and its report) or holds a wide table (a Crew member's
   * payment tab), which then keeps the whole width.
   */
  sideColumn?: boolean
  children: ReactNode
}) {
  const view = useJobRole(jobId).data
  const role = view?.role
  // A member who left reads no progress of the Job, so their tabs have no side column.
  const reads =
    sideColumn && state !== undefined && (hasStarted(state) || state === 'CANCELLED') && view?.crewKind !== 'FORMER'
  // Shared with Tổng quan, so it is cached.
  const progress = useJobProgress(reads ? jobId : undefined)
  // The column's place is held while the first read is on its way, so the content does not jump when it answers. A
  // read that failed is asked again every 30 s and is pending each time: the place is not held again for those.
  // Only a Crew member's own read says their Job is self-mentored (the same read the card makes).
  const me = useCrewMe(jobId, reads && role === 'CREW')
  const selfMentored = role === 'CUSTOMER_MENTOR' || me.data?.selfMentored === true
  const info =
    reads && (progress.data !== undefined ? hasJobInfo(progress.data, selfMentored) : progress.errorUpdateCount === 0)
  return (
    <div className={cn(jobBody, (aside || info) && jobBodyWithAside)}>
      <div className="flex min-w-0 flex-col gap-6">{children}</div>
      {aside}
      {info && progress.data && (
        <JobInfoCard
          jobId={jobId}
          progress={progress.data}
          audience={role === 'MENTOR' ? 'mentor' : role === 'CREW' ? 'crew' : 'customer'}
        />
      )}
    </div>
  )
}

/**
 * "Thông tin công việc" (UX-DR19): the next due date and the people (the Mentor, and for the Mentor the Crew still on
 * it). A Crew member reads the Mentor's name alone, under "Người hướng dẫn", and a Self-mentored Job, which has no
 * Mentor, names its Customer as that. A handed-over Milestone is no deadline ahead: it waits for its acceptance. The
 * Product is in the Job's header on every tab, so it is not said here a second time (2026-11-24). It sticks under the
 * top bar while the main column scrolls.
 */
export function JobInfoCard({
  jobId,
  progress,
  audience,
}: {
  jobId: string
  progress: JobProgress
  audience: ProgressAudience
}) {
  const role = useJobRole(jobId).data?.role
  // Only a Crew member's own read says their Job is self-mentored; the Crew pages' headers already ask for it.
  const me = useCrewMe(jobId, role === 'CREW')
  const selfMentored = role === 'CUSTOMER_MENTOR' || me.data?.selfMentored === true
  const open = progress.milestones.filter((milestone) => !['ACCEPTED', 'CANCELLED', 'SETTLED'].includes(milestone.state))
  const nextDue = open.find((milestone) => milestone.dueOn && milestone.state !== 'SUBMITTED')
  const handedOver = open.find((milestone) => milestone.state === 'SUBMITTED')
  // An ended Job has no due date ahead of it, so it says nothing about one.
  const over = progress.state === 'CLOSED' || progress.state === 'CANCELLED'
  const deadline = {
    term: t('screen.progress.deadline'),
    value: nextDue?.dueOn
      ? t('screen.progress.deadlineLine', { n: nextDue.number, date: formatCalendarDayMonth(nextDue.dueOn) })
      : handedOver
        ? t('screen.progress.handedOver', { n: handedOver.number })
        : t('screen.progress.noDeadline'),
  }
  const crew = audience === 'mentor' ? progress.crew.filter((member) => member.state !== 'RELEASED') : []
  const people: DescriptionItem = selfMentored
    ? { term: t('screen.progress.selfMentor'), value: progress.mentorName }
    : audience === 'crew'
      ? { term: t('screen.progress.mentorTerm'), value: progress.mentorName }
      : {
          term: t('screen.progress.people'),
          value: (
            <span className="flex flex-col">
              <span>{t('screen.progress.mentor', { name: progress.mentorName })}</span>
              {crew.map((member) => (
                <span key={member.accountId}>{t('screen.progress.member', { name: member.name })}</span>
              ))}
            </span>
          ),
        }
  // A Self-mentored Job's Customer may have no Mentor profile to name them by; then the card says nobody. An ended
  // Job has no deadline either: with nothing to say there is no card, and the bodies keep no column for it.
  const named = !selfMentored || progress.mentorName !== ''
  if (!hasJobInfo(progress, selfMentored)) {
    return null
  }
  return <SideCard items={[...(over ? [] : [deadline]), ...(named ? [people] : [])]} />
}

/**
 * The same one card before the Job starts: when an Open post lapses, the Mentor once one is chosen (a Self-mentored Job
 * has none), and the Product.
 */
export function OverviewInfoCard({ job, lapsesAt }: { job: Job; lapsesAt?: string }) {
  const mentor = job.selfMentored ? undefined : job.mentor?.displayName
  return (
    <SideCard
      items={[
        ...(lapsesAt ? [{ term: t('screen.job.detail.lapses'), value: formatDayMonth(lapsesAt) }] : []),
        ...(mentor ? [{ term: t('screen.progress.people'), value: t('screen.progress.mentor', { name: mentor }) }] : []),
        {
          term: t('screen.job.detail.product'),
          value: (
            <Link
              to={`/san-pham/${job.productId}`}
              className="inline-flex min-h-tap-min items-center text-primary underline-offset-4 wrap-anywhere hover:underline md:min-h-6"
            >
              {job.productName}
            </Link>
          ),
        },
      ]}
    />
  )
}

function SideCard({ items }: { items: DescriptionItem[] }) {
  return (
    <aside aria-label={t('screen.progress.aside')} className={STICKY}>
      <Card as="section" className="flex flex-col gap-4">
        <h2 className="text-h3">{t('screen.progress.aside')}</h2>
        <DescriptionList stacked items={items} />
      </Card>
    </aside>
  )
}
