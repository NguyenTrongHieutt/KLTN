import { PackageCheck } from 'lucide-react'
import { Link } from 'react-router'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { HandoverFileList } from '@/features/delivery/HandoverFileList'
import { HandoverLinkList } from '@/features/delivery/HandoverLinkList'
import { OutsideLink } from '@/features/delivery/OutsideLink'
import { useHandover, useHandovers, type HandoverList } from '@/features/delivery/deliveryApi'
import { useFinalMerge } from '@/features/job/closure/finalMergeApi'
import type { JobState } from '@/features/job/jobApi'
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
      (handover.round === current.round && Date.parse(handover.createdAt) > Date.parse(current.createdAt))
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
export function ProductDelivered({ jobId, jobState }: { jobId: string; jobState: JobState }) {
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
            <RegionState query={handovers} skeleton={null}>
              {null}
            </RegionState>
            <MilestoneList
              jobId={jobId}
              jobState={jobState}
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
  jobState,
  milestones,
  latest,
  reading,
}: {
  jobId: string
  jobState: JobState
  milestones: MilestoneProgress[]
  latest: Map<number, HandoverSummary>
  reading: boolean
}) {
  if (milestones.length === 0) {
    return <EmptyState compact icon={PackageCheck} title={t('screen.product.detail.deliveredEmpty')} />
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
            jobState={jobState}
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
  jobState,
  milestone,
  nextToFund,
  handover,
  reading,
}: {
  jobId: string
  jobState: JobState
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
        <h3 className="min-w-0 text-label font-semibold wrap-anywhere">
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
      {handover && <AcceptedObjects jobId={jobId} jobState={jobState} milestone={milestone} handover={handover} />}
    </Card>
  )
}

/** What an accepted Milestone delivered: read from its Delivery Report, so each Milestone has its own region. */
function AcceptedObjects({
  jobId,
  jobState,
  milestone,
  handover,
}: {
  jobId: string
  jobState: JobState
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
          {milestone.objects.includes('CODE') && <CodeDestination jobId={jobId} jobState={jobState} />}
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
 * Where the Job's code went, which is per Job (Story 26.9). The code is handed over when the Job ends, so while it is
 * Active this says so, and while it is Closing it points to the Job's page, where the Customer chooses how to receive
 * it. Neither reads the Final Merge: that read, made by the Customer while the closing choice is open, restarts a
 * failed check on the server. Once the Job has ended (Closed, or Cancelled) it says where the code went.
 */
function CodeDestination({ jobId, jobState }: { jobId: string; jobState: JobState }) {
  return (
    <div className="flex flex-col gap-1">
      <p className="text-caption font-semibold text-muted-foreground">{t('screen.product.detail.codeHeading')}</p>
      {jobState === 'ACTIVE' ? (
        <p className="text-body-sm text-muted-foreground">{t('screen.product.detail.codePending')}</p>
      ) : jobState === 'CLOSING' ? (
        <p className="flex flex-wrap items-baseline gap-x-2 gap-y-1 text-body-sm">
          <span className="text-muted-foreground">{t('screen.product.detail.codeClosing')}</span>
          <Link to={`/cong-viec/${jobId}`} className="text-primary underline-offset-4 hover:underline">
            {t('screen.product.detail.codeClosingLink')}
          </Link>
        </p>
      ) : (
        <EndedCodeLine jobId={jobId} />
      )}
    </div>
  )
}

/** The code of a Job that has ended: the Final Merge's branch, or the Customer's receipt, or "Chưa xác nhận". */
function EndedCodeLine({ jobId }: { jobId: string }) {
  const merge = useFinalMerge(jobId)
  // 404: no closing choice and no receipt, which reads as "not confirmed", not as a failed read.
  const notFound = merge.isError && isNotFound(merge.error)
  const region = { isPending: merge.isPending, isError: merge.isError && !notFound, error: merge.error, refetch: merge.refetch }
  return (
    <RegionState query={region} skeleton={<Skeleton className="h-6 w-2/3" />}>
      <CodeLine merge={merge.data} />
    </RegionState>
  )
}

function CodeLine({ merge }: { merge?: NonNullable<ReturnType<typeof useFinalMerge>['data']> }) {
  if (merge?.outcome === 'MERGED') {
    const branch = merge.merge?.branch
    return (
      <p className="flex flex-wrap items-center gap-x-3 gap-y-1 text-body-sm wrap-anywhere">
        <span>
          {branch
            ? t('screen.product.detail.codeMerged', { branch, repository: merge.repository })
            : t('screen.product.detail.codeMergedNoBranch', { repository: merge.repository })}
        </span>
        {merge.merge?.branchUrl && (
          // The domain stands beside the link, as on the Delivery Report; vibefix built it, so no N-11 line.
          <OutsideLink url={merge.merge.branchUrl} domain="github.com" label={t('screen.product.detail.codeBranch')} warning={false} />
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
