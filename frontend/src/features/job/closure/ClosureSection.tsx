import { Dialog } from '@base-ui/react/dialog'
import { useId, useState } from 'react'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useRetrying } from '@/components/useRetrying'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import {
  useClosure,
  useClosureCommand,
  useConfirmDeletion,
  useDataDeletion,
  type Closure,
  type DataDeletion,
} from './closureApi'
import { useCancellation } from '../cancellation/cancellationApi'
import { useJobRole } from '../jobRoleApi'
import { ClosingChoice } from './ClosingChoice'
import { FinalMergeStep } from './FinalMergeStep'
import { RevocationChecklist } from './RevocationChecklist'
import { Step } from './Step'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'

type Action = 'propose' | 'confirm' | 'decline'

/**
 * JOB-1's closure section (FR-37, FR-67, UX-DR55): "Đề nghị kết thúc công việc" when the Customer or
 * the Mentor may propose it; the open proposal with its date and "Xác nhận kết thúc" or "Từ chối" for
 * whoever is to answer; and, from the proposal through Closed, each party's steps done or pending, the
 * data-deletion ones from `repo` (FR-66), with "Chọn cách nhận mã" on a Code Job (FR-37, FR-38) -- the Closing
 * choice cards for the Customer, above the Final Merge's own states, and the read-only line in their place for the
 * Mentor and an active Crew member (Story 26.8) -- and, once the Job ends, their Revocation Checklist (FR-66).
 * A Crew member sees their own step only. The Mentor and the Crew
 * tick their data-deletion Checklist once the Job has ended. Proposing, confirming, and each tick ask
 * for confirmation first. In a Self-mentored Job the Customer is also the Mentor (Story 25.7): there is no second side,
 * so their closure takes effect at once on their word, the System's proposal asks only them, and declining it only
 * withdraws it.
 *
 * A Cancelled Job has no closure view (its read answers not-found), yet work accepted before the cancellation leaves
 * duties behind: `cancelled` shows them (see {@link CancelledDuties}).
 */
export function ClosureSection({ jobId, cancelled = false }: { jobId: string; cancelled?: boolean }) {
  const closure = useClosure(jobId)
  const deletion = useDataDeletion(jobId)
  // An auxiliary part of the overview: nothing while loading or for a not-found answer. Any other failed first read
  // says so, with Retry, since the closing deadlines run on; while that Retry runs the region holds its place.
  const retrying = useRetrying(closure)
  // First of all: a view cached from before the cancellation is out of date, and a later not-found answer keeps it.
  if (cancelled) {
    return <CancelledDuties jobId={jobId} />
  }
  if ((closure.isLoadingError && !isNotFound(closure.error)) || retrying) {
    return (
      <RegionState query={closure} skeleton={<Skeleton className="h-10 w-full" />}>
        {null}
      </RegionState>
    )
  }
  return closure.data ? <Content jobId={jobId} closure={closure.data} deletion={deletion.data} /> : null
}

/**
 * What a Job cancelled after work was accepted still owes (EXPERIENCE.md runs the closure section "through Closed or
 * Cancelled"): the Customer's way to receive the code, the Revocation Checklist of the Customer and the Mentor, and the
 * data-deletion Checklist of whoever holds a copy. Each part reads for itself and draws nothing when it has nothing,
 * and the card hides while all of them are empty, so a Job cancelled before any work shows no card. The Job's version
 * comes from the cancellation read, which answers for a Cancelled Job; when that read fails the card says so, with
 * Retry, since the Customer's download hangs on it, and holds its place while that Retry runs.
 */
