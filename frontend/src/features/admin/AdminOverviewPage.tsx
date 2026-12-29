import { Bell } from 'lucide-react'
import { Link } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Alert } from '@/components/ui/alert'
import { buttonVariants } from '@/components/ui/button-variants'
import { EmptyState } from '@/components/ui/empty-state'
import type { NotificationItem } from '@/features/notification/api'
import { notificationTitle } from '@/features/notification/texts'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonth, formatDayMonthTime, formatTime } from '@/lib/dates'
import { cardInteractive, cardSurface } from '@/components/ui/card-surface'
import { cn } from '@/lib/utils'
import { useAdminAlerts, useAdminOverview } from './adminApi'
import { Card } from '@/components/ui/card'
import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'

/** The alert badge of a notification type; anything not listed reads "Thông tin". */
const CATEGORY: Record<string, { label: MessageKey; tone: StatusTone }> = {
  'identity.admin_sign_in_locked': { label: 'screen.admin.overview.security', tone: 'problem' },
  'identity.administrator_created': { label: 'screen.admin.overview.security', tone: 'problem' },
}

const INFO: { label: MessageKey; tone: StatusTone } = { label: 'screen.admin.overview.info', tone: 'neutral' }

/** A queue's tile: a card that is a link, so it rises on hover. */
const tile = cn('flex flex-col gap-1 p-4 text-inherit no-underline md:p-5', cardSurface, cardInteractive)

/**
 * ADM-1 (`/quan-tri`, UX-DR13, UX-DR69): the queues that exist so far with their oldest item, and
 * the alert list, both refreshed every 60 s; a warning while only one Administrator can act (SG-10).
 * Later stories add their queue tiles.
 */
