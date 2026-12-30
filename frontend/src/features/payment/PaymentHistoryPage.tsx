import { ReceiptText } from 'lucide-react'
import { Link } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestColumn, TestTag } from '@/components/TestTag'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { cn } from '@/lib/utils'
import { usePaymentHistory, type CustomerHistory } from './paymentApi'
import { CELL_LABEL, paymentTone } from './partText'
import { TestModeBanner } from './TestModeBanner'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge } from '@/components/ui/status-badge'

/**
 * "Lịch sử thanh toán" (`/lich-su-thanh-toan`, FR-44, FR-45, UX-DR85, Story 22.5): CUS-10's, every funding and refund
 * per Job the user posted with per Milestone the released total, never what each person received. What the user
 * received as a Mentor or a Crew member is MEN-7's ("Số dư thử nghiệm"), where each line also lists the Crew's parts
 * for its Mentor: until 2026-11-24 the same lines stood here a second time as "Phần của bạn", and now the lead links
 * there.
 */
export function PaymentHistoryPage() {
  usePageTitle(t('screen.payment.history.title'))
  const history = usePaymentHistory()
  return (
    <Page>
      <div className="flex flex-col gap-0.5">
        <PageHeading>{t('screen.payment.history.title')}</PageHeading>
        <p className="text-body-sm text-muted-foreground">
          {t('screen.payment.history.lead')}{' '}
          <Link to="/so-du" className="text-primary underline-offset-4 hover:underline">
            {t('screen.payment.history.partsLink')}
          </Link>
        </p>
      </div>
      <TestModeBanner />
      <RegionState query={history} skeleton={<Skeleton className="h-64 w-full" />}>
        {history.data &&
          (history.data.jobs.length > 0 ? (
            <History history={history.data} />
          ) : (
            <EmptyState icon={ReceiptText} title={t('screen.payment.history.empty')} />
          ))}
      </RegionState>
    </Page>
  )
}

function Stat({ label, amount }: { label: MessageKey; amount: number }) {
  return (
    <Card className="flex flex-col gap-1">
      <span className="text-caption text-muted-foreground">{t(label)}</span>
      {/* At the foot of the tile, so the three amounts share a baseline however long each label is. */}
      <p className="mt-auto text-h3 tabular-nums">
        {formatVnd(amount)} <TestTag />
      </p>
    </Card>
  )
}

function rowItem(row: CustomerHistory['jobs'][number]['rows'][number]): string {
  if (row.kind === 'REFUND') {
    return t(row.simulated ? 'screen.payment.history.refundSimulated' : 'screen.payment.history.refund', { n: row.number })
  }
  return t('screen.payment.history.funding', { n: row.number })
}

function rowStatus(row: CustomerHistory['jobs'][number]['rows'][number]): string {
  return row.kind === 'REFUND'
    ? t(`screen.payment.history.refundStatus.${row.status}` as MessageKey)
    : t(`screen.payment.orderStatus.${row.status}` as MessageKey)
}

/** What each Milestone of a Job has released, one line per Milestone; nothing at all before any release. */
function Released({ milestones }: { milestones: CustomerHistory['jobs'][number]['milestones'] }) {
  const released = milestones.filter((milestone) => milestone.releasedTotalVnd > 0)
  if (released.length === 0) {
    return null
  }
  return (
    <ul className="flex flex-col gap-0.5 text-caption text-muted-foreground">
      {released.map((milestone) => (
        <li key={milestone.milestoneId} className="wrap-anywhere">
          {t('screen.payment.history.releasedLine', {
            n: milestone.number,
            title: milestone.title,
            amount: formatVnd(milestone.releasedTotalVnd),
          })}{' '}
          <TestTag />
        </li>
      ))}
    </ul>
  )
}

/** The user's fundings and refunds as the Customer of each Job (CUS-10). */
function History({ history }: { history: CustomerHistory }) {
  return (
    <section aria-labelledby="history-customer" className="flex flex-col gap-4">
      <h2 id="history-customer" className="text-h2">
        {t('screen.payment.history.customerTitle')}
      </h2>
      <div className="grid gap-3 md:grid-cols-3">
        <Stat label="screen.payment.history.held" amount={history.heldVnd} />
        <Stat label="screen.payment.history.released" amount={history.releasedVnd} />
        <Stat label="screen.payment.history.refunded" amount={history.refundedVnd} />
      </div>
      {history.jobs.map((job) => (
        <section key={job.jobId} aria-labelledby={`history-${job.jobId}`} className="flex flex-col gap-3">
          <h3 id={`history-${job.jobId}`} className="text-h3 wrap-anywhere">
            <Link to={`/cong-viec/${job.jobId}/thanh-toan`} className="text-foreground underline-offset-4 hover:underline">
              {job.title}
            </Link>
          </h3>
          <Card padding="none" className="relative overflow-x-auto">
            <table className="w-full text-left text-body-sm max-md:block md:min-w-[560px]">
              <thead className="text-caption text-muted-foreground max-md:sr-only">
                <tr className="border-b border-border">
                  <th scope="col" className="px-4 py-2 font-semibold">
                    {t('screen.payment.history.time')}
                  </th>
                  <th scope="col" className="px-4 py-2 font-semibold">
                    {t('screen.payment.history.item')}
                  </th>
                  <th scope="col" className="px-4 py-2 font-semibold">
                    <TestColumn>{t('screen.payment.history.amount')}</TestColumn>
                  </th>
                  <th scope="col" className="px-4 py-2 font-semibold">
                    {t('screen.payment.history.status')}
                  </th>
                </tr>
              </thead>
              <tbody className="max-md:block">
                {job.rows.map((row, index) => (
                  <tr
                    key={`${row.paymentOrderId}-${row.kind}-${index}`}
                    className="border-b border-border last:border-b-0 max-md:flex max-md:flex-col max-md:gap-1.5 max-md:p-4"
                  >
                    <td data-label={t('screen.payment.history.time')} className={cn('px-4 py-2.5 max-md:p-0', CELL_LABEL)}>
                      {formatDayMonthTime(row.at)}
                    </td>
                    <td className="px-4 py-2.5 max-md:p-0 max-md:font-semibold">{rowItem(row)}</td>
                    {/* The column's header carries the test note; a stacked row's label carries it too. */}
                    <td
                      data-label={`${t('screen.payment.history.amount')} (${t('shell.testColumn')})`}
                      className={cn('px-4 py-2.5 tabular-nums max-md:p-0', CELL_LABEL)}
                    >
                      {formatVnd(row.amountVnd)}
                    </td>
                    <td data-label={t('screen.payment.history.status')} className={cn('px-4 py-2.5 max-md:p-0', CELL_LABEL)}>
                      <StatusBadge tone={paymentTone(row.status)}>{rowStatus(row)}</StatusBadge>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
          <Released milestones={job.milestones} />
        </section>
      ))}
    </section>
  )
}