function CancelledDuties({ jobId }: { jobId: string }) {
  const ids = useId()
  const role = useJobRole(jobId).data?.role
  const cancellation = useCancellation(jobId)
  const retrying = useRetrying(cancellation)
  // Read here, not handed down: this observer mounts when the Job turns Cancelled, so what it holds is read again then.
  const deletion = useDataDeletion(jobId).data
  const version = cancellation.data?.version
  return (
    <Card as="section" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3 has-[>div:empty]:hidden">
      <h2 id={`${ids}-title`} className="text-h3">
        {t('screen.closure.titleCancelled')}
      </h2>
      <div className="flex flex-col gap-4">
        {(cancellation.isLoadingError && !isNotFound(cancellation.error)) || retrying ? (
          <RegionState query={cancellation} skeleton={<Skeleton className="h-10 w-full" />}>
            {null}
          </RegionState>
        ) : (
          version !== undefined && <ClosingChoice jobId={jobId} version={version} />
        )}
        {(role === 'CUSTOMER' || role === 'CUSTOMER_MENTOR' || role === 'MENTOR') && <RevocationChecklist jobId={jobId} />}
        {deletion?.mine && deletion.ended && <DeletionChecklist jobId={jobId} deletion={deletion} nested />}
      </div>
    </Card>
  )
}

