import { Star } from 'lucide-react'
import { t, type MessageKey } from '@/i18n/t'
import { formatMonthYear } from '@/lib/dates'
import type { HeadingLevel } from './headingLevel'
import { LevelHeading } from './LevelHeading'
import type { PortfolioEntry } from './historyApi'
import { StatusBadge } from '@/components/ui/status-badge'

/**
 * A profile's visible Rating summary in one role (AD-33): "{avg} sao ({n} lượt từ …)", "Mới" for a Mentor with no
 * Job closed with Accepted work, or "Chưa có lượt chấm sao".
 */
export function RatingLine({
  average,
  count,
  from,
  newcomer = false,
}: {
  average?: number
  count: number
  /** Who gave the Ratings: Customers rate a Mentor, Mentors rate a Crew member. */
  from: 'customers' | 'mentors'
  newcomer?: boolean
}) {
  if (count > 0 && average != null) {
    return (
      <p className="flex flex-wrap items-center gap-1.5 text-body-sm">
        <Star aria-hidden="true" className="size-4 fill-warning text-warning" />
        <span className="font-semibold">
          {t('screen.reputation.average', { average: average.toLocaleString('vi-VN', { maximumFractionDigits: 1 }) })}
        </span>
        <span className="text-muted-foreground">
          {t(from === 'customers' ? 'screen.reputation.fromCustomers' : 'screen.reputation.fromMentors', {
            n: count,
          })}
        </span>
      </p>
    )
  }
  if (newcomer) {
    return (
      <StatusBadge tone="progress">
        {t('screen.reputation.new')}
      </StatusBadge>
    )
  }
  return <p className="text-body-sm text-muted-foreground">{t('screen.reputation.none')}</p>
}

/**
 * "Hồ sơ năng lực" (FR-50): entries the platform makes from real Jobs; its caller leaves the section out while
 * there are none. Each shows its facts from records, the Rating once visible, the summary the Customer approved,
 * and the Product name only if allowed.
 */
export function PortfolioSection({
  entries,
  headingId,
  level = 2,
}: {
  entries: PortfolioEntry[]
  headingId: string
  /** The heading's level: 2 on its own, one below its history's inside one. */
  level?: HeadingLevel
}) {
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <LevelHeading level={level} id={headingId} className={level === 2 ? 'text-h3' : 'text-label font-semibold'}>
          {t('screen.reputation.portfolio')}
        </LevelHeading>
        <span className="text-caption text-muted-foreground">{t('screen.reputation.portfolioNote')}</span>
      </div>
      {/* One column, so a long summary leaves no blank neighbour. Each entry is a bordered box, as on the Job: it
          already sits inside a history's card. */}
      <ul className="grid gap-3">
        {entries.map((entry) => (
          <li
            key={`${entry.title}-${entry.closedAt}`}
            className="flex min-w-0 flex-col gap-1 rounded-md border border-border bg-background p-3"
          >
            <div className="flex flex-wrap items-center gap-2">
              <p className="min-w-0 text-label font-semibold wrap-anywhere">
                {entry.title || t('screen.reputation.portfolioFacts.untitled')}
              </p>
              {entry.selfMentored && <StatusBadge tone="neutral">{t('screen.reputation.selfMentoredTag')}</StatusBadge>}
            </div>
            {entry.productName && <p className="text-caption wrap-anywhere">{entry.productName}</p>}
            <p className="text-caption text-muted-foreground">
              {[
                entry.jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(' · '),
                formatMonthYear(entry.closedAt),
                t('screen.reputation.milestones', { n: entry.milestones }),
              ].join(' · ')}
            </p>
            <EntryFacts entry={entry} />
            {entry.skills.length > 0 && (
              <p className="text-caption text-muted-foreground wrap-anywhere">{entry.skills.join(' · ')}</p>
            )}
            {entry.summary && <p className="text-body-sm wrap-anywhere whitespace-pre-line">{entry.summary}</p>}
          </li>
        ))}
      </ul>
    </section>
  )
}

/**
 * The frozen facts of one entry. A fact the server sends as absent is left out, never drawn as zero: vibefix
 * freezes no count for a Job it did not count -- an entry from before Story 24.2, an Assessment Job, or a commit
 * list GitHub's compare had cut -- and a zero here would assert that the person contributed nothing.
 */
function EntryFacts({ entry }: { entry: PortfolioEntry }) {
  const fact =
    entry.role === 'MENTOR'
      ? entry.milestonesHandedOver != null &&
        t('screen.reputation.portfolioFacts.milestonesHandedOver', { n: entry.milestonesHandedOver })
      : entry.commitsAuthored != null &&
        t('screen.reputation.portfolioFacts.commitsAuthored', { n: entry.commitsAuthored })
  const facts = fact === false ? [] : [fact]
  return (
    <p className="flex flex-wrap items-center gap-1.5 text-caption">
      <span>{facts.join(' · ')}</span>
      {entry.rating != null && (
        <span className="flex items-center gap-1">
          <Star aria-hidden="true" className="size-3.5 fill-warning text-warning" />
          {t('screen.reputation.portfolioFacts.rating', { n: entry.rating })}
        </span>
      )}
    </p>
  )
}
