import { useId, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { useToasts } from '@/components/toasts'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { Button } from '@/components/ui/button'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { useFollowUpCommand, useFollowUps, type FollowUp, type FollowUps } from './followUpApi'
import { followUpProblem } from './followUpProblem'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

const JOB_TYPES = [
  'BUG_FIX',
  'NEW_FEATURE',
  'MODIFICATION',
  'IMPROVEMENT',
  'SECURITY_TESTING',
  'DEPLOYMENT_OPERATIONS',
  'DOCUMENTATION',
  'ASSESSMENT',
] as const

/**
 * JOB-1's "Công việc tiếp theo" (FR-11, UX-DR16): once the Assessment Job's handover is accepted the
 * Mentor drafts follow-up Jobs, each naming in their own words the recommendation it follows, and sends
 * them all to the Customer; the Customer opens each as a Draft Job Post in CUS-6, where only their own
 * "Đăng tin" publishes it, or skips it. vibefix keeps no documents (Story 24.1), so the citation is the
 * Mentor's own sentence. In a Self-mentored Job (AD-47) the Customer is the Mentor: they draft the follow-ups
 * themselves, and submitting turns each into a Draft Job Post of theirs at once, so nothing is opened or skipped
 * afterwards.
 */
export function FollowUpSection({ jobId }: { jobId: string }) {
  const followUps = useFollowUps(jobId)
  const data = followUps.data
  // An auxiliary part of the overview: nothing while loading, when the read fails, or with nothing to do.
  if (!data || (drafts(data) ? !data.available : data.followUps.length === 0)) {
    return null
  }
  return <Content jobId={jobId} data={data} />
}

/** Who drafts: the Mentor, or the Customer of a Self-mentored Job. */
function drafts(data: FollowUps): boolean {
  return data.audience === 'MENTOR' || data.selfMentored
}

function Content({ jobId, data }: { jobId: string; data: FollowUps }) {
  const ids = useId()
  return (
    <Card as="section" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3">
      <h2 id={`${ids}-title`} className="text-h3">
        {t('screen.followUps.heading')}
      </h2>
      {drafts(data) ? <MentorPart jobId={jobId} data={data} /> : <CustomerPart jobId={jobId} data={data} />}
    </Card>
  )
}

function typesText(types: string[]): string {
  return types.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(' · ')
}

function MentorPart({ jobId, data }: { jobId: string; data: FollowUps }) {
  const toasts = useToasts()
  const command = useFollowUpCommand(jobId)
  const [editing, setEditing] = useState<FollowUp | 'new'>()
  const [error, setError] = useState<string>()
  const [asking, setAsking] = useState(false)
  // The Customer who mentors: their submit makes Drafts of their own, so it asks first.
  const alone = data.audience !== 'MENTOR'
  const run = (action: Parameters<typeof command.mutate>[0], success?: MessageKey) => {
    setError(undefined)
    command.mutate(action, {
      onSuccess: () => {
        setEditing(undefined)
        setAsking(false)
        if (success) {
          toasts.success(t(success))
        }
      },
      onError: (failure) => {
        setAsking(false)
        setError(followUpProblem(failure))
      },
    })
  }
  const lead = alone
    ? data.submitted
      ? 'screen.followUps.selfSent'
      : 'screen.followUps.selfLead'
    : data.submitted
      ? 'screen.followUps.sent'
      : 'screen.followUps.mentorLead'
  return (
    <>
      <p className="text-body-sm">{t(lead)}</p>
      {data.followUps.length === 0 && !editing && (
        <p className="text-body-sm text-muted-foreground">{t('screen.followUps.none')}</p>
      )}
      <ul className="flex flex-col gap-2">
        {data.followUps.map((followUp) => (
          <li key={followUp.id} className="flex flex-col gap-1 rounded-md border border-border bg-background p-3 text-body-sm">
            <FollowUpSummary followUp={followUp} />
            <FollowUpOutcome followUp={followUp} />
            {!data.submitted && (
              <div className="flex flex-wrap justify-end gap-2">
                <Button type="button" variant="ghost" size="compact" onClick={() => setEditing(followUp)}>
                  {t('screen.followUps.edit')}
                </Button>
                <Button
                  type="button"
                  variant="ghost"
                  size="compact"
                  disabled={command.isPending}
                  onClick={() => run({ action: 'delete', followUpId: followUp.id })}
                >
                  {t('screen.followUps.remove')}
                </Button>
              </div>
            )}
          </li>
        ))}
      </ul>
      {editing && (
        <DraftForm
          key={editing === 'new' ? 'new' : editing.id}
          data={data}
          followUp={editing === 'new' ? undefined : editing}
          pending={command.isPending}
          onCancel={() => setEditing(undefined)}
          onSave={(content) =>
            run(editing === 'new' ? { action: 'create', content } : { action: 'update', followUpId: editing.id, content })
          }
        />
      )}
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      {!data.submitted && !editing && (
        <div className="flex flex-wrap justify-end gap-3">
          <Button type="button" variant="secondary" onClick={() => setEditing('new')}>
            {t('screen.followUps.add')}
          </Button>
          <Button
            type="button"
            disabled={data.followUps.length === 0 || command.isPending}
            onClick={() => (alone ? setAsking(true) : run({ action: 'submit' }, 'screen.followUps.submitted'))}
          >
            {t(alone ? 'screen.followUps.selfSubmit' : 'screen.followUps.submit')}
          </Button>
        </div>
      )}
      {alone && (
        <ConfirmDialog
          open={asking}
          title={t('screen.followUps.selfConfirmTitle')}
          body={t('screen.followUps.selfConfirmBody')}
          confirmLabel={t('screen.followUps.selfSubmit')}
          pending={command.isPending}
          onClose={() => setAsking(false)}
          onConfirm={() => run({ action: 'submit' }, 'screen.followUps.selfSubmitted')}
        />
      )}
    </>
  )
}

type DraftContent = {
  recommendationText: string
  title: string
  jobTypes: string[]
  skillIds: string[]
  scope: string
  criteria: string[]
  effortDays: number
}

function DraftForm({
  data,
  followUp,
  pending,
  onCancel,
  onSave,
}: {
  data: FollowUps
  followUp?: FollowUp
  pending: boolean
  onCancel: () => void
  onSave: (content: DraftContent) => void
}) {
  const ids = useId()
  const [recommendation, setRecommendation] = useState(followUp?.recommendationText ?? '')
  const [title, setTitle] = useState(followUp?.title ?? '')
  const [types, setTypes] = useState<string[]>(followUp?.jobTypes ?? [])
  const [scope, setScope] = useState(followUp?.scope ?? '')
  const [criteria, setCriteria] = useState((followUp?.criteria ?? []).join('\n'))
  const [effort, setEffort] = useState(String(followUp?.effortDays ?? ''))
  const lines = criteria
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line !== '')
  const days = Number(effort)
  const daysInRange = Number.isInteger(days) && days >= 1 && days <= 365
  // The limits are said under their fields; an error shows only once the field holds something.
  const criteriaError =
    lines.length > 10
      ? t('screen.followUps.criteriaTooMany')
      : lines.some((line) => line.length > 300)
        ? t('screen.followUps.criteriaTooLong')
        : undefined
  const effortError = effort !== '' && !daysInRange ? t('screen.followUps.effortOutOfRange') : undefined
  const criteriaHelper = t('screen.followUps.criteriaHelper')
  const effortHelper = t('screen.followUps.effortHelper')
  const ready =
    recommendation.trim() !== '' &&
    recommendation.trim().length <= 500 &&
    title.trim() !== '' &&
    types.length > 0 &&
    scope.trim() !== '' &&
    lines.length > 0 &&
    criteriaError === undefined &&
    daysInRange
  const toggle = (type: string) =>
    setTypes((current) => (current.includes(type) ? current.filter((found) => found !== type) : [...current, type]))
  return (
    <fieldset className="flex flex-col gap-2 rounded-md border border-border bg-background p-3 text-body-sm">
      <legend className="px-1 text-label">
        {followUp ? t('screen.followUps.edit') : t('screen.followUps.add')}
      </legend>
      <label htmlFor={`${ids}-recommendation`} className="text-label">
        {t('screen.followUps.recommendationLabel')}
      </label>
      <input
        id={`${ids}-recommendation`}
        value={recommendation}
        maxLength={500}
        onChange={(event) => setRecommendation(event.target.value)}
        className={inputClass}
      />
      <label htmlFor={`${ids}-title`} className="text-label">
        {t('screen.followUps.title')}
      </label>
      <input
        id={`${ids}-title`}
        value={title}
        maxLength={120}
        onChange={(event) => setTitle(event.target.value)}
        className={inputClass}
      />
      <fieldset aria-describedby={`${ids}-types-helper`} className="flex flex-col gap-1">
        <legend className="text-label">{t('screen.followUps.jobTypes')}</legend>
        <p id={`${ids}-types-helper`} className="text-caption text-muted-foreground">
          {t('screen.followUps.jobTypesHelper')}
        </p>
        <div className="flex flex-wrap gap-x-4">
          {JOB_TYPES.map((type) => (
            <label key={type} className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
              <input type="checkbox" className="size-4" checked={types.includes(type)} onChange={() => toggle(type)} />
              {t(`term.jobType${type}.label` as MessageKey)}
            </label>
          ))}
        </div>
      </fieldset>
      <label htmlFor={`${ids}-scope`} className="text-label">
        {t('screen.followUps.scope')}
      </label>
      <textarea
        id={`${ids}-scope`}
        value={scope}
        maxLength={2000}
        onChange={(event) => setScope(event.target.value)}
        className={cn(inputClass, 'min-h-18')}
      />
      <FormField
        id={`${ids}-criteria`}
        label={t('screen.followUps.criteria')}
        helper={criteriaHelper}
        error={criteriaError}
      >
        <textarea
          {...fieldProps(`${ids}-criteria`, criteriaError, criteriaHelper)}
          value={criteria}
          onChange={(event) => setCriteria(event.target.value)}
          className={cn(inputClass, 'min-h-18')}
        />
      </FormField>
      <FormField id={`${ids}-effort`} label={t('screen.followUps.effort')} helper={effortHelper} error={effortError}>
        <input
          {...fieldProps(`${ids}-effort`, effortError, effortHelper)}
          type="number"
          min={1}
          max={365}
          value={effort}
          onChange={(event) => setEffort(event.target.value)}
          className={cn(inputClass, 'w-32')}
        />
      </FormField>
      <div className="flex flex-wrap justify-end gap-3">
        <Button type="button" variant="ghost" onClick={onCancel}>
          {t('screen.followUps.cancel')}
        </Button>
        <Button
          type="button"
          disabled={!ready || pending}
          onClick={() =>
            onSave({
              recommendationText: recommendation.trim(),
              title: title.trim(),
              jobTypes: types,
              skillIds: followUp?.skillIds ?? data.skillIds,
              scope: scope.trim(),
              criteria: lines,
              effortDays: days,
            })
          }
        >
          {t('screen.followUps.save')}
        </Button>
      </div>
    </fieldset>
  )
}

