import { ArrowDown, ArrowUp, CircleCheck, MessageSquare } from 'lucide-react'
import { useId, useState, type ReactNode } from 'react'
import { inputClass } from '@/components/formField-props'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { TestTag } from '@/components/TestTag'
import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatCalendarDate, formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { useCommentOnAgreement, type AgreementComment, type AgreementContent, type CommentTarget } from './agreementApi'
import { stepCount } from './agreementChecks'
import { objectNames } from './handoverObjects'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'


export function CodeRights() {
  return (
    <Card as="section" className="flex flex-col gap-2">
      <h2 className="text-h3">{t('screen.agreement.codeRightsTitle')}</h2>
      <p className="text-body-sm">{t('screen.agreement.codeRights')}</p>
    </Card>
  )
}

/**
 * A criterion's "Cách kiểm tra" steps, for the Agreement and the handover form. When every line is numbered
 * ("1. …"), they are a list that keeps the typed numbers and indents a wrapped line under its text; any other text
 * stays as typed.
 */
export function CheckSteps({ steps }: { steps: string }) {
  const lines = steps
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
  const numbered = lines.map((line) => /^(\d+)[.)]\s+(.*)$/.exec(line)).filter((match) => match !== null)
  if (lines.length < 2 || numbered.length < lines.length) {
    return <p className="wrap-anywhere whitespace-pre-line">{steps}</p>
  }
  return (
    <ol className="list-decimal pl-5 wrap-anywhere">
      {numbered.map(([line, number, step], i) => (
        <li key={`${i}-${line}`} value={Number(number)}>
          {step}
        </li>
      ))}
    </ol>
  )
}

/**
 * FR-87: the two cases in which a Milestone's due date moves later with no new Agreement version, for every reader of
 * the Agreement, with the days a rework gets at least in this Job.
 */
export function DueRulesNote({ days }: { days: number }) {
  return (
    <Alert tone="info">
      <p>{t('screen.agreement.dueRules', { days })}</p>
    </Alert>
  )
}

type AgreementMilestone = AgreementContent['milestones'][number]

/**
 * The repository the Agreement names (R82, Story 26.5): "Kho GitHub: owner/name", or that none is linked. The Agreement
 * of the Customer and of the Mentor carries it, so a change of link is a change of the Agreement, which clears the
 * signatures; the Crew's reading does not name it (the Crew's view carries no repository).
 */
export function RepositoryLine({ repository, note }: { repository?: AgreementContent['repository']; note?: ReactNode }) {
  return (
    <Card as="section" aria-label={t('screen.agreement.repositoryTitle')} className="flex flex-col gap-1 text-body-sm">
      <p className="wrap-anywhere">
        <span className="font-semibold">{t('screen.agreement.repositoryTitle')}:</span>{' '}
        {repository ? (
          <span className="font-mono break-all">{repository.fullName}</span>
        ) : (
          <span className="text-muted-foreground">{t('screen.agreement.noRepository')}</span>
        )}
      </p>
      {note && <p className="text-caption text-muted-foreground">{note}</p>}
    </Card>
  )
}

/** The confirmed Agreement's version, who confirmed it and when: one card for the Customer, the Mentor and the Crew. */
export function ConfirmedCard({ versionNo, line, meta }: { versionNo: number; line?: string; meta: string }) {
  return (
    <Card as="section" role="status" className="flex flex-col gap-1 text-body-sm">
      <h2 className="flex items-center gap-2 text-h3">
        <CircleCheck aria-hidden="true" className="size-5 shrink-0 text-success" />
        {t('screen.agreement.review.confirmedTitle', { n: versionNo })}
      </h2>
      {line && <p>{line}</p>}
      <p className="text-caption text-muted-foreground">{meta}</p>
    </Card>
  )
}

/** What the Customer may do on the version shown (FR-16): comment, reorder, mark live systems. */
export interface ReviewControls {
  jobId: string
  versionNo: number
  comments: AgreementComment[]
  /** The latest version before the confirmation: comments can be added. */
  canComment: boolean
  /** "Lên"/"Xuống", while the Customer may still ask for changes. */
  onMove?: (index: number, delta: -1 | 1) => void
  /** The External Access entries marked as live systems. */
  live: Set<string>
  /** "Đây là hệ thống thật đang dùng", before the approval. */
  onLive?: (id: string, live: boolean) => void
}

