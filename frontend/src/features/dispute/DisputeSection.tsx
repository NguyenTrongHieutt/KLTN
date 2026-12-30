import { Dialog } from '@base-ui/react/dialog'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Pause } from 'lucide-react'
import { useId, useState } from 'react'
import { Link, useLocation } from 'react-router'
import { inputClass } from '@/components/formField-props'
import { TestTag } from '@/components/TestTag'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { ClampedText } from '@/components/ui/clamped-text'
import { NOTIFICATION_QUERY_KEY } from '@/features/notification/api'
import { t, type MessageKey } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { useJobDispute, type JobDispute } from './disputeApi'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * The Frozen banner "Đang tranh chấp — tiền và mọi thời hạn tạm dừng" for every party while a Dispute is
 * open (UX-DR22), and the decision once one is made. While it is open, the other side sends its one statement with
 * "Gửi trình bày" (FR-52), and both sides read them. "Mở tranh chấp" is {@link DisputeTrigger}, an action of the Job
 * header (EXPERIENCE.md, "Job header"); until a Dispute is open, that button is where `#tranh-chap` leads.
 * <p>
 * In a Self-mentored Job (Story 25.7c, AD-47) the two sides are the Customer and the Crew, never a Mentor: the
 * texts name the Crew ("nhóm thực hiện"); a member who was on the Crew side when the Dispute opened (`onSide`) reads
 * the reason and both statements, and may open one while a Milestone holds money; the Crew side has one statement,
 * written by the first member to send it; a member who joined later reads only that a Dispute is open.
 * `selfMentoredOnly` mounts it for a former member (their GET answers only when they were on the Crew side of a
 * Self-mentored Job's Dispute), and keeps a normal Job's page as it was.
 */
export function DisputeSection({ jobId, selfMentoredOnly = false }: { jobId: string; selfMentoredOnly?: boolean }) {
  const dispute = useJobDispute(jobId)
  // An auxiliary part of the page: nothing while loading or when the read fails.
  return dispute.data &&
    (!selfMentoredOnly || dispute.data.selfMentored) &&
    (dispute.data.open || dispute.data.decided) ? (
    <Content jobId={jobId} data={dispute.data} />
  ) : null
}

/**
 * "Mở tranh chấp" with the Open-Dispute dialog, for who the server says may open one (UX-DR56): the reason, what
 * freezes, what continues, and the other side's statement period.
 */
export function DisputeTrigger({ jobId, selfMentoredOnly = false }: { jobId: string; selfMentoredOnly?: boolean }) {
  const dispute = useJobDispute(jobId)
  return dispute.data && (!selfMentoredOnly || dispute.data.selfMentored) ? (
    <OpenDispute jobId={jobId} data={dispute.data} />
  ) : null
}

/**
 * The Frozen line of a Job tab other than Tổng quan (EXPERIENCE.md "Job header": frozen first): while a Dispute is
 * open, the banner's sentence and the way to the Dispute, which Tổng quan shows in full.
 */
export function FrozenBanner({ jobId, selfMentoredOnly = false }: { jobId: string; selfMentoredOnly?: boolean }) {
  const dispute = useJobDispute(jobId)
  // A Dispute does not hold everything (EXPERIENCE.md, Deadline chip; AD-7): a split's deadlines and its payout, the
  // commitment signature and a Crew Application's lapse go on. The tab that shows one of them says so under the
  // banner's sentence, in words that name the Dispute as the cause, so they stay true beside a Split Resolution.
  const { pathname } = useLocation()
  const exception: MessageKey | undefined = /\/phan-chia(\/|$)/.test(pathname)
    ? 'screen.dispute.bannerSplit'
    : /\/tuyen-thanh-vien(\/|$)/.test(pathname)
      ? 'screen.dispute.bannerRecruitment'
      : undefined
  if (!dispute.data?.open || (selfMentoredOnly && !dispute.data.selfMentored)) {
    return null
  }
  return (
    <Alert tone="warning" icon={Pause} title={<span role="status">{t('screen.dispute.banner')}</span>}>
      {exception && <p>{t(exception)}</p>}
      <Link
        to={`/cong-viec/${jobId}#tranh-chap`}
        className="inline-flex min-h-tap-min w-fit items-center font-semibold text-primary underline-offset-4 hover:underline md:min-h-6"
      >
        {t('screen.dispute.bannerLink')}
      </Link>
    </Alert>
  )
}

/** Who reads the section: a normal Job's reader, or one of the three readers of a Self-mentored Job's. */
type Mode = 'normal' | 'customer' | 'member' | 'later'

function modeOf(data: JobDispute): Mode {
  if (!data.selfMentored) {
    return 'normal'
  }
  if (data.audience !== 'CREW') {
    return 'customer'
  }
  // With none open, an active member is of the Crew and may open one; `onSide` speaks of the open Dispute only.
  return data.onSide || !data.open ? 'member' : 'later'
}

/** Stays mounted once the Dispute is open, so what the send says on success is still said. */
function OpenDispute({ jobId, data }: { jobId: string; data: JobDispute }) {
  const mode = modeOf(data)
  const ids = useId()
  const toasts = useToasts()
  const queryClient = useQueryClient()
  const [asking, setAsking] = useState(false)
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()
  const open = useMutation({
    mutationFn: (text: string) =>
      unwrap(apiClient.POST('/api/v1/boards/{boardId}/disputes', { params: { path: { boardId: jobId } }, body: { reason: text } })),
    onSuccess: (view) => {
      queryClient.setQueryData(['dispute', jobId], view)
      // The button is on every Job tab, so what a tab shows of money, deadlines and ways to end the Job is read again:
      // they are frozen. The reloads are not waited for: the header may leave the page meanwhile (the reader follows
      // "Xem tranh chấp"), and TanStack Query then skips what was given to `mutate`, the toast included.
      void Promise.all([
        queryClient.invalidateQueries({ queryKey: ['progress', jobId] }),
        queryClient.invalidateQueries({ queryKey: ['payment'] }),
        queryClient.invalidateQueries({ queryKey: ['change-requests', jobId] }),
        queryClient.invalidateQueries({ queryKey: ['cancellation', jobId] }),
        queryClient.invalidateQueries({ queryKey: NOTIFICATION_QUERY_KEY }),
      ])
    },
  })
  if (data.open || !data.canOpen) {
    return null
  }
  const send = () => {
    setError(undefined)
    open.mutate(reason.trim(), {
      onSuccess: () => {
        setAsking(false)
        toasts.success(t('screen.dispute.opened'))
      },
      onError: (failure) => setError(problemMessage(failure, { module: 'dispute' }).text),
    })
  }
  return (
    <div id="tranh-chap" className="scroll-mt-24">
      <Button type="button" variant="secondary" onClick={() => setAsking(true)}>
        {t('screen.dispute.open')}
      </Button>
      <Dialog.Root open={asking} onOpenChange={(next) => !next && setAsking(false)}>
        <Dialog.Portal>
          <DialogBackdrop className="z-[60]" />
          <DialogPopup className="z-[70]">
            <Dialog.Title className="text-h2">{t('screen.dispute.title')}</Dialog.Title>
            <Dialog.Description className="flex flex-col gap-2 text-body-sm">
              {DIALOG_LINES[mode].map((line) => (
                <span key={line}>{t(line)}</span>
              ))}
            </Dialog.Description>
            <label htmlFor={`${ids}-reason`} className="text-label">
              {t('screen.dispute.reason')}
            </label>
            <textarea
              id={`${ids}-reason`}
              value={reason}
              maxLength={2000}
              onChange={(event) => setReason(event.target.value)}
              className={cn(inputClass, 'min-h-18')}
            />
            {error && (
              <p role="alert" className="text-body-sm text-destructive">
                {error}
              </p>
            )}
            <div className="flex flex-wrap justify-between gap-3">
              <Button type="button" variant="secondary" onClick={() => setAsking(false)}>
                {t('screen.shared.back')}
              </Button>
              <Button type="button" variant="destructive" disabled={reason.trim() === '' || open.isPending} onClick={send}>
                {t('screen.dispute.send')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </div>
  )
}

/** The open Dispute's banner, or the decision of the last one. */
function Content({ jobId, data }: { jobId: string; data: JobDispute }) {
  const mode = modeOf(data)
  if (data.open) {
    return (
      <div id="tranh-chap">
        {/* The sentence alone is the live region: the statements and their form below are not read out with it. */}
        <Alert tone="warning" icon={Pause} title={<span role="status">{t('screen.dispute.banner')}</span>}>
          {mode === 'later' ? (
            // Joined after it opened: not on its Crew side, so neither the reason nor the statements are theirs to read.
            <p className="text-muted-foreground">{t('screen.dispute.notOnSide')}</p>
          ) : (
            <p className="text-muted-foreground">
              {t(`screen.dispute.openedBy.${data.open.openedBy}` as MessageKey, { time: formatDayMonthTime(data.open.openedAt) })}
            </p>
          )}
          {(data.audience !== 'CREW' || mode === 'member') && <Statements jobId={jobId} data={data} mode={mode} />}
        </Alert>
      </div>
    )
  }
  // A Job that goes on after a decision may be disputed again: the button that does it is then `#tranh-chap`.
  return data.decided ? <Decided id={data.canOpen ? undefined : 'tranh-chap'} decided={data.decided} /> : null
}

/** What the Open-Dispute dialog says, line by line, to each reader: the sides are named for the Job's mode. */
const DIALOG_LINES: Record<Mode, MessageKey[]> = {
  normal: ['screen.dispute.freezes', 'screen.dispute.continues', 'screen.dispute.decides', 'screen.dispute.period'],
  customer: [
    'screen.dispute.sidesCrew',
    'screen.dispute.freezes',
    'screen.dispute.continues',
    'screen.dispute.decidesSelf',
    'screen.dispute.periodCrew',
  ],
  member: [
    'screen.dispute.sidesMember',
    'screen.dispute.freezesMember',
    'screen.dispute.continues',
    'screen.dispute.decidesSelf',
    'screen.dispute.periodMember',
  ],
  // A member who joined later opens nothing, so the dialog is never drawn for them.
  later: [],
}

/**
 * The statements both sides read, and the other side's "Gửi trình bày" while it may still send one. In a Self-mentored
 * Job the reason is read here too, and the Crew side's one statement is the first member's: the form says so, and the
 * other members read the statement with no form.
 */
function Statements({ jobId, data, mode }: { jobId: string; data: JobDispute; mode: Mode }) {
  const ids = useId()
  const toasts = useToasts()
  const queryClient = useQueryClient()
  const [text, setText] = useState('')
  const [error, setError] = useState<string>()
  const state = useMutation({
    mutationFn: (statement: string) =>
      unwrap(
        apiClient.POST('/api/v1/boards/{boardId}/dispute/statement', {
          params: { path: { boardId: jobId } },
          body: { text: statement },
        }),
      ),
    onSuccess: async (view) => {
      queryClient.setQueryData(['dispute', jobId], view)
      await queryClient.invalidateQueries({ queryKey: NOTIFICATION_QUERY_KEY })
    },
  })
  const open = data.open
  if (!open) {
    return null
  }
  const send = () => {
    setError(undefined)
    state.mutate(text.trim(), {
      onSuccess: () => {
        setText('')
        toasts.success(t('screen.dispute.statementSent'))
      },
      onError: (failure) => {
        setError(problemMessage(failure, { module: 'dispute' }).text)
        if (mode === 'member') {
          // Another member may have written the Crew side's statement first: read the Dispute again.
          void queryClient.invalidateQueries({ queryKey: ['dispute', jobId] })
        }
      },
    })
  }
  const crewSide = mode === 'member'
  return (
    <div className="mt-2 flex flex-col gap-2">
      {mode !== 'normal' && (
        <div className="rounded-md bg-background p-3">
          <p className="text-caption text-muted-foreground">{t('screen.dispute.openedReason')}</p>
          <ClampedText lines={6}>{open.reason}</ClampedText>
        </div>
      )}
      {open.statements.map((statement) => (
        <div key={statement.side} className="rounded-md bg-background p-3">
          <p className="text-caption text-muted-foreground">
            {t(`screen.dispute.statementBy.${statement.side}` as MessageKey, { time: formatDayMonthTime(statement.submittedAt) })}
          </p>
          <ClampedText lines={6}>{statement.text}</ClampedText>
        </div>
      ))}
      {crewSide && !open.canState && open.statements.some((statement) => statement.side === 'CREW') && (
        <p className="text-caption text-muted-foreground">{t('screen.dispute.crewStatementDone')}</p>
      )}
      {open.canState && (
        <div className="flex flex-col gap-2">
          <label htmlFor={`${ids}-statement`} className="text-label">
            {t(crewSide ? 'screen.dispute.statementLabelCrew' : 'screen.dispute.statementLabel', {
              date: formatDayMonthTime(open.statementDueAt),
            })}
          </label>
          {crewSide && (
            <p id={`${ids}-statement-hint`} className="text-caption text-muted-foreground">
              {t('screen.dispute.statementOnce')}
            </p>
          )}
          <textarea
            id={`${ids}-statement`}
            value={text}
            maxLength={4000}
            aria-describedby={crewSide ? `${ids}-statement-hint` : undefined}
            onChange={(event) => setText(event.target.value)}
            className={cn(inputClass, 'min-h-24')}
          />
          {error && (
            <p role="alert" className="text-destructive">
              {error}
            </p>
          )}
          <div>
            <Button type="button" disabled={text.trim() === '' || state.isPending} onClick={send}>
              {t('screen.dispute.statementSend')}
            </Button>
          </div>
        </div>
      )}
    </div>
  )
}

function Decided({ decided, id }: { decided: NonNullable<JobDispute['decided']>; id?: string }) {
  return (
    <div id={id} className="flex flex-col gap-1 rounded-md bg-muted p-3 text-body-sm">
      {/* The sentence alone is the live region, as in the banner: "Xem thêm" below does not read the decision again. */}
      <p role="status" className="font-semibold">
        {t('screen.dispute.decided', { time: formatDayMonthTime(decided.decidedAt) })}
      </p>
      <p>{t(`screen.dispute.decidedNext.${decided.nextState}` as MessageKey)}</p>
      {decided.releaseVnd != null && decided.refundVnd != null && (
        <>
          <p>
            {t('screen.dispute.decidedRelease')}{' '}
            <span className="text-label font-bold tabular-nums">{formatVnd(decided.releaseVnd)}</span> <TestTag />
          </p>
          <p>
            {t('screen.dispute.decidedRefund')}{' '}
            <span className="text-label font-bold tabular-nums">{formatVnd(decided.refundVnd)}</span> <TestTag />
          </p>
        </>
      )}
      <ClampedText lines={6}>{t('screen.dispute.reasoning', { reasoning: decided.reasoning })}</ClampedText>
    </div>
  )
}
