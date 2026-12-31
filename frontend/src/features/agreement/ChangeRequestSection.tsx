import { useEffect, useId, useRef, useState, type ReactNode, type RefObject } from 'react'
import { useLocation } from 'react-router'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { TestTag } from '@/components/TestTag'
import { sessionExpiry } from '@/features/identity/sessionExpiry'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatCalendarDate, formatDayMonthTime, formatDeadlineDay } from '@/lib/dates'
import { formatVnd, groupDigits } from '@/lib/money'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { redirectTo } from '@/lib/redirect'
import { cn } from '@/lib/utils'
import { sameObjects, startingObjects, type HandoverObject } from './agreementChecks'
import { codeRefusal, objectNames } from './handoverObjects'
import { ObjectsChooser } from './ObjectsChooser'
import {
  useChangeRequestCommand,
  useRefreshChangeRequests,
  useTopUpOrder,
  useChangeRequests,
  useConfirmedVersions,
  type ChangeProposal,
  type ChangeRequest,
  type ChangeRequests,
} from './changeRequestApi'
import { Card } from '@/components/ui/card'

/**
 * JOB-6's "Đề nghị thay đổi" (FR-36, UX-DR57): either side proposes new due dates and, in the full form, a
 * new scope, Milestone titles and prices, removed Milestones, added, edited, or removed Acceptance Criteria
 * with their steps, and added Milestones, never a share; the Mentor states the cost and time impact; the
 * Customer approves and the Mentor confirms, each through the Confirmation dialog on the loaded Job
 * version; then the new Agreement version is in force. Every confirmed version stays listed (AD-29).
 *
 * In a Self-mentored Job (Story 25.7b, R14, R56, R57) the Customer is also the Mentor and proposes alone: a request that
 * only moves due dates later takes effect at once; anything else waits for every active member asked, each of whom
 * answers once until the date it lapses, and one refusal ends it. No impact, approval or confirmation exists there. A
 * member reads the request and answers it; in a normal Job the read answers not-found to a member, and nothing shows.
 */
export function ChangeRequestSection({ jobId }: { jobId: string }) {
  const requests = useChangeRequests(jobId)
  // An auxiliary part of the Agreement page: nothing while loading, or where the read answers not-found. A read that
  // failed otherwise says so, or a request waiting for an answer would be missed.
  if (requests.data) {
    return <Content jobId={jobId} data={requests.data} />
  }
  if (requests.isError && !isNotFound(requests.error)) {
    return (
      <RegionState query={requests} skeleton={null}>
        {null}
      </RegionState>
    )
  }
  return null
}

/** Whether a request moves due dates and nothing else: the texts about "hạn mới" are true only then. */
function datesOnly({ changes }: ChangeRequest): boolean {
  return !changes.scope && changes.milestones.length === 0 && changes.criteria.length === 0 && changes.addedMilestones.length === 0
}

function openBy(request: ChangeRequest): string {
  const prefix = datesOnly(request) ? 'screen.changeRequest.openBy' : 'screen.changeRequest.full.openBy'
  return t(`${prefix}.${request.proposer}` as MessageKey)
}

function due(date: string | null | undefined): string {
  return date ? formatCalendarDate(date) : t('screen.changeRequest.noDue')
}

/**
 * After a request left the section, and the button that was pressed with it: the keyboard goes on from "Đề nghị thay
 * đổi", which the section offers again. Only where the focus was lost; someone who moved on meanwhile is left alone.
 */
function resumeAt(button: RefObject<HTMLButtonElement | null>) {
  if (document.activeElement === document.body) {
    button.current?.focus({ preventScroll: true })
  }
}

function failure(error: unknown): string {
  if (error instanceof ApiError && error.problem.code === 'STALE') {
    return t('screen.changeRequest.stale')
  }
  // A top-up order may be refused for the payment module's own reason, which is worded there, as on the payment page.
  const module = error instanceof ApiError && error.problem.reason === 'PAYMENT_NOT_CONFIGURED' ? 'payment' : 'job'
  return codeRefusal(error) ?? problemMessage(error, { module, operation: t('screen.changeRequest.busyOperation') }).text
}

function Content({ jobId, data }: { jobId: string; data: ChangeRequests }) {
  const ids = useId()
  const [proposing, setProposing] = useState(false)
  // A member of a Self-mentored Job only reads and answers; the Customer there is also the Mentor.
  const member = data.audience === 'CREW'
  const lead = member
    ? 'screen.changeRequest.self.leadMember'
    : data.selfMentored
      ? 'screen.changeRequest.self.lead'
      : 'screen.changeRequest.lead'
  // No request now or before, and none can be made: an ended Job, or a member before the first one.
  const nothing = !data.open && data.history.length === 0 && !data.canPropose
  const section = useRef<HTMLElement>(null)
  const proposeButton = useRef<HTMLButtonElement>(null)
  const { hash } = useLocation()
  // A link to "#doi-han" lands before the section has loaded, so it scrolls here once it is there.
  useEffect(() => {
    if (hash === '#doi-han') {
      section.current?.scrollIntoView?.()
    }
  }, [hash])
  return (
    <Card as="section" ref={section} id="doi-han" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3">
      <h2 id={`${ids}-title`} className="text-h3">
        {t('screen.changeRequest.heading')}
      </h2>
      {(!nothing || member) && <p className="text-body-sm text-muted-foreground">{t(lead)}</p>}
      {nothing && <p className="text-body-sm text-muted-foreground">{t('screen.changeRequest.none')}</p>}
      {data.open && <OpenRequest jobId={jobId} data={data} request={data.open} proposeButton={proposeButton} />}
      {data.canPropose && !member &&
        (proposing ? (
          <ProposalForm jobId={jobId} data={data} onDone={() => setProposing(false)} />
        ) : (
          <div>
            <Button ref={proposeButton} type="button" variant="secondary" onClick={() => setProposing(true)}>
              {t('screen.changeRequest.propose')}
            </Button>
          </div>
        ))}
      {data.history.length > 0 && (
        <div className="flex flex-col gap-2">
          <h3 className="text-label font-semibold">{t('screen.changeRequest.history')}</h3>
          <ul className="flex flex-col gap-2">
            {data.history.map((request) => (
              <li key={request.id} className="flex flex-col gap-1 rounded-md bg-muted p-3 text-body-sm">
                <span className="text-label">{openBy(request)}</span>
                <p className="flex flex-wrap gap-x-3 text-caption text-muted-foreground">
                  <span>{formatDayMonthTime(request.createdAt)}</span>
                  <span>
                    {t(`screen.changeRequest.status.${request.status}` as MessageKey, {
                      version: request.agreementVersionNo ?? '',
                    })}
                  </span>
                </p>
                <details>
                  <summary className="min-h-tap-min cursor-pointer content-center text-label text-primary md:min-h-control-compact">
                    {t('screen.changeRequest.details')}
                  </summary>
                  <div className="flex flex-col gap-1">
                    <ChangeDetails request={request} />
                  </div>
                </details>
              </li>
            ))}
          </ul>
        </div>
      )}
      {/* A member picks a version in the Agreement's own selector above this section. */}
      {!member && <Versions jobId={jobId} />}
    </Card>
  )
}

