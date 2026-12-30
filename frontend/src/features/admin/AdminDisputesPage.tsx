import { Scale } from 'lucide-react'
import { useId, useState } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestTag } from '@/components/TestTag'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { ClampedText } from '@/components/ui/clamped-text'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge } from '@/components/ui/status-badge'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { ApiError } from '@/lib/apiClient'
import { problemMessage, sentence } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  useAdminDispute,
  useAdminDisputes,
  useDisputeCommand,
  type AdminDispute,
  type AdminDisputeRow,
} from './adminDisputesApi'
import { BackToList } from './BackToList'
import { CaseTabs } from './CaseTabs'
import { DecisionEvidence, DisputeEvidence } from './DisputeEvidence'
import { chipClass, rowClass } from './listStyles'
import { StepUpDialog } from './StepUpDialog'
import { Card } from '@/components/ui/card'

type Next = 'CONTINUE' | 'END' | 'CANCEL'

/**
 * ADM-4 (FR-54, AD-20, AD-31, UX-DR58): the Disputes, and one Dispute with its Held Milestone, "Nhận xử
 * lý", the decision form (release and refund that sum to what is held, the next state, the reasoning),
 * the summary, the step-up, and the execution "Bước {k}/4" with "Thử lại". Totals only. The assignee reads
 * the Evidence Package until 30 days after the decision (Story 15.2); every Administrator reads a decided
 * Dispute's evidence snapshot, kept after the Job's data is retired (Story 15.3). A Self-mentored Job's Dispute says its
 * sides are the Customer and the Crew, with the size of the Crew side, and its package reads the Crew Chat (Story 25.7c). A Held Milestone that is `refundOnly`
 * (nobody in a Self-mentored Job's Crew worked on it) cannot release anything: the form says so before the amounts and
 * fixes the release at 0 and the refund at all that is held; the server refuses any release above 0 with
 * `NO_SPLIT_PARTY`.
 */
export function AdminDisputesPage() {
  const { disputeId } = useParams()
  const disputes = useAdminDisputes()
  const [onlyLong, setOnlyLong] = useState(false)
  const rows = (disputes.data ?? []).filter((row) => !onlyLong || row.undecidedLong)
  usePageTitle(t('screen.admin.disputes.title'))
  const emptyTitle = t(
    onlyLong && disputes.data && disputes.data.length > 0
      ? 'screen.admin.disputes.emptyFiltered'
      : 'screen.admin.disputes.empty',
  )
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.disputes.title')}</PageHeading>
      <CaseTabs current="disputes" />
      {/* Below 1024 px an open Dispute takes the place of the filters and the list. */}
      <div
        role="group"
        aria-label={t('screen.admin.disputes.filterLong')}
        className={cn('flex flex-wrap gap-2', disputeId && 'hidden lg:flex')}
      >
        {[false, true].map((option) => (
          <button
            key={String(option)}
            type="button"
            aria-pressed={onlyLong === option}
            onClick={() => setOnlyLong(option)}
            className={chipClass(onlyLong === option)}
          >
            {t(option ? 'screen.admin.disputes.filterLong' : 'screen.admin.disputes.filterAll')}
          </button>
        ))}
      </div>
      {/* With nothing to list and nothing open, the empty state is all there is and takes the whole width. */}
      {!disputeId && disputes.data && rows.length === 0 ? (
        <EmptyState icon={Scale} title={emptyTitle} />
      ) : (
        <div className="grid gap-5 lg:grid-cols-[minmax(0,320px)_minmax(0,1fr)]">
          <div className={cn('flex min-w-0 flex-col gap-2', disputeId && 'hidden lg:flex')}>
            <RegionState query={disputes} skeleton={<Skeleton className="h-64 w-full" />}>
              {disputes.data &&
                (rows.length === 0 ? (
                  <EmptyState compact icon={Scale} title={emptyTitle} />
                ) : (
                  <DisputeRows rows={rows} current={disputeId} />
                ))}
            </RegionState>
          </div>
          {disputeId ? (
            <div className="flex min-w-0 flex-col gap-3">
              <BackToList to="/quan-tri/tranh-chap" />
              <DisputeDetail
                key={disputeId}
                disputeId={disputeId}
                // The 7-day flag is on the list's row only.
                undecidedLong={disputes.data?.find((row) => row.id === disputeId)?.undecidedLong}
              />
            </div>
          ) : (
            rows.length > 0 && (
              <Card as="p" dashed className="hidden text-body-sm text-muted-foreground lg:block">
                {t('screen.admin.disputes.pick')}
              </Card>
            )
          )}
        </div>
      )}
    </div>
  )
}

