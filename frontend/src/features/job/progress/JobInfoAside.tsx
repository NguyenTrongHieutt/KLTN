import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { Card } from '@/components/ui/card'
import { DescriptionList, type DescriptionItem } from '@/components/ui/description-list'
import type { Job, JobState } from '@/features/job/jobApi'
import { jobBody, jobBodyWithAside } from '@/features/job/jobFrame'
import { useJobRole } from '@/features/job/jobRoleApi'
import { hasStarted } from '@/features/job/jobState'
import { t } from '@/i18n/t'
import { formatCalendarDayMonth, formatDayMonth } from '@/lib/dates'
import { cn } from '@/lib/utils'
import type { ProgressAudience } from './ProgressOverview'
import { useJobProgress, type JobProgress } from './progressApi'

/** Where the side column sticks under the sticky top bar from 1024 px. */
const STICKY = 'lg:sticky lg:top-[calc(var(--spacing-header-height)+1.5rem)] lg:self-start'

/**
 * Every Job tab's body (UX-DR17): the tab's content in the main column and, from 1024 px, the side column
 * "Thông tin công việc" once the Job has started, and on a Cancelled Job that had, so the main column keeps one width on
 * every tab. With no side column to draw (before the start, or a progress read that answers nothing) the content takes
 * the whole width. `aside` is the side column of a Job that has none of its own yet: the Open Job's.
 */
export function JobTabBody({
  jobId,
  state,
  aside,
  children,
}: {
  jobId: string
  state?: JobState
  aside?: ReactNode
  children: ReactNode
}) {
  const view = useJobRole(jobId).data
  const role = view?.role
  // A member who left reads no progress of the Job, so their tabs have no side column.
  const reads = state !== undefined && (hasStarted(state) || state === 'CANCELLED') && view?.crewKind !== 'FORMER'
  // Shared with Tổng quan, so it is cached.
  const progress = useJobProgress(reads ? jobId : undefined)
  // The column's place is held while the first read is on its way, so the content does not jump when it answers.
  const info = reads && (progress.data !== undefined || !progress.isError)
  return (
    <div className={cn(jobBody, (aside || info) && jobBodyWithAside)}>
      <div className="flex min-w-0 flex-col gap-6">{children}</div>
      {aside}
      {info && progress.data && <JobInfoCard progress={progress.data} audience={role === 'MENTOR' ? 'mentor' : 'customer'} />}
    </div>
  )
}

/**
 * "Thông tin công việc" (UX-DR19): the next due date and the people (the Mentor, and for the Mentor the Crew still on
 * it). The Product is in the Job's header on every tab, so it is not said here a second time (2026-11-24). It sticks
 * under the top bar while the main column scrolls.
 */
export function JobInfoCard({ progress, audience }: { progress: JobProgress; audience: ProgressAudience }) {
  const nextDue = progress.milestones.find(
    (milestone) => milestone.dueOn && !['ACCEPTED', 'CANCELLED', 'SETTLED'].includes(milestone.state),
  )
  // An ended Job has no due date ahead of it, so it says nothing about one.
  const over = progress.state === 'CLOSED' || progress.state === 'CANCELLED'
  const deadline = {
    term: t('screen.progress.deadline'),
    value: nextDue?.dueOn
      ? t('screen.progress.deadlineLine', { n: nextDue.number, date: formatCalendarDayMonth(nextDue.dueOn) })
      : t('screen.progress.noDeadline'),
  }
  return (
    <SideCard
      items={[
        ...(over ? [] : [deadline]),
        {
          term: t('screen.progress.people'),
          value: (
            <span className="flex flex-col">
              <span>{t('screen.progress.mentor', { name: progress.mentorName })}</span>
              {audience === 'mentor' &&
                progress.crew
                  .filter((member) => member.state !== 'RELEASED')
                  .map((member) => <span key={member.accountId}>{t('screen.progress.member', { name: member.name })}</span>)}
            </span>
          ),
        },
      ]}
    />
  )
}

/** The same one card while the Job Post is Open: when the post lapses, and the Product it is about. */
export function PostingInfoCard({ job, lapsesAt }: { job: Job; lapsesAt: string }) {
  return (
    <SideCard
      items={[
        { term: t('screen.job.detail.lapses'), value: formatDayMonth(lapsesAt) },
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
