import { useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, PackageOpen } from 'lucide-react'
import { useEffect, useRef, type ReactNode } from 'react'
import { Link, Navigate, useParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { hasChat, useJobChat } from '@/features/chat/chatApi'
import { CrewJobHeader } from '@/features/crew/CrewJobHeader'
import { useCrewMe } from '@/features/crew/crewApi'
import { ByJobRole } from '@/features/job/ByJobRole'
import { useJob, type JobState } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { jobMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { MentorJobTabs } from '@/features/matching/MentorJobTabs'
import { useMentorJob } from '@/features/matching/mentorJobApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { hasStarted } from '@/features/job/jobState'
import { t, type MessageKey } from '@/i18n/t'
import { formatDate, formatDayMonth } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { CopyRunBanner } from './CopyRunBanner'
import { useCopyingHandover, useHandover, useHandovers, type HandoverList } from './deliveryApi'
import { DeliveryReportView } from './DeliveryReportView'
import { StatusBadge } from '@/components/ui/status-badge'
import { useMatchMedia } from '@/lib/useMatchMedia'
import { handoverTone } from './handoverTone'
import { Page } from '@/components/ui/page'
import { Alert } from '@/components/ui/alert'
import { EmptyState } from '@/components/ui/empty-state'

/**
 * JOB-5 "Bàn giao" (FR-32, UX-DR53, UX-DR68): the Job's handovers and, when one is chosen, its Delivery
 * Report. The Mentor sees "Tạo bàn giao" while a Milestone waits for its handover; the Customer reads
 * each report with the date to check by; Crew members read only.
 */
export function HandoverPage() {
  const { jobId, handoverId } = useParams()
  return (
    <ByJobRole
      jobId={jobId}
      customer={() => <CustomerHandovers jobId={jobId ?? ''} handoverId={handoverId} />}
      mentor={() => <MentorHandovers jobId={jobId ?? ''} handoverId={handoverId} />}
      // The handover decision is the Customer's (acceptance, revision request, return): the Customer's side.
      customerMentor={() => <CustomerHandovers jobId={jobId ?? ''} handoverId={handoverId} />}
      crew={() => <CrewHandovers jobId={jobId ?? ''} handoverId={handoverId} />}
    />
  )
}

function CustomerHandovers({ jobId, handoverId }: { jobId: string; handoverId: string | undefined }) {
  const job = useJob(jobId)
  // The unread dot of the other Job tabs; a Self-mentored Job has no Job Chat to ask.
  const chat = useJobChat(job.data && hasChat(job.data.state) && !job.data.selfMentored ? jobId : undefined)
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && !hasStarted(job.data.state)) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Content
      jobId={jobId}
      handoverId={handoverId}
      state={job.data?.state}
      header={
        <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
          {job.data && (
            <JobHeader title={job.data.title} state={job.data.state} meta={jobMeta(job.data)}>
              <JobTabs
                jobId={job.data.id}
                state={job.data.state}
                current="handover"
                chat={hasChat(job.data.state) ? { unread: chat.data?.unread ?? false } : undefined}
                agreement={job.data.agreementShared}
                payment={job.data.agreementConfirmed}
                handover
              />
            </JobHeader>
          )}
        </RegionState>
      }
    />
  )
}

function MentorHandovers({ jobId, handoverId }: { jobId: string; handoverId: string | undefined }) {
  const job = useMentorJob(jobId)
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && !hasStarted(job.data.state)) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Content
      jobId={jobId}
      handoverId={handoverId}
      state={job.data?.state}
      header={
        <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
          {job.data && (
            <JobHeader title={job.data.title} state={job.data.state} meta={jobMeta(job.data)}>
              <MentorJobTabs jobId={job.data.id} state={job.data.state} current="handover" payment={job.data.agreementConfirmed} />
            </JobHeader>
          )}
        </RegionState>
      }
    />
  )
}

function CrewHandovers({ jobId, handoverId }: { jobId: string; handoverId: string | undefined }) {
  const me = useCrewMe(jobId)
  const list = useHandovers(jobId)
  // The tab exists from Active on and on a Cancelled Job, so before that the route goes to Tổng quan.
  if (me.data && !hasStarted(me.data.state) && me.data.state !== 'CANCELLED') {
    return <Navigate to={`/cong-viec/${jobId}`} replace />
  }
  return (
    <Content
      jobId={jobId}
      handoverId={handoverId}
      state={me.data?.state}
      header={
        <CrewJobHeader
          jobId={jobId}
          current="handover"
          // FR-32: in a Self-mentored Job the members hand over, so the line says so once the list has answered.
          status={
            list.data && (
              <p className="text-caption text-muted-foreground">
                {t(list.data.canHandOver ? 'screen.handover.membersHandOver' : 'screen.handover.readOnly')}
              </p>
            )
          }
        />
      }
    />
  )
}