/**
 * A shared or confirmed version, read-only (FR-16, UX-DR34): the scope, the Milestones in the order
 * given with each criterion's "Cách kiểm tra" steps, External Access, and the code rights; with
 * `review`, the Customer's comments and choices beside each item.
 */
export function AgreementContentView({
  content,
  quotePrice,
  milestones = content.milestones,
  review,
  reworkDays,
  showRepository = false,
}: {
  content: AgreementContent
  quotePrice?: number
  milestones?: AgreementMilestone[]
  review?: ReviewControls
  /** The Job's rework days, for the note on due dates (FR-87). */
  reworkDays?: number
  /** The Customer's and the Mentor's reading name the linked repository; the Crew's does not (R82). */
  showRepository?: boolean
}) {
  const total = milestones.reduce((sum, milestone) => sum + (milestone.priceVnd ?? 0), 0)
  return (
    <>
      {!content.assessment && (
        <Card as="section" className="flex flex-col gap-2">
          <Commentable review={review} kind="SCOPE" label={t('screen.agreement.review.target.SCOPE')}>
            <h2 className="text-h3">{t('screen.agreement.scope')}</h2>
          </Commentable>
          {content.scope ? (
            <p className="text-body-sm wrap-anywhere whitespace-pre-line">{content.scope}</p>
          ) : (
            <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noScope')}</p>
          )}
          {content.codeJob && <p className="text-body-sm text-muted-foreground">{t('screen.agreement.codeStatement')}</p>}
          {content.skills.length > 0 && (
            <ul aria-label={t('screen.agreement.skills')} className="flex flex-wrap gap-1.5">
              {content.skills.map((skill) => (
                <li key={skill.id} className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
                  {skill.name}
                </li>
              ))}
            </ul>
          )}
        </Card>
      )}
      {showRepository && <RepositoryLine repository={content.repository} />}
      <section className="flex flex-col gap-3">
        <h2 className="text-h2">{t('screen.agreement.milestones')}</h2>
        {milestones.length === 0 && <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noMilestones')}</p>}
        {milestones.map((milestone, m) => (
          <MilestoneView key={milestone.id} milestone={milestone} index={m} count={milestones.length} review={review} />
        ))}
        <p className="px-4 text-body-sm md:px-5">
          <span className="text-label font-semibold tabular-nums">{t('screen.agreement.total', { total: formatVnd(total) })}</span>{' '}
          <TestTag />
          {quotePrice !== undefined && (
            <>
              {' · '}
              <span className={cn(total !== quotePrice && 'font-semibold text-warning')}>
                {t(total === quotePrice ? 'screen.agreement.matchesQuote' : 'screen.agreement.differsQuote')}
              </span>
            </>
          )}
        </p>
        {reworkDays !== undefined && <DueRulesNote days={reworkDays} />}
      </section>
      {(!content.assessment || content.externalAccess.length > 0) && (
        <Card as="section" className="flex flex-col gap-3">
          <h2 className="text-h3">{t('screen.agreement.externalAccess')}</h2>
          {content.externalAccess.length === 0 && (
            <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noAccess')}</p>
          )}
          <ul className="flex flex-col gap-3 text-body-sm">
            {content.externalAccess.map((entry) => {
              const live = entry.environment === 'PRODUCTION' || review?.live.has(entry.id)
              return (
                <li key={entry.id} className="flex flex-col gap-1.5">
                  <Commentable
                    review={review}
                    kind="EXTERNAL_ACCESS"
                    targetId={entry.id}
                    label={t('screen.agreement.review.target.EXTERNAL_ACCESS', { system: entry.system })}
                  >
                    <span className="flex min-w-0 grow flex-wrap items-center justify-between gap-2">
                      <span className="min-w-0 wrap-anywhere">
                        {entry.system} · {entry.purpose}{' '}
                        <span className="text-caption text-muted-foreground">
                          {t('screen.agreement.access')}: {t(`screen.agreement.access${entry.accessLevel}`)}
                        </span>
                      </span>
                      <StatusBadge tone={live ? 'problem' : 'neutral'} className="shrink-0">
                        {t(live ? 'screen.agreement.envPRODUCTION' : 'screen.agreement.envNON_PRODUCTION')}
                      </StatusBadge>
                    </span>
                  </Commentable>
                  {review?.onLive && entry.environment === 'NON_PRODUCTION' && (
                    <label className="flex items-center gap-2 text-body-sm">
                      <input
                        type="checkbox"
                        checked={review.live.has(entry.id)}
                        onChange={(event) => review.onLive?.(entry.id, event.target.checked)}
                      />
                      {t('screen.agreement.review.liveToggle')}
                    </label>
                  )}
                </li>
              )
            })}
          </ul>
        </Card>
      )}
      <CodeRights />
    </>
  )
}

function MilestoneView({
  milestone,
  index,
  count,
  review,
}: {
  milestone: AgreementMilestone
  index: number
  count: number
  review?: ReviewControls
}) {
  const label = t('screen.agreement.review.target.MILESTONE', { n: index + 1, title: milestone.title })
  return (
    <Card as="article" className="flex flex-col gap-2">
      <Commentable
        review={review}
        kind="MILESTONE"
        targetId={milestone.id}
        label={label}
        actions={
          review?.onMove && (
            <>
              <Button
                type="button"
                variant="ghost"
                size="compact"
                disabled={index === 0}
                aria-label={t('screen.agreement.review.upLabel', { item: label })}
                onClick={() => review.onMove?.(index, -1)}
              >
                <ArrowUp aria-hidden="true" className="size-4" />
                {t('screen.agreement.review.up')}
              </Button>
              <Button
                type="button"
                variant="ghost"
                size="compact"
                disabled={index === count - 1}
                aria-label={t('screen.agreement.review.downLabel', { item: label })}
                onClick={() => review.onMove?.(index, 1)}
              >
                <ArrowDown aria-hidden="true" className="size-4" />
                {t('screen.agreement.review.down')}
              </Button>
            </>
          )
        }
      >
        <h3 className="text-h3 wrap-anywhere">
          {t('screen.agreement.milestone', { n: index + 1 })}
          {milestone.title && ` · ${milestone.title}`}
        </h3>
      </Commentable>
      {(milestone.priceVnd != null || milestone.dueOn) && (
        <p className="flex flex-wrap gap-4 text-body-sm">
          {milestone.priceVnd != null && (
            <span>
              {t('screen.agreement.priceLine', { price: formatVnd(milestone.priceVnd) })} <TestTag />
            </span>
          )}
          {milestone.dueOn && <span>{t('screen.agreement.due', { date: formatCalendarDate(milestone.dueOn) })}</span>}
        </p>
      )}
      {milestone.objects && milestone.objects.length > 0 && (
        <p className="text-body-sm">{t('screen.agreement.delivers', { list: objectNames(milestone.objects) })}</p>
      )}
      <p className="text-caption text-muted-foreground">{t('screen.agreement.roundsCount', { n: milestone.revisionRounds })}</p>
      <p className="text-label font-semibold">{t('screen.agreement.criteriaTitle')}</p>
      {milestone.criteria.length === 0 && (
        <p className="text-body-sm text-muted-foreground">{t('screen.agreement.noCriteria')}</p>
      )}
      <ol className="flex list-decimal flex-col gap-2 pl-5 text-body-sm">
        {milestone.criteria.map((criterion, c) => (
          <li key={criterion.id} className="wrap-anywhere">
            <Commentable
              review={review}
              kind="CRITERION"
              targetId={criterion.id}
              label={t('screen.agreement.review.target.CRITERION', { c: c + 1, n: index + 1 })}
            >
              <span>
                {criterion.statement}{' '}
                {stepCount(criterion.checkSteps) > 0 && (
                  <span className="text-caption text-muted-foreground">
                    · {t('screen.agreement.stepsCount', { n: stepCount(criterion.checkSteps) })}
                  </span>
                )}
              </span>
            </Commentable>
            {criterion.checkSteps && (
              <div className="mt-1 rounded-md bg-muted px-3 py-2 text-body-sm">
                <CheckSteps steps={criterion.checkSteps} />
              </div>
            )}
          </li>
        ))}
      </ol>
    </Card>
  )
}

/**
 * An item with its comments: the item's heading, its actions and "Góp ý", the comments made on it,
 * and the comment form once opened. "Góp ý" stays at the item's top right however long its text is; below 768 px it
 * is its icon alone, and an item with other actions puts them all on a row under its heading.
 */
function Commentable({
  review,
  kind,
  targetId,
  label,
  actions,
  children,
}: {
  review?: ReviewControls
  kind: CommentTarget
  targetId?: string
  label: string
  actions?: ReactNode
  children: ReactNode
}) {
  const [open, setOpen] = useState(false)
  const comments = review?.comments.filter((comment) => comment.targetKind === kind && (comment.targetId ?? undefined) === targetId) ?? []
  return (
    <div className="flex flex-col gap-2">
      <div className={cn('flex gap-2', actions ? 'flex-col md:flex-row md:items-start' : 'items-start')}>
        <div className="min-w-0 grow">{children}</div>
        {(actions || review?.canComment) && (
          <span className={cn('flex shrink-0 flex-wrap items-center gap-1', !!actions && 'justify-end')}>
            {actions}
            {review?.canComment && (
              <Button
                type="button"
                variant="ghost"
                size="compact"
                className="min-w-tap-min md:min-w-0"
                aria-label={t('screen.agreement.review.commentOn', { item: label })}
                aria-expanded={open}
                onClick={() => setOpen(!open)}
              >
                <MessageSquare aria-hidden="true" className="size-4" />
                <span className={cn(!actions && 'max-md:sr-only')}>{t('screen.agreement.review.comment')}</span>
              </Button>
            )}
          </span>
        )}
      </div>
      {comments.map((comment) => (
        <p key={comment.id} className="rounded-md border-l-4 border-info bg-info-soft px-3 py-2 text-body-sm">
          <span className="block text-caption text-muted-foreground">
            {t('screen.agreement.review.yourComment', { time: formatDayMonthTime(comment.createdAt) })}
          </span>
          <span className="wrap-anywhere whitespace-pre-line">{comment.body}</span>
        </p>
      ))}
      {open && review && (
        <CommentForm review={review} kind={kind} targetId={targetId} label={label} onDone={() => setOpen(false)} />
      )}
    </div>
  )
}

function CommentForm({
  review,
  kind,
  targetId,
  label,
  onDone,
}: {
  review: ReviewControls
  kind: CommentTarget
  targetId?: string
  label: string
  onDone: () => void
}) {
  const ids = useId()
  const [body, setBody] = useState('')
  const send = useCommentOnAgreement(review.jobId)
  const toasts = useToasts()
  const submit = () =>
    send.mutate(
      { versionNo: review.versionNo, targetKind: kind, targetId, body: body.trim() },
      {
        onSuccess: () => {
          toasts.success(t('screen.agreement.review.commentSent'))
          onDone()
        },
        onError: (error) =>
          toasts.error(
            error instanceof ApiError && error.problem.code === 'STALE'
              ? t('error.STALE')
              : problemMessage(error, { module: 'job' }).text,
          ),
      },
    )
  return (
    <div className="flex flex-col gap-2 rounded-md border border-border bg-background p-3">
      <label htmlFor={`${ids}-body`} className="text-label">
        {t('screen.agreement.review.commentOn', { item: label })}
      </label>
      <textarea
        id={`${ids}-body`}
        value={body}
        maxLength={1000}
        onChange={(event) => setBody(event.target.value)}
        className={cn(inputClass, 'min-h-18')}
      />
      <div className="flex flex-wrap justify-end gap-2">
        <Button type="button" variant="ghost" size="compact" onClick={onDone}>
          {t('screen.agreement.review.commentCancel')}
        </Button>
        <Button type="button" size="compact" disabled={body.trim() === '' || send.isPending} onClick={submit}>
          {t('screen.agreement.review.commentSend')}
        </Button>
      </div>
    </div>
  )
}

