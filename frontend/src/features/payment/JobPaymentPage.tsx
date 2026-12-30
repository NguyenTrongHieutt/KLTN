import { ReceiptText } from 'lucide-react'
import { Link, Navigate, useParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { hasChat, mayHaveChat, useJobChat } from '@/features/chat/chatApi'
import { CrewJobHeader } from '@/features/crew/CrewJobHeader'
import { useCrewMe } from '@/features/crew/crewApi'
import { ByJobRole } from '@/features/job/ByJobRole'
import { useJob, type Job } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { jobMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
import { MentorJobTabs } from '@/features/matching/MentorJobTabs'
import { useMentorJob } from '@/features/matching/mentorJobApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { redirectTo } from '@/lib/redirect'
import { useMatchMedia } from '@/lib/useMatchMedia'
import {
  useBalance,
  useCreatePaymentOrder,
  useJobFunding,
  useMentorJobFunding,
  type FundingMilestone,
  type JobFunding,
  type MentorFundingMilestone,
  type MentorJobFunding,
} from './paymentApi'
import { PartLines } from './PartLines'
import { finalText, partyName, paymentTone, pendingText, pendingTone } from './partText'
import { RefundLine } from './RefundLine'
import { TestColumn, TestTag } from '@/components/TestTag'
import { TestModeBanner } from './TestModeBanner'
import { hasStarted } from '@/features/job/jobState'
import { Page } from '@/components/ui/page'
import { asideBeforeStart } from '@/features/job/progress/asideBeforeStart'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge } from '@/components/ui/status-badge'
import { milestoneStatusTone, type JobAudience } from '@/features/job/jobStateText'

/**
 * JOB-7 (`/cong-viec/{jobId}/thanh-toan`, FR-41, FR-44, FR-45, AD-14, AD-20), one variant per role in the Job. The
 * Customer's: N-13, each Milestone with its state and "Thanh toán" for the next one (or why it waits), and the
 * Payment Orders; "Thanh toán" creates the order and goes to VNPay's sandbox page in the same tab, and CUS-9 shows the
 * result. It never shows a part, a party, a pool, or a split. The Mentor's reads its own Assignee DTO: each
 * Milestone's split pending as "Chờ phân chia" with its pool, then each party's part. A Crew member's shows their own
 * lines of this Job from MEN-7 (Story 22.5, UX-DR106), and nothing for a member of no split yet. The Customer of a
 * Self-mentored Job (UX-DR131) keeps the Customer's funding side and reads beneath it what the Mentor's page says of
 * the splits, from the same read: "Chờ phân chia", then each member's part, never a part of their own.
 */
export function JobPaymentPage() {
  const { jobId } = useParams()
  return (
    <ByJobRole
      jobId={jobId}
      customer={() => <CustomerPayment jobId={jobId ?? ''} />}
      mentor={() => <MentorPayment jobId={jobId ?? ''} />}
      // Funding is the Customer's: the Customer's side, with the members' parts under it.
      customerMentor={() => <CustomerPayment jobId={jobId ?? ''} selfMentored />}
      crew={(view) => <CrewPayment jobId={jobId ?? ''} left={view.left} />}
    />
  )
}

/**
 * A Crew member's JOB-7: their own parts of this Job and the status of the splits they are a party of, read from
 * MEN-7's lines, so one access rule covers both and nobody else's line can show. A member before their signature finds
 * nothing, as on JOB-1. A member who left reads each line's role as JOB-H's "· đã rời" does (`left`).
 */
function CrewPayment({ jobId, left }: { jobId: string; left: boolean }) {
  const me = useCrewMe(jobId)
  const balance = useBalance()
  usePageTitle(me.data ? t('screen.payment.title', { job: me.data.title }) : t('screen.job.title'))
  if (me.isError && isNotFound(me.error)) {
    return <NotFoundScreen />
  }
  const lines = balance.data?.lines.filter((line) => line.jobId === jobId) ?? []
  return (
    <Page>
      <CrewJobHeader jobId={jobId} current="payment" />
      {/* The parts table needs the page's width for its columns, so this tab has no side column beside it. */}
      <JobTabBody jobId={jobId} state={me.data?.state} sideColumn={false}>
        <TestModeBanner />
        <section aria-labelledby="crew-parts-heading" className="flex flex-col gap-3">
          <h2 id="crew-parts-heading" className="text-h2">
            {t('screen.payment.history.partsTitle')}
          </h2>
          {/* In a Self-mentored Job the Customer drafts the split and reads every part (AD-29). */}
          <p className="text-body-sm text-muted-foreground">
            {t(me.data?.selfMentored ? 'screen.payment.crew.leadSelfMentored' : 'screen.payment.crew.lead')}
          </p>
          <RegionState query={balance} skeleton={<Skeleton className="h-32 w-full" />}>
            {balance.data &&
              (lines.length === 0 ? (
                <EmptyState
                  compact
                  icon={ReceiptText}
                  title={t('screen.payment.crew.emptyTitle')}
                  description={t('screen.payment.crew.emptyHelper')}
                />
              ) : (
                <PartLines lines={lines} crew={false} job={false} left={left} />
              ))}
          </RegionState>
        </section>
      </JobTabBody>
    </Page>
  )
}

function MentorPayment({ jobId }: { jobId: string }) {
  const job = useMentorJob(jobId)
  const funding = useMentorJobFunding(jobId)
  usePageTitle(job.data ? t('screen.payment.title', { job: job.data.title }) : t('screen.job.title'))
  if ((job.isError && isNotFound(job.error)) || (funding.isError && isNotFound(funding.error))) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
        {job.data && (
          <JobHeader title={job.data.title} state={job.data.state} meta={jobMeta(job.data)}>
            <MentorJobTabs jobId={job.data.id} state={job.data.state} current="payment" payment={job.data.agreementConfirmed} />
          </JobHeader>
        )}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state}>
        <TestModeBanner />
        <RegionState query={funding} skeleton={<Skeleton className="h-64 w-full" />}>
          {funding.data && <MentorFunding funding={funding.data} />}
        </RegionState>
      </JobTabBody>
    </Page>
  )
}

