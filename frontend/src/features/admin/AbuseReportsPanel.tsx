import { Flag } from 'lucide-react'
import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { inputClass } from '@/components/formField-props'
import { MessageText } from '@/components/MessageText'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { ClampedText } from '@/components/ui/clamped-text'
import { EmptyState } from '@/components/ui/empty-state'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  useAbuseReport,
  useAbuseReportCommand,
  useAbuseReports,
  useReportedMessage,
  type AbuseAction,
  type AbuseReport,
} from './adminAbuseReportsApi'
import { BackToList } from './BackToList'
import { rowClass } from './listStyles'
import { Card } from '@/components/ui/card'

/**
 * ADM-6's "Báo cáo vi phạm" tab (FR-69, FR-60, AD-20, UX-DR16): the queue, oldest open first, with titles and
 * names, never a message's or a note's text; "Nhận xử lý", after which the assignee reads the one reported
 * message or note (each read audited); and the decision: hide through FR-60, record the action taken, or
 * dismiss, with the outcome the reporter reads. A recruitment note shows in the detail as it read at filing: it was
 * public text, so it takes no grant and no audited read. The author's name leads to ADM-2, where they are acted on.
 * `screen.admin.reports.kind.PAGE` is kept for the reports filed on a Page before Story 24.1, when vibefix still
 * kept documents: no migration deletes that moderation history, so the queue still has to name its kind. No new
 * report can carry it -- `AbuseReports.KINDS` refuses it.
 */
export function AbuseReportsPanel() {
  const reports = useAbuseReports()
  const [current, setCurrent] = useState<string>()
  const list = useRef<HTMLDivElement>(null)
  const detail = useRef<HTMLDivElement>(null)
  const shown = useRef<string>(undefined)

  // Below 1024 px the report and the list take each other's place, and the pressed button goes with the one hidden:
  // focus follows, to the report's top on the way in and to the row that was open on the way back.
  useEffect(() => {
    const before = shown.current
    shown.current = current
    if (before === current || window.matchMedia('(min-width: 1024px)').matches) {
      return
    }
    if (current) {
      detail.current?.scrollIntoView?.({ block: 'start' })
      detail.current?.focus({ preventScroll: true })
    } else {
      list.current?.querySelector<HTMLElement>(`[data-report="${before}"]`)?.focus()
    }
  }, [current])

  // With nothing to list and nothing open, the empty state is all there is and takes the whole width.
  if (!current && reports.data?.length === 0) {
    return <EmptyState icon={Flag} title={t('screen.admin.reports.empty')} />
  }

  return (
    <div className="grid gap-5 lg:grid-cols-[minmax(0,320px)_minmax(0,1fr)]">
      {/* The choice is in state, not in the route: below 1024 px the list is hidden while a report is open. */}
      <div ref={list} className={cn('flex min-w-0 flex-col', current && 'hidden lg:flex')}>
        <RegionState query={reports} skeleton={<Skeleton className="h-64 w-full" />}>
          {reports.data &&
            (reports.data.length === 0 ? (
              <EmptyState compact icon={Flag} title={t('screen.admin.reports.empty')} />
            ) : (
              <Card
                as="ul"
                padding="none"
                aria-label={t('screen.admin.reports.listLabel')}
                className="flex flex-col divide-y divide-border overflow-hidden"
              >
                {reports.data.map((row) => (
                  <li key={row.id}>
                    <button
                      type="button"
                      data-report={row.id}
                      aria-current={row.id === current ? 'true' : undefined}
                      onClick={() => setCurrent(row.id)}
                      className={cn(rowClass(row.id === current), 'w-full text-left')}
                    >
                      <span className="text-caption text-muted-foreground">
                        {t(`screen.admin.reports.kind.${row.kind}` as MessageKey)} ·{' '}
                        {t(`screen.admin.reports.status.${row.status}` as MessageKey)}
                      </span>
                      <span className="text-label font-semibold line-clamp-2 wrap-anywhere" title={row.label}>
                        {row.label}
                      </span>
                      <span className="line-clamp-2 wrap-anywhere">{row.reason}</span>
                      <span className="text-caption text-muted-foreground">
                        {[
                          row.reporterName,
                          formatDayMonthTime(row.createdAt),
                          row.assignedToMe
                            ? t('screen.admin.reports.assignedToMe')
                            : row.assigned
                              ? t('screen.admin.reports.assigned')
                              : '',
                        ]
                          .filter(Boolean)
                          .join(' · ')}
                      </span>
                    </button>
                  </li>
                ))}
              </Card>
            ))}
        </RegionState>
      </div>
      {current ? (
        <div ref={detail} tabIndex={-1} className="flex min-w-0 flex-col gap-3 focus:outline-none">
          <BackToList onClick={() => setCurrent(undefined)} />
          <ReportDetail key={current} reportId={current} />
        </div>
      ) : (
        !!reports.data?.length && (
          <Card as="p" dashed className="hidden text-body-sm text-muted-foreground lg:block">
            {t('screen.admin.reports.pick')}
          </Card>
        )
      )}
    </div>
  )
}