function Changes({ request }: { request: ChangeRequest }) {
  return (
    <>
      <span className="text-label">{openBy(request)}</span>
      <ChangeDetails request={request} />
    </>
  )
}

function ChangeDetails({ request }: { request: ChangeRequest }) {
  return (
    <>
      <ul className="flex flex-col gap-0.5">
        {request.items.map((item) => (
          <li key={item.milestoneId}>
            {t('screen.changeRequest.change', { n: item.number, from: due(item.oldDueOn), to: due(item.newDueOn) })}
          </li>
        ))}
      </ul>
      <FullChanges request={request} />
      {request.description && <p className="wrap-anywhere whitespace-pre-line">{request.description}</p>}
      {request.impact && <p className="wrap-anywhere">{t('screen.changeRequest.impactLabel', { impact: request.impact })}</p>}
    </>
  )
}

/** What a request changes beyond due dates, as both sides read it before they agree. */
function FullChanges({ request }: { request: ChangeRequest }) {
  const changes = request.changes
  const lines: ReactNode[] = []
  // Every amount carries the test-mode tag (FR-45).
  const amount = (value: number) => (
    <>
      {formatVnd(value)} <TestTag />
    </>
  )
  for (const change of changes.milestones) {
    const n = change.number ?? 0
    if (change.remove) {
      lines.push(t('screen.changeRequest.full.removedLine', { n, title: change.oldTitle }))
      continue
    }
    if (change.title) {
      lines.push(t('screen.changeRequest.full.titleLine', { n, from: change.oldTitle, to: change.title }))
    }
    if (change.priceVnd != null) {
      lines.push(
        rich('screen.changeRequest.full.priceLine', {
          n,
          from: change.oldPriceVnd == null ? '' : amount(change.oldPriceVnd),
          to: amount(change.priceVnd),
        }),
      )
    }
    if (change.objects != null) {
      lines.push(
        t('screen.changeRequest.full.objectsLine', {
          n,
          from: objectNames(change.oldObjects, ', '),
          to: objectNames(change.objects, ', '),
        }),
      )
    }
  }
  for (const criterion of changes.criteria) {
    const n = criterion.milestoneNumber ?? 0
    lines.push(
      criterion.kind === 'ADDED'
        ? t('screen.changeRequest.full.addedCriterionLine', { n, statement: criterion.statement ?? '' })
        : criterion.kind === 'EDITED'
          ? t('screen.changeRequest.full.editedCriterionLine', { n, from: criterion.oldStatement ?? '', to: criterion.statement ?? '' })
          : t('screen.changeRequest.full.removedCriterionLine', { n, statement: criterion.oldStatement ?? '' }),
    )
  }
  for (const milestone of changes.addedMilestones) {
    const added = {
      title: milestone.title,
      price: amount(milestone.priceVnd),
      date: formatCalendarDate(milestone.dueOn),
      n: milestone.criteria.length,
    }
    lines.push(
      milestone.objects && milestone.objects.length > 0
        ? rich('screen.changeRequest.full.addedMilestoneObjectsLine', { ...added, objects: objectNames(milestone.objects, ', ') })
        : rich('screen.changeRequest.full.addedMilestoneLine', added),
    )
  }
  return (
    <>
      {/* The new scope is read whole before anyone agrees to it, in its own block with its paragraphs. */}
      {changes.scope && (
        <p className="wrap-anywhere whitespace-pre-line">{t('screen.changeRequest.full.scopeLine', { scope: changes.scope })}</p>
      )}
      {lines.length > 0 && (
        <ul className="flex flex-col gap-0.5">
          {lines.map((line, index) => (
            <li key={index} className="wrap-anywhere">
              {line}
            </li>
          ))}
        </ul>
      )}
    </>
  )
}

