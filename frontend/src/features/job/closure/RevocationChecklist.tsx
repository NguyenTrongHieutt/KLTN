import { Dialog } from '@base-ui/react/dialog'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useId, useState, type ReactNode } from 'react'
import type { components } from '@/api/schema'
import { TermHint } from '@/components/TermHint'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { NOTIFICATION_QUERY_KEY } from '@/features/notification/api'
import { t, type MessageKey } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Step } from './Step'

type Item = components['schemas']['RevocationItemView']
type Outcome = 'REMOVED' | 'ROTATED'

/** How many leavers' items stand open on the Job's page before the rest fold, so the page below stays in reach. */
const SHOWN_ON_PAGE = 3

const checklistKey = (jobId: string) => ['revocation-checklist', jobId] as const

function useChecklist(jobId: string) {
  return useQuery({
    queryKey: checklistKey(jobId),
    queryFn: () =>
      unwrap(apiClient.GET('/api/v1/boards/{boardId}/revocation-checklist', { params: { path: { boardId: jobId } } })),
    retry: false,
  })
}

/**
 * The Revocation Checklist (FR-66, UX-DR51, UX-DR55): when the Job ended, the Customer removes each access
 * they gave outside GitHub, with the identifiers the Mentor and the Crew entered and plain guidance, and
 * confirms it as "Đã gỡ quyền" or "Đã đổi khóa" after a short confirmation. Closure never waits for it.
 * The Mentor sees each item done or pending only. Nothing shows for a Job without External Access. A leaver's items are
 * {@link LeaverRevocations}'.
 */
export function RevocationChecklist({ jobId }: { jobId: string }) {
  const view = useChecklist(jobId).data
  const items = view?.items.filter((item) => !item.memberLogin) ?? []
  if (!view || items.length === 0) {
    return null
  }
  return view.audience === 'CUSTOMER' ? (
    <CustomerChecklist
      jobId={jobId}
      items={items}
      title={<TermHint term="revocationChecklist" />}
      lead={t('screen.closure.revocation.lead')}
      nested
    />
  ) : (
    <Steps items={items} />
  )
}

/**
 * The Customer's JOB-1 in every state (FR-66, R15, Story 21.6): each member who left has one item per External Access
 * item of the Agreement, identifier given or not, since the platform cannot know what the Customer granted; each is
 * ticked on its own, and a ticked one leaves the list. Nothing shows while none is open, and only the Customer reads them.
 */
export function LeaverRevocations({ jobId }: { jobId: string }) {
  const items = useChecklist(jobId).data?.items.filter((item) => item.memberLogin && !item.done) ?? []
  if (items.length === 0) {
    return null
  }
  return (
    <CustomerChecklist
      jobId={jobId}
      items={items}
      title={t('screen.closure.revocation.memberTitle')}
      lead={t('screen.closure.revocation.memberLead')}
    />
  )
}

/** The Mentor's view: the Customer's step per item, done or pending. */
function Steps({ items }: { items: Item[] }) {
  const ids = useId()
  return (
    <section aria-labelledby={`${ids}-title`} className="flex flex-col gap-2">
      <h3 id={`${ids}-title`} className="text-label font-semibold">
        <TermHint term="revocationChecklist" />
      </h3>
      <ul className="flex flex-col gap-1.5 text-body-sm">
        {items.map((item) => (
          <Step key={item.accessId} done={item.done} text={t('screen.closure.revocation.step', { system: item.system })} />
        ))}
      </ul>
    </section>
  )
}

