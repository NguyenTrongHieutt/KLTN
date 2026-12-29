import { Dialog } from '@base-ui/react/dialog'
import { TestTag } from '@/components/TestTag'
import { jobAside, jobHeaderCard } from '@/features/job/jobFrame'
import { Clock, TriangleAlert, X } from 'lucide-react'
import { useState } from 'react'
import { Link, Navigate, useNavigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { personPath } from '@/features/identity/personText'
import { t, type MessageKey } from '@/i18n/t'
import { formatCalendarDate, formatDayMonth } from '@/lib/dates'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { hasChat, mayHaveChat, useJobChat } from '@/features/chat/chatApi'
import { useJobApplications } from '@/features/matching/applicationApi'
import { isLinked, useProduct } from '@/features/product/productApi'
import { MentorJobPage } from '@/features/matching/MentorJobPage'
import { useCancelSelection } from '@/features/matching/mentorJobApi'
import { formatVnd } from '@/lib/money'
import { NoCrewAlert, NoCrewBanner } from '@/features/crew/NoCrew'
import { ByJobRole, JobPhaseBadge, JobRoleLine } from './ByJobRole'
import { LeaverRevocations } from './closure/RevocationChecklist'
import { useJob, useWithdrawJob, type Job } from './jobApi'
import { IntermediaryReadSwitch } from './IntermediaryReadSwitch'
import { JobTabs } from './JobTabs'
import { JobStateBadge } from './JobStateBadge'
import { RepositoryLinkPanel } from './link/RepositoryLinkPanel'
import { SelfMentorSwitch } from './SelfMentorSwitch'
import { hasStarted } from '@/features/job/jobState'
import { DisputeSection } from '@/features/dispute/DisputeSection'
import { CancellationSection } from './cancellation/CancellationSection'
import { SetupTracker } from './SetupTracker'
import { StageStrip } from './StageStrip'
import { CrewJobPage } from './progress/CrewJobPage'
import { ProgressOverview } from './progress/ProgressOverview'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { ClampedText } from '@/components/ui/clamped-text'
import { BusyBanner } from './BusyBanner'
import { DriftWarning } from './DriftWarning'
import { PostScreenshots } from './PostScreenshots'
import { JobTabBody } from './progress/JobInfoAside'
import { StatusBadge } from '@/components/ui/status-badge'

/**
 * JOB-1 Tổng quan (`/cong-viec/{jobId}`, UX-DR17, UX-DR19, UX-DR68). The Customer's: while Open, the
 * Job header, what happens next, the Job Post as Mentors read it, with a linked repository the reminder of the
 * confirmation before the start, the lapse date, and "Rút tin" (J2); while Selecting, the chosen Mentor, the held
 * Applications, and "Hủy lựa chọn" once the signature period passed (J5); from Active on, the
 * progress of each Milestone (FR-28); in every state but Cancelled, the repository link (offered while its window is
 * open, then the linked repository as fixed); in every state, the alert that the Mentor carries on with no Crew left and the
 * access of a member who left, still to remove (FR-66, R15). A Draft opens CUS-6. The Job's Mentor gets their own
 * JOB-1, and a Crew member theirs: the caller's role in this Job picks which (AD-43, UX-DR87, Story 20.6), and a Job where
 * the caller holds none is not found.
 */
export function JobPage() {
  const { jobId } = useParams()
  return (
    <ByJobRole
      jobId={jobId}
      customer={() => <CustomerJobPage jobId={jobId} />}
      mentor={() => <MentorJobPage jobId={jobId ?? ''} />}
      // The overview carries the Customer's duties (funding, the closing choice): the Customer's side.
      customerMentor={() => <CustomerJobPage jobId={jobId} />}
      crew={() => <CrewJobPage jobId={jobId ?? ''} />}
    />
  )
}

function CustomerJobPage({ jobId }: { jobId: string | undefined }) {
  const job = useJob(jobId)
  usePageTitle(job.data?.title ?? t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data?.state === 'DRAFT') {
    return <Navigate to={`/cong-viec/${job.data.id}/sua`} replace />
  }
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-96 w-full" />}>
        {job.data && <Overview job={job.data} />}
      </RegionState>
    </Page>
  )
}