function MentorFunding({ funding }: { funding: MentorJobFunding }) {
  const next = funding.milestones.find((milestone) => milestone.state === 'PLANNED')?.milestoneId
  return (
    <>
      <section aria-labelledby="mentor-funding-heading" className="flex flex-col gap-3">
        <h2 id="mentor-funding-heading" className="text-h2">
          {t('screen.payment.milestonesTitle')}
        </h2>
        {funding.milestones.map((milestone) => (
          <MentorMilestone key={milestone.milestoneId} jobId={funding.jobId} milestone={milestone} next={next} />
        ))}
      </section>
      <Card as="section" aria-labelledby="mentor-orders-heading" className="flex flex-col gap-2">
        <h2 id="mentor-orders-heading" className="text-h3">
          {t('screen.payment.mentor.ordersTitle')}
        </h2>
        {funding.orders.length === 0 ? (
          <EmptyState bare compact icon={ReceiptText} title={t('screen.payment.noOrders')} />
        ) : (
          <ul className="flex flex-col divide-y divide-border text-body-sm">
            {funding.orders.map((order, index) => (
              <li key={`${order.createdAt}-${index}`} className="flex flex-wrap items-center justify-between gap-2 py-2">
                <span className="flex min-w-0 flex-col gap-0.5">
                  <span className="tabular-nums">
                    {formatVnd(order.amountVnd)} <TestTag />
                  </span>
                  <span className="text-caption wrap-anywhere text-muted-foreground">
                    {`${t('screen.payment.history.funding', { n: order.number })} · ${formatDayMonthTime(order.createdAt)}`}
                  </span>
                </span>
                <OrderBadge status={order.status} />
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  )
}

function OrderBadge({ status }: { status: string }) {
  return (
    <StatusBadge tone={paymentTone(status)}>{t(`screen.payment.orderStatus.${status}` as MessageKey)}</StatusBadge>
  )
}

/** What both sides' views of a Milestone hold, so its badge and the top of its card are drawn one way. */
type MilestoneFacts = Pick<
  FundingMilestone,
  'milestoneId' | 'number' | 'title' | 'state' | 'priceVnd' | 'fundedVnd' | 'topUpVnd'
>

/** A Milestone's state as JOB-7 words it, in the tone Tổng quan gives the same state to the same side. */
function MilestoneBadge({
  milestone,
  next,
  audience,
  className,
}: {
  milestone: MilestoneFacts
  next: string | undefined
  audience: JobAudience
  className?: string
}) {
  return (
    <StatusBadge tone={milestoneStatusTone(milestone.state, audience, milestone.milestoneId === next)} className={className}>
      {t(`screen.payment.milestoneState.${stateKey(milestone, next)}` as MessageKey)}
    </StatusBadge>
  )
}

/**
 * The top of a Milestone's card, the Mentor's and, on a phone, the Customer's: its title with its state, then its
 * amounts. `releasedVnd` is left out while a split still holds the pool.
 */
function MilestoneSummary({
  milestone,
  next,
  audience,
  releasedVnd,
}: {
  milestone: MilestoneFacts
  next: string | undefined
  audience: JobAudience
  releasedVnd?: number
}) {
  return (
    <>
      <div className="flex flex-wrap items-start justify-between gap-2">
        <h3 className="min-w-0 flex-1 basis-60 text-h3 wrap-anywhere">
          {t('screen.payment.balance.milestoneLine', { n: milestone.number, title: milestone.title })}
        </h3>
        <MilestoneBadge milestone={milestone} next={next} audience={audience} />
      </div>
      {/* One amount a line, each followed by its tag (DESIGN.md, Money). */}
      <p className="flex flex-col gap-1 tabular-nums">
        <span>
          {t('screen.payment.amount')}:{' '}
          <span className="whitespace-nowrap">
            {formatVnd(milestone.priceVnd)} <TestTag />
          </span>
        </span>
        <span>
          {t('screen.payment.funded')}:{' '}
          <span className="whitespace-nowrap">
            {formatVnd(milestone.fundedVnd + milestone.topUpVnd)} <TestTag />
          </span>
        </span>
        {releasedVnd !== undefined && (
          <span>
            {t('screen.payment.released')}:{' '}
            <span className="whitespace-nowrap">
              {formatVnd(releasedVnd)} <TestTag />
            </span>
          </span>
        )}
      </p>
    </>
  )
}

/**
 * One Milestone of the Mentor's JOB-7. While its split has not paid out, "Đã chuyển" hides, since it counts the pool,
 * and the pooled amount shows as "Chờ phân chia" with the way to JOB-10 (UX-DR106); then each party's final part, an
 * erased person's as JOB-10 names them.
 */
function MentorMilestone({
  jobId,
  milestone,
  next,
}: {
  jobId: string
  milestone: MentorFundingMilestone
  next: string | undefined
}) {
  const pending = milestone.pooledVnd != null && !milestone.paid
  return (
    <Card as="article" className="flex flex-col gap-2 text-body-sm">
      <MilestoneSummary
        milestone={milestone}
        next={next}
        audience="mentor"
        releasedVnd={pending ? undefined : milestone.releasedTotalVnd}
      />
      <SplitReleases jobId={jobId} milestone={milestone} />
    </Card>
  )
}

/**
 * What a Milestone's split has paid, as the Mentor's JOB-7 shows it and the Customer's of a Self-mentored Job: while it
 * has not paid out, "Chờ phân chia" with the pool and the way to JOB-10; then each party's final part, an erased
 * person's as JOB-10 names them, and how the split became final.
 */
function SplitReleases({ jobId, milestone }: { jobId: string; milestone: MentorFundingMilestone }) {
  const pending = milestone.pooledVnd != null && !milestone.paid
  const final =
    milestone.splitStatus === 'FINAL' && !pending ? finalText(milestone.finality, milestone.finalAt) : undefined
  return (
    <>
      <p className="text-label font-semibold">{t('screen.payment.mentor.releasesTitle')}</p>
      {pending ? (
        <div className="flex flex-col items-start gap-1">
          <StatusBadge tone={pendingTone(milestone.splitStatus)}>{pendingText(milestone.splitStatus)}</StatusBadge>
          <p className="tabular-nums">
            {formatVnd(milestone.pooledVnd ?? 0)} <TestTag />{' '}
            {t('screen.split.ofMilestonePending', { n: milestone.number })}
          </p>
          <Link
            to={`/cong-viec/${jobId}/phan-chia/${milestone.milestoneId}`}
            className="text-primary underline-offset-4 hover:underline"
          >
            {t('screen.payment.balance.openSplit')}
          </Link>
        </div>
      ) : milestone.releases.length === 0 ? (
        <p className="text-muted-foreground">{t('screen.payment.mentor.noReleases')}</p>
      ) : (
        <ul className="flex flex-col gap-1">
          {milestone.releases.map((release, index) => (
            <li key={`${release.name}-${index}`} className="flex flex-wrap items-center gap-2 tabular-nums">
              <span className="min-w-0 font-semibold wrap-anywhere">{partyName(release)}</span>
              <span className="text-caption text-muted-foreground">{t(`screen.payment.mentor.role.${release.role}` as MessageKey)}</span>
              <span>
                {formatVnd(release.amountVnd)} <TestTag />
              </span>
              {release.percent != null && <span>{t('screen.payment.balance.percent', { n: release.percent })}</span>}
              {release.splitVersionNo != null && (
                <span className="text-caption text-muted-foreground">
                  {t('screen.payment.balance.version', { n: release.splitVersionNo })}
                </span>
              )}
            </li>
          ))}
        </ul>
      )}
      {final && <p className="text-caption text-muted-foreground">{final}</p>}
    </>
  )
}

function CustomerPayment({ jobId, selfMentored = false }: { jobId: string; selfMentored?: boolean }) {
  const job = useJob(jobId)
  const funding = useJobFunding(jobId)
  usePageTitle(job.data ? t('screen.payment.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && !job.data.agreementConfirmed) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
        {job.data && <Header job={job.data} />}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state} aside={asideBeforeStart(job.data)}>
        <TestModeBanner />
        <RegionState query={funding} skeleton={<Skeleton className="h-64 w-full" />}>
          {funding.data && <Funding funding={funding.data} selfMentored={selfMentored} />}
        </RegionState>
        {selfMentored && <MemberSplits jobId={jobId} />}
      </JobTabBody>
    </Page>
  )
}

/**
 * The Customer's of a Self-mentored Job, under the funding (UX-DR131): for each accepted Milestone what the Mentor's
 * page says of its split, read from the same endpoint: "Chờ phân chia" with the way to JOB-10, then each member's part.
 * The Customer drafts the split and takes no part of it, so no line here names the Customer a payee, and a Milestone
 * with no split yet is left out.
 */
function MemberSplits({ jobId }: { jobId: string }) {
  const funding = useMentorJobFunding(jobId)
  const milestones = (funding.data?.milestones ?? []).filter(
    (milestone) => milestone.splitStatus != null || milestone.pooledVnd != null || milestone.releases.length > 0,
  )
  return (
    <section aria-labelledby="member-splits-heading" className="flex flex-col gap-3">
      <h2 id="member-splits-heading" className="text-h2">
        {t('screen.payment.self.title')}
      </h2>
      <p className="text-body-sm text-muted-foreground">{t('screen.payment.self.lead')}</p>
      <RegionState query={funding} skeleton={<Skeleton className="h-32 w-full" />}>
        {funding.data &&
          (milestones.length === 0 ? (
            <EmptyState compact icon={ReceiptText} title={t('screen.payment.mentor.noReleases')} />
          ) : (
            milestones.map((milestone) => (
              <Card key={milestone.milestoneId} as="article" className="flex flex-col gap-2 text-body-sm">
                <h3 className="text-h3 wrap-anywhere">
                  {t('screen.payment.balance.milestoneLine', { n: milestone.number, title: milestone.title })}
                </h3>
                <SplitReleases jobId={jobId} milestone={milestone} />
              </Card>
            ))
          ))}
      </RegionState>
    </section>
  )
}

function Header({ job }: { job: Job }) {
  const chat = useJobChat(mayHaveChat(job.state) && !job.selfMentored ? job.id : undefined)
  return (
    <JobHeader title={job.title} state={job.state} meta={jobMeta(job)}>
      <JobTabs
        jobId={job.id}
        state={job.state}
        current="payment"
        chat={hasChat(job.state) || chat.data ? { unread: chat.data?.unread ?? false } : undefined}
        agreement={job.agreementShared}
        payment={job.agreementConfirmed}
        handover={hasStarted(job.state)}
      />
    </JobHeader>
  )
}

function stateKey(milestone: Pick<FundingMilestone, 'milestoneId' | 'state'>, next: string | undefined): string {
  return milestone.state === 'PLANNED' && milestone.milestoneId !== next ? 'LATER' : milestone.state
}

function blockedText(funding: JobFunding, milestone: FundingMilestone, selfMentored: boolean): string | undefined {
  if (!funding.configured) {
    return t('screen.payment.notConfigured')
  }
  if (milestone.fundable || !milestone.blockedReason) {
    return undefined
  }
  if (milestone.blockedReason === 'JOB_FROZEN') {
    return t('screen.payment.frozen')
  }
  if (milestone.blockedReason === 'NO_SIGNED_CREW') {
    // R7, Story 21.5: the Customer's words name no one. A Self-mentored Job has no Mentor to speak of.
    return t(selfMentored ? 'screen.payment.noSignedCrewSelf' : 'screen.payment.noSignedCrew')
  }
  const reason = t(`reason.job.${milestone.blockedReason}` as MessageKey)
  return reason.startsWith('reason.') ? undefined : reason.charAt(0).toUpperCase() + reason.slice(1)
}

function Funding({ funding, selfMentored }: { funding: JobFunding; selfMentored: boolean }) {
  // Below 768 px each Milestone is a card (DESIGN.md Data table), so its "Thanh toán" is not off to the side.
  const phone = useMatchMedia('(max-width: 767px)')
  const create = useCreatePaymentOrder(funding.jobId)
  const toasts = useToasts()
  const nextMilestone = funding.milestones.find((milestone) => milestone.state === 'PLANNED')
  const next = nextMilestone?.milestoneId
  // Why the next Milestone cannot be paid yet: one line under the table, where it has the room its cell lacks, or
  // under the button of its card.
  const blocked = nextMilestone ? blockedText(funding, nextMilestone, selfMentored) : undefined
  const pay = (milestone: FundingMilestone) =>
    create.mutate(
      { milestoneId: milestone.milestoneId, version: funding.version },
      {
        onSuccess: (created) => redirectTo(created.payUrl),
        onError: (error) =>
          toasts.error(
            error instanceof ApiError && error.problem.code === 'STALE'
              ? t('error.STALE')
              : problemMessage(error, { module: error instanceof ApiError && error.problem.reason === 'PAYMENT_NOT_CONFIGURED' ? 'payment' : 'job', action: t('screen.payment.payAction') }).text,
          ),
      },
    )
  const payButton = (milestone: FundingMilestone, size: 'default' | 'compact') => (
    <Button
      type="button"
      size={size}
      className={size === 'compact' ? 'whitespace-nowrap' : 'w-full'}
      aria-label={t('screen.payment.payLabel', { n: milestone.number })}
      aria-describedby={blocked ? `blocked-${milestone.milestoneId}` : undefined}
      disabled={!milestone.fundable || !funding.configured || create.isPending}
      onClick={() => pay(milestone)}
    >
      {create.isPending ? t('screen.payment.paying') : t('screen.payment.pay')}
    </Button>
  )
  return (
    <>
      <section aria-labelledby="funding-heading" className="flex flex-col gap-3">
        <h2 id="funding-heading" className="text-h2">
          {t('screen.payment.milestonesTitle')}
        </h2>
        {phone ? (
          funding.milestones.map((milestone) => (
            <Card key={milestone.milestoneId} as="article" className="flex flex-col gap-2 text-body-sm">
              <MilestoneSummary
                milestone={milestone}
                next={next}
                audience="customer"
                releasedVnd={milestone.releasedTotalVnd}
              />
              {milestone.refundAtEndVnd > 0 && (
                <p className="text-caption text-muted-foreground">
                  {t('screen.payment.refundAtEnd', { amount: formatVnd(milestone.refundAtEndVnd) })}
                </p>
              )}
              {milestone.milestoneId === next && (
                <>
                  {payButton(milestone, 'default')}
                  {blocked && (
                    <p id={`blocked-${next}`} className="text-muted-foreground">
                      {blocked}
                    </p>
                  )}
                </>
              )}
            </Card>
          ))
        ) : (
          <Card padding="none" className="relative overflow-x-auto">
            <table className="w-full text-left text-body-sm">
              <thead className="text-caption text-muted-foreground">
                <tr className="border-b border-border">
                  <th scope="col" className="w-1/5 px-2.5 py-2 font-semibold whitespace-nowrap">
                    {t('screen.payment.milestone')}
                  </th>
                  <th scope="col" className="px-2.5 py-2 font-semibold">
                    <TestColumn>{t('screen.payment.amount')}</TestColumn>
                  </th>
                  <th scope="col" className="px-2.5 py-2 font-semibold">
                    <TestColumn>{t('screen.payment.funded')}</TestColumn>
                  </th>
                  <th scope="col" className="px-2.5 py-2 font-semibold">
                    <TestColumn>{t('screen.payment.released')}</TestColumn>
                  </th>
                  <th scope="col" className="px-2.5 py-2 font-semibold whitespace-nowrap">
                    {t('screen.payment.status')}
                  </th>
                </tr>
              </thead>
              <tbody>
                {funding.milestones.map((milestone) => (
                  <tr key={milestone.milestoneId} className="border-b border-border align-top last:border-b-0">
                    <td className="max-w-64 px-2.5 py-3 wrap-anywhere">
                      {t('screen.payment.row', { n: milestone.number, title: milestone.title })}
                    </td>
                    <td className="px-2.5 py-3 tabular-nums">{formatVnd(milestone.priceVnd)}</td>
                    <td className="px-2.5 py-3 tabular-nums">{formatVnd(milestone.fundedVnd + milestone.topUpVnd)}</td>
                    <td className="px-2.5 py-3 tabular-nums">
                      {formatVnd(milestone.releasedTotalVnd)}
                      {milestone.refundAtEndVnd > 0 && (
                        <p className="text-caption text-muted-foreground">
                          {t('screen.payment.refundAtEnd', { amount: formatVnd(milestone.refundAtEndVnd) })}
                        </p>
                      )}
                    </td>
                    {/* The button stands under the badge: a column of its own does not fit beside the amounts. The
                        column keeps the width of two words, so a long status wraps once, as a box and not a blob. */}
                    <td className="min-w-36 px-2.5 py-3">
                      <div className="flex flex-col items-start gap-2">
                        <MilestoneBadge milestone={milestone} next={next} audience="customer" className="rounded-lg whitespace-normal" />
                        {milestone.milestoneId === next && payButton(milestone, 'compact')}
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
            {blocked && (
              <p id={`blocked-${next}`} className="sticky left-0 border-t border-border px-2.5 py-3 text-body-sm text-muted-foreground">
                {blocked}
              </p>
            )}
          </Card>
        )}
      </section>
      <Card as="section" aria-labelledby="orders-heading" className="flex flex-col gap-2">
        <h2 id="orders-heading" className="text-h3">
          {t('screen.payment.ordersTitle')}
        </h2>
        {funding.orders.length === 0 ? (
          <EmptyState bare compact icon={ReceiptText} title={t('screen.payment.noOrders')} />
        ) : (
          <ul className="flex flex-col divide-y divide-border">
            {funding.orders.map((order) => (
              <li key={order.id} className="flex flex-wrap items-center justify-between gap-2 py-2 text-body-sm">
                <span className="flex min-w-0 flex-col gap-0.5">
                  <span>
                    {formatVnd(order.amountVnd)} <TestTag />
                  </span>
                  {order.refund && <RefundLine refund={order.refund} />}
                  <span className="text-caption wrap-anywhere text-muted-foreground">
                    {/* The whole code, as the result page shows it, so the two can be compared. */}
                    {rich('screen.payment.orderLine', {
                      n: String(order.number),
                      time: formatDayMonthTime(order.createdAt),
                      reference: <span className="font-mono break-all">{order.reference}</span>,
                    })}
                  </span>
                </span>
                <span className="flex items-center gap-3">
                  <OrderBadge status={order.status} />
                  <Link
                    to={`/thanh-toan/${order.id}`}
                    className="inline-flex min-h-tap-min items-center text-primary underline-offset-4 hover:underline md:min-h-6"
                  >
                    {t('screen.payment.orderOpen')}
                  </Link>
                </span>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  )
}
