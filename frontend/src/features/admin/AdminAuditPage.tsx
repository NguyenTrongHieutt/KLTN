import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { ScrollText } from 'lucide-react'
import { Fragment, useId, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/ui/empty-state'
import { t } from '@/i18n/t'
import { apiClient, unwrap } from '@/lib/apiClient'
import { Card } from '@/components/ui/card'
import { formatRecordTime } from './recordTime'

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

/** The objects a filter of this page can ask for, and the filter that takes their ID. */
const FILTER_OF: Record<string, 'jobId' | 'accountId'> = { 'job.job': 'jobId', 'identity.account': 'accountId' }

/** 44 px tall on the phone, whatever the text size of its cell. */
const LINK_CLASS = 'inline-block py-1 text-primary underline underline-offset-4 max-md:inline-flex max-md:min-h-tap-min max-md:items-center max-md:py-0'

/** A raw key or ID that may break after '.', ':' and '_', so it is not broken inside a word. */
function breakable(code: string) {
  return code.split(/(?<=[.:_])/).map((part, index) => (
    <Fragment key={index}>
      {index > 0 && <wbr />}
      {part}
    </Fragment>
  ))
}

/**
 * ADM-8 (`/quan-tri/nhat-ky`, FR-63, SG-28): the read-only Audit Log, newest first, by Job or by user,
 * with the actor, the time, the action, and the affected objects. An actor, an account, or a Job in a row filters the
 * log by itself, so nobody needs to know an ID to use the filters.
 */
export function AdminAuditPage() {
  usePageTitle(t('screen.admin.audit.title'))
  const [params, setParams] = useSearchParams()
  const jobId = params.get('jobId') ?? undefined
  const accountId = params.get('accountId') ?? undefined
  const page = Math.max(1, Number.parseInt(params.get('page') ?? '1', 10) || 1) - 1
  const [job, setJob] = useState(jobId ?? '')
  const [account, setAccount] = useState(accountId ?? '')
  const [error, setError] = useState<string>()
  const ids = useId()
  // The fields follow the address too, which a link in a row and the browser's Back change.
  const [shown, setShown] = useState({ jobId, accountId })
  if (shown.jobId !== jobId || shown.accountId !== accountId) {
    setShown({ jobId, accountId })
    setJob(jobId ?? '')
    setAccount(accountId ?? '')
    setError(undefined)
  }
  const entries = useQuery({
    queryKey: ['admin', 'audit', jobId, accountId, page],
    queryFn: () => unwrap(apiClient.GET('/api/v1/admin/audit', { params: { query: { jobId, accountId, page } } })),
    retry: false,
    // The rows and the pager stay while the next page loads.
    placeholderData: keepPreviousData,
  })

  function submit(event: FormEvent) {
    event.preventDefault()
    const next = new URLSearchParams()
    for (const [key, value] of [
      ['jobId', job.trim()],
      ['accountId', account.trim()],
    ]) {
      if (value === '') continue
      if (!UUID.test(value)) {
        setError(t('screen.admin.audit.badId'))
        return
      }
      next.set(key, value)
    }
    setError(undefined)
    setParams(next)
  }

  const pages = Math.max(1, Math.ceil((entries.data?.total ?? 0) / (entries.data?.size ?? 50)))
  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.audit.heading')}</PageHeading>
      <form role="search" onSubmit={submit} className="flex flex-wrap items-end gap-3">
        <div className="flex min-w-0 grow flex-col gap-1">
          <label htmlFor={`${ids}-job`} className="text-label">
            {t('screen.admin.audit.job')}
          </label>
          <input
            id={`${ids}-job`}
            value={job}
            aria-describedby={`${ids}-hint`}
            onChange={(event) => setJob(event.target.value)}
            className={inputClass}
          />
        </div>
        <div className="flex min-w-0 grow flex-col gap-1">
          <label htmlFor={`${ids}-account`} className="text-label">
            {t('screen.admin.audit.account')}
          </label>
          <input
            id={`${ids}-account`}
            value={account}
            aria-describedby={`${ids}-hint`}
            onChange={(event) => setAccount(event.target.value)}
            className={inputClass}
          />
        </div>
        <Button type="submit">{t('screen.admin.audit.filter')}</Button>
      </form>
      <p id={`${ids}-hint`} className="-mt-4 text-caption text-muted-foreground">
        {t('screen.admin.audit.idHint')}
      </p>
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      <RegionState query={entries} skeleton={<Skeleton className="h-64 w-full" />}>
        {entries.data &&
          (entries.data.items.length === 0 ? (
            <EmptyState compact icon={ScrollText} title={t('screen.admin.audit.empty')} />
          ) : (
            <Card padding="none" className="relative overflow-x-auto">
              {/* Below 768 px each entry is a card of its own (DESIGN.md, Data table). */}
              <table className="w-full text-left text-body-sm max-md:block">
                <caption className="sr-only">{t('screen.admin.audit.caption')}</caption>
                <thead className="border-b border-border bg-muted text-caption text-muted-foreground max-md:sr-only">
                  <tr>
                    <th scope="col" className="p-3">
                      {t('screen.admin.audit.time')}
                    </th>
                    <th scope="col" className="p-3">
                      {t('screen.admin.audit.actor')}
                    </th>
                    <th scope="col" className="p-3">
                      {t('screen.admin.audit.action')}
                    </th>
                    <th scope="col" className="p-3">
                      {t('screen.admin.audit.objects')}
                    </th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-border max-md:block">
                  {entries.data.items.map((entry) => (
                    <tr key={entry.id} className="max-md:flex max-md:flex-col max-md:p-3">
                      <td className="p-3 whitespace-nowrap tabular-nums max-md:p-0">{formatRecordTime(entry.occurredAt)}</td>
                      <td className="p-3 wrap-anywhere max-md:p-0">
                        {entry.system ? (
                          t('screen.admin.audit.system')
                        ) : entry.actorAccountId ? (
                          <Link to={`/quan-tri/nhat-ky?accountId=${entry.actorAccountId}`} className={LINK_CLASS}>
                            {entry.actorName ?? entry.actorAccountId}
                          </Link>
                        ) : (
                          entry.actorName
                        )}
                      </td>
                      <td className="p-3 font-mono text-caption wrap-break-word max-md:p-0">{breakable(entry.action)}</td>
                      <td className="p-3 font-mono text-caption wrap-break-word max-md:p-0">
                        <ul>
                          {entry.objects.map((object) => {
                            const name = breakable(`${object.type}:${object.id.slice(0, 8)}`)
                            const filter = FILTER_OF[object.type]
                            return (
                              <li key={`${object.type}:${object.id}`}>
                                {filter ? (
                                  <Link to={`/quan-tri/nhat-ky?${filter}=${object.id}`} className={LINK_CLASS}>
                                    {/* One box, so the flex link does not make each piece of the name an item. */}
                                    <span className="min-w-0">{name}</span>
                                  </Link>
                                ) : (
                                  name
                                )}
                              </li>
                            )
                          })}
                        </ul>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>
          ))}
      </RegionState>
      {pages > 1 && (
        <nav aria-label={t('screen.admin.audit.pagination')} className="flex items-center justify-between gap-2">
          <Button
            variant="secondary"
            size="compact"
            disabled={page === 0}
            onClick={() => {
              const next = new URLSearchParams(params)
              next.set('page', `${page}`)
              setParams(next)
            }}
          >
            {t('screen.admin.audit.previous')}
          </Button>
          <span className="text-caption">{t('screen.admin.audit.page', { page: page + 1, pages })}</span>
          <Button
            variant="secondary"
            size="compact"
            disabled={page + 1 >= pages}
            onClick={() => {
              const next = new URLSearchParams(params)
              next.set('page', `${page + 2}`)
              setParams(next)
            }}
          >
            {t('screen.admin.audit.next')}
          </Button>
        </nav>
      )}
    </div>
  )
}