function Overview({ job }: { job: Job }) {
  const bids = useJobApplications(job.state === 'OPEN' || job.state === 'SELECTING' ? job.id : undefined)
  const applications = bids.data ?? []
  // A Self-mentored Job has no Job Chat to ask for (FR-85).
  const chat = useJobChat(mayHaveChat(job.state) && !job.selfMentored ? job.id : undefined)
  const types = job.jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(', ')
  const open = job.state === 'OPEN' && job.lapsesAt != null
  // The optional repository link (R81 to R83): offered while the window is open, fixed and read-only after it.
  const link = <RepositoryLinkPanel job={job} returnTo={`/cong-viec/${job.id}`} />
  return (
    <>
      <div className={jobHeaderCard}>
        <nav aria-label={t('screen.job.detail.breadcrumb')} className="text-caption text-muted-foreground">
          <Link to="/cong-viec" className="text-primary underline-offset-4 hover:underline">
            {t('screen.job.detail.breadcrumb')}
          </Link>{' '}
          / <span className="wrap-anywhere">{job.title}</span>
        </nav>
        <div className="flex flex-wrap items-start justify-between gap-3">
          {/* A basis, so a long title wraps beside the actions and they drop below only on a narrow screen. */}
          <div className="flex min-w-0 flex-1 basis-80 flex-col gap-1">
            <div className="flex flex-wrap items-center gap-2">
              <PageHeading className="text-h2 md:text-h1">{job.title}</PageHeading>
              <JobStateBadge state={job.state} />
              <JobPhaseBadge jobId={job.id} />
            </div>
            <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
              <p className="text-caption text-muted-foreground wrap-anywhere">
                {job.productName} · {types}
              </p>
              <JobRoleLine jobId={job.id} />
            </div>
          </div>
          {job.state === 'OPEN' && (
            <div className="flex flex-wrap items-start gap-3 sm:justify-end">
              <SelfMentorSwitch job={job} openBids={bids.data?.length} />
              <Withdraw job={job} />
            </div>
          )}
        </div>
        <StageStrip state={job.state} />
        <JobTabs
          jobId={job.id}
          state={job.state}
          current="overview"
          applications={job.state === 'OPEN' ? (bids.data?.length ?? null) : undefined}
          chat={hasChat(job.state) || chat.data ? { unread: chat.data?.unread ?? false } : undefined}
          agreement={job.agreementShared}
          payment={job.agreementConfirmed}
          handover={hasStarted(job.state)}
        />
      </div>
      {job.mentor && <NoCrewAlert jobId={job.id} mentor={job.mentor.displayName} />}
      {job.selfMentored && <NoCrewBanner jobId={job.id} />}
      <LeaverRevocations jobId={job.id} />
      {(job.state === 'ACTIVE' || job.state === 'CLOSING') && <BusyBanner jobId={job.id} />}
      {job.state === 'STARTING' && <DriftWarning jobId={job.id} />}
      {job.state === 'SELECTING' && job.mentor && job.ndaDueAt ? (
        <JobTabBody jobId={job.id} state={job.state}>
          <Card as="section" aria-labelledby="job-selecting" className="flex flex-col gap-2">
            <h2 id="job-selecting" className="text-h3">
              {t('screen.matching.selecting.title', { mentor: job.mentor.displayName })}
            </h2>
            <p className="text-body-sm">
              {t('screen.matching.selecting.body', { mentor: job.mentor.displayName, date: formatDayMonth(job.ndaDueAt) })}
            </p>
            {job.mentor.githubLogin && (
              <Link to={personPath(job.mentor.githubLogin)} className="w-fit text-body-sm text-primary underline-offset-4 hover:underline">
                {t('screen.matching.selecting.profile')}
              </Link>
            )}
            <p className="text-body-sm text-muted-foreground">{t('screen.matching.selecting.ifNot')}</p>
            {applications.some((application) => application.status === 'ON_HOLD') && (
              <div className="flex flex-col gap-1.5">
                <h3 className="text-label font-semibold">{t('screen.matching.selecting.held')}</h3>
                <ul className="flex flex-col divide-y divide-border rounded-md border border-border">
                  {applications
                    .filter((application) => application.status === 'ON_HOLD')
                    .map((application) => (
                      <li key={application.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-body-sm">
                        <span className="min-w-0 wrap-anywhere">{application.mentor.displayName}</span>
                        <span className="text-caption text-muted-foreground">
                          {formatVnd(application.priceVnd)} <TestTag /> ·{' '}
                          {t('screen.matching.days', { n: application.timelineDays })}
                        </span>
                      </li>
                    ))}
                </ul>
              </div>
            )}
            {job.canCancelSelection && <CancelSelection job={job} />}
          </Card>
          {/* The Job Post stays readable while the chosen Mentor signs (EXPERIENCE.md). */}
          <JobPost job={job} />
          {link}
        </JobTabBody>
      ) : open && job.lapsesAt ? (
        <div className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_280px]">
          <div className="flex min-w-0 flex-col gap-6">
            <NextSteps lapsesAt={job.lapsesAt} jobId={job.id} bids={bids} />
            <JobPost job={job} />
            {link}
            <CleanBeforeStart productId={job.productId} />
          </div>
          <Aside job={job} lapsesAt={job.lapsesAt} />
        </div>
      ) : hasStarted(job.state) || job.state === 'CANCELLED' ? (
        <>
          <ProgressOverview jobId={job.id} audience="customer" optional={job.state === 'CANCELLED'} />
          {/* R84: the Customer's switch for reading the Intermediary Repository on GitHub, while its repositories exist. */}
          <IntermediaryReadSwitch jobId={job.id} />
          {link}
        </>
      ) : (
        <JobTabBody jobId={job.id} state={job.state}>
          {job.state === 'AGREEMENT' && (
            <>
              <AgreementStep job={job} />
              {link}
            </>
          )}
          {/* While Starting, the step tracker below is the page: it says what is being prepared and who acts next. */}
          {job.state !== 'AGREEMENT' && job.state !== 'STARTING' && (
            <>
              {link}
              <p className="text-body-sm text-muted-foreground">{t('screen.job.detail.notYet')}</p>
            </>
          )}
          {job.state === 'STARTING' && (
            <>
              <SetupTracker jobId={job.id} required />
              <IntermediaryReadSwitch jobId={job.id} />
              {link}
            </>
          )}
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
 * While the Agreement is open: where it stands for the Customer and the tab to open next. The Mentor is still drafting,
 * a draft waits for the Customer, or the Agreement is confirmed and the Job waits for a signed Crew member and
 * Milestone 1 (R7).
 */
function AgreementStep({ job }: { job: Job }) {
  const base = `/cong-viec/${job.id}`
  // A Self-mentored Job (FR-85): the Customer drafts the Agreement and recruits the Crew, and nobody shares a draft.
  const step = job.selfMentored && !job.agreementConfirmed
    ? {
        title: t('screen.job.detail.selfMentoredTitle'),
        body: t('screen.job.detail.selfMentoredBody'),
        links: [
          { to: `${base}/thoa-thuan`, label: t('screen.agreement.tab') },
          { to: `${base}/tuyen-thanh-vien`, label: t('screen.recruitment.tab') },
          { to: `${base}/trao-doi-nhom`, label: t('screen.crewChat.tab') },
        ],
      }
    : job.agreementConfirmed
    ? {
        title: t('screen.job.detail.agreementConfirmedTitle'),
        body: t('screen.job.detail.agreementConfirmedBody'),
        links: [
          { to: `${base}/thanh-toan`, label: t('screen.payment.tab') },
          { to: `${base}/thoa-thuan`, label: t('screen.agreement.tab') },
          // The Job waits for a signed member, and in a Self-mentored Job the Customer recruits them (FR-85).
          ...(job.selfMentored ? [{ to: `${base}/tuyen-thanh-vien`, label: t('screen.recruitment.tab') }] : []),
        ],
      }
    : job.agreementShared
      ? {
          title: t('screen.job.detail.agreementSharedTitle'),
          body: t('screen.job.detail.agreementSharedBody'),
          links: [
            { to: `${base}/thoa-thuan`, label: t('screen.agreement.tab') },
            { to: `${base}/tro-chuyen`, label: t('screen.chat.tab') },
          ],
        }
      : {
          title: t('screen.job.detail.agreementDraftingTitle'),
          body: t('screen.job.detail.agreementDraftingBody'),
          links: [{ to: `${base}/tro-chuyen`, label: t('screen.chat.tab') }],
        }
  return (
    <Card as="section" className="flex flex-col gap-2">
      <h2 className="text-h3">{step.title}</h2>
      <p className="text-body-sm text-muted-foreground">{step.body}</p>
      <div className="flex flex-wrap gap-2 pt-1">
        {step.links.map((link, index) => (
          <Link
            key={link.to}
            to={link.to}
            className={buttonVariants({ variant: index === 0 && step.links.length > 1 ? 'primary' : 'secondary', size: 'compact' })}
          >
            {link.label}
          </Link>
        ))}
      </div>
    </Card>
  )
}

function LapseChip({ lapsesAt }: { lapsesAt: string }) {
  return (
    <StatusBadge tone="neutral">
      <Clock aria-hidden="true" className="size-4" />
      {t('screen.job.detail.lapsesChip', { date: formatDayMonth(lapsesAt) })}
    </StatusBadge>
  )
}

/**
 * With a linked repository, the Open Job reminds the Customer of what they confirm before work starts (EXPERIENCE.md,
 * UJ-1's climax; R83). vibefix's copies are private and no applicant reads the code, so nothing here says otherwise;
 * a Job with no link shows nothing. The Product is the one the link panel already loaded.
 */
function CleanBeforeStart({ productId }: { productId: string }) {
  const product = useProduct(productId)
  if (!product.data || !isLinked(product.data)) {
    return null
  }
  return (
    <div role="note" className="flex gap-3 rounded-md border-l-4 border-warning bg-warning-soft p-4">
      <TriangleAlert aria-hidden="true" className="size-5 shrink-0 text-warning" />
      <p className="text-body-sm">{t('screen.job.detail.cleanBeforeStart')}</p>
    </div>
  )
}

/**
 * "Chưa có đơn ứng tuyển" and the three steps of "Điều gì xảy ra tiếp theo" (UX-DR68). No count is claimed until the
 * Applications are read.
 */
function NextSteps({
  lapsesAt,
  jobId,
  bids,
}: {
  lapsesAt: string
  jobId: string
  bids: ReturnType<typeof useJobApplications>
}) {
  const applications = bids.data?.length
  const steps = [
    ['nextApply', 'nextApplyBody'],
    ['nextChoose', 'nextChooseBody'],
    ['nextSign', 'nextSignBody'],
  ] as const
  return (
    <Card
      as="section"
      aria-labelledby={applications === undefined ? undefined : 'job-applications'}
      aria-label={applications === undefined ? t('screen.matching.tabUnknown') : undefined}
      className="flex flex-col gap-3"
    >
      {applications === undefined ? (
        <>
          <div className="flex justify-end">
            <LapseChip lapsesAt={lapsesAt} />
          </div>
          <RegionState query={bids} skeleton={<Skeleton className="h-10 w-full" />}>
            {null}
          </RegionState>
        </>
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 id="job-applications" className="text-h3">
              {applications > 0
                ? t('screen.matching.overviewCount', { n: applications })
                : t('screen.job.detail.applicationsTitle')}
            </h2>
            <LapseChip lapsesAt={lapsesAt} />
          </div>
          {applications > 0 ? (
            <Link
              to={`/cong-viec/${jobId}/ung-tuyen`}
              className="w-fit text-body-sm text-primary underline-offset-4 hover:underline"
            >
              {t('screen.matching.overviewOpen')}
            </Link>
          ) : (
            <p className="text-body-sm text-muted-foreground">{t('screen.job.detail.applicationsBody')}</p>
          )}
        </>
      )}
      <h3 className="text-label font-semibold">{t('screen.job.detail.nextTitle')}</h3>
      <ol className="flex flex-col gap-3">
        {steps.map(([title, body], index) => (
          <li key={title} className="flex gap-3">
            <span
              aria-hidden="true"
              className="flex size-7 shrink-0 items-center justify-center rounded-full bg-primary-soft text-label font-semibold text-primary"
            >
              {index + 1}
            </span>
            <span className="flex flex-col gap-0.5">
              <span className="text-label font-semibold">{t(`screen.job.detail.${title}`)}</span>
              <span className="text-body-sm text-muted-foreground">{t(`screen.job.detail.${body}`)}</span>
            </span>
          </li>
        ))}
      </ol>
      <p className="text-caption text-muted-foreground">
        {t('screen.job.detail.lapseNote', { date: formatDayMonth(lapsesAt) })}
      </p>
    </Card>
  )
}

/** The Job Post as Mentors read it (FR-9, FR-12). */
function JobPost({ job }: { job: Job }) {
  const answers = [
    ['problem', job.problem],
    ['expected', job.expected],
    ['appUsers', job.appUsers],
    ['doneCheck', job.doneCheck],
  ] as const
  // What the Customer asked to receive, under the names the Post shows the Mentors (FR-9).
  const wanted = (job.wantedObjects ?? []).map((object) => t(`screen.job.form.wanted${object}` as MessageKey)).join(', ')
  return (
    <Card as="section" aria-labelledby="job-post" className="flex flex-col gap-3">
      <h2 id="job-post" className="text-h3">
        {t('screen.job.detail.postTitle')}
      </h2>
      {answers.map(
        ([field, answer]) =>
          answer && (
            <div key={field} className="flex flex-col gap-1 text-body-sm">
              <p className="text-label font-semibold">{t(`screen.job.detail.${field}`)}</p>
              <ClampedText lines={6}>{answer}</ClampedText>
            </div>
          ),
      )}
      {wanted !== '' && (
        <div className="flex flex-col gap-1 text-body-sm">
          <p className="text-label font-semibold">{t('screen.job.form.wantedTitle')}</p>
          <p>{wanted}</p>
        </div>
      )}
      {job.skills.length > 0 && (
        <div className="flex flex-wrap items-center gap-1.5">
          <span className="text-label font-semibold text-body-sm">{t('screen.job.detail.skills')}</span>
          {job.skills.map((skill) => (
            <span key={skill.id} className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
              {skill.name}
            </span>
          ))}
        </div>
      )}
      <p className="text-body-sm">
        {job.budget && (
          <>
            {t('screen.job.detail.budget', { budget: t(`screen.job.form.budget${job.budget}` as MessageKey) })}{' '}
            <TestTag />
          </>
        )}
        {job.openedAt && <> · {t('screen.job.detail.openedOn', { date: formatDayMonth(job.openedAt) })}</>}
      </p>
      {job.deadline && (
        <p className="text-body-sm">{t('screen.job.detail.deadline', { date: formatCalendarDate(job.deadline) })}</p>
      )}
      {job.screenshots.length > 0 && <PostScreenshots screenshots={job.screenshots} labelAs="h3" />}
    </Card>
  )
}

function Aside({ job, lapsesAt }: { job: Job; lapsesAt: string }) {
  return (
    <aside className={jobAside}>
      <Card as="section" aria-labelledby="job-upcoming" className="flex flex-col gap-2">
        <h3 id="job-upcoming" className="text-h3">
          {t('screen.job.detail.upcoming')}
        </h3>
        <div className="flex items-center justify-between gap-2 text-body-sm">
          <span>{t('screen.job.detail.lapses')}</span>
          <StatusBadge tone="neutral">
            {formatDayMonth(lapsesAt)}
          </StatusBadge>
        </div>
      </Card>
      <Card as="section" aria-labelledby="job-product" className="flex flex-col gap-1.5 text-body-sm">
        <h3 id="job-product" className="text-h3">
          {t('screen.job.detail.product')}
        </h3>
        <Link to={`/san-pham/${job.productId}`} className="wrap-anywhere text-primary underline-offset-4 hover:underline">
          {job.productName}
        </Link>
      </Card>
    </aside>
  )
}

/** "Rút tin" (J2): the Job Post returns to Draft, after a confirmation. */
function Withdraw({ job }: { job: Job }) {
  const [open, setOpen] = useState(false)
  const withdraw = useWithdrawJob()
  const toasts = useToasts()
  const navigate = useNavigate()
  const confirm = () =>
    withdraw.mutate(job.id, {
      onSuccess: () => {
        setOpen(false)
        toasts.success(t('screen.job.detail.withdrawn'))
        void navigate(`/cong-viec/${job.id}/sua`)
      },
      onError: (error) => {
        setOpen(false)
        toasts.error(problemMessage(error, { module: 'job' }).text)
      },
    })
  return (
    <>
      <Button type="button" variant="secondary" onClick={() => setOpen(true)}>
        {t('screen.job.detail.withdraw')}
      </Button>
      <Dialog.Root open={open} onOpenChange={setOpen}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.job.detail.withdrawTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">{t('screen.job.detail.withdrawBody')}</Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.job.detail.withdrawCancel')}</Dialog.Close>
              <Button type="button" onClick={confirm} disabled={withdraw.isPending}>
                {t(withdraw.isPending ? 'screen.job.detail.withdrawing' : 'screen.job.detail.withdrawConfirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
}

/** "Hủy lựa chọn" (FR-15): once the signature period passed, J5 returns the Job to Open. */
function CancelSelection({ job }: { job: Job }) {
  const [open, setOpen] = useState(false)
  const cancel = useCancelSelection(job.id)
  const toasts = useToasts()
  const confirm = () =>
    cancel.mutate(job.version, {
      onSuccess: () => {
        setOpen(false)
        toasts.success(t('screen.matching.selecting.cancelled'))
      },
      onError: (error) => {
        setOpen(false)
        toasts.error(problemMessage(error, { module: 'job' }).text)
      },
    })
  return (
    <>
      <Button type="button" variant="secondary" className="w-fit" onClick={() => setOpen(true)}>
        {t('screen.matching.selecting.cancel')}
      </Button>
      <Dialog.Root open={open} onOpenChange={setOpen}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.matching.selecting.cancelTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">{t('screen.matching.selecting.cancelBody')}</Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.matching.selecting.cancelBack')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirm} disabled={cancel.isPending}>
                {t('screen.matching.selecting.cancel')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
}