function DisputeRows({ rows, current }: { rows: AdminDisputeRow[]; current?: string }) {
  return (
    <Card as="ul" padding="none" className="flex flex-col divide-y divide-border overflow-hidden">
      {rows.map((row) => (
        <li key={row.id}>
          <Link
            to={`/quan-tri/tranh-chap/${row.id}`}
            aria-current={row.id === current ? 'page' : undefined}
            className={rowClass(row.id === current)}
          >
            <span className="text-label font-semibold line-clamp-2 wrap-anywhere" title={row.jobTitle}>
              {row.jobTitle}
            </span>
            <span className="text-caption text-muted-foreground">
              {[
                t(`screen.admin.disputes.openedBy.${row.openedBy}` as MessageKey),
                formatDayMonthTime(row.openedAt),
                t(`screen.admin.disputes.status.${row.status}` as MessageKey),
                row.assignedToMe ? t('screen.admin.disputes.assignedToMe') : row.assigned ? t('screen.admin.disputes.assigned') : '',
                row.hasStatement ? t('screen.admin.disputes.hasStatement') : '',
              ]
                .filter((part) => part !== '')
                .join(' · ')}
            </span>
            {(row.undecidedLong || row.executionStatus === 'EXECUTION_FAILED') && (
              <span className="flex flex-wrap gap-1">
                {row.undecidedLong && <StatusBadge tone="waiting">{t('screen.admin.disputes.filterLong')}</StatusBadge>}
                {row.executionStatus === 'EXECUTION_FAILED' && (
                  <StatusBadge tone="problem">{t('screen.admin.disputes.executionStatus.EXECUTION_FAILED')}</StatusBadge>
                )}
              </span>
            )}
          </Link>
        </li>
      ))}
    </Card>
  )
}

function DisputeDetail({ disputeId, undecidedLong }: { disputeId: string; undecidedLong?: boolean }) {
  const dispute = useAdminDispute(disputeId)
  return (
    <RegionState query={dispute} skeleton={<Skeleton className="h-96 w-full" />}>
      {dispute.data && <Detail data={dispute.data} undecidedLong={undecidedLong} />}
    </RegionState>
  )
}

