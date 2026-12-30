import { Dialog } from '@base-ui/react/dialog'
import { jobAside, jobBody, jobBodyWithAside } from '@/features/job/jobFrame'
import { X } from 'lucide-react'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { NoCrewBanner } from '@/features/crew/NoCrew'
import { JobHeaderCard } from '@/features/job/JobHeader'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { MentorJobTabs } from './MentorJobTabs'
import { useMentorAgreement } from '@/features/agreement/agreementApi'
import { jobMeta } from '@/features/job/jobMeta'
import { useDeclineSelection, useMentorJob, useSignNda, type MentorJob } from './mentorJobApi'
import { NDA_VERSION } from './nda'
import { CommitEmailNotice, NdaText } from './NdaText'
import { ProgressOverview } from '@/features/job/progress/ProgressOverview'
import { DisputeSection } from '@/features/dispute/DisputeSection'
import { CancellationSection } from '@/features/job/cancellation/CancellationSection'
import { SetupTracker } from '@/features/job/SetupTracker'
import { BusyBanner } from '@/features/job/BusyBanner'
import { DriftWarning } from '@/features/job/DriftWarning'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { hasStarted } from '@/features/job/jobState'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card, CardHeader } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

/**
 * JOB-1 for the Job's Mentor (FR-15, UX-DR52): while Selecting, the NDA panel with N-14, the NDA text
 * and its version, and for a Code Job N-23 with "Tôi đã hiểu"; "Ký cam kết" applies J4 and "Từ chối"
 * J5 after a confirmation. From Agreement on, what comes next.
 */
export function MentorJobPage({ jobId }: { jobId: string }) {
  const job = useMentorJob(jobId)
  usePageTitle(job.data?.title ?? t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-96 w-full" />}>
        {job.data && <Overview job={job.data} />}
      </RegionState>
    </Page>
  )
}

function Overview({ job }: { job: MentorJob }) {
  return (
    <>
      <JobHeaderCard
        title={job.title}
        state={job.state}
        meta={jobMeta(job)}
        namedStages
        status={<p className="text-body-sm">{t('screen.nda.chosen', { date: formatDayMonth(job.selectedAt) })}</p>}
      >
        <MentorJobTabs jobId={job.id} state={job.state} current="overview" payment={job.agreementConfirmed} />
      </JobHeaderCard>
      <NoCrewBanner jobId={job.id} />
      {(job.state === 'ACTIVE' || job.state === 'CLOSING') && <BusyBanner jobId={job.id} />}
      {job.state === 'STARTING' && <DriftWarning jobId={job.id} />}
      {job.state === 'SELECTING' ? (
        <div className={cn(jobBody, jobBodyWithAside)}>
          <NdaPanel job={job} />
          <aside className={jobAside}>
            <Card as="section" aria-labelledby="after-signing" className="flex flex-col gap-2">
              <h3 id="after-signing" className="text-h3">
                {t('screen.nda.afterTitle')}
              </h3>
              <ol className="flex list-decimal flex-col gap-1.5 pl-5 text-body-sm">
                <li>{t('screen.nda.afterChat')}</li>
                <li>{t('screen.nda.afterAgreement')}</li>
                <li>{t('screen.nda.afterCrew')}</li>
              </ol>
            </Card>
            <Card as="section" aria-labelledby="customer-sees" className="flex flex-col gap-1.5 text-body-sm">
              <h3 id="customer-sees" className="text-h3">
                {t('screen.nda.customerSeesTitle')}
              </h3>
              <p className="text-muted-foreground">{t('screen.nda.customerSees')}</p>
            </Card>
          </aside>
        </div>
      ) : hasStarted(job.state) || job.state === 'CANCELLED' ? (
        <>
          {/* R6: an Assessment Job's read invitations are still out after J7, so the tracker stays (Story 23.11b). */}
          <SetupTracker jobId={job.id} />
          <ProgressOverview key={job.id} jobId={job.id} audience="mentor" optional={job.state === 'CANCELLED'} />
        </>
      ) : (
        <JobTabBody jobId={job.id} state={job.state}>
          {job.state === 'AGREEMENT' && <AgreementStep key={job.id} job={job} />}
          {/* The Mentor reads the same step tracker the Customer and the Crew do, and with it why a start is blocked. */}
          <SetupTracker jobId={job.id} required={job.state === 'STARTING'} />
          {(job.state === 'AGREEMENT' || job.state === 'STARTING') && (
            <>
              <DisputeSection jobId={job.id} />
              <CancellationSection jobId={job.id} />
            </>
          )}
        </JobTabBody>
      )}
    </>
  )
}

/**
 * While the Agreement is open: what the Mentor does next, and the tabs it happens in. Until the Agreement is confirmed,
 * drafting it and recruiting the Crew; once a draft is sent and says what the live one says, it waits for the Customer
 * and recruiting is the next step, and once they approved it, confirming is. After the confirmation only the Crew is
 * missing (R7).
 */
