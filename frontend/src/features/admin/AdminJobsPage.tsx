import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { Briefcase } from 'lucide-react'
import { Link, useParams, useSearchParams } from 'react-router'
import type { components } from '@/api/schema'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { EmptyState } from '@/components/ui/empty-state'
import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'
import { milestoneStatusTone } from '@/features/job/jobStateText'
import { t, type MessageKey } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { formatCalendarDayMonth, formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { cn } from '@/lib/utils'
import { BackToList } from './BackToList'
import { chipClass, rowClass } from './listStyles'
import { Card } from '@/components/ui/card'

type OversightJob = components['schemas']['OversightJobView']
type Flag = 'OVERDUE' | 'FROZEN'

const STATES = ['OPEN', 'SELECTING', 'AGREEMENT', 'STARTING', 'ACTIVE', 'CLOSING', 'CLOSED', 'CANCELLED'] as const
const FLAGS: Flag[] = ['OVERDUE', 'FROZEN']

/** The tones the user pages give a Job's state. */
function jobTone(state: string): StatusTone {
  if (state === 'CLOSED') return 'done'
  return state === 'DRAFT' || state === 'CANCELLED' ? 'neutral' : 'progress'
}

/** The user pages' Milestone tones, without "waiting": nothing here waits on the Administrator. */
function milestoneStateTone(state: string): StatusTone {
  const tone = milestoneStatusTone(state, 'mentor', false)
  return tone === 'waiting' ? 'progress' : tone
}

/**
 * ADM-5 (`/quan-tri/cong-viec/{jobId?}`, FR-68, FR-63, UX-DR69): Jobs by state, overdue, or frozen, each
 * with its Milestones; the chosen Job links to its Audit Log entries. No Job Chat or Crew Chat is here.
 */
export function AdminJobsPage() {
  usePageTitle(t('screen.admin.jobs.title'))
  const { jobId } = useParams()
  const [params, setParams] = useSearchParams()
  const state = STATES.find((candidate) => candidate === params.get('state'))
  const flag = FLAGS.find((candidate) => candidate === params.get('flag'))
  const page = Math.max(1, Number.parseInt(params.get('page') ?? '1', 10) || 1) - 1
  const jobs = useQuery({
    queryKey: ['admin', 'jobs', state, flag, page],
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/jobs', { params: { query: { state, flag, page } } })),
    retry: false,
    // The rows and the pager stay while the next page loads.
    placeholderData: keepPreviousData,
  })

  function update(next: { state?: string; flag?: string; page?: number }) {
    const search = new URLSearchParams()
    const merged = { state, flag, page: 0, ...next }
    if (merged.state) search.set('state', merged.state)
    if (merged.flag) search.set('flag', merged.flag)
    search.set('page', `${merged.page + 1}`)
    setParams(search)
  }

  const pages = Math.max(1, Math.ceil((jobs.data?.total ?? 0) / (jobs.data?.size ?? 20)))
  const search = params.toString() ? `?${params.toString()}` : ''

  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.jobs.heading')}</PageHeading>
      {/* Below 1024 px an open Job takes the place of the filters and the list. */}
      <div className={cn('flex flex-col gap-2', jobId && 'hidden lg:flex')}>
        <div role="group" aria-label={t('screen.admin.jobs.stateFilter')} className="flex flex-wrap gap-2">
          <button type="button" aria-pressed={state === undefined} onClick={() => update({ state: undefined })} className={chipClass(state === undefined)}>
            {t('screen.admin.jobs.filterAllStates')}
          </button>
          {STATES.map((option) => (
            <button
              key={option}
              type="button"
              aria-pressed={state === option}
              onClick={() => update({ state: state === option ? undefined : option })}
              className={chipClass(state === option)}
            >
              {t(`screen.admin.jobs.state.${option}` as MessageKey)}
            </button>
          ))}
        </div>
        <div role="group" aria-label={t('screen.admin.jobs.flagFilter')} className="flex flex-wrap gap-2">
          {/* Each row has its own way back to everything: a flag stays on when only the state is cleared. */}
          <button type="button" aria-pressed={flag === undefined} onClick={() => update({ flag: undefined })} className={chipClass(flag === undefined)}>
            {t('screen.admin.jobs.filterAll')}
          </button>
          {FLAGS.map((option) => (
            <button
              key={option}
              type="button"
              aria-pressed={flag === option}
              onClick={() => update({ flag: flag === option ? undefined : option })}
              className={chipClass(flag === option)}
            >
              {t(`screen.admin.jobs.flag.${option}` as MessageKey)}
            </button>
          ))}
        </div>
      </div>
      <div className="flex flex-col gap-5 lg:flex-row lg:items-start">
        <aside className={cn('flex flex-col gap-3 lg:w-[320px] lg:shrink-0', jobId && 'hidden lg:flex')}>
          <RegionState query={jobs} skeleton={<Skeleton className="h-40 w-full" />}>
            {jobs.data &&
              (jobs.data.items.length === 0 ? (
                <EmptyState compact icon={Briefcase} title={t('screen.admin.jobs.empty')} />
              ) : (
                <Card as="ul" padding="none"
                  aria-label={t('screen.admin.jobs.listLabel')}
                  className="flex flex-col divide-y divide-border overflow-hidden"
                >
                  {jobs.data.items.map((job) => (
                    <li key={job.id}>
                      <Link
                        to={`/quan-tri/cong-viec/${job.id}${search}`}
                        aria-current={job.id === jobId ? 'page' : undefined}
                        className={rowClass(job.id === jobId)}
                      >
                        <span className="text-label font-semibold line-clamp-2 wrap-anywhere" title={job.title}>
                          {job.title}
                        </span>
                        <span className="flex flex-wrap gap-1">
                          {/* On the chosen row's tint a badge of the same tint would lose its shape. */}
                          <StatusBadge tone={jobTone(job.state)} className={job.id === jobId ? 'bg-card ring-1 ring-border' : undefined}>
                            {t(`screen.admin.jobs.state.${job.state}` as MessageKey)}
                          </StatusBadge>
                          {job.overdue && <StatusBadge tone="problem">{t('screen.admin.jobs.flag.OVERDUE')}</StatusBadge>}
                          {job.frozen && <StatusBadge tone="problem">{t('screen.admin.jobs.flag.FROZEN')}</StatusBadge>}
                        </span>
                      </Link>
                    </li>
                  ))}
                </Card>
              ))}
          </RegionState>
          {pages > 1 && (
            <nav aria-label={t('screen.admin.jobs.pagination')} className="flex items-center justify-between gap-2">
              <Button variant="secondary" size="compact" disabled={page === 0} onClick={() => update({ page: page - 1 })}>
                {t('screen.admin.jobs.previous')}
              </Button>
              <span className="text-caption">{t('screen.admin.jobs.page', { page: page + 1, pages })}</span>
              <Button variant="secondary" size="compact" disabled={page + 1 >= pages} onClick={() => update({ page: page + 1 })}>
                {t('screen.admin.jobs.next')}
              </Button>
            </nav>
          )}
        </aside>
        <div className="flex min-w-0 grow flex-col gap-4">
          {jobId ? (
            <>
              <BackToList to={`/quan-tri/cong-viec${search}`} />
              <JobPanel key={jobId} jobId={jobId} />
            </>
          ) : (
            !!jobs.data?.items.length && (
              <Card as="p" dashed className="hidden text-body-sm text-muted-foreground lg:block">
                {t('screen.admin.jobs.pick')}
              </Card>
            )
          )}
        </div>
      </div>
    </div>
  )
}

