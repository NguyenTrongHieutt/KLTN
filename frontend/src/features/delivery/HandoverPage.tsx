import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef, type ReactNode } from 'react'
import { Link, Navigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { ByJobRole, JobRoleLine } from '@/features/job/ByJobRole'
import { useJob } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { customerMeta, mentorMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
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
      crew={() => <Content jobId={jobId ?? ''} handoverId={handoverId} header={null} />}
    />
  )
}

function CustomerHandovers({ jobId, handoverId }: { jobId: string; handoverId: string | undefined }) {
  const job = useJob(jobId)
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
      header={
        <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
          {job.data && (
            <JobHeader title={job.data.title} state={job.data.state} meta={customerMeta(job.data)}>
              <JobTabs
                jobId={job.data.id}
                state={job.data.state}
                current="handover"
                chat={{ unread: false }}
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
      header={
        <RegionState query={job} skeleton={<Skeleton className="h-24 w-full" />}>
          {job.data && (
            <JobHeader title={job.data.title} state={job.data.state} meta={mentorMeta(job.data)}>
              <MentorJobTabs jobId={job.data.id} state={job.data.state} current="handover" payment={job.data.agreementConfirmed} />
            </JobHeader>
          )}
        </RegionState>
      }
    />
  )
}

function Content({ jobId, handoverId, header }: { jobId: string; handoverId: string | undefined; header: ReactNode }) {
  const list = useHandovers(jobId)
  const report = useHandover(handoverId)
  const wide = useMatchMedia('(min-width: 1024px)')
  usePageTitle(list.data ? t('screen.handover.title', { job: list.data.title }) : t('screen.handover.tab'))
  if ((list.isError && isNotFound(list.error)) || (report.isError && isNotFound(report.error))) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      {header ?? (
        <div className="flex flex-col gap-1">
          <Link to={`/cong-viec/${jobId}`} className="w-fit text-label text-muted-foreground underline-offset-4 hover:underline">
            {t('screen.handover.back')}
          </Link>
          <PageHeading>{list.data?.title ?? t('screen.handover.tab')}</PageHeading>
          {/* FR-32: in a Self-mentored Job the members hand over, so the line says so once the list has answered. */}
          {list.data && (
            <p className="text-body-sm text-muted-foreground">
              {t(list.data.canHandOver ? 'screen.handover.membersHandOver' : 'screen.handover.readOnly')}
            </p>
          )}
          <JobRoleLine jobId={jobId} />
        </div>
      )}
      <RegionState query={list} skeleton={<Skeleton className="h-48 w-full" />}>
        {list.data && (
          <div className="grid gap-5 lg:grid-cols-[320px_minmax(0,1fr)]">
            <div className="flex flex-col gap-3">
              {list.data.audience !== 'CUSTOMER' && !list.data.assessment && <CopyingHandover jobId={jobId} />}
              <HandoverListPanel list={list.data} jobId={jobId} current={handoverId} />
            </div>
            <div className="min-w-0">
              {!handoverId && wide && list.data.handovers.length > 0 ? (
                // From 1024 px the list and the report sit side by side, so the latest handover opens at once.
                <Navigate replace to={`/cong-viec/${jobId}/ban-giao/${list.data.handovers[list.data.handovers.length - 1].id}`} />
              ) : handoverId ? (
                <RegionState query={report} skeleton={<Skeleton className="h-96 w-full" />}>
                  {report.data && <DeliveryReportView report={report.data} />}
                </RegionState>
              ) : (
                <p className="text-body-sm text-muted-foreground">
                  {list.data.handovers.length === 0 ? t('screen.handover.none') : t('screen.handover.pick')}
                </p>
              )}
            </div>
          </div>
        )}
      </RegionState>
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
        <div className="flex flex-col gap-2 rounded-md border-l-4 border-info bg-info-soft p-4 text-body-sm">
          <p>{t('screen.handover.waiting', { n: list.waiting.number, title: list.waiting.title })}</p>
          <Link to={`/cong-viec/${jobId}/ban-giao/tao`} className={cn(buttonVariants({ size: 'compact' }), 'self-start')}>
            {t('screen.handover.create')}
          </Link>
        </div>
      )}
      <ul className="flex flex-col gap-2">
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
              <StatusBadge tone={handoverTone(handover.status, handover.auto, list.audience === 'CUSTOMER')} className="mt-1">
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
    </nav>
  )
}