function OpenRequest({
  jobId,
  data,
  request,
  proposeButton,
}: {
  jobId: string
  data: ChangeRequests
  request: ChangeRequest
  /** "Đề nghị thay đổi", which the section offers again once this request is gone. */
  proposeButton: RefObject<HTMLButtonElement | null>
}) {
  const ids = useId()
  const toasts = useToasts()
  const command = useChangeRequestCommand(jobId)
  const [impact, setImpact] = useState('')
  const [asking, setAsking] = useState<'approve' | 'confirm'>()
  const [refusing, setRefusing] = useState(false)
  const [error, setError] = useState<string>()
  const customer = data.audience === 'CUSTOMER'
  // Self-mentored: no impact, approval or confirmation exist; the members answer, and the Customer withdraws.
  const alone = data.selfMentored
  const member = data.audience === 'CREW'
  // A command whose answer takes the request off the section takes this part with it: a withdrawal, a confirmation
  // that applies the request, a last answer. TanStack then skips the callbacks handed to `mutate`, so every outcome
  // here is told from the command's promise.
  const run = (action: Parameters<typeof command.mutate>[0], success: MessageKey) => {
    setError(undefined)
    void command.mutateAsync(action).then(
      () => {
        setAsking(undefined)
        setRefusing(false)
        toasts.success(t(success))
      },
      (failed: unknown) => {
        setAsking(undefined)
        setRefusing(false)
        setError(failure(failed))
      },
    )
  }
  const withdraw = () => {
    setError(undefined)
    void command.mutateAsync({ action: 'withdraw', requestId: request.id }).then(
      () => {
        toasts.success(t('screen.changeRequest.withdrawn'))
        resumeAt(proposeButton)
      },
      (failed: unknown) => setError(failure(failed)),
    )
  }
  const needsImpact = !alone && request.impact == null
  const approved = request.customerApprovedAt != null
  const dates = datesOnly(request)
  const approveLabel = t(dates ? 'screen.changeRequest.approve' : 'screen.changeRequest.full.approve')
  const confirmLabel = t(dates ? 'screen.changeRequest.confirm' : 'screen.changeRequest.full.confirm')
  if (request.status === 'AWAITING_TOP_UP') {
    return <AwaitingTopUp jobId={jobId} data={data} request={request} proposeButton={proposeButton} />
  }
  return (
    <div className="flex flex-col gap-2 rounded-md border border-border bg-background p-3 text-body-sm">
      <Changes request={request} />
      {alone && <MembersAnswers request={request} member={member} />}
      {needsImpact &&
        (customer ? (
          <p className="text-muted-foreground">{t('screen.changeRequest.waitingImpact')}</p>
        ) : (
          <div className="flex flex-col gap-2">
            <label htmlFor={`${ids}-impact`} className="text-label">
              {t('screen.changeRequest.impact')}
            </label>
            <textarea
              id={`${ids}-impact`}
              value={impact}
              maxLength={1000}
              onChange={(event) => setImpact(event.target.value)}
              className={cn(inputClass, 'min-h-18')}
            />
            <div>
              <Button
                type="button"
                disabled={impact.trim() === '' || command.isPending}
                onClick={() =>
                  run({ action: 'impact', requestId: request.id, impact: impact.trim() }, 'screen.changeRequest.impactToast')
                }
              >
                {t('screen.changeRequest.addImpact')}
              </Button>
            </div>
          </div>
        ))}
      {!alone && !needsImpact && !approved && !customer && (
        <p className="text-muted-foreground">{t('screen.changeRequest.waitingCustomer')}</p>
      )}
      {!alone && approved && customer && <p className="text-muted-foreground">{t('screen.changeRequest.approved')}</p>}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      <div className="flex flex-wrap justify-end gap-3">
        {request.mine && !member && (
          <Button
            type="button"
            variant="ghost"
            disabled={command.isPending}
            onClick={withdraw}
          >
            {t('screen.changeRequest.withdraw')}
          </Button>
        )}
        {!alone && customer && !approved && !needsImpact && (
          <Button type="button" disabled={command.isPending} onClick={() => setAsking('approve')}>
            {approveLabel}
          </Button>
        )}
        {!alone && !customer && approved && (
          <Button type="button" disabled={command.isPending} onClick={() => setAsking('confirm')}>
            {confirmLabel}
          </Button>
        )}
        {alone && member && request.mayAnswer && (
          <>
            <Button type="button" variant="secondary" disabled={command.isPending} onClick={() => setRefusing(true)}>
              {t('screen.changeRequest.self.refuse')}
            </Button>
            <Button
              type="button"
              disabled={command.isPending}
              onClick={() =>
                run({ action: 'answer', requestId: request.id, agree: true }, 'screen.changeRequest.self.agreedToast')
              }
            >
              {t('screen.changeRequest.self.agree')}
            </Button>
          </>
        )}
      </div>
      {!alone && (
        <ConfirmDialog
          open={asking !== undefined}
          title={t(dates ? 'screen.changeRequest.confirmTitle' : 'screen.changeRequest.full.confirmTitle')}
          body={t(dates ? 'screen.changeRequest.confirmBody' : 'screen.changeRequest.full.confirmBody')}
          confirmLabel={asking === 'confirm' ? confirmLabel : approveLabel}
          pending={command.isPending}
          onConfirm={() =>
            asking &&
            run(
              { action: asking, requestId: request.id, version: data.version },
              asking === 'confirm' ? 'screen.changeRequest.confirmedToast' : 'screen.changeRequest.approvedToast',
            )
          }
          onClose={() => setAsking(undefined)}
        />
      )}
      {alone && member && (
        // One refusal ends the request for everybody, and the answer cannot be changed: the member confirms first.
        <ConfirmDialog
          open={refusing}
          title={t('screen.changeRequest.self.refuseTitle')}
          body={`${t('screen.changeRequest.self.refuseBody')} ${t('screen.changeRequest.self.answerFinal')}`}
          confirmLabel={t('screen.changeRequest.self.refuse')}
          destructive
          pending={command.isPending}
          onConfirm={() => run({ action: 'answer', requestId: request.id, agree: false }, 'screen.changeRequest.self.refusedToast')}
          onClose={() => setRefusing(false)}
        />
      )}
    </div>
  )
}

/**
 * What an open request of a Self-mentored Job says about the members' answers (Story 25.7b): how many of those asked
 * agreed and by when it lapses, or that nobody is left to ask; to a member also the question, or their own answer.
 */
function MembersAnswers({ request, member }: { request: ChangeRequest; member: boolean }) {
  const asked = request.asked
  const agreed = request.agreed ?? 0
  const own = member
    ? request.mayAnswer
      ? t('screen.changeRequest.self.memberAsk')
      : request.myAnswer === 'AGREED'
        ? t('screen.changeRequest.self.youAgreed')
        : request.myAnswer === 'REFUSED'
          ? t('screen.changeRequest.self.youRefused')
          : t('screen.changeRequest.self.notAsked')
    : undefined
  return (
    <div className="flex flex-col gap-0.5">
      {asked === 0 && !member && <p className="text-label">{t('screen.changeRequest.self.nobody')}</p>}
      {asked != null && asked > 0 && (
        <p className="text-label">{t('screen.changeRequest.self.waiting', { agreed, asked })}</p>
      )}
      {/* Agreed by all and still open: the Job is busy or a Milestone is handed over, and it applies as soon as it can. */}
      {asked != null && asked > 0 && agreed === asked && (
        <p className="text-muted-foreground">{t('screen.changeRequest.self.allAgreed')}</p>
      )}
      {request.answerBy && (
        <p className="text-caption text-muted-foreground">
          {t('screen.changeRequest.self.answerBy', { date: formatDeadlineDay(request.answerBy) })}
        </p>
      )}
      {own && <p className="text-muted-foreground">{own}</p>}
    </div>
  )
}

type CriterionDraft = { statement: string; steps: string; remove: boolean }
type NewCriterionDraft = { key: string; statement: string; steps: string }
type MilestoneDraft = {
  title: string
  price: string
  objects: HandoverObject[]
  remove: boolean
  criteria: Record<string, CriterionDraft>
  added: NewCriterionDraft[]
}
type AddedDraft = {
  key: string
  title: string
  price: string
  dueOn: string
  rounds: string
  objects: HandoverObject[]
  criteria: NewCriterionDraft[]
}

