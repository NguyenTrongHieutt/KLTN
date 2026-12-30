import { MessagesSquare } from 'lucide-react'
import { useId, useState } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { ClampedText } from '@/components/ui/clamped-text'
import { EmptyState } from '@/components/ui/empty-state'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { BackToList } from './BackToList'
import { CaseTabs } from './CaseTabs'
import {
  useAdminTeamIssue,
  useAdminTeamIssues,
  useCrewChatEvidence,
  useTeamIssueCommand,
  type AdminTeamIssue,
} from './adminTeamIssuesApi'
import { EvidenceChat } from './EvidenceChat'
import { rowClass } from './listStyles'
import { PanelTabs } from './PanelTabs'
import { StepUpDialog } from './StepUpDialog'
import { Card } from '@/components/ui/card'

/**
 * ADM-4's "Khiếu nại nội bộ" tab (FR-63, FR-79, AD-20, AD-40, UX-DR84): the escalated Team Issues about a Rating, the
 * undecided first; one with "Nhận xử lý", the Team Evidence Package (the Crew Chat and the Rating),
 * each read under the assignee's grant and audited by its module, and the decision: keeping or removing the
 * Rating, with written reasoning and the step-up. Decisions are final.
 */
export function AdminTeamIssuesPage() {
  const { teamIssueId } = useParams()
  // The list's own query (the same key), so that "choose one" is said only when there is one to choose.
  const issues = useAdminTeamIssues()
  usePageTitle(t('screen.admin.teamIssues.title'))
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.disputes.title')}</PageHeading>
      <CaseTabs current="teamIssues" />
      {/* With nothing to list and nothing open, the empty state is all there is and takes the whole width. */}
      {!teamIssueId && issues.data?.length === 0 ? (
        <EmptyState icon={MessagesSquare} title={t('screen.admin.teamIssues.empty')} />
      ) : (
        <div className="grid gap-5 lg:grid-cols-[minmax(0,320px)_minmax(0,1fr)]">
          <div className={cn('flex min-w-0 flex-col gap-2', teamIssueId && 'hidden lg:flex')}>
            <IssueList current={teamIssueId} />
          </div>
          {teamIssueId ? (
            <div className="flex min-w-0 flex-col gap-3">
              <BackToList to="/quan-tri/khieu-nai-noi-bo" />
              <IssueDetail key={teamIssueId} teamIssueId={teamIssueId} />
            </div>
          ) : (
            !!issues.data?.length && (
              <Card as="p" dashed className="hidden text-body-sm text-muted-foreground lg:block">
                {t('screen.admin.teamIssues.pick')}
              </Card>
            )
          )}
        </div>
      )}
    </div>
  )
}

function IssueList({ current }: { current?: string }) {
  const issues = useAdminTeamIssues()
  return (
    <RegionState query={issues} skeleton={<Skeleton className="h-64 w-full" />}>
      {issues.data &&
        (issues.data.length === 0 ? (
          <EmptyState compact icon={MessagesSquare} title={t('screen.admin.teamIssues.empty')} />
        ) : (
          <Card as="ul" padding="none" className="flex flex-col divide-y divide-border overflow-hidden">
            {issues.data.map((row) => (
              <li key={row.id}>
                <Link
                  to={`/quan-tri/khieu-nai-noi-bo/${row.id}`}
                  aria-current={row.id === current ? 'page' : undefined}
                  className={rowClass(row.id === current)}
                >
                  <span className="text-label font-semibold line-clamp-2 wrap-anywhere" title={row.jobTitle}>
                    {row.jobTitle}
                  </span>
                  <span className="text-caption text-muted-foreground">
                    {[
                      t('screen.admin.teamIssues.subject'),
                      formatDayMonthTime(row.escalatedAt),
                      t(row.phase === 'ESCALATED' ? 'screen.admin.teamIssues.waiting' : 'screen.admin.teamIssues.decided'),
                      row.assignedToMe
                        ? t('screen.admin.teamIssues.assignedToMe')
                        : row.assigned
                          ? t('screen.admin.teamIssues.assigned')
                          : '',
                    ]
                      .filter((part) => part !== '')
                      .join(' · ')}
                  </span>
                </Link>
              </li>
            ))}
          </Card>
        ))}
    </RegionState>
  )
}