function JobPanel({ jobId }: { jobId: string }) {
  const job = useQuery({
    queryKey: ['admin', 'jobs', 'detail', jobId],
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/jobs/{jobId}', { params: { path: { jobId } } })),
    retry: false,
  })
  return (
    <RegionState query={job} skeleton={<Skeleton className="h-64 w-full" />}>
      {job.data && <JobDetail job={job.data} />}
    </RegionState>
  )
}

function JobDetail({ job }: { job: OversightJob }) {
  return (
    <Card as="section" aria-labelledby="job-heading" className="flex flex-col gap-3 text-body-sm">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id="job-heading" className="min-w-0 text-h3 wrap-anywhere">
          {job.title}
        </h2>
        <StatusBadge tone={jobTone(job.state)}>{t(`screen.admin.jobs.state.${job.state}` as MessageKey)}</StatusBadge>
      </div>
      <p className="text-muted-foreground">
        {[
          job.customerName ? t('screen.admin.jobs.customer', { name: job.customerName }) : '',
          job.mentorName ? t('screen.admin.jobs.mentor', { name: job.mentorName }) : '',
          t('screen.admin.jobs.updated', { time: formatDayMonthTime(job.updatedAt) }),
        ]
          .filter((part) => part !== '')
          .join(' · ')}
      </p>
      {job.frozen && <p className="text-label text-destructive">{t('screen.admin.jobs.frozenLine')}</p>}
      <h3 className="text-label font-semibold">{t('screen.admin.jobs.milestones')}</h3>
      {job.milestones.length === 0 ? (
        <p className="text-muted-foreground">{t('screen.admin.jobs.noMilestones')}</p>
      ) : (
        // From 1280 px, where the card beside the sidebar and the list is wide enough, the state and the dates stand in
        // columns of one width, so they line up from row to row; below it they wrap under the title.
        <ul className="flex flex-col divide-y divide-border">
          {job.milestones.map((milestone) => (
            <li key={milestone.id} className="grid gap-x-3 gap-y-1 py-2 xl:grid-cols-[minmax(0,1fr)_9rem_9rem] xl:items-start">
              <span className="min-w-0 text-label wrap-anywhere">{t('screen.admin.jobs.milestone', { n: milestone.number, title: milestone.title })}</span>
              <span>
                <StatusBadge tone={milestoneStateTone(milestone.state)}>
                  {t(`screen.admin.jobs.milestoneState.${milestone.state}` as MessageKey)}
                </StatusBadge>
              </span>
              <span className="flex flex-col">
                {milestone.dueOn && <span>{t('screen.admin.jobs.due', { date: formatCalendarDayMonth(milestone.dueOn) })}</span>}
                {milestone.overdueSince && (
                  <span className="text-destructive">{t('screen.admin.jobs.overdueSince', { date: formatDayMonth(milestone.overdueSince) })}</span>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
      <div>
        <Link to={`/quan-tri/nhat-ky?jobId=${job.id}`} className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
          {t('screen.admin.jobs.auditLink')}
        </Link>
      </div>
    </Card>
  )
}