let draftKeys = 0
const nextKey = () => `k${++draftKeys}`
const whole = (text: string) => (/^\d+$/.test(text.trim()) ? Number(text.trim()) : undefined)
const filled = (criterion: { statement: string; steps: string }) =>
  criterion.statement.trim() !== '' && criterion.steps.trim() !== ''

function initialDrafts(data: ChangeRequests): Record<string, MilestoneDraft> {
  const drafts: Record<string, MilestoneDraft> = {}
  for (const milestone of data.milestones) {
    const criteria: Record<string, CriterionDraft> = {}
    for (const criterion of milestone.criteria) {
      criteria[criterion.id] = { statement: criterion.statement, steps: criterion.checkSteps, remove: false }
    }
    drafts[milestone.id] = {
      title: milestone.title,
      price: milestone.priceVnd == null ? '' : String(milestone.priceVnd),
      // An Assessment's Milestone always hands over its report link (R90).
      objects: data.assessment ? [...new Set<HandoverObject>(['LINK', ...(milestone.objects ?? [])])] : (milestone.objects ?? []),
      remove: false,
      criteria,
      added: [],
    }
  }
  return drafts
}

/** Only a Planned Milestone's objects change (an earlier one is held or final); its chooser is offered by this. */
const objectsChangeable = (milestone: ChangeRequests['milestones'][number]) => milestone.changeable && milestone.state === 'PLANNED'

/**
 * A chooser left empty, or code ticked in a Job that started with no repositories (R88): the request names a
 * Milestone the server would refuse.
 */
function objectsMissing(data: ChangeRequests, drafts: Record<string, MilestoneDraft>, added: AddedDraft[]): boolean {
  const unusable = (objects: readonly HandoverObject[]) => objects.length === 0 || (!data.codeAllowed && objects.includes('CODE'))
  return (
    data.milestones.some((milestone) => {
      const draft = drafts[milestone.id]
      return objectsChangeable(milestone) && draft !== undefined && !draft.remove && unusable(draft.objects)
    }) || added.some((milestone) => milestone.title.trim() !== '' && unusable(milestone.objects))
  )
}

/** A criterion with only its statement or only its steps: it would be left out of the request without a word. */
const half = (criterion: { statement: string; steps: string }) =>
  (criterion.statement.trim() !== '') !== (criterion.steps.trim() !== '')

/** The entries started and not finished, which keep the request from being sent; said under the form's buttons. */
function unfinished(
  data: ChangeRequests,
  scope: string,
  drafts: Record<string, MilestoneDraft>,
  added: AddedDraft[],
): string[] {
  const found: string[] = []
  // An emptied field is not "no change": the request would leave without it and still say it was sent.
  if ((data.scope ?? '') !== '' && scope.trim() === '') {
    found.push(t('screen.changeRequest.missing.scope'))
  }
  for (const milestone of data.milestones) {
    const draft = drafts[milestone.id]
    if (!draft || !milestone.changeable || draft.remove) {
      continue
    }
    const n = milestone.number
    if (milestone.title !== '' && draft.title.trim() === '') {
      found.push(t('screen.changeRequest.missing.title', { n }))
    }
    if (milestone.priceVnd != null && whole(draft.price) === undefined) {
      found.push(t('screen.changeRequest.missing.price', { n }))
    }
    const emptied = milestone.criteria.some((criterion) => {
      const edit = draft.criteria[criterion.id]
      if (!edit || edit.remove || filled(edit)) {
        return false
      }
      return edit.statement !== criterion.statement || edit.steps !== criterion.checkSteps
    })
    if (emptied || draft.added.some(half)) {
      found.push(t('screen.changeRequest.missing.criterion', { n }))
    }
  }
  added.forEach((milestone, index) => {
    const complete =
      milestone.title.trim() !== '' &&
      whole(milestone.price) !== undefined &&
      whole(milestone.rounds) !== undefined &&
      milestone.dueOn !== '' &&
      milestone.criteria.some(filled) &&
      !milestone.criteria.some(half)
    if (!complete) {
      found.push(t('screen.changeRequest.missing.newMilestone', { n: data.milestones.length + index + 1 }))
    }
  })
  return found
}

/** The full form's body beyond due dates: only what differs from the confirmed Agreement. */
function changesOf(data: ChangeRequests, scope: string, drafts: Record<string, MilestoneDraft>, added: AddedDraft[]) {
  const milestones: NonNullable<ChangeProposal['milestones']> = []
  const editedCriteria: NonNullable<ChangeProposal['editedCriteria']> = []
  const removedCriteria: string[] = []
  const addedCriteria: NonNullable<ChangeProposal['addedCriteria']> = []
  for (const milestone of data.milestones) {
    const draft = drafts[milestone.id]
    if (!draft || !milestone.changeable) {
      continue
    }
    const title = draft.title.trim() !== milestone.title ? draft.title.trim() : undefined
    const price = whole(draft.price)
    const priceVnd = price !== undefined && price !== milestone.priceVnd ? price : undefined
    const objects =
      !draft.remove && objectsChangeable(milestone) && draft.objects.length > 0 && !sameObjects(draft.objects, milestone.objects ?? [])
        ? draft.objects
        : undefined
    if (draft.remove || title !== undefined || priceVnd !== undefined || objects !== undefined) {
      milestones.push({ milestoneId: milestone.id, title, priceVnd, objects, remove: draft.remove })
    }
    if (draft.remove) {
      continue
    }
    for (const criterion of milestone.criteria) {
      const edit = draft.criteria[criterion.id]
      if (edit?.remove) {
        removedCriteria.push(criterion.id)
      } else if (edit && (edit.statement.trim() !== criterion.statement || edit.steps.trim() !== criterion.checkSteps)) {
        editedCriteria.push({ criterionId: criterion.id, statement: edit.statement.trim(), checkSteps: edit.steps.trim() })
      }
    }
    for (const criterion of draft.added.filter(filled)) {
      addedCriteria.push({ milestoneId: milestone.id, statement: criterion.statement.trim(), checkSteps: criterion.steps.trim() })
    }
  }
  const addedMilestones = added
    .filter((milestone) => milestone.title.trim() !== '')
    .map((milestone) => ({
      title: milestone.title.trim(),
      priceVnd: whole(milestone.price) ?? 0,
      dueOn: milestone.dueOn,
      revisionRounds: whole(milestone.rounds) ?? 2,
      objects: milestone.objects,
      criteria: milestone.criteria.filter(filled).map((criterion) => ({
        statement: criterion.statement.trim(),
        checkSteps: criterion.steps.trim(),
      })),
    }))
  const changedScope = scope.trim() !== '' && scope.trim() !== (data.scope ?? '') ? scope.trim() : undefined
  // Only what changes is sent, so a due-date request reads as before.
  return {
    ...(changedScope !== undefined && { scope: changedScope }),
    ...(milestones.length > 0 && { milestones }),
    ...(editedCriteria.length > 0 && { editedCriteria }),
    ...(removedCriteria.length > 0 && { removedCriteria }),
    ...(addedCriteria.length > 0 && { addedCriteria }),
    ...(addedMilestones.length > 0 && { addedMilestones }),
  }
}