function Content({
  jobId,
  handoverId,
  state,
  header,
}: {
  jobId: string
  handoverId: string | undefined
  /** The Job's state, once read. The tab is two panes itself, the list and the report, so it has no side column. */
  state?: JobState
  header: ReactNode
}) {
  const list = useHandovers(jobId)
  const report = useHandover(handoverId)
  const wide = useMatchMedia('(min-width: 1024px)')
  usePageTitle(list.data ? t('screen.handover.title', { job: list.data.title }) : t('screen.handover.tab'))
  if ((list.isError && isNotFound(list.error)) || (report.isError && isNotFound(report.error))) {
    return <NotFoundScreen />
  }
  // With nothing handed over and no report asked for, one column with the empty state stands for the list.
  const empty = list.data?.handovers.length === 0 && !handoverId
  return (
    <Page>
      {header}
      <JobTabBody jobId={jobId} state={state} sideColumn={false}>
        <RegionState query={list} skeleton={<Skeleton className="h-48 w-full" />}>
          {list.data && (
            // One tree for both shapes, so the copy's banner is not remounted when the first handover appears.
            <div
              className={cn(
                empty ? 'flex min-w-0 flex-col gap-3' : 'grid grid-cols-1 gap-5 lg:grid-cols-[320px_minmax(0,1fr)]',
              )}
            >
              <div className={empty ? 'contents' : 'flex min-w-0 flex-col gap-3'}>
                {list.data.audience !== 'CUSTOMER' && !list.data.assessment && <CopyingHandover jobId={jobId} />}
                {(!empty || list.data.waiting) && (
                  <HandoverListPanel list={list.data} jobId={jobId} current={handoverId} />
                )}
              </div>
              <div className="min-w-0">
                {empty ? (
                  <EmptyState icon={PackageOpen} title={t('screen.handover.none')} />
                ) : !handoverId && wide ? (
                  // From 1024 px the list and the report are both on screen, so the latest handover opens at once.
                  <Navigate replace to={`/cong-viec/${jobId}/ban-giao/${list.data.handovers[list.data.handovers.length - 1].id}`} />
                ) : handoverId ? (
                  <>
                    {/* Below 1024 px the opened report hides the list, so this leads back to it. */}
                    <Link
                      to={`/cong-viec/${jobId}/ban-giao`}
                      className="mb-3 inline-flex min-h-tap-min items-center gap-1 text-label text-primary underline-offset-4 hover:underline lg:hidden"
                    >
                      <ArrowLeft aria-hidden="true" className="size-4" />
                      {t('screen.handover.list')}
                    </Link>
                    <RegionState query={report} skeleton={<Skeleton className="h-96 w-full" />}>
                      {report.data && <DeliveryReportView report={report.data} />}
                    </RegionState>
                  </>
                ) : (
                  <p className="text-body-sm text-muted-foreground max-lg:hidden">{t('screen.handover.pick')}</p>
                )}
              </div>
            </div>
          )}
        </RegionState>
      </JobTabBody>
    </Page>
  )
}

/**
 * The handover the runner is copying, for the Mentor and the Crew of a Code Job (UX-DR115, AD-46, Story 23.8b):
 * the Busy banner's visual with the Actions run status row, read again every 3 s while the copy is pending. The
 * Customer hears nothing until the pull request is open, so this is never rendered for them, and an Assessment
 * Job hands over no code, so it never has a submission to read. When the copy ends, the Job's handovers are read
 * again, because that list does not poll: the handover the copy recorded shows without a reload.
 */
function CopyingHandover({ jobId }: { jobId: string }) {
  const client = useQueryClient()
  const submission = useCopyingHandover(jobId)
  const state = submission.data?.state
  const copying = state === 'PENDING' ? submission.data : undefined
  const settled = useRef(false)
  useEffect(() => {
    if (state === undefined || state === 'PENDING') {
      settled.current = false
      return
    }
    if (settled.current) {
      return
    }
    settled.current = true
    void client.invalidateQueries({ queryKey: ['handovers', jobId], exact: true })
  }, [client, jobId, state])
  return copying ? <CopyRunBanner submission={copying} /> : null
}

function HandoverListPanel({ list, jobId, current }: { list: HandoverList; jobId: string; current: string | undefined }) {
  return (
    <nav aria-label={t('screen.handover.list')} className="flex flex-col gap-3">
      {list.waiting && (
        <Alert
          tone="info"
          action={
            <Link to={`/cong-viec/${jobId}/ban-giao/tao`} className={buttonVariants({ size: 'compact' })}>
              {t('screen.handover.create')}
            </Link>
          }
        >
          <p className="wrap-anywhere">
            {t('screen.handover.waiting', { n: list.waiting.number, title: list.waiting.title })}
          </p>
        </Alert>
      )}
      {list.handovers.length > 0 && (
        <ul className={cn('flex flex-col gap-2', current && 'max-lg:hidden')}>
          {[...list.handovers].reverse().map((handover) => (
            <li key={handover.id}>
              <Link
                to={`/cong-viec/${jobId}/ban-giao/${handover.id}`}
                aria-current={handover.id === current ? 'page' : undefined}
                className={cn(
                  'flex flex-col gap-0.5 rounded-lg border p-3 text-body-sm no-underline',
                  handover.id === current ? 'border-primary bg-primary-soft' : 'border-border bg-card hover:bg-muted',
                )}
              >
                <span className="font-semibold wrap-anywhere">
                  {t('screen.handover.item', { n: handover.number, title: handover.milestoneTitle })}
                </span>
                <span className="text-caption text-muted-foreground">
                  {t('screen.handover.itemMeta', { round: handover.round, date: formatDate(handover.createdAt) })}
                </span>
                <StatusBadge
                  tone={handoverTone(handover.status, handover.auto, list.audience === 'CUSTOMER')}
                  // On the selected item's soft fill a badge of the same colour would not read as a pill.
                  className={cn('mt-1', handover.id === current && 'border border-border-strong bg-card')}
                >
                  {handover.auto
                    ? t('screen.handover.status.auto')
                    : handover.returned
                      ? t('screen.handover.status.RETURNED')
                      : list.audience === 'CUSTOMER' && handover.status === 'SUBMITTED'
                        ? t('screen.handover.status.customer', { date: formatDayMonth(handover.checkBy) })
                        : t(`screen.handover.status.${handover.status}` as MessageKey)}
                </StatusBadge>
              </Link>
            </li>
          ))}
        </ul>
      )}
    </nav>
  )
}