function ReportDetail({ reportId }: { reportId: string }) {
  const report = useAbuseReport(reportId)
  return (
    <RegionState query={report} skeleton={<Skeleton className="h-64 w-full" />}>
      {report.data && <Detail data={report.data} />}
    </RegionState>
  )
}

function Detail({ data }: { data: AbuseReport }) {
  const command = useAbuseReportCommand(data.id)
  const [error, setError] = useState<string>()
  const open = data.status === 'OPEN'
  return (
    <Card as="section" className="flex flex-col gap-4 text-body-sm">
      <div className="flex flex-col gap-1">
        <span className="text-caption text-muted-foreground">{t(`screen.admin.reports.kind.${data.kind}` as MessageKey)}</span>
        <h2 className="text-h3 wrap-anywhere">{data.label}</h2>
        <p className="text-caption text-muted-foreground">
          {t('screen.admin.reports.filedBy', {
            name: data.reporterName ?? t('screen.admin.reports.erased'),
            time: formatDayMonthTime(data.createdAt),
          })}
          {data.authorId && data.authorName && (
            <>
              {' · '}
              {rich('screen.admin.reports.author', {
                name: (
                  <Link
                    to={`/quan-tri/nguoi-dung/${data.authorId}`}
                    className="text-primary underline-offset-4 hover:underline"
                  >
                    {data.authorName}
                  </Link>
                ),
              })}
            </>
          )}
        </p>
      </div>
      <div className="flex flex-col gap-1">
        <span className="text-label">{t('screen.admin.reports.reason')}</span>
        <ClampedText lines={6}>{data.reason}</ClampedText>
      </div>
      {data.reportedText && (
        <div className="flex flex-col gap-1 rounded-md border border-border p-3">
          <span className="text-label">{t('screen.admin.reports.item')}</span>
          <p className="wrap-anywhere whitespace-pre-line">{data.reportedText}</p>
        </div>
      )}
      {data.itemReadable && <ReportedItem data={data} />}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      {!open ? (
        <div className="flex flex-col gap-1 rounded-md bg-muted p-3">
          <p className="font-semibold">{t(`screen.admin.reports.status.${data.status}` as MessageKey)}</p>
          {data.outcome && <p className="wrap-anywhere whitespace-pre-line">{data.outcome}</p>}
          {data.decidedAt && <p className="text-caption text-muted-foreground">{formatDayMonthTime(data.decidedAt)}</p>}
        </div>
      ) : !data.assignedToMe ? (
        <div>
          <Button
            type="button"
            disabled={command.isPending}
            onClick={() =>
              command.mutate(
                { action: 'take' },
                {
                  onSuccess: () => setError(undefined),
                  onError: (failure) => setError(problemMessage(failure, { module: 'admin' }).text),
                },
              )
            }
          >
            {t('screen.admin.reports.take')}
          </Button>
        </div>
      ) : (
        <DecisionForm data={data} onError={setError} />
      )}
    </Card>
  )
}

