import { Plus, Trash2 } from 'lucide-react'
import { useId, useState, type ReactNode } from 'react'
import { Link, Navigate, useParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { SkillPicker } from '@/components/SkillPicker'
import { useToasts } from '@/components/toasts'
import { Alert, type AlertTone } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { hasChat } from '@/features/chat/chatApi'
import { useMentorCrew } from '@/features/crew/crewApi'
import { CrewHeaderLine, MentorCrewSection } from '@/features/crew/MentorCrew'
import { ByJobRole } from '@/features/job/ByJobRole'
import { JobHeader } from '@/features/job/JobHeader'
import { jobMeta } from '@/features/job/jobMeta'
import { isRecruiting } from '@/features/job/jobState'
import { MentorJobTabs } from '@/features/matching/MentorJobTabs'
import { useMentorJob } from '@/features/matching/mentorJobApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { ApiError } from '@/lib/apiClient'
import { formatCalendarDate, formatDayMonthTime } from '@/lib/dates'
import { formatVnd, groupDigits } from '@/lib/money'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { TestTag } from '@/components/TestTag'
import { CodeRights, DueRulesNote, RepositoryLine } from './AgreementContent'
import {
  useConfirmAgreement,
  useMentorAgreement,
  useSaveAgreement,
  useShareAgreement,
  type AgreementContent,
  type AgreementDraft,
} from './agreementApi'
import {
  digits,
  orderedObjects,
  problemsOf,
  startingObjects,
  technicalOnly,
  type DraftAccess,
  type DraftMilestone,
  type DraftProblem,
} from './agreementChecks'
import { CrewAgreement } from './CrewAgreement'
import { CustomerAgreement, FreezeCommitment } from './CustomerAgreement'
import { ChangeRequestSection } from './ChangeRequestSection'
import { ExternalAccessSection } from './ExternalAccessSection'
import { confirmFailed } from './confirmText'
import { ConfirmCard, ConfirmedView, CustomerFeedback } from './MentorReview'
import { ObjectsChooser } from './ObjectsChooser'
import { inOrder } from './reviewTargets'
import { Page } from '@/components/ui/page'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { Card } from '@/components/ui/card'

/**
 * JOB-6 "Thỏa thuận" (`/cong-viec/{jobId}/thoa-thuan`, FR-16, FR-17, FR-75, AD-29, UX-DR34, UX-DR60):
 * the Mentor drafts and shares the Agreement with the Customer's comments in view, sees the Crew who signed below the
 * editor (recruited on JOB-9, Story 21.5), and confirms once the Customer approved, with no Crew condition (R7); the
 * Customer reviews the shared versions (`CustomerAgreement`); a picked applicant and an active Crew member read it
 * (`CrewAgreement`, Story 25.1b). The caller's role in the Job picks which (Story 20.6). The Customer of a
 * Self-mentored Job drafts in the same editor and confirms alone, in one step (UX-DR124, Story 25.3).
 */
export function AgreementPage() {
  const { jobId = '' } = useParams()
  return (
    <ByJobRole
      jobId={jobId || undefined}
      customer={() => <CustomerAgreement key={jobId} jobId={jobId} />}
      mentor={() => <MentorAgreement jobId={jobId} />}
      // The Customer of a Self-mentored Job drafts the Agreement: the Mentor's side.
      customerMentor={() => <MentorAgreement jobId={jobId} />}
      // A member who left reads the Agreement no more (AD-41): the API answers not-found, so nothing is asked.
      crew={(role) =>
        role.crewKind === 'FORMER' ? <NotFoundScreen /> : <CrewAgreement key={jobId} jobId={jobId} kind={role.crewKind} />
      }
    />
  )
}

function Frame({ children }: { children: ReactNode }) {
  return (
    <Page>
      {children}
    </Page>
  )
}

function MentorAgreement({ jobId }: { jobId: string }) {
  const job = useMentorJob(jobId)
  const draft = useMentorAgreement(jobId)
  const crew = useMentorCrew(jobId)
  // The one-step confirmation's N-6, dialog and request are kept here, since a save loads the editor again.
  const [freeze, setFreeze] = useState(false)
  const [asking, setAsking] = useState(false)
  const confirm = useConfirmAgreement(jobId)
  const alone = draft.data?.selfMentored === true
  usePageTitle(job.data ? t('screen.agreement.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  // A Cancelled Job keeps its confirmed Agreement, to read only (UX-DR17). A draft never confirmed has nothing to show,
  // and is never opened for editing or confirming.
  const cancelled = job.data?.state === 'CANCELLED'
  // J9 and J10 release every Crew row: an ended Job says who the confirmed version named, not that nobody signed.
  const ended = cancelled || job.data?.state === 'CLOSED'
  if (job.data && (cancelled ? !job.data.agreementConfirmed : !hasChat(job.data.state))) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Frame>
      <RegionState query={job} skeleton={<Skeleton className="h-44 w-full" />}>
        {job.data && (
          <JobHeader
            title={job.data.title}
            state={job.data.state}
            meta={jobMeta(job.data)}
            status={crew.data && !(ended && crew.data.members.length === 0) && <CrewHeaderLine crew={crew.data} />}
          >
            <MentorJobTabs
              jobId={job.data.id}
              state={job.data.state}
              current="agreement"
              payment={job.data.agreementConfirmed}
            />
          </JobHeader>
        )}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state}>
        {/* The confirmed Agreement is read, so it keeps one reading width; the editor takes the whole column. */}
        <div className={cn('flex w-full flex-col gap-6', draft.data?.confirmed && 'max-w-reading-max')}>
          <RegionState query={draft} skeleton={<Skeleton className="h-96 w-full" />}>
            {draft.data &&
              (draft.data.confirmed ? (
                <ConfirmedView confirmed={draft.data.confirmed} reworkDays={draft.data.reworkDays} alone={alone} />
              ) : cancelled ? null : (
                <Editor
                  key={draft.data.revision}
                  jobId={jobId}
                  draft={draft.data}
                  alone={
                    alone
                      ? {
                          // The mode is the draft's own word, so the editor never shows a normal Job's "Gửi cho khách
                          // hàng" while the Job and its Crew are still loading; the confirmation waits for both.
                          versions:
                            job.data && crew.data ? { version: job.data.version, crewVersion: crew.data.crewVersion } : undefined,
                          freeze,
                          onFreeze: setFreeze,
                          asking,
                          onAsking: setAsking,
                          confirming: confirm.isPending,
                          confirm: confirm.mutateAsync,
                        }
                      : undefined
                  }
                />
              ))}
          </RegionState>
          {draft.data?.confirmed && <ExternalAccessSection jobId={jobId} selfMentored={alone} />}
          {draft.data?.confirmed && <ChangeRequestSection jobId={jobId} />}
          <RegionState query={crew} skeleton={<Skeleton className="h-64 w-full" />}>
            {crew.data && (
              <MentorCrewSection
                jobId={jobId}
                crew={crew.data}
                recruits={job.data !== undefined && isRecruiting(job.data.state)}
                ended={ended ? { confirmedCrew: draft.data?.confirmed?.crew ?? [] } : undefined}
              />
            )}
          </RegionState>
          {job.data && draft.data && crew.data && !draft.data.confirmed && !alone && !cancelled && (
            <ConfirmCard job={job.data} draft={draft.data} crewVersion={crew.data.crewVersion} />
          )}
        </div>
      </JobTabBody>
    </Frame>
  )
}

function toMilestones(content: AgreementContent): DraftMilestone[] {
  return content.milestones.map((milestone) => ({
    id: milestone.id,
    title: milestone.title,
    price: milestone.priceVnd == null ? '' : String(milestone.priceVnd),
    dueOn: milestone.dueOn ?? '',
    revisionRounds: milestone.revisionRounds,
    // An Assessment's report is always a link, so its Milestone never lacks one.
    objects: orderedObjects(content.assessment ? [...(milestone.objects ?? []), 'LINK'] : (milestone.objects ?? [])),
    criteria: milestone.criteria.map((criterion) => ({ ...criterion })),
  }))
}

/** What the one-step confirmation of a Self-mentored Job carries from the page (Story 25.3). */
type Alone = {
  /** The Job's and the Crew's versions the confirmation names (AD-23); none until both have loaded. */
  versions?: { version: number; crewVersion: number }
  freeze: boolean
  onFreeze: (checked: boolean) => void
  asking: boolean
  onAsking: (open: boolean) => void
  confirming: boolean
  confirm: ReturnType<typeof useConfirmAgreement>['mutateAsync']
}

/**
 * The Mentor's editor (FR-16, UX-DR34, UX-DR44): every entity keeps the UUID it was created with, the
 * draft saves only on "Lưu bản nháp", and "Gửi cho khách hàng" waits until nothing is missing.
 *
 * With `alone`, the Customer of a Self-mentored Job drafts here (FR-85, UX-DR124): nothing is shared and nobody
 * reviews, so "Xác nhận thỏa thuận" takes the place of "Gửi cho khách hàng", with N-6 for a Code Job. A system the
 * draft marks as production is a live system: the one person who drafts is the one who knows.
 */
function Editor({ jobId, draft, alone }: { jobId: string; draft: AgreementDraft; alone?: Alone }) {
  const ids = useId()
  const content = draft.content
  const assessment = content.assessment
  const [scope, setScope] = useState(content.scope)
  const [price, setPrice] = useState(content.priceVnd == null ? '' : String(content.priceVnd))
  const [skills, setSkills] = useState(content.skills.map((skill) => skill.id))
  const [milestones, setMilestones] = useState(() => toMilestones(content))
  const [access, setAccess] = useState<DraftAccess[]>(() => content.externalAccess.map((entry) => ({ ...entry })))
  const [dirty, setDirty] = useState(false)
  const save = useSaveAgreement(jobId)
  const share = useShareAgreement(jobId)
  const toasts = useToasts()
  const problems = problemsOf({ scope, price, milestones, access }, assessment)
  const total = milestones.reduce((sum, milestone) => sum + (digits(milestone.price) ?? 0), 0)
  const agreed = digits(price)
  const pending = save.isPending || share.isPending || alone?.confirming === true
  const defaultRounds = milestones[0]?.revisionRounds ?? 2
  // The posting's hint, and whether the Agreement names a linked repository (R82, R90): code needs none (Story 26.7),
  // but only a link makes it what a new Milestone delivers without being asked.
  const source = { hint: draft.wantedObjects, repositoryLinked: content.repository != null }

  const touch = <T,>(setter: (value: T) => void) => (value: T) => {
    setter(value)
    setDirty(true)
  }
  const setMilestone = (index: number, next: Partial<DraftMilestone>) =>
    touch(setMilestones)(milestones.map((milestone, m) => (m === index ? { ...milestone, ...next } : milestone)))

  const body = () => ({
    revision: draft.revision,
    scope,
    priceVnd: digits(price),
    skillIds: skills,
    milestones: milestones.map((milestone) => ({
      id: milestone.id,
      title: milestone.title,
      priceVnd: digits(milestone.price),
      dueOn: milestone.dueOn === '' ? undefined : milestone.dueOn,
      revisionRounds: milestone.revisionRounds,
      objects: milestone.objects,
      criteria: milestone.criteria,
    })),
    externalAccess: access,
  })
  const failed = (error: unknown) =>
    toasts.error(
      error instanceof ApiError && error.problem.code === 'STALE'
        ? t('screen.agreement.stale')
        : problemMessage(error, { module: 'job' }).text,
    )
  const saveDraft = () => save.mutate(body(), { onSuccess: () => toasts.success(t('screen.agreement.saved')), onError: failed })
  const shareDraft = () => {
    const send = (revision: number) =>
      share.mutate(revision, {
        onSuccess: (shared) => toasts.success(t('screen.agreement.shared', { n: shared.versions.at(-1)?.versionNo ?? 1 })),
        onError: failed,
      })
    if (dirty) {
      save.mutate(body(), { onSuccess: (saved) => send(saved.revision), onError: failed })
    } else {
      send(draft.revision)
    }
  }
  const last = draft.versions.at(-1)
  const production = access.filter((entry) => entry.environment === 'PRODUCTION').map((entry) => entry.id)
  const blocked: MessageKey | undefined =
    problems.length > 0
      ? 'screen.agreement.alone.blockedProblems'
      : alone && content.codeJob && !alone.freeze
        ? 'screen.agreement.alone.blockedFreeze'
        : alone && !alone.versions
          ? 'screen.agreement.alone.blockedWaiting'
          : undefined
  // The draft on screen is what is confirmed: unsaved edits are saved first, and the confirmation names that revision.
  const confirmAlone = async () => {
    if (!alone?.versions) {
      return
    }
    const { version, crewVersion } = alone.versions
    try {
      const revision = dirty ? (await save.mutateAsync(body())).revision : draft.revision
      await alone.confirm({
        version,
        crewVersion,
        revision,
        freezeCommitment: alone.freeze,
        liveAccessIds: production,
      })
      toasts.success(t('screen.agreement.review.confirmed'))
    } catch (error) {
      toasts.error(confirmFailed(error, true))
    } finally {
      alone.onAsking(false)
    }
  }

  return (
    <div className="flex w-full flex-col gap-5">
      <CustomerFeedback
        review={draft.review}
        content={content}
        onApplyOrder={(order) => {
          touch(setMilestones)(inOrder(milestones, order))
          // A change on the page only: an error of an earlier save still stands.
          toasts.success(t('screen.agreement.review.orderApplied'), { keepErrors: true })
        }}
      />
      <div className="flex flex-wrap items-center justify-between gap-2 text-body-sm text-muted-foreground">
        <span>
          {alone
            ? t('screen.agreement.alone.lead')
            : last
              ? t('screen.agreement.lastShared', { n: last.versionNo, time: formatDayMonthTime(last.sharedAt) })
              : t('screen.agreement.notShared')}
        </span>
        {draft.quote && (
          <span>
            {rich('screen.agreement.quote', {
              price: (
                <span className="whitespace-nowrap">
                  {formatVnd(draft.quote.priceVnd)} <TestTag />
                </span>
              ),
              days: String(draft.quote.timelineDays),
            })}
          </span>
        )}
      </div>

      <Card as="section" aria-labelledby={`${ids}-scope`} className="flex flex-col gap-3">
        <h2 id={`${ids}-scope`} className="text-h3">
          {t('screen.agreement.scope')}
        </h2>
        {assessment ? (
          <p className="text-body-sm">{t('screen.agreement.assessmentNote')}</p>
        ) : (
          <>
            <textarea
              aria-labelledby={`${ids}-scope`}
              aria-describedby={`${ids}-scope-help`}
              value={scope}
              maxLength={4000}
              onChange={(event) => touch(setScope)(event.target.value)}
              className={cn(inputClass, 'field-sizing-content max-h-96 min-h-24')}
            />
            <p id={`${ids}-scope-help`} className="text-caption text-muted-foreground">
              {t(alone ? 'screen.agreement.alone.scopeHelp' : 'screen.agreement.scopeHelp')}
            </p>
          </>
        )}
        {content.codeJob && <p className="rounded-md bg-muted p-3 text-body-sm">{t('screen.agreement.codeStatement')}</p>}
        <div className="grid gap-3 md:grid-cols-2">
          <div className="flex flex-col gap-1">
            <label htmlFor={`${ids}-price`} className="text-label">
              {t('screen.agreement.price')}
            </label>
            <div className="flex items-center gap-2">
              <input
                id={`${ids}-price`}
                inputMode="numeric"
                value={groupDigits(price)}
                onChange={(event) => touch(setPrice)(event.target.value)}
                aria-describedby={`${ids}-price-help`}
                className={cn(inputClass, 'min-w-0 grow')}
              />
              <TestTag />
            </div>
            <span id={`${ids}-price-help`} className="text-caption text-muted-foreground">
              {t(alone ? 'screen.agreement.alone.priceHelp' : 'screen.agreement.priceHelp')}
            </span>
          </div>
          {!assessment && (
            <div className="flex flex-col gap-1">
              <label htmlFor={`${ids}-skills`} className="text-label">
                {t('screen.agreement.skills')}
              </label>
              <SkillPicker
                id={`${ids}-skills`}
                value={skills}
                onChange={touch(setSkills)}
                known={content.skills.map((skill) => ({ id: skill.id, name: skill.name, active: true }))}
                max={10}
              />
            </div>
          )}
        </div>
      </Card>

      {/* R82: the Agreement names the repository the Job links; the Customer changes it on the Job's page. */}
      <RepositoryLine
        repository={content.repository}
        note={
          alone
            ? rich('screen.agreement.repositoryNoteAlone', {
                job: (
                  <Link to={`/cong-viec/${jobId}`} className="text-primary underline-offset-4 hover:underline">
                    {t('screen.agreement.repositoryNoteAloneLink')}
                  </Link>
                ),
              })
            : t('screen.agreement.repositoryNote')
        }
      />

      <section aria-labelledby={`${ids}-milestones`} className="flex flex-col gap-3">
        <h2 id={`${ids}-milestones`} className="text-h2">
          {t('screen.agreement.milestones')}
        </h2>
        {milestones.map((milestone, m) => (
          <MilestoneCard
            key={milestone.id}
            index={m}
            milestone={milestone}
            assessment={assessment}
            selfMentored={alone !== undefined}
            repositoryLinked={source.repositoryLinked}
            onChange={(next) => setMilestone(m, next)}
            onRemove={() => touch(setMilestones)(milestones.filter((_, other) => other !== m))}
          />
        ))}
        {milestones.length === 0 && <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noMilestones')}</p>}
        <div className="flex flex-wrap items-center justify-between gap-2 text-body-sm">
          <span>
            {t('screen.agreement.total', { total: formatVnd(total) })} <TestTag />
            {agreed !== undefined && milestones.length > 0 && (
              <>
                {' · '}
                <span className={cn(agreed !== total && 'font-semibold text-warning')}>
                  {t(agreed === total ? 'screen.agreement.matchesPrice' : 'screen.agreement.differsPrice')}
                </span>
              </>
            )}
            {draft.quote && milestones.length > 0 && (
              <>
                {' · '}
                {t(total === draft.quote.priceVnd ? 'screen.agreement.matchesQuote' : 'screen.agreement.differsQuote')}
              </>
            )}
          </span>
          {!assessment && (
            <Button
              type="button"
              variant="ghost"
              size="compact"
              onClick={() =>
                touch(setMilestones)([
                  ...milestones,
                  {
                    id: crypto.randomUUID(),
                    title: '',
                    price: '',
                    dueOn: '',
                    revisionRounds: defaultRounds,
                    objects: startingObjects(source.hint, true, source.repositoryLinked),
                    criteria: [{ id: crypto.randomUUID(), statement: '', checkSteps: '' }],
                  },
                ])
              }
            >
              <Plus aria-hidden="true" className="size-4" />
              {t('screen.agreement.addMilestone')}
            </Button>
          )}
        </div>
        <DueRulesNote days={draft.reworkDays} />
      </section>

      {!assessment && <AccessEditor access={access} onChange={touch(setAccess)} />}

      <CodeRights />

      {problems.length > 0 && (
        <ProblemSummary
          problems={problems}
          // Nothing is wrong with a draft nobody has touched or shared yet: the list then only says what it needs.
          tone={dirty || draft.versions.length > 0 ? 'warning' : 'info'}
          selfMentored={alone !== undefined}
        />
      )}
      {alone && content.codeJob && <FreezeCommitment checked={alone.freeze} onChange={alone.onFreeze} />}
      <div className="flex flex-wrap justify-between gap-3">
        <Button type="button" variant="secondary" onClick={saveDraft} disabled={pending || !dirty}>
          {t('screen.agreement.save')}
        </Button>
        {alone ? (
          <Button
            type="button"
            onClick={() => alone.onAsking(true)}
            disabled={pending || blocked !== undefined}
            aria-describedby={`${ids}-alone-why`}
          >
            {t('screen.agreement.review.confirm')}
          </Button>
        ) : (
          <Button type="button" onClick={shareDraft} disabled={pending || problems.length > 0}>
            {t('screen.agreement.share')}
          </Button>
        )}
      </div>
      {alone && (
        <>
          {/* The line keeps its height once the confirmation is unblocked, so the buttons above it stay put. */}
          <p id={`${ids}-alone-why`} className="min-h-4.5 text-right text-caption text-muted-foreground">
            {blocked && t(blocked)}
          </p>
          <ConfirmDialog
            open={alone.asking}
            title={t('screen.agreement.review.confirmDialogTitle')}
            body={[
              t('screen.agreement.alone.dialogBody'),
              ...(production.length > 0 ? [t('screen.agreement.alone.dialogLive', { n: production.length })] : []),
            ].join(' ')}
            confirmLabel={t('screen.agreement.review.confirm')}
            pending={pending}
            onConfirm={confirmAlone}
            onClose={() => alone.onAsking(false)}
          />
        </>
      )}
    </div>
  )
}

function MilestoneCard({
  index,
  milestone,
  assessment,
  selfMentored,
  repositoryLinked,
  onChange,
  onRemove,
}: {
  index: number
  milestone: DraftMilestone
  assessment: boolean
  selfMentored: boolean
  repositoryLinked: boolean
  onChange: (next: Partial<DraftMilestone>) => void
  onRemove: () => void
}) {
  const ids = useId()
  const n = index + 1
  const setCriterion = (c: number, next: Partial<DraftMilestone['criteria'][number]>) =>
    onChange({ criteria: milestone.criteria.map((criterion, other) => (other === c ? { ...criterion, ...next } : criterion)) })
  return (
    <Card as="article" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3">
      <div className="flex items-center justify-between gap-2">
        <h3 id={`${ids}-title`} className="text-h3">
          {t('screen.agreement.milestone', { n })}
        </h3>
        {!assessment && (
          <Button
            type="button"
            variant="ghost"
            size="compact"
            className="min-w-tap-min md:min-w-0"
            onClick={onRemove}
            aria-label={t('screen.agreement.removeMilestone', { n })}
          >
            <Trash2 aria-hidden="true" className="size-4" />
          </Button>
        )}
      </div>
      <div className="grid gap-3 md:grid-cols-2">
        {assessment ? (
          <div className="flex min-w-0 flex-col gap-1">
            <span className="text-label">{t('screen.agreement.milestoneTitle')}</span>
            <p className="text-body-sm wrap-anywhere">{milestone.title}</p>
          </div>
        ) : (
          <Field id={`${ids}-name`} label={t('screen.agreement.milestoneTitle')}>
            <input id={`${ids}-name`} value={milestone.title} maxLength={120} onChange={(event) => onChange({ title: event.target.value })} className={inputClass} />
          </Field>
        )}
        <Field id={`${ids}-price`} label={t('screen.agreement.milestonePrice')}>
          <div className="flex items-center gap-2">
            <input
              id={`${ids}-price`}
              inputMode="numeric"
              value={groupDigits(milestone.price)}
              onChange={(event) => onChange({ price: event.target.value })}
              className={cn(inputClass, 'min-w-0 grow')}
            />
            <TestTag />
          </div>
        </Field>
        <Field id={`${ids}-due`} label={t('screen.agreement.milestoneDue')}>
          <input
            id={`${ids}-due`}
            type="date"
            value={milestone.dueOn}
            onChange={(event) => onChange({ dueOn: event.target.value })}
            aria-describedby={milestone.dueOn ? `${ids}-due-shown` : undefined}
            className={inputClass}
          />
          {/* The browser writes the field in its own language's order; this line says the date day first. */}
          {milestone.dueOn && (
            <span id={`${ids}-due-shown`} className="text-caption text-muted-foreground">
              {t('screen.agreement.due', { date: formatCalendarDate(milestone.dueOn) })}
            </span>
          )}
        </Field>
        <Field id={`${ids}-rounds`} label={t('screen.agreement.rounds')}>
          <input
            id={`${ids}-rounds`}
            type="number"
            min={0}
            max={10}
            value={milestone.revisionRounds}
            disabled={assessment}
            onChange={(event) => onChange({ revisionRounds: Math.max(0, Math.min(10, Number(event.target.value) || 0)) })}
            className={inputClass}
          />
        </Field>
      </div>
      <ObjectsChooser
        value={milestone.objects}
        onChange={(objects) => onChange({ objects })}
        legend={t('screen.agreement.objects.legend')}
        assessment={assessment}
        repositoryLinked={repositoryLinked}
        selfMentored={selfMentored}
      />
      {milestone.criteria.map((criterion, c) => (
        <div key={criterion.id} className="flex flex-col gap-2 rounded-md border border-border bg-background p-3">
          <div className="flex items-center justify-between gap-2">
            {assessment ? (
              <span className="text-label">{t('screen.agreement.criterion', { n: c + 1 })}</span>
            ) : (
              <label htmlFor={`${ids}-c${c}`} className="text-label">
                {t('screen.agreement.criterion', { n: c + 1 })}
              </label>
            )}
            {!assessment && (
              <Button
                type="button"
                variant="ghost"
                size="compact"
                className="min-w-tap-min md:min-w-0"
                aria-label={t('screen.agreement.removeCriterion', { n: c + 1 })}
                onClick={() => onChange({ criteria: milestone.criteria.filter((_, other) => other !== c) })}
              >
                <Trash2 aria-hidden="true" className="size-4" />
              </Button>
            )}
          </div>
          {assessment ? (
            <p className="text-body-sm wrap-anywhere">{criterion.statement}</p>
          ) : (
            <textarea
              id={`${ids}-c${c}`}
              rows={2}
              value={criterion.statement}
              maxLength={500}
              // One line of text, shown whole: a line break becomes a space.
              onChange={(event) => setCriterion(c, { statement: event.target.value.replace(/[\r\n]+/g, ' ') })}
              className={cn(inputClass, 'field-sizing-content max-h-40')}
            />
          )}
          {!assessment && technicalOnly(criterion.statement) && (
            <p className="text-body-sm text-warning">{t('screen.agreement.technical')}</p>
          )}
          {assessment ? (
            <>
              <span className="text-label">{t('screen.agreement.steps')}</span>
              <p className="text-body-sm wrap-anywhere whitespace-pre-line">{criterion.checkSteps}</p>
            </>
          ) : (
            <>
              <label htmlFor={`${ids}-s${c}`} className="text-label">
                {t('screen.agreement.steps')}
              </label>
              <textarea
                id={`${ids}-s${c}`}
                value={criterion.checkSteps}
                maxLength={2000}
                onChange={(event) => setCriterion(c, { checkSteps: event.target.value })}
                aria-describedby={`${ids}-s${c}-help`}
                className={cn(inputClass, 'field-sizing-content max-h-80 min-h-18')}
              />
              <span id={`${ids}-s${c}-help`} className="text-caption text-muted-foreground">
                {t(selfMentored ? 'screen.agreement.alone.stepsHelp' : 'screen.agreement.stepsHelp')}
              </span>
            </>
          )}
        </div>
      ))}
      {!assessment && (
        <Button
          type="button"
          variant="ghost"
          size="compact"
          className="self-start"
          onClick={() => onChange({ criteria: [...milestone.criteria, { id: crypto.randomUUID(), statement: '', checkSteps: '' }] })}
        >
          <Plus aria-hidden="true" className="size-4" />
          {t('screen.agreement.addCriterion')}
        </Button>
      )}
    </Card>
  )
}

function Field({ id, label, children }: { id: string; label: string; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1">
      <label htmlFor={id} className="text-label">
        {label}
      </label>
      {children}
    </div>
  )
}

function AccessEditor({ access, onChange }: { access: DraftAccess[]; onChange: (next: DraftAccess[]) => void }) {
  const ids = useId()
  const set = (index: number, next: Partial<DraftAccess>) =>
    onChange(access.map((entry, a) => (a === index ? { ...entry, ...next } : entry)))
  return (
    <Card as="section" aria-labelledby={`${ids}-heading`} className="flex flex-col gap-3">
      <h2 id={`${ids}-heading`} className="text-h3">
        {t('screen.agreement.externalAccess')}
      </h2>
      {access.length === 0 && <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noAccess')}</p>}
      {access.map((entry, a) => (
        <div key={entry.id} className="grid gap-2 rounded-md border border-border bg-background p-3 md:grid-cols-2 md:items-start">
          <Field id={`${ids}-sys${a}`} label={t('screen.agreement.system')}>
            <input id={`${ids}-sys${a}`} value={entry.system} maxLength={120} onChange={(event) => set(a, { system: event.target.value })} className={inputClass} />
          </Field>
          <Field id={`${ids}-pur${a}`} label={t('screen.agreement.purpose')}>
            <textarea
              id={`${ids}-pur${a}`}
              rows={2}
              value={entry.purpose}
              maxLength={300}
              onChange={(event) => set(a, { purpose: event.target.value.replace(/[\r\n]+/g, ' ') })}
              className={cn(inputClass, 'field-sizing-content max-h-40')}
            />
          </Field>
          <Field id={`${ids}-env${a}`} label={t('screen.agreement.environment')}>
            <select
              id={`${ids}-env${a}`}
              value={entry.environment}
              onChange={(event) => set(a, { environment: event.target.value as DraftAccess['environment'] })}
              className={inputClass}
            >
              <option value="NON_PRODUCTION">{t('screen.agreement.envNON_PRODUCTION')}</option>
              <option value="PRODUCTION">{t('screen.agreement.envPRODUCTION')}</option>
            </select>
          </Field>
          <Field id={`${ids}-lvl${a}`} label={t('screen.agreement.access')}>
            <select
              id={`${ids}-lvl${a}`}
              value={entry.accessLevel}
              onChange={(event) => set(a, { accessLevel: event.target.value as DraftAccess['accessLevel'] })}
              className={inputClass}
            >
              {(['READ', 'WRITE', 'ADMIN'] as const).map((level) => (
                <option key={level} value={level}>
                  {t(`screen.agreement.access${level}` as MessageKey)}
                </option>
              ))}
            </select>
          </Field>
          <Button
            type="button"
            variant="ghost"
            size="compact"
            className="min-w-tap-min justify-self-end md:col-span-2 md:min-w-0"
            aria-label={t('screen.agreement.removeAccess', { n: a + 1 })}
            onClick={() => onChange(access.filter((_, other) => other !== a))}
          >
            <Trash2 aria-hidden="true" className="size-4" />
          </Button>
        </div>
      ))}
      <Button
        type="button"
        variant="ghost"
        size="compact"
        className="self-start"
        onClick={() =>
          onChange([...access, { id: crypto.randomUUID(), system: '', purpose: '', environment: 'NON_PRODUCTION', accessLevel: 'READ' }])
        }
      >
        <Plus aria-hidden="true" className="size-4" />
        {t('screen.agreement.addAccess')}
      </Button>
    </Card>
  )
}

/** What is still missing; no role, since the list changes with every keystroke. */
function ProblemSummary({ problems, tone, selfMentored }: { problems: DraftProblem[]; tone: AlertTone; selfMentored: boolean }) {
  return (
    <Alert tone={tone}>
      <p>{t(selfMentored ? 'screen.agreement.alone.summary' : 'screen.agreement.summary', { n: problems.length })}</p>
      <ul className="list-disc pl-5">
        {problems.map((problem, index) => (
          <li key={`${problem.code}-${index}`}>
            {t(`screen.agreement.problem.${problem.code}` as MessageKey, {
              n: problem.milestone ?? problem.access ?? 0,
              c: problem.criterion ?? 0,
            })}
          </li>
        ))}
      </ul>
    </Alert>
  )
}
