import { ExternalLink } from 'lucide-react'
import { Link } from 'react-router'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Card } from '@/components/ui/card'
import { HandoverFileList } from '@/features/delivery/HandoverFileList'
import { HandoverLinkList } from '@/features/delivery/HandoverLinkList'
import { useHandover, useHandovers, type HandoverList } from '@/features/delivery/deliveryApi'
import { useFinalMerge } from '@/features/job/closure/finalMergeApi'
import { milestoneStateText, milestoneTone } from '@/features/job/jobStateText'
import { useJobProgress, type MilestoneProgress } from '@/features/job/progress/progressApi'
import { t } from '@/i18n/t'
import { formatDate } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'

type HandoverSummary = HandoverList['handovers'][number]

/** The latest handover of each Milestone, by the Milestone's number: the highest round, then the newest. */
function latestByNumber(handovers: HandoverSummary[]): Map<number, HandoverSummary> {
  const latest = new Map<number, HandoverSummary>()
  for (const handover of handovers) {
    const current = latest.get(handover.number)
    if (
      current === undefined ||
      handover.round > current.round ||
      (handover.round === current.round && handover.createdAt > current.createdAt)
    ) {
      latest.set(handover.number, handover)
    }
  }
  return latest
}

/**
 * CUS-4's "Đã bàn giao" (Story 26.9, FR-7, FR-20): the Job's Milestones, and for each Milestone whose latest handover
 * is accepted what it delivered: its files and links, a link to its Delivery Report and, for code, where the code
 * went. A Milestone that is not accepted shows its state and no objects. The Milestones, the handovers and each
 * report are separate reads with their own loading and error states, so one failed read leaves the rest.
 */
export function ProductDelivered({ jobId }: { jobId: string }) {
  const progress = useJobProgress(jobId)
  const handovers = useHandovers(jobId)
  return (
    <section aria-labelledby="product-delivered-heading" className="flex flex-col gap-3">
      <div className="flex flex-col gap-1">
        <h2 id="product-delivered-heading" className="text-h2">
          {t('screen.product.detail.deliveredHeading')}
        </h2>
        <p className="text-body-sm text-muted-foreground">{t('screen.product.detail.deliveredLead')}</p>
      </div>
      <RegionState query={progress} skeleton={<Skeleton className="h-32 w-full rounded-lg" />}>
        {progress.data && (
          <>
            {/* A failed or slow handover read is said once, above the list, which keeps its Milestones. */}
            <RegionState query={handovers} skeleton={<Skeleton className="h-8 w-full rounded-lg" />}>
              {null}
            </RegionState>
            <MilestoneList
              jobId={jobId}
              milestones={[...progress.data.milestones].sort((a, b) => a.number - b.number)}
              latest={latestByNumber(handovers.data?.handovers ?? [])}
              reading={handovers.isPending}
            />
          </>
        )}
      </RegionState>
    </section>
  )
}

function MilestoneList({
  jobId,
  milestones,
  latest,
  reading,
}: {
  jobId: string
  milestones: MilestoneProgress[]
  latest: Map<number, HandoverSummary>
  reading: boolean
}) {
  if (milestones.length === 0) {
    return <p className="text-body-sm text-muted-foreground">{t('screen.product.detail.deliveredEmpty')}</p>
  }
  const nextToFund = milestones.find((milestone) => milestone.state === 'PLANNED')?.milestoneId
  return (
    <ol className="flex flex-col gap-3">
      {milestones.map((milestone) => {
        const handover = latest.get(milestone.number)
        return (
          <MilestoneEntry
            key={milestone.milestoneId}
            jobId={jobId}
            milestone={milestone}
            nextToFund={milestone.milestoneId === nextToFund}
            // Only an Accepted Milestone has anything to wait for.
            handover={handover?.status === 'ACCEPTED' ? handover : undefined}
            reading={reading && milestone.state === 'ACCEPTED'}
          />
        )
      })}
    </ol>
  )
}

function MilestoneEntry({
  jobId,
  milestone,
  nextToFund,
  handover,
  reading,
}: {
  jobId: string
  milestone: MilestoneProgress
  nextToFund: boolean
  handover?: HandoverSummary
  reading: boolean
}) {
  const state = milestoneStateText(milestone.state, 'customer', {
    nextToFund,
    autoAccepted: milestone.autoAccepted,
    refunded: milestone.refunded,
  })
  return (
    <Card as="li" className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="min-w-0 text-label font-semibold break-words">
          {t('screen.product.detail.milestone', { n: milestone.number, title: milestone.title })}
        </h3>
        <span
          className={cn(
            'w-fit rounded-full px-2.5 py-0.5 text-caption font-semibold',
            milestoneTone(milestone.state, 'customer', nextToFund),
          )}
        >
          {state}
        </span>
      </div>
      {reading && <Skeleton className="h-10 w-full" />}
      {handover && <AcceptedObjects jobId={jobId} milestone={milestone} handover={handover} />}
    </Card>
  )
}

