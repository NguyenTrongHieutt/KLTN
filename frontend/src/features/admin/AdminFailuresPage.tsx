import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { CircleCheck } from 'lucide-react'
import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import type { components } from '@/api/schema'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { EmptyState } from '@/components/ui/empty-state'
import { t } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { OVERVIEW_QUERY_KEY } from './adminApi'
import { StepUpDialog } from './StepUpDialog'
import { Card } from '@/components/ui/card'

type Failures = components['schemas']['FailuresView']

const FAILURES_QUERY_KEY = ['admin', 'failures'] as const

/**
 * ADM-7 (`/quan-tri/thao-tac-loi`, FR-64, AD-6, AD-9, SG-10): what failed for good, in one place. A failed
 * operation is retried behind the step-up from its first attempt, reading back first so no effect repeats;
 * a failed Dispute execution is retried on ADM-4; stalled event publications are listed. vibefix scans no
 * code (2026-11-12), so there is no false-positive queue.
 */
export function AdminFailuresPage() {
  usePageTitle(t('screen.admin.failures.title'))
  const failures = useQuery({
    queryKey: FAILURES_QUERY_KEY,
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/failures')),
    retry: false,
  })
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.failures.heading')}</PageHeading>
      <RegionState query={failures} skeleton={<Skeleton className="h-96 w-full" />}>
        {failures.data && <Queues failures={failures.data} />}
      </RegionState>
    </div>
  )
}

function Queues({ failures }: { failures: Failures }) {
  const toasts = useToasts()
  const queryClient = useQueryClient()
  const [retrying, setRetrying] = useState<string>()
  const settle = (saved: Failures) => {
    queryClient.setQueryData(FAILURES_QUERY_KEY, saved)
    void queryClient.invalidateQueries({ queryKey: OVERVIEW_QUERY_KEY })
  }
  const retry = useMutation({
    mutationFn: ({ operationId, code }: { operationId: string; code: string }) =>
      unwrap(
        apiClient.POST('/api/v1/admin/failures/operations/{operationId}/retry', {
          params: { path: { operationId } },
          body: { stepUpCode: code },
        }),
      ),
    onSuccess: (saved) => {
      settle(saved)
      setRetrying(undefined)
      toasts.success(t('screen.admin.failures.retried'))
    },
  })
  return (
    <div className="flex flex-col gap-5">
      <Section title={t('screen.admin.failures.operations')} empty={failures.operations.length === 0}>
        {failures.operations.map((operation) => (
          <li key={operation.id} className="flex flex-wrap items-start justify-between gap-3 p-4 text-body-sm">
            <div className="flex min-w-0 flex-[1_1_15rem] flex-col gap-0.5">
              <span className="font-mono text-caption break-all">{operation.type}</span>
              <span>{t('screen.admin.failures.operationLine', { error: operation.errorCode, attempts: operation.attempts })}</span>
              <span className="text-caption text-muted-foreground">
                {formatDayMonthTime(operation.failedAt)}
                {operation.jobId && (
                  <>
                    {' · '}
                    <Link to={`/quan-tri/cong-viec/${operation.jobId}`} className="text-primary underline-offset-4 hover:underline">
                      {t('screen.admin.failures.job')}
                    </Link>
                  </>
                )}
              </span>
            </div>
            <Button type="button" size="compact" onClick={() => setRetrying(operation.id)}>
              {t('screen.admin.failures.retry')}
            </Button>
          </li>
        ))}
      </Section>
      <Section title={t('screen.admin.failures.executions')} empty={failures.executions.length === 0}>
        {failures.executions.map((execution) => (
          <li key={execution.disputeId} className="flex flex-wrap items-start justify-between gap-3 p-4 text-body-sm">
            <div className="flex min-w-0 flex-[1_1_15rem] flex-col gap-0.5">
              <span>{t('screen.admin.failures.executionLine', { step: execution.step + 1 })}</span>
              <span className="text-caption text-muted-foreground wrap-anywhere">
                {formatDayMonthTime(execution.failedAt)} · {execution.failure}
              </span>
            </div>
            <Link to={`/quan-tri/tranh-chap/${execution.disputeId}`} className={buttonVariants({ variant: 'secondary', size: 'compact' })}>
              {t('screen.admin.failures.openDispute')}
            </Link>
          </li>
        ))}
      </Section>
      <Section title={t('screen.admin.failures.stalled')} empty={failures.stalledEvents.length === 0}>
        {failures.stalledEvents.map((event) => (
          <li key={event.id} className="flex flex-col gap-0.5 p-4 text-body-sm">
            <span className="font-mono text-caption break-all">{event.eventType}</span>
            <span className="text-caption text-muted-foreground break-all">
              {t('screen.admin.failures.stalledLine', { listener: event.listenerId, attempts: event.attempts })} ·{' '}
              {formatDayMonthTime(event.stalledAt)}
            </span>
          </li>
        ))}
      </Section>
      <StepUpDialog
        open={retrying !== undefined}
        onOpenChange={(open) => !open && setRetrying(undefined)}
        confirmLabel={t('screen.admin.failures.retry')}
        pending={retry.isPending}
        summary={
          <p className="text-body-sm font-semibold wrap-anywhere">
            {t('screen.admin.failures.retrySummary', {
              type: failures.operations.find((operation) => operation.id === retrying)?.type ?? '',
            })}
          </p>
        }
        onConfirm={(code, refused) => retrying && retry.mutate({ operationId: retrying, code }, { onError: refused })}
      />
    </div>
  )
}

function Section({ title, empty, children }: { title: string; empty: boolean; children: ReactNode }) {
  return (
    <section className="flex flex-col gap-2">
      <h2 className="text-h2">{title}</h2>
      {empty ? (
        <EmptyState compact icon={CircleCheck} title={t('screen.admin.failures.empty')} />
      ) : (
        <Card as="ul" padding="none" className="flex flex-col divide-y divide-border overflow-hidden">{children}</Card>
      )}
    </section>
  )
}
