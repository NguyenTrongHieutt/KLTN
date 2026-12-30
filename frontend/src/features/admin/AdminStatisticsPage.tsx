import { useQuery } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { t, type MessageKey } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { Card } from '@/components/ui/card'

type Statistic = components['schemas']['StatisticView']

/** A Job's life in order: Draft, then the order of the Job filter chips on ADM-5. */
const JOB_STATES = ['DRAFT', 'OPEN', 'SELECTING', 'AGREEMENT', 'STARTING', 'ACTIVE', 'CLOSING', 'CLOSED', 'CANCELLED']

/**
 * A group's rows as shown: the server sends them by key, so Job states are put in the order of a Job's life (an unknown
 * one last), and no locked account is a known zero rather than a missing figure.
 */
function rowsOf(group: { group: string; counts: Statistic[] }): Statistic[] {
  if (group.group === 'jobsByState') {
    const place = (key: string) => (JOB_STATES.includes(key) ? JOB_STATES.indexOf(key) : JOB_STATES.length)
    return [...group.counts].sort((a, b) => place(a.key) - place(b.key))
  }
  if (group.group === 'lockedAccounts' && group.counts.length === 0) {
    return [{ key: 'LOCKED', value: 0, unit: 'COUNT' }]
  }
  return group.counts
}

/** The key's label in `vi.json`; a key without one (a new Job Type, say) shows as it is. */
function keyLabel(group: string, key: string): string {
  const path = `screen.admin.statistics.key.${group}.${key}`
  const label = t(path as MessageKey)
  return label === path ? key : label
}

/** A count as it is; a rate as "75,5 %"; an average as "4,5"; days as "3,2 ngày" (all three sent in tenths). */
function formatted(statistic: Statistic): string {
  const oneDecimal = (statistic.value / 10).toLocaleString('vi-VN', { minimumFractionDigits: 1, maximumFractionDigits: 1 })
  switch (statistic.unit) {
    case 'PERCENT_TENTHS':
      return `${oneDecimal} %`
    case 'AVERAGE_TENTHS':
      return oneDecimal
    case 'DAYS_TENTHS':
      return t('screen.admin.statistics.days', { n: oneDecimal })
    default:
      return statistic.value.toLocaleString('vi-VN')
  }
}

/**
 * A bar's share of its track: counts against the group's largest count, rates out of 100 %, averages out of 5. Days
 * have no natural maximum (a count of days is not a share of anything), so they get no bar, only their figure.
 */
function width(statistic: Statistic, maxCount: number): number | undefined {
  switch (statistic.unit) {
    case 'PERCENT_TENTHS':
      return Math.min(100, statistic.value / 10)
    case 'AVERAGE_TENTHS':
      return Math.min(100, (statistic.value / 50) * 100)
    case 'DAYS_TENTHS':
      return undefined
    default:
      return (statistic.value / maxCount) * 100
  }
}

/**
 * ADM-9 (`/quan-tri/thong-ke`, FR-62, FR-35, FR-78, SM-9, SM-C2, UX-DR2, UX-DR46, UX-DR69): each group of
 * figures as a list of rows with a plain bar, so it reads as cards on a phone; no chart library and no names.
 * Counts, rates (completion, on time, first-pass approvals, acceptance shares), averages (Ratings, private
 * feedback), and days (the average lateness of a first handover, with no bar) each read in their unit. The private-feedback figures (about Mentors, and apart from them about Customers
 * who led their own Jobs) appear only once they cover at least 5 feedbacks across 3 people each; a rate without anything to count is left out.
 */
export function AdminStatisticsPage() {
  usePageTitle(t('screen.admin.statistics.title'))
  const statistics = useQuery({
    queryKey: ['admin', 'statistics'],
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/statistics')),
    retry: false,
  })
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.statistics.heading')}</PageHeading>
      <RegionState query={statistics} skeleton={<Skeleton className="h-96 w-full" />}>
        {statistics.data && (
          <div className="grid gap-4 md:grid-cols-2">
            {statistics.data.groups.map((group) => {
              const rows = rowsOf(group)
              const counts = rows.filter((count) => count.unit === 'COUNT')
              const max = Math.max(1, ...counts.map((count) => count.value))
              const feedback = group.group === 'privateFeedback' || group.group === 'privateFeedbackOnCustomers'
              return (
                <Card as="section"
                  key={group.group}
                  aria-labelledby={`group-${group.group}`}
                  className="flex flex-col gap-2 text-body-sm"
                >
                  <h2 id={`group-${group.group}`} className="text-h3">
                    {t(`screen.admin.statistics.group.${group.group}` as MessageKey)}
                  </h2>
                  {rows.length === 0 ? (
                    <p className="text-muted-foreground">
                      {t(
                        group.group === 'privateFeedbackOnCustomers'
                          ? 'screen.admin.statistics.customerFeedbackHidden'
                          : feedback
                            ? 'screen.admin.statistics.feedbackHidden'
                            : 'screen.admin.statistics.none',
                      )}
                    </p>
                  ) : (
                    <dl className="flex flex-col gap-2">
                      {rows.map((count) => {
                        const share = feedback && count.unit === 'COUNT' ? undefined : width(count, max)
                        return (
                          <div key={count.key} className="flex flex-col gap-1">
                            <div className="flex items-baseline justify-between gap-3">
                              <dt className="min-w-0 wrap-anywhere">{keyLabel(group.group, count.key)}</dt>
                              <dd className="shrink-0 font-semibold whitespace-nowrap tabular-nums">{formatted(count)}</dd>
                            </div>
                            {share !== undefined && (
                              <div aria-hidden="true" className="h-1.5 w-full overflow-hidden rounded-full bg-muted">
                                <div
                                  className={count.unit === 'COUNT' ? 'h-full rounded-full bg-primary' : 'h-full rounded-full bg-success'}
                                  style={{ width: `${Math.round(share)}%` }}
                                />
                              </div>
                            )}
                          </div>
                        )
                      })}
                    </dl>
                  )}
                </Card>
              )
            })}
          </div>
        )}
      </RegionState>
    </div>
  )
}