/**
 * A raised Held price that waits for the Customer to pay the difference (Story 14.2). Until then its proposer may still
 * withdraw it, as while it was open; they confirm first, since a withdrawal cannot be taken back.
 */
function AwaitingTopUp({
  jobId,
  data,
  request,
  proposeButton,
}: {
  jobId: string
  data: ChangeRequests
  request: ChangeRequest
  proposeButton: RefObject<HTMLButtonElement | null>
}) {
  const toasts = useToasts()
  const topUp = useTopUpOrder(jobId)
  const command = useChangeRequestCommand(jobId)
  const refresh = useRefreshChangeRequests(jobId)
  const payButton = useRef<HTMLButtonElement>(null)
  const withdrawButton = useRef<HTMLButtonElement>(null)
  const [withdrawing, setWithdrawing] = useState(false)
  const [error, setError] = useState<string>()
  const amount = formatVnd(request.topUpVnd ?? 0)
  const customer = data.audience === 'CUSTOMER'
  // A member of a Self-mentored Job never proposes, so never withdraws.
  const mayWithdraw = request.mine && data.audience !== 'CREW'
  const busy = topUp.isPending || command.isPending
  // A refusal is told in the block, where the person pressed, and the section reads the request again: it may have
  // changed meanwhile, as when its top-up was just paid, it was withdrawn, or its Milestone was handed over. Where the
  // request is gone, and the block with what it said, a toast tells it again, and the keyboard goes on once the section
  // has drawn what it read.
  const refused = (failed: unknown, withdrawal = false) => {
    const text = failure(failed)
    setError(text)
    // A lost session is told by its own dialog, and reading again would only be refused the same way.
    if (failed instanceof ApiError && failed.status === 401) {
      return
    }
    void refresh().then((now) => {
      // Still waiting, with this block on the screen to say why. Someone who left the page has no block to read, and
      // would take a withdrawal that failed as done.
      if (now?.open?.id === request.id && (payButton.current || withdrawButton.current)) {
        return
      }
      // A withdrawal whose answer was lost may have been done all the same: then that is what there is to say.
      if (withdrawal && now?.history.some((past) => past.id === request.id && past.status === 'WITHDRAWN')) {
        toasts.success(t('screen.changeRequest.withdrawn'))
      } else {
        toasts.error(text)
      }
      requestAnimationFrame(() => resumeAt(proposeButton))
    })
  }
  // As in OpenRequest: told from the promise, since the withdrawn request takes this part away.
  const withdraw = () => {
    setError(undefined)
    void command.mutateAsync({ action: 'withdraw', requestId: request.id }).then(
      () => {
        toasts.success(t('screen.changeRequest.withdrawn'))
        resumeAt(proposeButton)
      },
      (failed: unknown) => {
        setWithdrawing(false)
        // A lost session is told by its own dialog, which then holds the screen and the focus.
        if (!(failed instanceof ApiError && failed.status === 401)) {
          refused(failed, true)
        }
      },
    )
  }
  return (
    <Alert tone="warning">
      <Changes request={request} />
      <p className="font-semibold">
        {t(customer ? 'screen.changeRequest.full.topUpNeeded' : 'screen.changeRequest.full.topUpMentor', { amount })}
      </p>
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      {(customer || mayWithdraw) && (
        <div className="flex flex-wrap gap-3">
          {customer && (
            <Button
              ref={payButton}
              type="button"
              disabled={busy}
              onClick={() => {
                setError(undefined)
                // Told from the promise, as the withdrawal is: another read may take this part away before the order
                // answers. Someone who left the page meanwhile is not sent to VNPay. A refusal reads the Job again:
                // after a handover it has a new version, which the next press sends.
                void topUp.mutateAsync(data.version).then((created) => {
                  if (payButton.current) {
                    redirectTo(created.payUrl)
                  }
                }, refused)
              }}
            >
              {t('screen.changeRequest.full.payTopUp')}
            </Button>
          )}
          {mayWithdraw && (
            <Button ref={withdrawButton} type="button" variant="ghost" disabled={busy} onClick={() => setWithdrawing(true)}>
              {t('screen.changeRequest.withdraw')}
            </Button>
          )}
        </div>
      )}
      {mayWithdraw && (
        <ConfirmDialog
          open={withdrawing}
          title={t('screen.changeRequest.full.withdrawTitle')}
          body={t('screen.changeRequest.full.withdrawBody')}
          confirmLabel={t('screen.changeRequest.withdraw')}
          destructive
          pending={command.isPending}
          // A withdrawal that is out cannot be taken back, so the dialog stays until the server answers.
          locked={command.isPending}
          // Back to "Rút đề nghị" while it stands. Once the request is gone the dialog moves no focus (`resumeAt`
          // does): left to its own rule it would hand it to whatever opened an earlier dialog on the page. Nor does it
          // take the focus from the lost session's dialog.
          finalFocus={() =>
            !sessionExpiry.isExpired() && withdrawButton.current?.isConnected ? withdrawButton.current : false
          }
          onConfirm={withdraw}
          onClose={() => setWithdrawing(false)}
        />
      )}
    </Alert>
  )
}

