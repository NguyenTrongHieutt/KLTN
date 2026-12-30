import { PauseSyncHelp } from '@/features/job/PauseSyncHelp'
import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useId, useState, type ReactNode } from 'react'
import { Navigate } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { hasChat, mayHaveChat, useJobChat } from '@/features/chat/chatApi'
import { useJob, type Job } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { jobMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { TestTag } from '@/components/TestTag'
import { AgreementContentView, ConfirmedCard } from './AgreementContent'
import { ChangeRequestSection } from './ChangeRequestSection'
import { ExternalAccessSection } from './ExternalAccessSection'
import {
  useApproveAgreement,
  useCustomerAgreement,
  useRequestAgreementChanges,
  type AgreementVersion,
  type ConfirmedAgreement,
} from './agreementApi'
import { draftDays, inOrder, moved } from './reviewTargets'
import { hasStarted } from '@/features/job/jobState'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { asideBeforeStart } from '@/features/job/progress/asideBeforeStart'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { Card, CardHeader } from '@/components/ui/card'

/**
 * The Customer's JOB-6 (FR-16, FR-17, UX-DR34): the shared versions with "Góp ý", "Lên"/"Xuống", the
 * live-system choice (N-7), N-6, "Yêu cầu sửa" and "Duyệt thỏa thuận", each at the `Job.version` the
 * screen loaded; once confirmed, the Agreement version with its confirmers and the Crew's usernames.
 */
export function CustomerAgreement({ jobId }: { jobId: string }) {
  const job = useJob(jobId)
  const [version, setVersion] = useState<number>()
  const agreement = useCustomerAgreement(jobId, version)
  usePageTitle(job.data ? t('screen.agreement.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && !job.data.agreementShared) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  // The confirmed card names its own version: the draft number beside it would read as a second one.
  const confirmedShown = agreement.data?.confirmed?.draftVersionNo === agreement.data?.versionNo
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-44 w-full" />}>
        {job.data && <CustomerHeader job={job.data} />}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state} aside={asideBeforeStart(job.data)}>
        <div className="flex w-full max-w-reading-max flex-col gap-6">
          <RegionState query={agreement} skeleton={<Skeleton className="h-96 w-full" />}>
            {agreement.data && job.data && (
              <div
                aria-busy={agreement.isPlaceholderData}
                className={cn('flex w-full flex-col gap-5', agreement.isPlaceholderData && 'opacity-60')}
              >
                {(agreement.data.versions.length > 1 || !confirmedShown) && (
                  <div className="flex flex-wrap items-end justify-between gap-3">
                    {agreement.data.versions.length > 1 && (
                      <VersionPicker
                        versions={agreement.data.versions}
                        value={version ?? agreement.data.versionNo}
                        confirmed={agreement.data.confirmed}
                        onChange={setVersion}
                      />
                    )}
                    {!confirmedShown && (
                      <p className="text-body-sm text-muted-foreground">
                        {t('screen.agreement.sentBy', {
                          n: agreement.data.versionNo,
                          time: formatDayMonthTime(agreement.data.sharedAt),
                        })}
                      </p>
                    )}
                  </div>
                )}
                <Review key={`${agreement.data.versionNo}-${job.data.version}`} job={job.data} agreement={agreement.data} />
                {agreement.data.confirmed && <ExternalAccessSection jobId={jobId} />}
              </div>
            )}
          </RegionState>
          {agreement.data?.confirmed && <ChangeRequestSection jobId={jobId} />}
        </div>
      </JobTabBody>
    </Page>
  )
}

function Review({ job, agreement }: { job: Job; agreement: AgreementVersion }) {
  const latest = agreement.versionNo === agreement.latestVersionNo
  const confirmed = agreement.confirmed?.draftVersionNo === agreement.versionNo ? agreement.confirmed : undefined
  const reviewable = latest && !agreement.confirmed && job.state === 'AGREEMENT'
  const decidable = reviewable && !agreement.approvedAt && !agreement.changeRequested
  // An applied Change Request rewrites the confirmed content only, so the confirmed version reads from there.
  const content = confirmed?.content ?? agreement.content
  const original = content.milestones.map((milestone) => milestone.id)
  const [order, setOrder] = useState(original)
  const [live, setLive] = useState<Set<string>>(() => new Set(confirmed?.liveAccessIds ?? []))
  const [asking, setAsking] = useState<string>()
  const [freeze, setFreeze] = useState(false)
  const [dialog, setDialog] = useState<'changes' | 'approve'>()
  const reordered = order.join() !== original.join()
  const codeJob = agreement.content.codeJob
  const blocked = reordered ? 'order' : codeJob && !freeze ? 'freeze' : undefined

  return (
    <>
      <Status agreement={agreement} confirmed={confirmed} latest={latest} />
      {agreement.quote && <Compare agreement={agreement} content={content} />}
      <AgreementContentView
        content={content}
        quotePrice={agreement.quote?.priceVnd}
        milestones={inOrder(content.milestones, order)}
        reworkDays={agreement.reworkDays}
        showRepository
        review={{
          jobId: job.id,
          versionNo: agreement.versionNo,
          comments: agreement.comments,
          canComment: reviewable,
          onMove: decidable ? (index, delta) => setOrder(moved(order, index, delta)) : undefined,
          live,
          onLive: decidable
            ? (id, next) => {
                if (next) {
                  setAsking(id)
                } else {
                  setLive(new Set([...live].filter((entry) => entry !== id)))
                }
              }
            : undefined,
        }}
      />
      <CrewLine crew={agreement.crew} confirmedCrew={agreement.confirmed?.crew ?? []} state={job.state} />
      {decidable && (
        <>
          {reordered && (
            <div role="status" className="flex flex-wrap items-center justify-between gap-2 rounded-md bg-muted p-3 text-body-sm">
              <span>{t('screen.agreement.review.reordered')}</span>
              <Button type="button" variant="ghost" size="compact" onClick={() => setOrder(original)}>
                {t('screen.agreement.review.resetOrder')}
              </Button>
            </div>
          )}
          {codeJob && <FreezeCommitment checked={freeze} onChange={setFreeze} />}
          <p className="text-body-sm text-muted-foreground">{t('screen.agreement.review.afterApprove')}</p>
          <div className="flex flex-wrap justify-between gap-3">
            <Button type="button" variant="secondary" onClick={() => setDialog('changes')}>
              {t('screen.agreement.review.requestChanges')}
            </Button>
            <Button type="button" disabled={blocked !== undefined} aria-describedby="approve-why" onClick={() => setDialog('approve')}>
              {t('screen.agreement.review.approve')}
            </Button>
          </div>
          {/* The line keeps its height once the approval is unblocked: at the foot of the page, removing it moved the buttons under the pointer. */}
          <p id="approve-why" className="min-h-4.5 text-right text-caption text-muted-foreground">
            {blocked &&
              t(blocked === 'order' ? 'screen.agreement.review.approveBlockedOrder' : 'screen.agreement.review.approveBlockedFreeze')}
          </p>
        </>
      )}
      {!agreement.confirmed && !decidable && <p className="text-body-sm text-muted-foreground">{t('screen.agreement.next')}</p>}
      {dialog === 'changes' && (
        <ChangesDialog job={job} agreement={agreement} order={reordered ? order : undefined} onClose={() => setDialog(undefined)} />
      )}
      {dialog === 'approve' && (
        <ApproveDialog job={job} agreement={agreement} freeze={freeze} live={[...live]} onClose={() => setDialog(undefined)} />
      )}
      <ChoiceDialog
        open={asking !== undefined}
        title={t('screen.agreement.review.n7Title')}
        primary={{ label: t('screen.agreement.review.n7Test'), onClick: () => setAsking(undefined) }}
        secondary={{
          label: t('screen.agreement.review.n7Live'),
          onClick: () => {
            if (asking) {
              setLive(new Set([...live, asking]))
            }
            setAsking(undefined)
          },
        }}
        onClose={() => setAsking(undefined)}
      >
        <p className="text-body-sm">{t('screen.agreement.review.n7Body')}</p>
      </ChoiceDialog>
    </>
  )
}

function Status({ agreement, confirmed, latest }: { agreement: AgreementVersion; confirmed?: ConfirmedAgreement; latest: boolean }) {
  if (confirmed) {
    return (
      <ConfirmedCard
        versionNo={confirmed.versionNo}
        line={t('screen.agreement.review.confirmedLine')}
        meta={t('screen.agreement.review.confirmedAt', { time: formatDayMonthTime(confirmed.confirmedAt) })}
      />
    )
  }
  const text = !latest
    ? t('screen.agreement.review.statusOld', { n: agreement.latestVersionNo })
    : agreement.approvedAt
      ? t('screen.agreement.review.statusApproved', { n: agreement.versionNo, time: formatDayMonthTime(agreement.approvedAt) })
      : agreement.changeRequested
        ? t('screen.agreement.review.statusChanges', { n: agreement.versionNo })
        : undefined
  return text ? <Alert role="status">{text}</Alert> : null
}

/**
 * The shown content's price and timeline beside the Application's quote (FR-16), differing rows highlighted: the
 * confirmed content once there is one, since an applied Change Request rewrites only that.
 */
function Compare({ agreement, content }: { agreement: AgreementVersion; content: AgreementVersion['content'] }) {
  const quote = agreement.quote
  if (!quote) {
    return null
  }
  const days = draftDays(
    agreement.agreementStartedAt,
    content.milestones.map((milestone) => milestone.dueOn),
  )
  const rows: { label: MessageKey; value: ReactNode; quoted: ReactNode; same: boolean }[] = [
    {
      label: 'screen.agreement.review.comparePrice',
      value: content.priceVnd == null ? '—' : (
        <>
          {formatVnd(content.priceVnd)} <TestTag />
        </>
      ),
      quoted: (
        <>
          {formatVnd(quote.priceVnd)} <TestTag />
        </>
      ),
      same: content.priceVnd === quote.priceVnd,
    },
    {
      label: 'screen.agreement.review.compareTimeline',
      value: days === undefined ? '—' : t('screen.agreement.review.days', { n: days }),
      quoted: t('screen.agreement.review.days', { n: quote.timelineDays }),
      same: days === quote.timelineDays,
    },
  ]
  return (
    <Card as="section" className="flex flex-col gap-2">
      <h2 className="text-h3">{t('screen.agreement.review.compareTitle')}</h2>
      <ul className="flex flex-col gap-1.5 text-body-sm">
        {rows.map((row) => (
          <li
            key={row.label}
            className={cn('flex flex-wrap items-center justify-between gap-2 rounded-md px-3 py-2', !row.same && 'bg-warning-soft')}
          >
            <span>
              <span className="font-semibold">{t(row.label)}:</span> {row.value}
            </span>
            <span className="text-caption">
              {rich('screen.agreement.review.quoteSide', { value: row.quoted })} ·{' '}
              <span className={cn('font-semibold', !row.same && 'text-warning')}>
                {t(row.same ? 'screen.agreement.review.same' : 'screen.agreement.review.differs')}
              </span>
            </span>
          </li>
        ))}
      </ul>
    </Card>
  )
}

/**
 * "Nhóm thực hiện" for the Customer (FR-75, R15, A-05, Story 21.5): the GitHub usernames of the members who signed,
 * refreshed as members join or leave, never a pick, a name, a profile or a share. With none, in Agreement the Mentor is
 * still looking for the Crew, and on a running Job the Mentor carries on (`job.crew_empty`). J9 and J10 release every
 * row, so an ended Job shows who the confirmed version named, or no line.
 */
function CrewLine({ crew, confirmedCrew, state }: { crew: string[]; confirmedCrew: string[]; state: string }) {
  const ended = state === 'CLOSED' || state === 'CANCELLED'
  const shown = ended && crew.length === 0 ? confirmedCrew : crew
  if (ended && shown.length === 0) {
    return null
  }
  return (
    <Card as="section" className="flex flex-col gap-2 text-body-sm">
      <CardHeader title={t('screen.crew.customer.title')} />
      {shown.length > 0 ? (
        <ul className="flex flex-wrap gap-x-3 gap-y-1">
          {shown.map((login) => (
            <li key={login} className="min-w-0 font-mono break-all">
              {login}
            </li>
          ))}
        </ul>
      ) : (
        <p className="text-muted-foreground">
          {t(state === 'AGREEMENT' ? 'screen.crew.customer.none' : 'screen.crew.customer.carriesOn')}
        </p>
      )}
      <p className="text-caption text-muted-foreground">{t('screen.crew.customer.note')}</p>
    </Card>
  )
}

/** N-6, bordered, with "Cách tạm dừng đồng bộ" (draft per-builder text until OQ7). */
export function FreezeCommitment({ checked, onChange }: { checked: boolean; onChange: (checked: boolean) => void }) {
  return (
    <Card className="flex flex-col gap-2 border-2">
      <label className="flex items-start gap-3 text-body-sm">
        <input type="checkbox" className="mt-1" checked={checked} onChange={(event) => onChange(event.target.checked)} />
        <span>{t('screen.agreement.review.n6')}</span>
      </label>
      {/* In line with the checkbox's text: the box (16 px) and the gap (12 px). */}
      <div className="flex flex-col gap-2 pl-7">
        <PauseSyncHelp />
      </div>
    </Card>
  )
}

function decisionFailed(error: unknown): string {
  if (error instanceof ApiError && error.problem.code === 'STALE') {
    return t('error.STALE')
  }
  // R82: the Agreement names the repository link, and a change of link makes this version out of date until the Mentor
  // sends the Agreement again (Story 26.5).
  if (error instanceof ApiError && error.problem.reason === 'DRAFT_CHANGED') {
    return t('screen.agreement.review.draftChanged')
  }
  return problemMessage(error, { module: 'job', action: t('screen.agreement.review.decisionAction') }).text
}

function ChangesDialog({
  job,
  agreement,
  order,
  onClose,
}: {
  job: Job
  agreement: AgreementVersion
  order?: string[]
  onClose: () => void
}) {
  const ids = useId()
  const [note, setNote] = useState('')
  const send = useRequestAgreementChanges(job.id)
  const toasts = useToasts()
  const submit = () =>
    send.mutate(
      { version: job.version, versionNo: agreement.versionNo, note: note.trim(), milestoneOrder: order },
      {
        onSuccess: () => {
          toasts.success(t('screen.agreement.review.changesSent'))
          onClose()
        },
        onError: (error) => {
          onClose()
          toasts.error(decisionFailed(error))
        },
      },
    )
  return (
    <ChoiceDialog
      open
      title={t('screen.agreement.review.changesTitle', { n: agreement.versionNo })}
      primary={{ label: t('screen.agreement.review.changesSend'), onClick: submit, disabled: note.trim() === '' || send.isPending }}
      secondary={{ label: t('screen.agreement.review.back'), onClick: onClose }}
      onClose={onClose}
    >
      <p className="text-body-sm">{t('screen.agreement.review.changesLead')}</p>
      <label htmlFor={`${ids}-note`} className="text-label">
        {t('screen.agreement.review.changesNote')}
      </label>
      <textarea
        id={`${ids}-note`}
        value={note}
        maxLength={2000}
        onChange={(event) => setNote(event.target.value)}
        className={cn(inputClass, 'min-h-24')}
      />
      {order && <p className="text-caption text-muted-foreground">{t('screen.agreement.review.changesOrder')}</p>}
    </ChoiceDialog>
  )
}

function ApproveDialog({
  job,
  agreement,
  freeze,
  live,
  onClose,
}: {
  job: Job
  agreement: AgreementVersion
  freeze: boolean
  live: string[]
  onClose: () => void
}) {
  const approve = useApproveAgreement(job.id)
  const toasts = useToasts()
  const submit = () =>
    approve.mutate(
      { version: job.version, versionNo: agreement.versionNo, freezeCommitment: freeze, liveAccessIds: live },
      {
        onSuccess: () => {
          toasts.success(t('screen.agreement.review.approved'))
          onClose()
        },
        onError: (error) => {
          onClose()
          toasts.error(decisionFailed(error))
        },
      },
    )
  return (
    <ChoiceDialog
      open
      title={t('screen.agreement.review.approveTitle', { n: agreement.versionNo })}
      primary={{ label: t('screen.agreement.review.approveConfirm'), onClick: submit, disabled: approve.isPending }}
      secondary={{ label: t('screen.agreement.review.back'), onClick: onClose }}
      onClose={onClose}
    >
      <p className="text-body-sm">{t('screen.agreement.review.approveWhat')}</p>
      <ul className="flex list-disc flex-col gap-1 pl-5 text-body-sm">
        <li>{t('screen.agreement.review.approveWhatMentor')}</li>
        <li>{t('screen.agreement.review.approveWhatEffect')}</li>
        <li>{t('screen.agreement.review.approveWhatPay')}</li>
        {agreement.content.codeJob && <li>{t('screen.agreement.review.approveWhatFreeze')}</li>}
        {live.length > 0 && <li>{t('screen.agreement.review.approveWhatLive', { n: live.length })}</li>}
      </ul>
    </ChoiceDialog>
  )
}

/** A dialog with one primary action and one other choice (DESIGN.md Confirmation dialog). */
function ChoiceDialog({
  open,
  title,
  primary,
  secondary,
  onClose,
  children,
}: {
  open: boolean
  title: string
  primary: { label: string; onClick: () => void; disabled?: boolean }
  secondary: { label: string; onClick: () => void }
  onClose: () => void
  children: ReactNode
}) {
  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop className="z-[60]" />
        <DialogPopup className="z-[70] gap-3">
          <div className="flex items-start justify-between gap-3">
            <Dialog.Title className="text-h2 wrap-anywhere">{title}</Dialog.Title>
            <Dialog.Close
              aria-label={t('screen.shared.close')}
              className="inline-flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:size-8"
            >
              <X aria-hidden="true" className="size-5" />
            </Dialog.Close>
          </div>
          {children}
          <div className="mt-1 flex flex-wrap justify-between gap-3">
            <Button type="button" variant="secondary" onClick={secondary.onClick}>
              {secondary.label}
            </Button>
            <Button type="button" disabled={primary.disabled} onClick={primary.onClick}>
              {primary.label}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}

function CustomerHeader({ job }: { job: Job }) {
  const chat = useJobChat(mayHaveChat(job.state) ? job.id : undefined)
  return (
    <JobHeader title={job.title} state={job.state} meta={jobMeta(job)}>
      <JobTabs
        jobId={job.id}
        current="agreement"
        chat={hasChat(job.state) || chat.data ? { unread: chat.data?.unread ?? false } : undefined}
        agreement
        payment={job.agreementConfirmed}
        handover={hasStarted(job.state)}
      />
    </JobHeader>
  )
}

function VersionPicker({
  versions,
  value,
  confirmed,
  onChange,
}: {
  versions: { versionNo: number; sharedAt: string }[]
  value: number
  confirmed?: ConfirmedAgreement
  onChange: (version: number) => void
}) {
  const ids = useId()
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={`${ids}-version`} className="text-label">
        {t('screen.agreement.version')}
      </label>
      <select id={`${ids}-version`} value={value} onChange={(event) => onChange(Number(event.target.value))} className={inputClass}>
        {[...versions].reverse().map((version) => (
          <option key={version.versionNo} value={version.versionNo}>
            {confirmed?.draftVersionNo === version.versionNo
              ? t('screen.agreement.review.confirmedOption', { n: confirmed.versionNo, date: formatDayMonth(confirmed.confirmedAt) })
              : t('screen.agreement.versionOption', { n: version.versionNo, date: formatDayMonth(version.sharedAt) })}
          </option>
        ))}
      </select>
    </div>
  )
}