function Detail({ data, undecidedLong }: { data: AdminDispute; undecidedLong?: boolean }) {
  const toasts = useToasts()
  const command = useDisputeCommand(data.id)
  const [error, setError] = useState<string>()
  const fail = (failure: unknown) => setError(refusalText(failure))
  return (
    <Card as="section" className="flex flex-col gap-4 text-body-sm">
      <div className="flex flex-wrap items-center gap-2">
        <h2 className="min-w-0 text-h3 wrap-anywhere">{data.jobTitle}</h2>
        <StatusBadge tone={data.status === 'OPEN' ? 'progress' : 'done'}>
          {t(`screen.admin.disputes.status.${data.status}` as MessageKey)}
        </StatusBadge>
        {(data.assignedToMe || data.assigned) && (
          <StatusBadge tone="neutral">
            {t(data.assignedToMe ? 'screen.admin.disputes.assignedToMe' : 'screen.admin.disputes.assigned')}
          </StatusBadge>
        )}
        {/* The flag comes from the list's row, which may be older than the decision just made. */}
        {data.status === 'OPEN' && undecidedLong && (
          <StatusBadge tone="waiting">{t('screen.admin.disputes.filterLong')}</StatusBadge>
        )}
        {data.status === 'OPEN' && data.statements.length > 0 && (
          <StatusBadge tone="neutral">{t('screen.admin.disputes.hasStatement')}</StatusBadge>
        )}
      </div>
      <p className="text-caption text-muted-foreground">
        {t(`screen.admin.disputes.openedBy.${data.openedBy}` as MessageKey)} · {formatDayMonthTime(data.openedAt)} ·{' '}
        {t(`screen.admin.disputes.concern.${data.concern}` as MessageKey)}
      </p>
      {/* A Self-mentored Job's Dispute: the sides are the Customer and the Crew, and the evidence holds the Crew Chat. */}
      {data.selfMentored && (
        <p className="rounded-md bg-muted p-3">{t('screen.admin.disputes.selfMentoredLine', { n: data.crewSide })}</p>
      )}
      <div className="flex flex-col gap-1">
        <span className="text-label">{t('screen.admin.disputes.reason')}</span>
        <ClampedText lines={6}>{data.reason}</ClampedText>
      </div>
      <p>
        {data.held ? (
          <>
            {t('screen.admin.disputes.held', {
              n: data.held.number,
              title: data.held.title,
              amount: formatVnd(data.held.releasableVnd),
            })}{' '}
            <TestTag />
          </>
        ) : (
          t('screen.admin.disputes.noHeld')
        )}
      </p>
      {data.statements.map((statement) => (
        <div key={statement.side} className="flex flex-col gap-1 rounded-md bg-muted p-3">
          <span className="text-caption text-muted-foreground">
            {t(`screen.admin.disputes.statementBy.${statement.side}` as MessageKey, { time: formatDayMonthTime(statement.submittedAt) })}
          </span>
          <ClampedText lines={6}>{statement.text}</ClampedText>
        </div>
      ))}
      {data.status === 'OPEN' && data.statements.length === 0 && data.decidable && (
        <p className="text-caption text-muted-foreground">{t('screen.admin.disputes.noStatement')}</p>
      )}
      {data.evidenceReadable ? (
        <DisputeEvidence data={data} />
      ) : (
        <p className="text-caption text-muted-foreground">
          {t(data.status === 'OPEN' ? 'screen.admin.disputes.evidence.takeFirst' : 'screen.admin.disputes.evidence.closed')}
        </p>
      )}
      {data.evidenceSnapshot && <DecisionEvidence snapshot={data.evidenceSnapshot} selfMentored={data.selfMentored} />}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      {data.decision ? (
        <Outcome data={data} onRetry={() => command.mutate({ action: 'retry' }, { onError: fail })} pending={command.isPending} />
      ) : data.status === 'OPEN' && !data.assignedToMe ? (
        <div className="flex flex-col gap-2">
          {data.assigned && (
            <p className="text-caption text-muted-foreground">{t('screen.admin.splitResolutions.takenByOther')}</p>
          )}
          <Button
            className="self-start"
            type="button"
            disabled={command.isPending}
            onClick={() => command.mutate({ action: 'take' }, { onSuccess: () => setError(undefined), onError: fail })}
          >
            {t('screen.admin.disputes.take')}
          </Button>
        </div>
      ) : data.status === 'OPEN' && !data.decidable ? (
        <p className="rounded-md bg-muted p-3">
          {t('screen.admin.disputes.waitStatement', { date: formatDayMonthTime(data.statementDueAt) })}
        </p>
      ) : (
        data.status === 'OPEN' && (
          <DecisionForm
            data={data}
            pending={command.isPending}
            onDecide={(body, refused) =>
              command.mutate(
                { action: 'decide', body },
                {
                  onSuccess: () => toasts.success(t('screen.admin.disputes.decided')),
                  onError: (failure) => {
                    // The case itself, not the code: the words stand above the form, and the step-up closes.
                    if (isNoSplitParty(failure)) {
                      setError(refusalText(failure))
                    }
                    refused(failure)
                  },
                },
              )
            }
          />
        )
      )}
    </Card>
  )
}

function isNoSplitParty(error: unknown): boolean {
  return error instanceof ApiError && error.problem.reason === 'NO_SPLIT_PARTY'
}