function AgreementStep({ job }: { job: MentorJob }) {
  const confirmed = job.agreementConfirmed
  // Only the Agreement's own read says whether a draft was sent; the Thỏa thuận tab reads the same one.
  const agreement = useMentorAgreement(job.id, !confirmed)
  // The read answers NOT_FOUND while there is no draft. It is remembered: reading it again starts over as pending.
  const [noDraft, setNoDraft] = useState(false)
  if (!noDraft && isNotFound(agreement.error)) {
    setNoDraft(true)
  }
  // Until the read answered, the card says nothing about what was sent, and offers no step for it.
  const known = confirmed || noDraft || agreement.data !== undefined
  const review = agreement.data?.review
  const sent = !confirmed && review?.draftMatchesShared && !review.changeRequest ? review.latestVersionNo : undefined
  const approved = sent !== undefined && !!review?.approvedAt
  // Waiting on the Customer, the draft is no longer the step ahead.
  const waiting = sent !== undefined && !approved
  return (
    <Card as="section" className="flex flex-col gap-2">
      <h2 className="text-h3">{t(confirmed ? 'screen.nda.confirmedTitle' : 'screen.nda.signedTitle')}</h2>
      {known ? (
        <>
          <p className="text-body-sm text-muted-foreground">
            {confirmed
              ? t('screen.nda.confirmedBody')
              : sent === undefined
                ? t('screen.nda.signedBody')
                : t(approved ? 'screen.nda.approvedBody' : 'screen.nda.sentBody', { n: sent })}
          </p>
          <div className="flex flex-wrap gap-2 pt-1">
            {!confirmed && (
              <Link
                to={`/cong-viec/${job.id}/thoa-thuan`}
                className={buttonVariants({ variant: waiting ? 'secondary' : 'primary', size: 'compact' })}
              >
                {t(approved ? 'screen.nda.confirmAgreement' : waiting ? 'screen.nda.openAgreement' : 'screen.nda.openDraft')}
              </Link>
            )}
            <Link
              to={`/cong-viec/${job.id}/tuyen-thanh-vien`}
              className={buttonVariants({ variant: confirmed || waiting ? 'primary' : 'secondary', size: 'compact' })}
            >
              {t('screen.recruitment.tab')}
            </Link>
          </div>
        </>
      ) : (
        <RegionState query={agreement} skeleton={<Skeleton className="h-20 w-full" />}>
          {null}
        </RegionState>
      )}
    </Card>
  )
}

function NdaPanel({ job }: { job: MentorJob }) {
  const sign = useSignNda(job.id)
  const toasts = useToasts()
  const [understood, setUnderstood] = useState(false)
  const [declining, setDeclining] = useState(false)
  const needsNotice = job.codeJob && !job.commitEmailNoticeAcknowledged
  const blocked = needsNotice && !understood
  const submit = () =>
    sign.mutate(
      { ndaVersion: NDA_VERSION, commitEmailNoticeAcknowledged: understood || job.commitEmailNoticeAcknowledged },
      {
        onSuccess: () => toasts.success(t('screen.nda.signed')),
        onError: (error) => {
          const message = problemMessage(error, { module: 'matching' })
          toasts.error(message.text, message.link)
        },
      },
    )
  return (
    <Card as="section" aria-labelledby="nda-heading" className="flex flex-col gap-4">
      <CardHeader
        id="nda-heading"
        title={t('screen.nda.title', { version: NDA_VERSION })}
        aside={
          job.ndaDueAt && (
            <StatusBadge tone="waiting">
              {t('screen.commitment.due', { date: formatDayMonthTime(job.ndaDueAt) })}
            </StatusBadge>
          )
        }
      />
      <NdaText />
      {needsNotice && <CommitEmailNotice understood={understood} onChange={setUnderstood} />}
      <div className="flex flex-wrap items-center gap-3">
        <Button type="button" onClick={submit} disabled={blocked || sign.isPending} aria-describedby="nda-why">
          {t('screen.nda.sign')}
        </Button>
        <Button type="button" variant="secondary" onClick={() => setDeclining(true)}>
          {t('screen.nda.decline')}
        </Button>
      </div>
      <p id="nda-why" className="text-caption text-muted-foreground">
        {t(needsNotice ? 'screen.nda.whyNotice' : 'screen.nda.why', {
          date: job.ndaDueAt ? formatDayMonth(job.ndaDueAt) : '',
        })}
      </p>
      {declining && <DeclineDialog job={job} onClose={() => setDeclining(false)} />}
    </Card>
  )
}

function DeclineDialog({ job, onClose }: { job: MentorJob; onClose: () => void }) {
  const decline = useDeclineSelection(job.id)
  const toasts = useToasts()
  const navigate = useNavigate()
  const confirm = () =>
    decline.mutate(job.version, {
      onSuccess: () => {
        toasts.success(t('screen.nda.declined'))
        void navigate('/cong-viec')
      },
      onError: (error) => {
        onClose()
        toasts.error(
          error instanceof ApiError && error.problem.code === 'STALE'
            ? t('error.STALE')
            : problemMessage(error, { module: 'job' }).text,
        )
      },
    })
  return (
    <Dialog.Root open onOpenChange={(open) => !open && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup>
          <div className="flex items-start justify-between gap-3">
            <Dialog.Title className="text-h2">{t('screen.nda.declineTitle')}</Dialog.Title>
            <Dialog.Close
              aria-label={t('screen.shared.close')}
              className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
            >
              <X aria-hidden="true" />
            </Dialog.Close>
          </div>
          <Dialog.Description className="text-body-sm">{t('screen.nda.declineBody')}</Dialog.Description>
          <div className="flex flex-wrap justify-between gap-3">
            <Dialog.Close render={<Button variant="secondary" />}>{t('screen.nda.declineBack')}</Dialog.Close>
            <Button type="button" variant="destructive" onClick={confirm} disabled={decline.isPending}>
              {t('screen.nda.decline')}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