function ProposalForm({ jobId, data, onDone }: { jobId: string; data: ChangeRequests; onDone: () => void }) {
  const ids = useId()
  const toasts = useToasts()
  const command = useChangeRequestCommand(jobId)
  const [dates, setDates] = useState<Record<string, string>>({})
  const [scope, setScope] = useState(data.scope ?? '')
  const [drafts, setDrafts] = useState(() => initialDrafts(data))
  const [added, setAdded] = useState<AddedDraft[]>([])
  const [description, setDescription] = useState('')
  const [impact, setImpact] = useState('')
  const [error, setError] = useState<string>()
  const customer = data.audience === 'CUSTOMER'
  // The posting's hint and whether code may be named, as the Change Requests view gives them to both sides (R90): a Job
  // that has repositories names code, with or without a linked one (Story 26.7); one that started with none never does.
  const source = { hint: data.wantedObjects, codeAllowed: data.codeAllowed }
  const items = Object.entries(dates)
    .filter(([, date]) => date !== '')
    .map(([milestoneId, newDueOn]) => ({ milestoneId, newDueOn }))
  const changes = changesOf(data, scope, drafts, added)
  const changed = Object.keys(changes).length > 0
  const notReady = unfinished(data, scope, drafts, added)
  const missing = [
    ...(items.length === 0 && !changed && notReady.length === 0 ? [t('screen.changeRequest.missing.change')] : []),
    ...notReady,
    ...(objectsMissing(data, drafts, added) ? [t('screen.changeRequest.missing.objects')] : []),
    ...((customer ? description : impact).trim() === ''
      ? [t(customer ? 'screen.changeRequest.missing.description' : 'screen.changeRequest.missing.impact')]
      : []),
  ]
  const update = (milestoneId: string, change: (draft: MilestoneDraft) => MilestoneDraft) =>
    setDrafts((current) => {
      const draft = current[milestoneId]
      return draft ? { ...current, [milestoneId]: change(draft) } : current
    })
  const send = () => {
    setError(undefined)
    // Told from the promise: the sent request takes this form off the section before the command settles, and
    // TanStack then skips the callbacks handed to `mutate`. The form must still be closed, or it would come back
    // unasked when the request ends.
    void command
      .mutateAsync({
        action: 'propose',
        body: {
          items,
          version: data.version,
          ...changes,
          ...(customer ? { description: description.trim() } : { impact: impact.trim() }),
        },
      })
      .then(
        (sent) => {
          // A Self-mentored Job's request that only moves due dates later is in force at once: nothing is left open.
          toasts.success(t(data.selfMentored && !sent.open ? 'screen.changeRequest.self.appliedToast' : 'screen.changeRequest.sent'))
          onDone()
        },
        (failed: unknown) => setError(failure(failed)),
      )
  }
  return (
    <fieldset className="flex min-w-0 flex-col gap-3 rounded-md border border-border bg-background p-3 text-body-sm">
      <legend className="px-1 text-label">{t('screen.changeRequest.propose')}</legend>
      <label htmlFor={`${ids}-scope`} className="text-label">
        {t('screen.changeRequest.full.scope')}
      </label>
      <textarea
        id={`${ids}-scope`}
        value={scope}
        maxLength={4000}
        onChange={(event) => setScope(event.target.value)}
        className={cn(inputClass, 'min-h-18')}
      />
      <ul className="flex flex-col gap-3">
        {data.milestones.map((milestone) => {
          const draft = drafts[milestone.id]
          return (
            <li key={milestone.id} className="flex flex-col gap-2 rounded-md border border-border p-3">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="flex min-w-0 flex-col wrap-anywhere">
                  <span className="text-label">
                    {t('screen.changeRequest.milestone', { n: milestone.number, title: milestone.title })}
                  </span>
                  <span className="text-caption text-muted-foreground">
                    {t('screen.changeRequest.currentDue', { date: due(milestone.dueOn) })}
                  </span>
                </span>
                {milestone.changeable ? (
                  <div className="flex flex-col items-end gap-1">
                    <label htmlFor={`${ids}-${milestone.id}`} className="flex items-center gap-2">
                      <span className="text-label">{t('screen.changeRequest.newDue')}</span>
                      <input
                        id={`${ids}-${milestone.id}`}
                        type="date"
                        value={dates[milestone.id] ?? ''}
                        onChange={(event) => setDates((current) => ({ ...current, [milestone.id]: event.target.value }))}
                        className={cn(inputClass, 'w-44')}
                        aria-label={`${t('screen.changeRequest.newDue')} ${milestone.number}`}
                        aria-describedby={dates[milestone.id] ? `${ids}-${milestone.id}-shown` : undefined}
                      />
                    </label>
                    {/* The browser writes the field in its own language's order; this line says the date day first. */}
                    {dates[milestone.id] && (
                      <span id={`${ids}-${milestone.id}-shown`} className="text-caption text-muted-foreground">
                        {t('screen.agreement.due', { date: formatCalendarDate(dates[milestone.id]) })}
                      </span>
                    )}
                  </div>
                ) : (
                  <span className="text-caption text-muted-foreground">{t('screen.changeRequest.final')}</span>
                )}
              </div>
              {milestone.changeable && draft && (
                <details className="flex flex-col gap-2">
                  <summary className="cursor-pointer text-label text-primary">{t('screen.changeRequest.full.more')}</summary>
                  <div className="mt-2 flex flex-col gap-2">
                    <label className="flex flex-col gap-1">
                      <span className="text-label">{t('screen.changeRequest.full.title', { n: milestone.number })}</span>
                      <input
                        value={draft.title}
                        maxLength={120}
                        onChange={(event) => update(milestone.id, (current) => ({ ...current, title: event.target.value }))}
                        className={inputClass}
                      />
                    </label>
                    <label className="flex flex-col gap-1">
                      <span className="text-label">{t('screen.changeRequest.full.price', { n: milestone.number })}</span>
                      <input
                        inputMode="numeric"
                        value={groupDigits(draft.price)}
                        onChange={(event) =>
                          update(milestone.id, (current) => ({ ...current, price: event.target.value.replace(/[^0-9]/g, '') }))
                        }
                        className={inputClass}
                      />
                      {milestone.held && <HeldPriceNote milestone={milestone} price={whole(draft.price)} />}
                    </label>
                    <label className="flex items-center gap-2">
                      <input
                        type="checkbox"
                        checked={draft.remove}
                        onChange={(event) => update(milestone.id, (current) => ({ ...current, remove: event.target.checked }))}
                      />
                      {t(milestone.held ? 'screen.changeRequest.full.removeHeld' : 'screen.changeRequest.full.remove', {
                        n: milestone.number,
                      })}
                    </label>
                    {!draft.remove &&
                      (objectsChangeable(milestone) ? (
                        <ObjectsChooser
                          value={draft.objects}
                          onChange={(objects) => update(milestone.id, (current) => ({ ...current, objects }))}
                          legend={t('screen.changeRequest.full.objects', { n: milestone.number })}
                          codeAllowed={source.codeAllowed}
                          assessment={data.assessment}
                        />
                      ) : (
                        <p className="text-caption text-muted-foreground">
                          {milestone.objects && milestone.objects.length > 0 && (
                            <>{t('screen.agreement.delivers', { list: objectNames(milestone.objects) })} · </>
                          )}
                          {t('screen.changeRequest.full.objectsFixed')}
                        </p>
                      ))}
                    {!draft.remove && (
                      <div className="flex flex-col gap-2">
                        <span className="text-label">{t('screen.changeRequest.full.criteria')}</span>
                        {milestone.criteria.map((criterion, index) => {
                          const edit = draft.criteria[criterion.id]
                          return (
                            edit && (
                              <div key={criterion.id} className="flex flex-col gap-1 rounded-md bg-muted p-2">
                                <label className="flex flex-col gap-1">
                                  <span className="text-label">
                                    {t('screen.changeRequest.full.criterion', { n: milestone.number, m: index + 1 })}
                                  </span>
                                  <textarea
                                    rows={2}
                                    value={edit.statement}
                                    maxLength={500}
                                    disabled={edit.remove}
                                    onChange={(event) => {
                                      // One line of text, shown whole: a line break becomes a space.
                                      const statement = event.target.value.replace(/[\r\n]+/g, ' ')
                                      update(milestone.id, (current) => ({
                                        ...current,
                                        criteria: { ...current.criteria, [criterion.id]: { ...edit, statement } },
                                      }))
                                    }}
                                    className={cn(inputClass, 'field-sizing-content max-h-40')}
                                  />
                                </label>
                                <label className="flex flex-col gap-1">
                                  <span className="text-label">{t('screen.changeRequest.full.steps')}</span>
                                  <textarea
                                    value={edit.steps}
                                    maxLength={2000}
                                    disabled={edit.remove}
                                    onChange={(event) =>
                                      update(milestone.id, (current) => ({
                                        ...current,
                                        criteria: { ...current.criteria, [criterion.id]: { ...edit, steps: event.target.value } },
                                      }))
                                    }
                                    className={cn(inputClass, 'min-h-14')}
                                  />
                                </label>
                                <label className="flex items-center gap-2 text-caption">
                                  <input
                                    type="checkbox"
                                    checked={edit.remove}
                                    onChange={(event) =>
                                      update(milestone.id, (current) => ({
                                        ...current,
                                        criteria: { ...current.criteria, [criterion.id]: { ...edit, remove: event.target.checked } },
                                      }))
                                    }
                                  />
                                  {t('screen.changeRequest.full.removeCriterion', { n: milestone.number, m: index + 1 })}
                                </label>
                              </div>
                            )
                          )
                        })}
                        {draft.added.map((criterion) => (
                          <NewCriterionFields
                            key={criterion.key}
                            criterion={criterion}
                            label={t('screen.changeRequest.full.newCriterion', { n: milestone.number })}
                            onChange={(next) =>
                              update(milestone.id, (current) => ({
                                ...current,
                                added: current.added.map((found) => (found.key === criterion.key ? next : found)),
                              }))
                            }
                          />
                        ))}
                        <div>
                          <Button
                            type="button"
                            size="compact"
                            variant="secondary"
                            onClick={() =>
                              update(milestone.id, (current) => ({
                                ...current,
                                added: [...current.added, { key: nextKey(), statement: '', steps: '' }],
                              }))
                            }
                          >
                            {t('screen.changeRequest.full.addCriterion')}
                          </Button>
                        </div>
                      </div>
                    )}
                  </div>
                </details>
              )}
            </li>
          )
        })}
        {added.map((milestone, index) => (
          <li key={milestone.key} className="flex flex-col gap-2 rounded-md border border-primary p-3">
            <span className="text-label">{t('screen.changeRequest.full.newMilestone', { n: data.milestones.length + index + 1 })}</span>
            {(
              [
                ['title', 'screen.changeRequest.full.newTitle', 'text'],
                ['price', 'screen.changeRequest.full.newPrice', 'numeric'],
                ['dueOn', 'screen.changeRequest.full.newDue', 'date'],
                ['rounds', 'screen.changeRequest.full.newRounds', 'numeric'],
              ] as const
            ).map(([field, label, kind]) => (
              <div key={field} className="flex flex-col gap-1">
                <label className="flex flex-col gap-1">
                  <span className="text-label">{t(label)}</span>
                  <input
                    type={kind === 'date' ? 'date' : 'text'}
                    inputMode={kind === 'numeric' ? 'numeric' : undefined}
                    value={field === 'price' ? groupDigits(milestone.price) : milestone[field]}
                    aria-describedby={kind === 'date' && milestone.dueOn ? `${ids}-${milestone.key}-shown` : undefined}
                    onChange={(event) =>
                      setAdded((current) =>
                        current.map((found) =>
                          found.key === milestone.key
                            ? { ...found, [field]: kind === 'numeric' ? event.target.value.replace(/[^0-9]/g, '') : event.target.value }
                            : found,
                        ),
                      )
                    }
                    className={inputClass}
                  />
                </label>
                {kind === 'date' && milestone.dueOn && (
                  <span id={`${ids}-${milestone.key}-shown`} className="text-caption text-muted-foreground">
                    {t('screen.agreement.due', { date: formatCalendarDate(milestone.dueOn) })}
                  </span>
                )}
              </div>
            ))}
            <ObjectsChooser
              value={milestone.objects}
              onChange={(objects) =>
                setAdded((current) => current.map((found) => (found.key === milestone.key ? { ...found, objects } : found)))
              }
              legend={t('screen.changeRequest.full.newObjects', { n: data.milestones.length + index + 1 })}
              codeAllowed={source.codeAllowed}
              assessment={data.assessment}
            />
            {milestone.criteria.map((criterion) => (
              <NewCriterionFields
                key={criterion.key}
                criterion={criterion}
                label={t('screen.changeRequest.full.newCriterion', { n: data.milestones.length + index + 1 })}
                onChange={(next) =>
                  setAdded((current) =>
                    current.map((found) =>
                      found.key === milestone.key
                        ? { ...found, criteria: found.criteria.map((old) => (old.key === criterion.key ? next : old)) }
                        : found,
                    ),
                  )
                }
              />
            ))}
            <div className="flex flex-wrap gap-2">
              <Button
                type="button"
                size="compact"
                variant="secondary"
                onClick={() =>
                  setAdded((current) =>
                    current.map((found) =>
                      found.key === milestone.key
                        ? { ...found, criteria: [...found.criteria, { key: nextKey(), statement: '', steps: '' }] }
                        : found,
                    ),
                  )
                }
              >
                {t('screen.changeRequest.full.addCriterion')}
              </Button>
              <Button
                type="button"
                size="compact"
                variant="ghost"
                onClick={() => setAdded((current) => current.filter((found) => found.key !== milestone.key))}
              >
                {t('screen.changeRequest.full.dropMilestone')}
              </Button>
            </div>
          </li>
        ))}
      </ul>
      <div>
        <Button
          type="button"
          size="compact"
          variant="secondary"
          onClick={() =>
            setAdded((current) => [
              ...current,
              {
                key: nextKey(),
                title: '',
                price: '',
                dueOn: '',
                rounds: '2',
                // An Assessment's added Milestone hands over a report link too (R90).
                objects: data.assessment ? ['LINK'] : startingObjects(source.hint, source.codeAllowed, source.codeAllowed),
                criteria: [{ key: nextKey(), statement: '', steps: '' }],
              },
            ])
          }
        >
          {t('screen.changeRequest.full.addMilestone')}
        </Button>
      </div>
      {!customer && <p className="text-caption text-muted-foreground">{t('screen.changeRequest.full.noShares')}</p>}
      <label htmlFor={`${ids}-text`} className="text-label">
        {t(customer ? 'screen.changeRequest.description' : 'screen.changeRequest.impact')}
      </label>
      <textarea
        id={`${ids}-text`}
        value={customer ? description : impact}
        maxLength={customer ? 2000 : 1000}
        onChange={(event) => (customer ? setDescription(event.target.value) : setImpact(event.target.value))}
        className={cn(inputClass, 'min-h-18')}
      />
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      <div className="flex flex-wrap justify-end gap-3">
        <Button type="button" variant="ghost" onClick={onDone}>
          {t('screen.changeRequest.cancel')}
        </Button>
        <Button
          type="button"
          disabled={missing.length > 0 || command.isPending}
          aria-describedby={`${ids}-why`}
          onClick={send}
        >
          {t('screen.changeRequest.send')}
        </Button>
      </div>
      {/* The line keeps its height once the request can be sent, so the buttons above it stay put. */}
      <p id={`${ids}-why`} className="min-h-4.5 text-right text-caption wrap-anywhere text-muted-foreground">
        {missing.length > 0 && t('screen.changeRequest.missing.lead', { list: missing.join('; ') })}
      </p>
    </fieldset>
  )
}