function IssueDetail({ teamIssueId }: { teamIssueId: string }) {
  const issue = useAdminTeamIssue(teamIssueId)
  return (
    <RegionState query={issue} skeleton={<Skeleton className="h-96 w-full" />}>
      {issue.data && <Detail data={issue.data} />}
    </RegionState>
  )
}

function Detail({ data }: { data: AdminTeamIssue }) {
  const toasts = useToasts()
  const command = useTeamIssueCommand(data.id)
  const [error, setError] = useState<string>()
  const fail = (failure: unknown) => setError(problemMessage(failure, { module: 'dispute' }).text)
  const open = data.phase === 'ESCALATED'
  return (
    <Card as="section" className="flex flex-col gap-4 text-body-sm">
      <h2 className="text-h3 wrap-anywhere">{data.jobTitle}</h2>
      <p className="text-caption text-muted-foreground">
        {t('screen.admin.teamIssues.subject')} ·{' '}
        {t('screen.admin.teamIssues.people', {
          // An erased account has no name, and `||` covers the empty one too.
          raiser: data.raiserName || t('screen.admin.splitResolutions.unnamed'),
          mentor: data.mentorName || t('screen.admin.users.unnamed'),
        })}{' '}
        ·{' '}
        {t('screen.admin.teamIssues.escalatedAt', { time: formatDayMonthTime(data.escalatedAt) })}
      </p>
      <div className="flex flex-col gap-1">
        <span className="text-label">{t('screen.admin.teamIssues.reason')}</span>
        <ClampedText lines={6}>{data.reason}</ClampedText>
      </div>
      <p>
        {data.answerKind == null
          ? t('screen.admin.teamIssues.answer.none')
          : t(`screen.admin.teamIssues.answer.${data.answerKind as 'KEEP' | 'WITHDRAW_RATING'}`)}
      </p>
      {data.assignedToMe && <Evidence data={data} />}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      {data.decision ? (
        <Outcome data={data} />
      ) : open && !data.assignedToMe ? (
        <div className="flex flex-col gap-2">
          {data.assigned && (
            <p className="text-caption text-muted-foreground">{t('screen.admin.splitResolutions.takenByOther')}</p>
          )}
          <p className="text-caption text-muted-foreground">{t('screen.admin.teamIssues.takeNote')}</p>
          <div>
            <Button
              type="button"
              disabled={command.isPending}
              onClick={() => command.mutate({ action: 'take' }, { onSuccess: () => setError(undefined), onError: fail })}
            >
              {t('screen.admin.teamIssues.take')}
            </Button>
          </div>
        </div>
      ) : open ? (
        <DecisionForm
          pending={command.isPending}
          onDecide={(body, refused) =>
            command.mutate(
              { action: 'decide', body },
              {
                onSuccess: () => toasts.success(t('screen.admin.teamIssues.decision.decided')),
                onError: refused,
              },
            )
          }
        />
      ) : (
        // It ended without an Administrator's decision: what ended it is the only thing left to say.
        <p className="rounded-md bg-muted p-3">{t(`screen.teamIssue.ending.${data.ending ?? 'MOOT'}` as MessageKey)}</p>
      )}
    </Card>
  )
}

function Outcome({ data }: { data: AdminTeamIssue }) {
  const decision = data.decision
  if (!decision) {
    return null
  }
  return (
    <div className="flex flex-col gap-1 rounded-md bg-muted p-3">
      <p className="font-semibold">
        {t(decision.ratingRemoved ? 'screen.admin.teamIssues.decision.outcomeRemoved' : 'screen.admin.teamIssues.decision.outcomeKept')}
      </p>
      <p className="wrap-anywhere whitespace-pre-line">{decision.reasoning}</p>
      <p className="text-caption text-muted-foreground">
        {t('screen.admin.teamIssues.decision.at', { time: formatDayMonthTime(decision.decidedAt) })}
      </p>
    </div>
  )
}

type Body = { removeRating: boolean; reasoning: string; stepUpCode: string }