/** What an accepted Milestone delivered: read from its Delivery Report, so each Milestone has its own region. */
function AcceptedObjects({
  jobId,
  milestone,
  handover,
}: {
  jobId: string
  milestone: MilestoneProgress
  handover: HandoverSummary
}) {
  const report = useHandover(handover.id)
  // The links it delivered are its "Sản phẩm bàn giao" links, as the Delivery Report's objects list them; the links
  // that support the check stay on the report.
  const deliverables = report.data?.links.filter((link) => link.kind === 'DELIVERABLE') ?? []
  return (
    <RegionState query={report} skeleton={<Skeleton className="h-16 w-full" />}>
      {report.data && (
        <div className="flex flex-col gap-3">
          {report.data.files.length > 0 && (
            <div className="flex flex-col gap-1.5">
              <p className="text-caption font-semibold text-muted-foreground">{t('screen.product.detail.deliveredFiles')}</p>
              <HandoverFileList files={report.data.files} />
            </div>
          )}
          {deliverables.length > 0 && (
            <div className="flex flex-col gap-1.5">
              <p className="text-caption font-semibold text-muted-foreground">{t('screen.product.detail.deliveredLinks')}</p>
              <HandoverLinkList links={deliverables} />
            </div>
          )}
          {milestone.objects.includes('CODE') && <CodeDestination jobId={jobId} />}
          <Link
            to={`/cong-viec/${jobId}/ban-giao/${handover.id}`}
            aria-label={t('screen.product.detail.deliveredReportLabel', { n: milestone.number })}
            className="w-fit text-body-sm text-primary underline-offset-4 hover:underline"
          >
            {t('screen.product.detail.deliveredReport')}
          </Link>
        </div>
      )}
    </RegionState>
  )
}

/**
 * Where the Job's code went, which is per Job (Story 26.9): the Final Merge's branch in its repository, or the day
 * the Customer confirmed receiving the code, or "Chưa xác nhận" (also while no closing choice or receipt exists, which
 * the read answers with 404).
 */
function CodeDestination({ jobId }: { jobId: string }) {
  const merge = useFinalMerge(jobId)
  // 404: no closing choice and no receipt yet, which reads as "not confirmed", not as a failed read.
  const notFound = merge.isError && isNotFound(merge.error)
  const region = { isPending: merge.isPending, isError: merge.isError && !notFound, error: merge.error, refetch: merge.refetch }
  return (
    <div className="flex flex-col gap-1">
      <p className="text-caption font-semibold text-muted-foreground">{t('screen.product.detail.codeHeading')}</p>
      <RegionState query={region} skeleton={<Skeleton className="h-6 w-2/3" />}>
        <CodeLine merge={merge.data} />
      </RegionState>
    </div>
  )
}

function CodeLine({ merge }: { merge?: NonNullable<ReturnType<typeof useFinalMerge>['data']> }) {
  if (merge?.outcome === 'MERGED') {
    const branch = merge.merge?.branch
    return (
      <p className="flex flex-wrap items-center gap-x-3 gap-y-1 text-body-sm break-words">
        <span>
          {branch
            ? t('screen.product.detail.codeMerged', { branch, repository: merge.repository })
            : t('screen.product.detail.codeMergedNoBranch', { repository: merge.repository })}
        </span>
        {merge.merge?.branchUrl && (
          <a
            href={merge.merge.branchUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex items-center gap-1 text-primary underline-offset-4 hover:underline"
          >
            {t('screen.product.detail.codeBranch')}
            <ExternalLink aria-hidden="true" className="size-3.5" />
            <span className="sr-only">{t('screen.product.newTab')}</span>
          </a>
        )}
      </p>
    )
  }
  if (merge?.receipt?.confirmedAt) {
    return <p className="text-body-sm">{t('screen.product.detail.codeDownloaded', { date: formatDate(merge.receipt.confirmedAt) })}</p>
  }
  return (
    <p className="text-body-sm">
      <span className="font-semibold">{t('screen.product.detail.codeUnconfirmed')}</span>
      <span className="text-muted-foreground"> · {t('screen.product.detail.codeUnconfirmedHint')}</span>
    </p>
  )
}