/** A Held Milestone's new price: a rise waits for the top-up, a cut is refunded when the Milestone ends. */
function HeldPriceNote({ milestone, price }: { milestone: ChangeRequests['milestones'][number]; price: number | undefined }) {
  const before = milestone.priceVnd ?? 0
  if (price === undefined || price === before) {
    return <span className="text-caption text-muted-foreground">{t('screen.changeRequest.full.heldPrice')}</span>
  }
  const key = price > before ? 'screen.changeRequest.full.rise' : 'screen.changeRequest.full.cut'
  return (
    <span className="text-caption">
      {t(key, { n: milestone.number, price: formatVnd(price), amount: formatVnd(Math.abs(price - before)) })}
    </span>
  )
}

function NewCriterionFields({
  criterion,
  label,
  onChange,
}: {
  criterion: NewCriterionDraft
  label: string
  onChange: (next: NewCriterionDraft) => void
}) {
  return (
    <div className="flex flex-col gap-1 rounded-md bg-primary-soft p-2">
      <label className="flex flex-col gap-1">
        <span className="text-label">{label}</span>
        <textarea
          rows={2}
          value={criterion.statement}
          maxLength={500}
          onChange={(event) => onChange({ ...criterion, statement: event.target.value.replace(/[\r\n]+/g, ' ') })}
          className={cn(inputClass, 'field-sizing-content max-h-40')}
        />
      </label>
      <label className="flex flex-col gap-1">
        <span className="text-label">{t('screen.changeRequest.full.steps')}</span>
        <textarea
          value={criterion.steps}
          maxLength={2000}
          onChange={(event) => onChange({ ...criterion, steps: event.target.value })}
          className={cn(inputClass, 'min-h-14')}
        />
      </label>
    </div>
  )
}

