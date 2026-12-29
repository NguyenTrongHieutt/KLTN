import { Link } from 'react-router'
import { StatusBadge } from '@/components/ui/status-badge'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import type { JobSummary } from './jobApi'
import { JobStateBadge } from './JobStateBadge'
import { StageStrip } from './StageStrip'
import { jobGrid, jobTile } from './jobTile'

/**
 * A divided list of the Customer's Jobs (CUS-7's groups, CUS-4's Jobs): the title, a meta line (the Product unless
 * `showProduct` is false, and the Job types), the last edit under it, and the state badge, with "Tự hướng dẫn" beside
 * it for a Job in `selfMentored`. A Draft links to its form.
 */
export function JobSummaryList({
  jobs,
  showProduct = true,
  label,
  selfMentored,
}: {
  jobs: JobSummary[]
  showProduct?: boolean
  label?: string
  /** The IDs of the Jobs the user mentors themself: the list's own read does not say it. */
  selfMentored?: ReadonlySet<string>
}) {
  return (
    <ul aria-label={label} className={jobGrid}>
      {jobs.map((job) => {
        const about = [
          showProduct ? job.productName : '',
          job.jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(', '),
        ]
          .filter((part) => part !== '')
          .join(' · ')
        return (
          <li key={job.id}>
            <Link
              to={job.state === 'DRAFT' ? `/cong-viec/${job.id}/sua` : `/cong-viec/${job.id}`}
              className={jobTile}
            >
              <span className="flex min-w-0 flex-col gap-1">
                <span title={job.title} className="line-clamp-2 text-label font-semibold wrap-anywhere">
                  {job.title}
                </span>
                <span className="flex flex-col text-caption text-muted-foreground">
                  {about !== '' && (
                    <span title={about} className="line-clamp-2 wrap-anywhere">
                      {about}
                    </span>
                  )}
                  {/* A line of its own, never clamped: the Job page does not say this date, and touch has no tooltip. */}
                  <span>{t('screen.job.editedOn', { date: formatDayMonth(job.updatedAt) })}</span>
                </span>
              </span>
              {/* The state, then where the Job stands among the seven stages, as its card on Trang chủ shows it
                  (2026-11-24): a tile no longer holds a title and a badge alone. A Job with no stage (cancelled)
                  shows the badge only. */}
              <span className="mt-auto flex flex-col gap-3">
                <span className="flex flex-wrap gap-2">
                  <JobStateBadge state={job.state} />
                  {selfMentored?.has(job.id) && (
                    <StatusBadge tone="neutral">{t('screen.reputation.selfMentoredTag')}</StatusBadge>
                  )}
                </span>
                <StageStrip state={job.state} compact />
              </span>
            </Link>
          </li>
        )
      })}
    </ul>
  )
}