/** A 400 `VALIDATION` has the shared sentence, so the one reason that says why no release can be made reads its own. */
function refusalText(error: unknown): string {
  return isNoSplitParty(error)
    ? sentence(t('reason.dispute.NO_SPLIT_PARTY'))
    : problemMessage(error, { module: 'dispute' }).text
}

function Outcome({ data, onRetry, pending }: { data: AdminDispute; onRetry: () => void; pending: boolean }) {
  const decision = data.decision!
  const execution = data.execution
  return (
    <div className="flex flex-col gap-2 rounded-md bg-muted p-3">
      <span className="text-label">{t('screen.admin.disputes.decision')}</span>
      <p>
        {t('screen.admin.disputes.summary', {
          release: formatVnd(decision.releaseVnd ?? 0),
          refund: formatVnd(decision.refundVnd ?? 0),
          next: t(`screen.admin.disputes.nextOption.${decision.nextState}` as MessageKey),
        })}{' '}
        <TestTag />
      </p>
      <p className="wrap-anywhere whitespace-pre-line">{decision.reasoning}</p>
      {execution && (
        <p className="text-caption">
          {t('screen.admin.disputes.step', { k: Math.min(4, execution.step + (execution.status === 'DONE' ? 0 : 1)) })} ·{' '}
          {t(`screen.admin.disputes.executionStatus.${execution.status}` as MessageKey)}
        </p>
      )}
      {execution?.status === 'EXECUTION_FAILED' && (
        <>
          <p className="text-caption text-destructive wrap-anywhere">
            {t('screen.admin.disputes.failure', { failure: execution.failure ?? '' })}
          </p>
          <div>
            <Button type="button" disabled={pending} onClick={onRetry}>
              {t('screen.admin.disputes.retry')}
            </Button>
          </div>
        </>
      )}
    </div>
  )
}