function Versions({ jobId }: { jobId: string }) {
  const versions = useConfirmedVersions(jobId)
  if (!versions.data || versions.data.versions.length < 2) {
    return null
  }
  const newest = Math.max(...versions.data.versions.map((version) => version.versionNo))
  return (
    <div className="flex flex-col gap-2">
      <h3 className="text-label font-semibold">{t('screen.changeRequest.versions')}</h3>
      <ul className="flex flex-col gap-2">
        {versions.data.versions.map((version) => (
          <li key={version.versionNo} className="rounded-md bg-muted px-3 py-1 text-body-sm">
            <details open={version.versionNo === newest}>
              <summary className="min-h-tap-min cursor-pointer content-center text-label md:min-h-control-compact">
                {t('screen.changeRequest.version', { n: version.versionNo, date: formatDayMonthTime(version.confirmedAt) })}
              </summary>
              <div className="flex flex-col gap-0.5 pb-2 wrap-anywhere">
                <span className="text-caption whitespace-pre-line">{version.scope}</span>
                {version.milestones.map((milestone, index) => (
                  <span key={milestone.id} className="text-caption">
                    {t('screen.changeRequest.milestone', { n: index + 1, title: milestone.title })}: {due(milestone.dueOn)}
                    {milestone.priceVnd != null && (
                      <>
                        {` · ${formatVnd(milestone.priceVnd)}`} <TestTag />
                      </>
                    )}
                    {milestone.criteria.length > 0 ? ` · ${t('screen.changeRequest.full.criteriaCount', { n: milestone.criteria.length })}` : ''}
                    {milestone.objects && milestone.objects.length > 0
                      ? ` · ${t('screen.agreement.delivers', { list: objectNames(milestone.objects, ', ') })}`
                      : ''}
                  </span>
                ))}
              </div>
            </details>
          </li>
        ))}
      </ul>
    </div>
  )
}