function CustomerChecklist({
  jobId,
  items,
  title,
  lead,
  nested = false,
}: {
  jobId: string
  items: Item[]
  title: ReactNode
  lead: string
  /** A muted box inside the closure section's card; otherwise a card of its own on the page, its long list folded. */
  nested?: boolean
}) {
  const ids = useId()
  const toasts = useToasts()
  const client = useQueryClient()
  const [asking, setAsking] = useState<{ item: Item; outcome: Outcome }>()
  const [error, setError] = useState<string>()
  const confirm = useMutation({
    mutationFn: ({ item, outcome }: { item: Item; outcome: Outcome }) =>
      unwrap(
        apiClient.POST('/api/v1/boards/{boardId}/revocation-checklist/{accessId}', {
          params: { path: { boardId: jobId, accessId: item.accessId } },
          body: { outcome, memberLogin: item.memberLogin },
        }),
      ),
    // Here, first: the last open item empties a list, which unmounts this, and TanStack skips `mutate`'s callbacks.
    onSuccess: (next) => {
      setAsking(undefined)
      setError(undefined)
      toasts.success(t('screen.closure.revocation.saved'))
      client.setQueryData(checklistKey(jobId), next)
      void client.invalidateQueries({ queryKey: NOTIFICATION_QUERY_KEY })
    },
  })
  const row = (item: Item) => (
    <li
      key={`${item.accessId}-${item.memberLogin ?? ''}`}
      className="flex min-w-0 flex-col gap-1.5 rounded-md border border-border bg-card p-3"
    >
      <p className="font-semibold wrap-anywhere">
        {item.memberLogin
          ? t('screen.closure.revocation.memberItem', { system: item.system, login: item.memberLogin })
          : item.system}{' '}
        <span className="text-caption font-normal text-muted-foreground">
          {t(`screen.closure.revocation.environment.${item.environment}` as MessageKey)} ·{' '}
          {t(`screen.closure.revocation.level.${item.accessLevel}` as MessageKey)}
        </span>
      </p>
      {item.identifiers.length > 0 ? (
        <div>
          <p>{t('screen.closure.revocation.identifiers')}</p>
          <ul className="flex flex-col gap-0.5">
            {item.identifiers.map((identifier) => (
              <li key={`${identifier.githubLogin}-${identifier.identifier}`}>
                <code className="font-mono text-caption break-all">{identifier.identifier}</code>{' '}
                <span className="text-caption text-muted-foreground">(@{identifier.githubLogin})</span>
              </li>
            ))}
          </ul>
        </div>
      ) : (
        <p>{t('screen.closure.revocation.noIdentifiers')}</p>
      )}
      <p className="text-muted-foreground wrap-anywhere">
        {t('screen.closure.revocation.guidance', { system: item.system })}
      </p>
      {item.done && item.confirmedAt ? (
        <p className="text-caption text-success">
          {t(item.outcome === 'ROTATED' ? 'screen.closure.revocation.doneRotated' : 'screen.closure.revocation.doneRemoved', {
            time: formatDayMonthTime(item.confirmedAt),
          })}
        </p>
      ) : (
        <div className="flex flex-wrap gap-2">
          {/* Two answers of equal weight, and one pair for each item: neither is the page's primary action. */}
          <Button type="button" size="compact" variant="secondary" onClick={() => setAsking({ item, outcome: 'REMOVED' })}>
            {t('screen.closure.revocation.removed')}
          </Button>
          <Button type="button" size="compact" variant="secondary" onClick={() => setAsking({ item, outcome: 'ROTATED' })}>
            {t('screen.closure.revocation.rotated')}
          </Button>
        </div>
      )}
    </li>
  )
  const shown = nested ? items : items.slice(0, SHOWN_ON_PAGE)
  const folded = items.slice(shown.length)
  const Heading = nested ? 'h3' : 'h2'
  const content = (
    <>
      <Heading id={`${ids}-title`} className={nested ? 'text-label font-semibold' : 'text-h3'}>
        {title}
      </Heading>
      <p>{lead}</p>
      <ul className="flex flex-col gap-3">{shown.map(row)}</ul>
      {folded.length > 0 && (
        <details>
          <summary className="w-fit cursor-pointer py-3 text-primary underline-offset-4 hover:underline md:py-1.5">
            {t('screen.closure.revocation.more', { n: folded.length })}
          </summary>
          <ul className="mt-2 flex flex-col gap-3">{folded.map(row)}</ul>
        </details>
      )}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      <Dialog.Root open={asking !== undefined} onOpenChange={(next) => !next && setAsking(undefined)}>
        <Dialog.Portal>
          <DialogBackdrop className="z-[60]" />
          <DialogPopup size="sm" className="z-[70]">
            <Dialog.Title className="text-h2">
              {asking && t('screen.closure.revocation.confirmTitle', { system: asking.item.system })}
            </Dialog.Title>
            <Dialog.Description className="text-body-sm">
              {asking &&
                t(asking.outcome === 'ROTATED' ? 'screen.closure.revocation.rotated' : 'screen.closure.revocation.removed')}
              . {t('screen.closure.revocation.confirmBody')}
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
                  confirm.mutate(
                    { item: asking.item, outcome: asking.outcome },
                    {
                      onError: (failure) => {
                        setAsking(undefined)
                        setError(problemMessage(failure, { module: 'repo' }).text)
                      },
                    },
                  )
                }
              >
                {t('screen.closure.revocation.confirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
  return nested ? (
    <section aria-labelledby={`${ids}-title`} className="flex flex-col gap-3 rounded-md bg-muted p-3 text-body-sm">
      {content}
    </section>
  ) : (
    <Card as="section" aria-labelledby={`${ids}-title`} className="flex flex-col gap-3 text-body-sm">
      {content}
    </Card>
  )
}