function DecisionForm({
  data,
  pending,
  onDecide,
}: {
  data: AdminDispute
  pending: boolean
  onDecide: (
    body: { releaseVnd?: number; refundVnd?: number; nextState: Next; reasoning: string; stepUpCode: string },
    refused: (error: unknown) => void,
  ) => void
}) {
  const ids = useId()
  const held = data.held?.releasableVnd
  // Nothing can be released on a Milestone no member worked on: the release is 0 and the refund is all that is held.
  const refundOnly = held !== undefined && data.held?.refundOnly === true
  const [release, setRelease] = useState(refundOnly ? '0' : '')
  const [refund, setRefund] = useState(refundOnly ? String(held) : '')
  const [next, setNext] = useState<Next>(data.plannedRemains ? 'CONTINUE' : 'END')
  const [reasoning, setReasoning] = useState('')
  const [reviewing, setReviewing] = useState(false)
  const [stepUp, setStepUp] = useState(false)
  const releaseVnd = Number(release || 0)
  const refundVnd = Number(refund || 0)
  const sum = releaseVnd + refundVnd
  const amountsOk = held === undefined || (Number.isInteger(releaseVnd) && Number.isInteger(refundVnd) && sum === held)
  // While a field is still empty and the other is not above what is held, nothing has been entered wrong: the line says
  // what the two must make.
  const unfilled = !amountsOk && (release === '' || refund === '') && (held === undefined || sum <= held)
  const ready = amountsOk && reasoning.trim() !== ''
  const options: Next[] = data.plannedRemains ? ['CONTINUE', 'END', 'CANCEL'] : ['END', 'CANCEL']
  const reviewLine = t('screen.admin.disputes.summary', {
    release: formatVnd(held === undefined ? 0 : releaseVnd),
    refund: formatVnd(held === undefined ? 0 : refundVnd),
    next: t(`screen.admin.disputes.nextOption.${next}` as MessageKey),
  })
  return (
    <fieldset className="flex flex-col gap-3 rounded-md border border-border bg-background p-3">
      <legend className="px-1 text-label">{t('screen.admin.disputes.decision')}</legend>
      {refundOnly && (
        <p id={`${ids}-refund-only`} className="rounded-md bg-muted p-3">
          {t('screen.admin.disputes.refundOnly')}
        </p>
      )}
      {held !== undefined && (
        <>
          <label htmlFor={`${ids}-release`} className="text-label">
            {t('screen.admin.disputes.release')}
          </label>
          <input
            id={`${ids}-release`}
            inputMode="numeric"
            value={release}
            readOnly={refundOnly}
            aria-describedby={refundOnly ? `${ids}-refund-only` : undefined}
            onChange={(event) => setRelease(event.target.value.replace(/[^0-9]/g, ''))}
            className={cn(inputClass, refundOnly && 'bg-muted text-muted-foreground')}
          />
          <label htmlFor={`${ids}-refund`} className="text-label">
            {t('screen.admin.disputes.refund')}
          </label>
          <input
            id={`${ids}-refund`}
            inputMode="numeric"
            value={refund}
            readOnly={refundOnly}
            aria-describedby={refundOnly ? `${ids}-refund-only` : undefined}
            onChange={(event) => setRefund(event.target.value.replace(/[^0-9]/g, ''))}
            className={cn(inputClass, refundOnly && 'bg-muted text-muted-foreground')}
          />
          <p
            role="status"
            className={cn('text-caption', unfilled ? 'text-muted-foreground' : amountsOk ? 'text-success' : 'text-destructive')}
          >
            {unfilled ? (
              t('screen.admin.disputes.sumHint', { held: formatVnd(held) })
            ) : (
              <>
                {t('screen.admin.disputes.sum', { sum: formatVnd(sum), held: formatVnd(held) })} ·{' '}
                {t(amountsOk ? 'screen.admin.disputes.sumOk' : 'screen.admin.disputes.sumMismatch')}
              </>
            )}{' '}
            <TestTag />
          </p>
        </>
      )}
      <p className="text-caption text-muted-foreground">{t('screen.admin.disputes.merge')}</p>
      <fieldset className="flex flex-col gap-1">
        <legend className="text-label">{t('screen.admin.disputes.next')}</legend>
        <div className="flex flex-wrap gap-x-4">
          {options.map((option) => (
            <label key={option} className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
              <input
                type="radio"
                name={`${ids}-next`}
                className="size-4"
                checked={next === option}
                onChange={() => setNext(option)}
              />
              {t(`screen.admin.disputes.nextOption.${option}` as MessageKey)}
            </label>
          ))}
        </div>
      </fieldset>
      <label htmlFor={`${ids}-reasoning`} className="text-label">
        {t('screen.admin.disputes.reasoning')}
      </label>
      <textarea
        id={`${ids}-reasoning`}
        value={reasoning}
        maxLength={4000}
        onChange={(event) => setReasoning(event.target.value)}
        className={cn(inputClass, 'min-h-24')}
      />
      {reviewing && (
        <p className="rounded-md bg-muted p-3 text-body-sm">
          {reviewLine} <TestTag />
        </p>
      )}
      <div className="flex justify-end">
        {reviewing ? (
          <Button type="button" variant="destructive" disabled={!ready || pending} onClick={() => setStepUp(true)}>
            {t('screen.admin.disputes.confirm')}
          </Button>
        ) : (
          <Button type="button" disabled={!ready} onClick={() => setReviewing(true)}>
            {t('screen.admin.disputes.review')}
          </Button>
        )}
      </div>
      <StepUpDialog
        open={stepUp}
        onOpenChange={setStepUp}
        confirmLabel={t('screen.admin.disputes.confirm')}
        pending={pending}
        summary={
          <p className="text-body-sm font-semibold">
            {reviewLine} <TestTag />
          </p>
        }
        onConfirm={(code, refused) =>
          onDecide(
            held === undefined
              ? { nextState: next, reasoning: reasoning.trim(), stepUpCode: code }
              : { releaseVnd, refundVnd, nextState: next, reasoning: reasoning.trim(), stepUpCode: code },
            (failure) => {
              if (isNoSplitParty(failure)) {
                setStepUp(false)
              } else {
                refused(failure)
              }
            },
          )
        }
      />
    </fieldset>
  )
}