function FollowUpSummary({ followUp }: { followUp: FollowUp }) {
  return (
    <>
      <p className="text-label font-semibold wrap-anywhere">{followUp.title}</p>
      <p className="text-caption text-muted-foreground wrap-anywhere">
        {[typesText(followUp.jobTypes), t('screen.followUps.effortDays', { n: followUp.effortDays })].join(' · ')}
      </p>
      {/* Whole, on its own line: nowhere else does the Customer read it before deciding. */}
      <p className="text-caption text-muted-foreground wrap-anywhere">{followUp.recommendationText}</p>
      <details>
        <summary className="min-h-tap-min cursor-pointer text-label md:min-h-control-compact">
          {t('screen.followUps.scopeAndCriteria')}
        </summary>
        <p className="wrap-anywhere whitespace-pre-line">{followUp.scope}</p>
        <ul className="mt-1 list-disc pl-5">
          {followUp.criteria.map((line, index) => (
            <li key={index} className="wrap-anywhere">
              {line}
            </li>
          ))}
        </ul>
      </details>
    </>
  )
}

/**
 * What became of a follow-up, the same in the Mentor's list and the Customer's: opened, with where its Draft Job Post
 * is (CUS-6), the same destination "Mở để đăng tin" goes to, or skipped. One still waiting says nothing here: the
 * list's lead already does.
 */