function Content({ jobId, closure, deletion }: { jobId: string; closure: Closure; deletion: DataDeletion | undefined }) {
  const ids = useId()
  const toasts = useToasts()
  const command = useClosureCommand(jobId)
  const [asking, setAsking] = useState<Action>()
  const [error, setError] = useState<string>()
  // The Customer of a Self-mentored Job is its Mentor too: the view says so, in the same read as the rest.
  const alone = closure.selfMentored && closure.audience === 'CUSTOMER'
  const proposal = closure.proposal
  const open = proposal?.status === 'OPEN'
  // The combined role is the Mentor too: a second, Mentor's step would name the same person twice.
  const steps = alone ? closure.steps.filter((step) => step.party !== 'MENTOR') : closure.steps
  if (!proposal && closure.steps.length === 0 && !closure.canPropose && !closure.disputable) {
    return null
  }

  const run = (action: Action) => {
    setError(undefined)
    command.mutate(
      { action, version: closure.version },
      {
        onSuccess: (next) => {
          setAsking(undefined)
          toasts.success(
            t(
              action === 'decline'
                ? alone
                  ? 'screen.closure.self.declined'
                  : 'screen.closure.declined'
                : next.state === 'ACTIVE'
                  ? action === 'propose'
                    ? 'screen.closure.proposed'
                    : 'screen.closure.confirmedOne'
                  : 'screen.closure.closed',
            ),
          )
        },
        onError: (failure) => {
          setAsking(undefined)
          const reason = failure instanceof ApiError ? failure.problem.reason : undefined
          setError(
            failure instanceof ApiError && failure.problem.code === 'STALE'
              ? t('screen.closure.stale')
              : reason === 'MILESTONE_HELD'
                ? t('screen.closure.held')
                : problemMessage(failure, { module: 'job' }).text,
          )
        },
      },
    )
  }

  return (
    <Card as="section" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3">
      <h2 id={`${ids}-title`} className="text-h3">
        {t(closure.state === 'CLOSED' ? 'screen.closure.titleClosed' : 'screen.closure.title')}
      </h2>
      {closure.state === 'CLOSED' && <p className="text-body-sm">{t('screen.closure.done')}</p>}
      {closure.state === 'CLOSING' && <p className="text-body-sm">{t('screen.closure.closing')}</p>}
      {open && proposal && (
        <p className="text-body-sm">
          {proposal.kind === 'AUTOMATIC'
            ? t('screen.closure.automatic', { date: formatDayMonth(proposal.autoConfirmAt ?? proposal.answerBy) })
            : t(`screen.closure.proposedBy.${proposal.proposer}` as MessageKey, { date: formatDayMonth(proposal.answerBy) })}
          {alone && proposal.answerable && <> {t('screen.closure.self.oneAnswer')}</>}
        </p>
      )}
      {steps.length > 0 &&
        (closure.state === 'CLOSED' ? (
          // Once the Job has ended, the finished steps fold into one line that opens on demand (2026-11-23).
          <details className="group text-body-sm">
            <summary className="w-fit cursor-pointer py-3 text-primary underline-offset-4 hover:underline md:py-1.5">
              {t('screen.closure.stepsSummary', {
                done: steps.filter((step) => step.done).length + (deletion?.parties.filter((party) => party.confirmed).length ?? 0),
                total: steps.length + (deletion?.parties.length ?? 0),
              })}
            </summary>
            <div className="mt-2">
              <ul className="flex flex-col gap-1.5 text-body-sm">
                {steps.map((step, index) => (
                  <Step
                    key={`${step.party}-${index}`}
                    done={step.done}
                    text={t(`screen.closure.step.${step.party}.${step.step}` as MessageKey, { name: step.name })}
                  />
                ))}
                {deletion?.parties.map((party, index) => (
                  <Step
                    key={`deletion-${index}`}
                    done={party.confirmed}
                    text={t(`screen.closure.deletion.${party.party}` as MessageKey, { name: party.name })}
                  />
                ))}
              </ul>
            </div>
          </details>
        ) : (
          <ul className="flex flex-col gap-1.5 text-body-sm">
            {steps.map((step, index) => (
              <Step
                key={`${step.party}-${index}`}
                done={step.done}
                text={t(`screen.closure.step.${step.party}.${step.step}` as MessageKey, { name: step.name })}
              />
            ))}
            {deletion?.parties.map((party, index) => (
              <Step
                key={`deletion-${index}`}
                done={party.confirmed}
                text={t(`screen.closure.deletion.${party.party}` as MessageKey, { name: party.name })}
              />
            ))}
          </ul>
        ))}
      {/* The endpoint answers the Customer, the Mentor and an active Crew member; anyone else reads nothing. */}
      {(closure.audience === 'CUSTOMER' || closure.audience === 'MENTOR' || closure.audience === 'CREW')
        && (closure.steps.length > 0 || closure.state !== 'ACTIVE') && (
          <ClosingChoice jobId={jobId} version={closure.version} />
        )}
      {closure.audience === 'CUSTOMER' && (closure.steps.length > 0 || closure.state !== 'ACTIVE') && (
        <FinalMergeStep jobId={jobId} />
      )}
      {(closure.audience === 'CUSTOMER' || closure.audience === 'MENTOR') && closure.state !== 'ACTIVE' && (
        <RevocationChecklist jobId={jobId} />
      )}
      {deletion?.mine && (closure.steps.length > 0 || deletion.ended) && (
        <DeletionChecklist jobId={jobId} deletion={deletion} nested />
      )}
      {closure.disputable && (
        <p className="flex flex-wrap items-center gap-2 text-body-sm">
          {t('screen.closure.disputable')}
          <a href="#tranh-chap" className="text-primary underline-offset-4 hover:underline">
            {t('screen.closure.openDispute')}
          </a>
        </p>
      )}
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      {alone && open && proposal?.answerable && (
        <p className="text-caption text-muted-foreground">{t('screen.closure.self.declineNote')}</p>
      )}
      {((open && proposal?.answerable) || closure.canPropose) && (
        <div className="flex flex-wrap justify-end gap-3">
          {open && proposal?.answerable && (
            <>
              <Button type="button" onClick={() => setAsking('confirm')} disabled={command.isPending}>
                {t('screen.closure.confirm')}
              </Button>
              <Button type="button" variant="secondary" onClick={() => run('decline')} disabled={command.isPending}>
                {t('screen.closure.decline')}
              </Button>
            </>
          )}
          {closure.canPropose && (
            <Button type="button" variant="secondary" onClick={() => setAsking('propose')} disabled={command.isPending}>
              {t(alone ? 'screen.closure.self.propose' : 'screen.closure.propose')}
            </Button>
          )}
        </div>
      )}
      <Dialog.Root open={asking !== undefined} onOpenChange={(next) => !next && setAsking(undefined)}>
        <Dialog.Portal>
          <DialogBackdrop className="z-[60]" />
          <DialogPopup size="sm" className="z-[70]">
            <Dialog.Title className="text-h2">
              {t(
                asking === 'propose'
                  ? alone
                    ? 'screen.closure.self.proposeTitle'
                    : 'screen.closure.proposeTitle'
                  : 'screen.closure.confirmTitle',
              )}
            </Dialog.Title>
            <Dialog.Description className="text-body-sm">
              {t(asking === 'propose' && alone ? 'screen.closure.self.effects' : 'screen.closure.effects')}
            </Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Button type="button" variant="secondary" onClick={() => setAsking(undefined)}>
                {t('screen.shared.back')}
              </Button>
              <Button type="button" disabled={command.isPending} onClick={() => asking && run(asking)}>
                {t(asking === 'propose' ? (alone ? 'screen.closure.self.propose' : 'screen.closure.propose') : 'screen.closure.confirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </Card>
  )
}

/**
 * The data-deletion Checklist (FR-66, UX-DR51): each tick asks first and is kept with the time. A member who left may
 * tick theirs before the Job ends (Story 21.6). It is a card of its own on a page, and a muted box where `nested` in
 * the closure section's card.
 */
export function DeletionChecklist({
  jobId,
  deletion,
  nested = false,
}: {
  jobId: string
  deletion: DataDeletion
  nested?: boolean
}) {
  const ids = useId()
  const Heading = nested ? 'h3' : 'h2'
  const toasts = useToasts()
  const confirm = useConfirmDeletion(jobId)
  const [asking, setAsking] = useState<'NON_CODE_DATA' | 'PREVIEWS'>()
  const [error, setError] = useState<string>()
  const content = (
    <>
      <Heading id={`${ids}-title`} className={nested ? 'text-label font-semibold' : 'text-h3'}>
        {t('screen.closure.deletion.mine')}
      </Heading>
      <p>{deletion.ended || deletion.left ? t('screen.closure.deletion.lead') : t('screen.closure.deletion.notYet')}</p>
      {(deletion.mine ?? []).map((row) => {
        const item = row.item as 'NON_CODE_DATA' | 'PREVIEWS'
        return (
          <label
            key={item}
            htmlFor={`${ids}-${item}`}
            className="flex min-h-tap-min items-start gap-2 py-3 md:min-h-control-compact md:py-2"
          >
            <input
              id={`${ids}-${item}`}
              type="checkbox"
              className="mt-0.5 size-4 shrink-0"
              checked={row.confirmedAt != null}
              disabled={row.confirmedAt != null || !(deletion.ended || deletion.left) || confirm.isPending}
              onChange={() => setAsking(item)}
            />
            <span className="flex min-w-0 flex-col gap-0.5">
              <span className="wrap-anywhere">{t(`screen.closure.deletion.${item}` as MessageKey)}</span>
              {row.confirmedAt && (
                <span className="text-caption text-muted-foreground">
                  {t('screen.closure.deletion.confirmedAt', { time: formatDayMonthTime(row.confirmedAt) })}
                </span>
              )}
            </span>
          </label>
        )
      })}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      <Dialog.Root open={asking !== undefined} onOpenChange={(next) => !next && setAsking(undefined)}>
        <Dialog.Portal>
          <DialogBackdrop className="z-[60]" />
          <DialogPopup size="sm" className="z-[70]">
            <Dialog.Title className="text-h2">{t('screen.closure.deletion.dialogTitle')}</Dialog.Title>
            <Dialog.Description className="text-body-sm">
              {asking && t(`screen.closure.deletion.${asking}` as MessageKey)}. {t('screen.closure.deletion.dialogBody')}
            </Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Button type="button" variant="secondary" onClick={() => setAsking(undefined)}>
                {t('screen.shared.back')}
              </Button>
              <Button
                type="button"
                disabled={confirm.isPending}
                onClick={() =>
                  asking &&
                  confirm.mutate(asking, {
                    onSuccess: () => {
                      setAsking(undefined)
                      setError(undefined)
                      toasts.success(t('screen.closure.deletion.saved'))
                    },
                    onError: (failure) => {
                      setAsking(undefined)
                      setError(problemMessage(failure, { module: 'repo' }).text)
                    },
                  })
                }
              >
                {t('screen.closure.deletion.confirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
  return nested ? (
    <div role="group" aria-labelledby={`${ids}-title`} className="flex flex-col gap-2 rounded-md bg-muted p-3 text-body-sm">
      {content}
    </div>
  ) : (
    <Card role="group" aria-labelledby={`${ids}-title`} className="flex flex-col gap-2 text-body-sm">
      {content}
    </Card>
  )
}