export function AdminOverviewPage() {
  usePageTitle(t('screen.admin.overview.title'))
  const overview = useAdminOverview()
  const alerts = useAdminAlerts()
  const failed = overview.data?.failedOperations
  const stalled = overview.data?.stalledEvents
  const lowFeedback = overview.data?.lowFeedback
  const lowCustomerFeedback = overview.data?.lowCustomerFeedback
  const disputes = overview.data?.disputes

  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <div className="flex flex-wrap items-baseline justify-between gap-3">
        <PageHeading>{t('screen.admin.overview.heading')}</PageHeading>
        {overview.dataUpdatedAt > 0 && (
          <p className="text-caption text-muted-foreground">
            {t('screen.admin.overview.updatedAt', { time: formatTime(new Date(overview.dataUpdatedAt).toISOString()) })}
          </p>
        )}
      </div>
      {overview.data?.activeAdministrators === 1 && (
        <Alert
          tone="warning"
          role="status"
          action={
            <Link to="/quan-tri/quan-tri-vien" className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
              {t('screen.admin.overview.onlyOneAction')}
            </Link>
          }
        >
          <p>{t('screen.admin.overview.onlyOne')}</p>
        </Alert>
      )}
      <RegionState query={overview} skeleton={<Skeleton className="h-24 w-full max-w-xs" />}>
        <section className="grid gap-4 sm:grid-cols-2 xl:grid-cols-3" aria-label={t('screen.admin.overview.heading')}>
          {disputes && (
            <Link to="/quan-tri/tranh-chap" className={tile}>
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.disputes')}</p>
              <p className={cn('text-h1', disputes.count > 0 && 'text-warning')}>{disputes.count}</p>
              <p className="text-caption text-muted-foreground">
                {disputes.oldestAt
                  ? t('screen.admin.overview.oldest', { date: formatDayMonth(disputes.oldestAt) })
                  : t('screen.admin.overview.empty')}
              </p>
            </Link>
          )}
          {lowFeedback && (
            <Link
              to="/quan-tri/nguoi-dung?status=LOW_FEEDBACK"
              className={tile}
            >
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.lowFeedback')}</p>
              <p className={cn('text-h1', lowFeedback.count > 0 && 'text-warning')}>{lowFeedback.count}</p>
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.lowFeedbackNote')}</p>
            </Link>
          )}
          {lowCustomerFeedback && (
            <Link
              to="/quan-tri/nguoi-dung?status=LOW_CUSTOMER_FEEDBACK"
              className={tile}
            >
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.lowCustomerFeedback')}</p>
              <p className={cn('text-h1', lowCustomerFeedback.count > 0 && 'text-warning')}>{lowCustomerFeedback.count}</p>
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.lowCustomerFeedbackNote')}</p>
            </Link>
          )}
          {overview.data?.teamIssues && (
            <Link
              to="/quan-tri/khieu-nai-noi-bo"
              className={tile}
            >
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.teamIssues')}</p>
              <p className={cn('text-h1', overview.data.teamIssues.count > 0 && 'text-warning')}>{overview.data.teamIssues.count}</p>
              <p className="text-caption text-muted-foreground">
                {overview.data.teamIssues.oldestAt
                  ? t('screen.admin.overview.oldest', { date: formatDayMonth(overview.data.teamIssues.oldestAt) })
                  : t('screen.admin.overview.empty')}
              </p>
            </Link>
          )}
          {overview.data?.splitResolutions && (
            <Link
              to="/quan-tri/tranh-chap/phan-chia"
              className={tile}
            >
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.splitResolutions')}</p>
              <p className={cn('text-h1', overview.data.splitResolutions.count > 0 && 'text-warning')}>
                {overview.data.splitResolutions.count}
              </p>
              <p className="text-caption text-muted-foreground">
                {overview.data.splitResolutions.oldestAt
                  ? t('screen.admin.overview.oldest', { date: formatDayMonth(overview.data.splitResolutions.oldestAt) })
                  : t('screen.admin.overview.empty')}
              </p>
            </Link>
          )}
          {overview.data?.skillSuggestions && (
            <Link
              to="/quan-tri/ky-nang?tab=de-xuat"
              className={tile}
            >
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.skillSuggestions')}</p>
              <p className="text-h1">{overview.data.skillSuggestions.count}</p>
              <p className="text-caption text-muted-foreground">
                {overview.data.skillSuggestions.oldestAt
                  ? t('screen.admin.overview.oldest', { date: formatDayMonth(overview.data.skillSuggestions.oldestAt) })
                  : t('screen.admin.overview.empty')}
              </p>
            </Link>
          )}
          {failed && (
            <Link to="/quan-tri/thao-tac-loi" className={tile}>
              <p className="text-caption text-muted-foreground">{t('screen.admin.overview.failedOperations')}</p>
              <p className={cn('text-h1', failed.count > 0 && 'text-destructive')}>{failed.count}</p>
              <p className="text-caption text-muted-foreground">
                {failed.oldestAt
                  ? t('screen.admin.overview.oldest', { date: formatDayMonth(failed.oldestAt) })
                  : t('screen.admin.overview.empty')}
              </p>
              {overview.data?.failedExecutions && overview.data.failedExecutions.count > 0 && (
                <p className="text-caption text-muted-foreground">
                  {t('screen.admin.overview.failedExecutions', { n: overview.data.failedExecutions.count })}
                </p>
              )}
            </Link>
          )}
        </section>
      </RegionState>
      <section aria-labelledby="alerts-heading" className="flex flex-col gap-3">
        <h2 id="alerts-heading" className="text-h2">
          {t('screen.admin.overview.alerts')}
        </h2>
        <RegionState query={alerts} skeleton={<Skeleton className="h-32 w-full" />}>
          <AlertList items={alerts.data?.items ?? []} stalled={stalled} />
        </RegionState>
      </section>
    </div>
  )
}

function AlertList({ items, stalled }: { items: NotificationItem[]; stalled?: { count: number; oldestAt?: string } }) {
  const system = stalled && stalled.count > 0
  if (!system && items.length === 0) {
    return <EmptyState compact icon={Bell} title={t('screen.admin.overview.noAlerts')} />
  }
  return (
    <Card as="ul" padding="none" className="divide-y divide-border text-body-sm">
      {system && (
        <li className="flex flex-wrap items-center gap-3 px-4 py-3">
          <StatusBadge tone="waiting">
            {t('screen.admin.overview.system')}
          </StatusBadge>
          <p className="min-w-0 flex-[1_1_12rem] wrap-anywhere">{t('screen.admin.overview.stalledEvents', { n: stalled.count })}</p>
          {stalled.oldestAt && <span className="text-caption text-muted-foreground">{formatDayMonthTime(stalled.oldestAt)}</span>}
        </li>
      )}
      {items.map((item) => {
        const category = CATEGORY[item.type] ?? INFO
        return (
          <li key={item.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
            <StatusBadge tone={category.tone}>{t(category.label)}</StatusBadge>
            <p className="min-w-0 flex-[1_1_12rem] wrap-anywhere">{notificationTitle(item)}</p>
            <span className="text-caption text-muted-foreground">{formatDayMonthTime(item.createdAt)}</span>
          </li>
        )
      })}
    </Card>
  )
}