/**
 * The one message the report names, read under its grant; the note says each read is recorded. Story 24.2 retired
 * the Board, so a Chat message is the only Job content a report can name.
 */
function ReportedItem({ data }: { data: AbuseReport }) {
  const message = useReportedMessage(data.targetId, true)
  return (
    <div className="flex flex-col gap-1 rounded-md border border-border p-3">
      <span className="text-label">{t('screen.admin.reports.item')}</span>
      <span className="text-caption text-muted-foreground">{t('screen.admin.reports.itemNote')}</span>
      <RegionState query={message} skeleton={<Skeleton className="h-16 w-full" />}>
        {message.data && (
          <>
            <p className="text-caption text-muted-foreground">
              {message.data.author} · {formatDayMonthTime(message.data.sentAt)}
            </p>
            <p className="wrap-anywhere whitespace-pre-line">
              <MessageText text={message.data.body} />
            </p>
          </>
        )}
      </RegionState>
    </div>
  )
}

function DecisionForm({ data, onError }: { data: AbuseReport; onError: (error: string | undefined) => void }) {
  const ids = useId()
  const toasts = useToasts()
  const command = useAbuseReportCommand(data.id)
  const actions: AbuseAction[] = data.hideable ? ['HIDE', 'ACTION_TAKEN', 'DISMISS'] : ['ACTION_TAKEN', 'DISMISS']
  const [action, setAction] = useState<AbuseAction>(actions[0])
  const [hideReason, setHideReason] = useState('')
  const [outcome, setOutcome] = useState('')
  const ready = outcome.trim() !== '' && (action !== 'HIDE' || hideReason.trim() !== '')

  function submit(event: FormEvent) {
    event.preventDefault()
    if (!ready) {
      return
    }
    onError(undefined)
    command.mutate(
      {
        action: 'decide',
        body: { action, outcome: outcome.trim(), hideReason: action === 'HIDE' ? hideReason.trim() : undefined },
      },
      {
        onSuccess: () => toasts.success(t('screen.admin.reports.decided')),
        onError: (failure) => onError(problemMessage(failure, { module: 'admin' }).text),
      },
    )
  }

  return (
    <form onSubmit={submit} className="flex flex-col gap-3">
      <fieldset className="flex flex-col gap-2">
        <legend className="text-label">{t('screen.admin.reports.action')}</legend>
        {actions.map((option) => (
          <label key={option} className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
            <input
              type="radio"
              name={`${ids}-action`}
              checked={action === option}
              onChange={() => setAction(option)}
              className="size-4"
            />
            {t(`screen.admin.reports.actions.${option}` as MessageKey)}
          </label>
        ))}
      </fieldset>
      {action === 'HIDE' && (
        <div className="flex flex-col gap-1">
          <label htmlFor={`${ids}-hide`} className="text-label">
            {t('screen.admin.reports.hideReason')}
          </label>
          <textarea
            id={`${ids}-hide`}
            value={hideReason}
            maxLength={500}
            onChange={(event) => setHideReason(event.target.value)}
            className={cn(inputClass, 'min-h-20')}
          />
        </div>
      )}
      <div className="flex flex-col gap-1">
        <label htmlFor={`${ids}-outcome`} className="text-label">
          {t('screen.admin.reports.outcome')}
        </label>
        <textarea
          id={`${ids}-outcome`}
          value={outcome}
          maxLength={500}
          onChange={(event) => setOutcome(event.target.value)}
          className={cn(inputClass, 'min-h-20')}
        />
      </div>
      <div>
        <Button type="submit" variant={action === 'HIDE' ? 'destructive' : 'primary'} disabled={!ready || command.isPending}>
          {t('screen.admin.reports.decide')}
        </Button>
      </div>
    </form>
  )
}