function FollowUpOutcome({ followUp }: { followUp: FollowUp }) {
  if (followUp.status === 'DISCARDED') {
    return <StatusBadge tone="neutral">{t('screen.followUps.discarded')}</StatusBadge>
  }
  if (followUp.status !== 'OPENED') {
    return null
  }
  return (
    <div className="flex flex-wrap items-center gap-2">
      <StatusBadge tone="done">{t('screen.followUps.opened')}</StatusBadge>
      {followUp.draftJobId && (
        <Link
          to={`/cong-viec/${followUp.draftJobId}`}
          className="text-caption text-primary underline-offset-4 hover:underline"
        >
          {t('screen.followUps.openDraft')}
        </Link>
      )}
    </div>
  )
}

function CustomerPart({ jobId, data }: { jobId: string; data: FollowUps }) {
  const navigate = useNavigate()
  const command = useFollowUpCommand(jobId)
  const [error, setError] = useState<string>()
  // Opening runs CUS-6's save, so its refusals carry job's reasons.
  const fail = (failure: Error) => {
    const reason = failure instanceof ApiError ? failure.problem.reason : undefined
    const module = reason === 'ASSESSMENT_ALONE' ? 'job' : 'delivery'
    setError(problemMessage(failure, { module }).text)
  }
  return (
    <>
      <p className="text-body-sm">{t('screen.followUps.customerLead')}</p>
      <ul className="flex flex-col gap-2">
        {data.followUps.map((followUp) => (
          <li key={followUp.id} className="flex flex-col gap-1 rounded-md border border-border bg-background p-3 text-body-sm">
            <FollowUpSummary followUp={followUp} />
            {followUp.status === 'SUBMITTED' && (
              <div className="flex flex-wrap justify-end gap-3">
                <Button
                  type="button"
                  variant="ghost"
                  disabled={command.isPending}
                  onClick={() => command.mutate({ action: 'discard', followUpId: followUp.id }, { onError: fail })}
                >
                  {t('screen.followUps.discard')}
                </Button>
                <Button
                  type="button"
                  variant="secondary"
                  disabled={command.isPending}
                  onClick={() =>
                    command.mutate(
                      { action: 'open', followUpId: followUp.id },
                      {
                        onSuccess: (result) => {
                          if (result && 'draftJobId' in result) {
                            void navigate(`/cong-viec/${result.draftJobId}`)
                          }
                        },
                        onError: fail,
                      },
                    )
                  }
                >
                  {t('screen.followUps.open')}
                </Button>
              </div>
            )}
            <FollowUpOutcome followUp={followUp} />
          </li>
        ))}
      </ul>
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
    </>
  )
}