function DecisionForm({
  pending,
  onDecide,
}: {
  pending: boolean
  onDecide: (body: Body, refused: (error: unknown) => void) => void
}) {
  const ids = useId()
  const [remove, setRemove] = useState(false)
  const [reasoning, setReasoning] = useState('')
  const [stepUp, setStepUp] = useState(false)
  const ready = reasoning.trim() !== ''
  return (
    <fieldset className="flex flex-col gap-3 rounded-md border border-border bg-background p-3">
      <legend className="px-1 text-label">{t('screen.admin.teamIssues.decision.title')}</legend>
      <div className="flex flex-wrap gap-x-4">
        {[false, true].map((option) => (
          <label key={String(option)} className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
            <input
              type="radio"
              name={`${ids}-rating`}
              className="size-4"
              checked={remove === option}
              onChange={() => setRemove(option)}
            />
            {t(option ? 'screen.admin.teamIssues.decision.remove' : 'screen.admin.teamIssues.decision.keep')}
          </label>
        ))}
      </div>
      <label htmlFor={`${ids}-reasoning`} className="text-label">
        {t('screen.admin.teamIssues.decision.reasoning')}
      </label>
      <textarea
        id={`${ids}-reasoning`}
        value={reasoning}
        maxLength={4000}
        onChange={(event) => setReasoning(event.target.value)}
        className={cn(inputClass, 'min-h-24')}
      />
      <p className="text-caption text-muted-foreground">{t('screen.admin.teamIssues.decision.final')}</p>
      <div className="flex justify-end">
        <Button type="button" variant="destructive" disabled={!ready || pending} onClick={() => setStepUp(true)}>
          {t('screen.admin.teamIssues.decision.confirm')}
        </Button>
      </div>
      <StepUpDialog
        open={stepUp}
        onOpenChange={setStepUp}
        confirmLabel={t('screen.admin.teamIssues.decision.confirm')}
        pending={pending}
        summary={
          <p className="text-body-sm font-semibold">
            {t('screen.admin.teamIssues.decision.summary', {
              choice: t(remove ? 'screen.admin.teamIssues.decision.remove' : 'screen.admin.teamIssues.decision.keep'),
            })}
          </p>
        }
        onConfirm={(code, refused) =>
          onDecide({ removeRating: remove, reasoning: reasoning.trim(), stepUpCode: code }, refused)
        }
      />
    </fieldset>
  )
}

type EvidenceTab = 'chat' | 'rating'

const EVIDENCE_TABS: EvidenceTab[] = ['chat', 'rating']

/** The Team Evidence Package, each part read from its module under the grant (AD-40, UX-DR84). */
function Evidence({ data }: { data: AdminTeamIssue }) {
  const [tab, setTab] = useState<EvidenceTab>('chat')
  return (
    <section aria-labelledby="team-evidence" className="flex flex-col gap-3">
      <h3 id="team-evidence" className="text-h3">
        {t('screen.admin.teamIssues.evidence.title')}
      </h3>
      <PanelTabs
        label={t('screen.admin.teamIssues.evidence.title')}
        items={EVIDENCE_TABS.map((option) => ({
          value: option,
          label: t(`screen.admin.teamIssues.evidence.${option}` as MessageKey),
        }))}
        value={tab}
        onChange={setTab}
        panelClassName="max-h-[min(65dvh,40rem)] overflow-y-auto overscroll-contain"
      >
        {tab === 'chat' && <ChatEvidence jobId={data.jobId} />}
        {tab === 'rating' &&
          (data.rating ? (
            <div className="flex flex-col gap-1 rounded-md bg-muted p-3">
              <p className="font-semibold">{t('screen.admin.teamIssues.evidence.stars', { n: data.rating.stars })}</p>
              <p className="wrap-anywhere whitespace-pre-line">{data.rating.comment}</p>
              {data.rating.hiddenAt && (
                <p className="text-caption text-muted-foreground">{t('screen.admin.teamIssues.evidence.hidden')}</p>
              )}
            </div>
          ) : (
            <p className="text-muted-foreground">{t('screen.admin.disputes.evidence.empty')}</p>
          ))}
      </PanelTabs>
    </section>
  )
}

function ChatEvidence({ jobId }: { jobId: string }) {
  const chat = useCrewChatEvidence(jobId, true)
  return (
    <EvidenceChat
      chat={chat}
      empty={<p className="text-muted-foreground">{t('screen.admin.teamIssues.evidence.noMessages')}</p>}
    />
  )
}
