import { Dialog } from '@base-ui/react/dialog'
import { UserSearch } from 'lucide-react'
import { useId, useState, type FormEvent } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { DescriptionList } from '@/components/ui/description-list'
import { EmptyState } from '@/components/ui/empty-state'
import { erasureBlockerText } from '@/features/identity/erasureBlockers'
import { t, type MessageKey } from '@/i18n/t'
import { formatCalendarDate, formatDate, formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  useAdminUser,
  useAdminUsers,
  useEraseUser,
  useUserCommand,
  type AdminUser,
  type PersonLink,
  type UserFilter,
  type UserQuery,
} from './adminUsersApi'
import { BackToList } from './BackToList'
import { chipClass, rowClass } from './listStyles'
import { formatRecordTime } from './recordTime'
import { StepUpDialog } from './StepUpDialog'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

const FILTERS: UserFilter[] = ['LOCKED', 'VERIFIED', 'LOW_FEEDBACK', 'LOW_CUSTOMER_FEEDBACK']

const PAGE_SIZE = 20

function readQuery(params: URLSearchParams): UserQuery {
  const status = FILTERS.find((candidate) => candidate === params.get('status'))
  const page = Math.max(1, Number.parseInt(params.get('page') ?? '1', 10) || 1) - 1
  return { q: params.get('q') ?? undefined, status, page }
}

function nameOf(user: { name?: string; githubLogin?: string }): string {
  return user.name ?? (user.githubLogin ? `@${user.githubLogin}` : t('screen.admin.users.unnamed'))
}

/**
 * ADM-2 (`/quan-tri/nguoi-dung/{accountId?}`, FR-5, FR-59, FR-78, AD-19, UX-DR46, UX-DR69, UX-DR81, UX-DR110):
 * the search with status chips, and the chosen account with its verification, the accounts that may be the
 * same person (by kind, never a value), its history, and the private feedback about it as a Mentor, which only
 * Administrators read, with its Empty state while there is none, and in a block of its own the feedback about it
 * as a Customer who led their own Jobs (never merged with the Mentor's). No account carries a role (Story 20.3): a
 * person's roles are per Job. Locking and unlocking take a reason; nobody is approved, verified, or revoked
 * here (Story 19.7), while the old revocations stay readable in the history.
 */
export function AdminUsersPage() {
  usePageTitle(t('screen.admin.users.title'))
  const { accountId } = useParams()
  const [params, setParams] = useSearchParams()
  const query = readQuery(params)
  const users = useAdminUsers(query)
  const [text, setText] = useState(query.q ?? '')
  const searchId = useId()

  function update(next: Partial<UserQuery>) {
    const merged = { ...query, ...next }
    const search = new URLSearchParams()
    if (merged.q) search.set('q', merged.q)
    if (merged.status) search.set('status', merged.status)
    search.set('page', `${merged.page + 1}`)
    setParams(search)
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    update({ q: text.trim() || undefined, page: 0 })
  }

  const rows = users.data?.items ?? []
  const pages = Math.max(1, Math.ceil((users.data?.total ?? 0) / PAGE_SIZE))
  const search = params.toString() ? `?${params.toString()}` : ''

  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.users.heading')}</PageHeading>
      {/* Below 1024 px an open account takes the place of the search, the filters and the list. */}
      <form role="search" onSubmit={submit} className={cn('flex flex-wrap items-end gap-2', accountId && 'hidden lg:flex')}>
        <div className="flex min-w-0 grow flex-col gap-1">
          <label htmlFor={searchId} className="text-label">
            {t('screen.admin.users.search')}
          </label>
          <input
            id={searchId}
            type="search"
            value={text}
            maxLength={100}
            onChange={(event) => setText(event.target.value)}
            className={inputClass}
          />
        </div>
        <Button type="submit">{t('screen.admin.users.find')}</Button>
      </form>
      <Chips
        label={t('screen.admin.users.statusFilter')}
        all={t('screen.admin.users.filterAll')}
        options={FILTERS}
        current={query.status}
        text={(status) => t(`screen.admin.users.filter.${status}` as MessageKey)}
        onPick={(status) => update({ status, page: 0 })}
        className={accountId ? 'hidden lg:flex' : undefined}
      />
      <div className="flex flex-col gap-5 lg:flex-row lg:items-start">
        <aside className={cn('flex flex-col gap-3 lg:w-[320px] lg:shrink-0', accountId && 'hidden lg:flex')}>
          <RegionState query={users} skeleton={<Skeleton className="h-40 w-full" />}>
            {rows.length === 0 ? (
              <EmptyState compact icon={UserSearch} title={t('screen.admin.users.empty')} />
            ) : (
              <Card as="ul" padding="none"
                aria-label={t('screen.admin.users.listLabel')}
                className="flex flex-col divide-y divide-border overflow-hidden"
              >
                {rows.map((row) => (
                  <li key={row.id}>
                    <Link
                      to={`/quan-tri/nguoi-dung/${row.id}${search}`}
                      aria-current={row.id === accountId ? 'page' : undefined}
                      className={rowClass(row.id === accountId)}
                    >
                      <span className="text-label font-semibold line-clamp-2 wrap-anywhere" title={nameOf(row)}>
                        {nameOf(row)}
                      </span>
                      <span className="text-caption text-muted-foreground">
                        {[
                          row.status ? t(`screen.admin.users.status.${row.status}` as MessageKey) : '',
                          row.locked ? t('screen.admin.users.locked') : '',
                        ]
                          .filter((part) => part !== '')
                          .join(' · ')}
                      </span>
                    </Link>
                  </li>
                ))}
              </Card>
            )}
          </RegionState>
          {pages > 1 && (
            <nav aria-label={t('screen.admin.users.pagination')} className="flex items-center justify-between gap-2">
              <Button variant="secondary" size="compact" disabled={query.page === 0} onClick={() => update({ page: query.page - 1 })}>
                {t('screen.admin.users.previous')}
              </Button>
              <span className="text-caption">{t('screen.admin.users.page', { page: query.page + 1, pages })}</span>
              <Button
                variant="secondary"
                size="compact"
                disabled={query.page + 1 >= pages}
                onClick={() => update({ page: query.page + 1 })}
              >
                {t('screen.admin.users.next')}
              </Button>
            </nav>
          )}
        </aside>
        <div className="flex min-w-0 grow flex-col gap-4">
          {accountId ? (
            <>
              <BackToList to={`/quan-tri/nguoi-dung${search}`} />
              <UserPanel key={accountId} accountId={accountId} />
            </>
          ) : (
            rows.length > 0 && (
              <Card as="p" dashed className="hidden text-body-sm text-muted-foreground lg:block">
                {t('screen.admin.users.pick')}
              </Card>
            )
          )}
        </div>
      </div>
    </div>
  )
}

function Chips<T extends string>({
  label,
  all,
  options,
  current,
  text,
  onPick,
  className,
}: {
  label: string
  /** The first chip, chosen while nothing narrows the list. */
  all: string
  options: T[]
  current?: T
  text: (option: T) => string
  onPick: (option: T | undefined) => void
  className?: string
}) {
  return (
    <div role="group" aria-label={label} className={cn('flex flex-wrap gap-2', className)}>
      <button type="button" aria-pressed={current === undefined} onClick={() => onPick(undefined)} className={chipClass(current === undefined)}>
        {all}
      </button>
      {options.map((option) => (
        <button
          key={option}
          type="button"
          aria-pressed={current === option}
          onClick={() => onPick(current === option ? undefined : option)}
          className={chipClass(current === option)}
        >
          {text(option)}
        </button>
      ))}
    </div>
  )
}

type Asking = 'lock' | 'unlock'

function UserPanel({ accountId }: { accountId: string }) {
  const user = useAdminUser(accountId)
  return (
    <RegionState query={user} skeleton={<Skeleton className="h-96 w-full" />}>
      {user.data && <UserDetail user={user.data} />}
    </RegionState>
  )
}

function UserDetail({ user }: { user: AdminUser }) {
  const [asking, setAsking] = useState<Asking>()
  const verified = user.verification?.current === true
  return (
    <>
      <Card as="section" aria-labelledby="user-heading" className="flex flex-col gap-3 text-body-sm">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <h2 id="user-heading" className="text-h3 wrap-anywhere">
            {nameOf(user)}
          </h2>
          {user.lockedAt && (
            <StatusBadge tone="problem">
              {t('screen.admin.users.locked')}
            </StatusBadge>
          )}
        </div>
        <DescriptionList
          items={[
            ...(user.githubLogin ? [{ term: t('screen.admin.users.github'), value: `@${user.githubLogin}` }] : []),
            ...(user.email ? [{ term: t('screen.admin.users.email'), value: user.email }] : []),
            { term: t('screen.admin.users.createdAt'), value: formatDate(user.createdAt) },
            {
              term: t('screen.admin.users.verification'),
              value: user.verification
                ? t(verified ? 'screen.admin.users.verifiedUntil' : 'screen.admin.users.verificationExpired', {
                    method: t(`screen.admin.users.method.${user.verification.method}` as MessageKey),
                    date: formatCalendarDate(user.verification.validUntil),
                  })
                : t('screen.admin.users.unverified'),
            },
            ...(user.lockReason ? [{ term: t('screen.admin.users.lockReason'), value: user.lockReason }] : []),
          ]}
        />
        <div className="flex flex-wrap gap-2">
          {user.lockedAt ? (
            <Button type="button" variant="secondary" onClick={() => setAsking('unlock')}>
              {t('screen.admin.users.unlock')}
            </Button>
          ) : (
            <Button type="button" variant="destructive" onClick={() => setAsking('lock')}>
              {t('screen.admin.users.lock')}
            </Button>
          )}
          <Link to={`/quan-tri/nhat-ky?accountId=${user.id}`} className={buttonVariants({ variant: 'secondary' })}>
            {t('screen.admin.users.auditLink')}
          </Link>
        </div>
        <p className="text-caption text-muted-foreground">
          {t(user.lockedAt ? 'screen.admin.users.unlockNote' : 'screen.admin.users.lockNote')}
        </p>
      </Card>
      {user.deletionRequest && <DeletionSection user={user} />}
      <PersonLinks links={user.personLinks} />
      <Card as="section" aria-labelledby="feedback-heading" className="flex flex-col gap-2 text-body-sm">
        <h3 id="feedback-heading" className="text-h3">
          {t('screen.admin.users.feedback')}
        </h3>
        <p className="text-caption text-muted-foreground">{t('screen.admin.users.feedbackPrivate')}</p>
        {user.feedback ? (
          <>
            <p className="tabular-nums">
              {t('screen.admin.users.feedbackSummary', { average: user.feedback.average.toLocaleString('vi-VN'), n: user.feedback.count })}
            </p>
            {user.feedback.comments.length > 0 && (
              <ul aria-labelledby="feedback-heading" tabIndex={0} className="flex max-h-80 flex-col gap-1 overflow-y-auto">
                {user.feedback.comments.map((comment, index) => (
                  <li key={index} className="rounded-md bg-muted p-2 wrap-anywhere whitespace-pre-line">
                    {comment}
                  </li>
                ))}
              </ul>
            )}
          </>
        ) : (
          <p className="text-muted-foreground">{t('screen.admin.users.feedbackEmpty')}</p>
        )}
      </Card>
      <Card as="section" aria-labelledby="customer-feedback-heading" className="flex flex-col gap-2 text-body-sm">
        <h3 id="customer-feedback-heading" className="text-h3">
          {t('screen.admin.users.customerFeedback')}
        </h3>
        <p className="text-caption text-muted-foreground">{t('screen.admin.users.customerFeedbackPrivate')}</p>
        {user.customerFeedback ? (
          <>
            <p className="tabular-nums">
              {t('screen.admin.users.feedbackSummary', {
                average: user.customerFeedback.average.toLocaleString('vi-VN'),
                n: user.customerFeedback.count,
              })}
            </p>
            {user.customerFeedback.comments.length > 0 && (
              <ul
                aria-labelledby="customer-feedback-heading"
                tabIndex={0}
                className="flex max-h-80 flex-col gap-1 overflow-y-auto"
              >
                {user.customerFeedback.comments.map((comment, index) => (
                  <li key={index} className="rounded-md bg-muted p-2 wrap-anywhere whitespace-pre-line">
                    {comment}
                  </li>
                ))}
              </ul>
            )}
          </>
        ) : (
          <p className="text-muted-foreground">{t('screen.admin.users.customerFeedbackEmpty')}</p>
        )}
      </Card>
      <Card as="section" aria-labelledby="history-heading" className="flex flex-col gap-2 text-body-sm">
        <h3 id="history-heading" className="text-h3">
          {t('screen.admin.users.history')}
        </h3>
        {user.history.length === 0 ? (
          <p className="text-muted-foreground">{t('screen.admin.users.noHistory')}</p>
        ) : (
          <ul aria-labelledby="history-heading" tabIndex={0} className="flex max-h-80 flex-col gap-2 overflow-y-auto">
            {user.history.map((action, index) => (
              <li key={index} className="flex flex-col gap-0.5">
                <span className="text-label">
                  {t(`screen.admin.users.action.${action.action}` as MessageKey)} · {formatRecordTime(action.actedAt)}
                  {action.actedBy ? ` · ${action.actedBy}` : ''}
                </span>
                <span className="wrap-anywhere text-muted-foreground">{action.reason}</span>
              </li>
            ))}
          </ul>
        )}
      </Card>
      {asking && <ReasonDialog user={user} action={asking} onClose={() => setAsking(undefined)} />}
    </>
  )
}

/**
 * "Tài khoản có thể cùng một người" (AD-19): each other account sharing a verified email or LinkedIn
 * signal with this one, by kind only; an erased account has no name and no page to open.
 */
function PersonLinks({ links }: { links: PersonLink[] }) {
  return (
    <Card as="section" aria-labelledby="links-heading" className="flex flex-col gap-2 text-body-sm">
      <h3 id="links-heading" className="text-h3">
        {t('screen.admin.users.personLinks.title')}
      </h3>
      <p className="text-caption text-muted-foreground">{t('screen.admin.users.personLinks.note')}</p>
      {links.length === 0 ? (
        <p className="text-muted-foreground">{t('screen.admin.users.personLinks.empty')}</p>
      ) : (
        <ul className="flex flex-col gap-2">
          {links.map((link) => (
            <li key={link.accountId} className="flex flex-wrap items-center gap-2">
              {link.erased ? (
                <span className="text-label text-muted-foreground">{t('screen.admin.users.personLinks.erased')}</span>
              ) : (
                <Link
                  to={`/quan-tri/nguoi-dung/${link.accountId}`}
                  className="min-w-0 wrap-anywhere text-label text-primary underline-offset-4 hover:underline"
                >
                  {link.name || t('screen.admin.users.unnamed')}
                </Link>
              )}
              {link.locked && !link.erased && (
                <StatusBadge tone="problem">
                  {t('screen.admin.users.personLinks.locked')}
                </StatusBadge>
              )}
              <span className="text-caption text-muted-foreground">
                {t('screen.admin.users.personLinks.createdAt', { date: formatDate(link.createdAt) })}
              </span>
              {link.kinds.map((kind) => (
                <StatusBadge key={kind} tone="neutral">
                  {t(`screen.admin.users.personLinks.kind.${kind}` as MessageKey)}
                </StatusBadge>
              ))}
            </li>
          ))}
        </ul>
      )}
    </Card>
  )
}

/**
 * The person's account deletion request (NFR-11, AD-24): when it was sent, what keeps it waiting (each Job
 * linked to ADM-5), and "Xác nhận xóa tài khoản" behind the step-up once nothing does.
 */
function DeletionSection({ user }: { user: AdminUser }) {
  const toasts = useToasts()
  const navigate = useNavigate()
  const erase = useEraseUser(user.id)
  const [stepUp, setStepUp] = useState(false)
  const [error, setError] = useState<string>()
  const deletion = user.deletionRequest!
  return (
    <Card as="section" aria-labelledby="deletion-heading" className="flex flex-col gap-2 text-body-sm">
      <h3 id="deletion-heading" className="text-h3">
        {t('screen.admin.users.deletion.title')}
      </h3>
      <p>{t('screen.admin.users.deletion.requested', { time: formatDayMonthTime(deletion.requestedAt) })}</p>
      {deletion.blockers.length > 0 ? (
        <div className="flex flex-col gap-1">
          <p className="text-label">{t('screen.admin.users.deletion.waiting')}</p>
          <ul className="flex flex-col gap-1">
            {deletion.blockers.map((blocker, index) => (
              <li key={`${blocker.reason}-${blocker.jobId ?? ''}-${index}`}>
                {blocker.jobId ? (
                  <Link to={`/quan-tri/cong-viec/${blocker.jobId}`} className="text-primary underline-offset-4 hover:underline">
                    {erasureBlockerText(blocker, 'admin')}
                  </Link>
                ) : (
                  erasureBlockerText(blocker, 'admin')
                )}
              </li>
            ))}
          </ul>
          <p className="text-caption text-muted-foreground">{t('screen.admin.users.deletion.lockFirst')}</p>
        </div>
      ) : (
        <p className="text-caption text-muted-foreground">{t('screen.admin.users.deletion.effects')}</p>
      )}
      {error && (
        <p role="alert" className="text-destructive">
          {error}
        </p>
      )}
      <div>
        <Button type="button" variant="destructive" disabled={deletion.blockers.length > 0} onClick={() => setStepUp(true)}>
          {t('screen.admin.users.deletion.confirm')}
        </Button>
      </div>
      <StepUpDialog
        open={stepUp}
        onOpenChange={setStepUp}
        confirmLabel={t('screen.admin.users.deletion.confirm')}
        pending={erase.isPending}
        summary={
          <p className="text-body-sm font-semibold wrap-anywhere">
            {t('screen.admin.users.deletion.summary', { name: nameOf(user) })}
          </p>
        }
        onConfirm={(code, refused) =>
          erase.mutate(code, {
            onSuccess: () => {
              toasts.success(t('screen.admin.users.deletion.done'))
              navigate('/quan-tri/nguoi-dung')
            },
            onError: (failure) => {
              refused(failure)
              setError(problemMessage(failure, { module: 'identity' }).text)
            },
          })
        }
      />
    </Card>
  )
}

/** Lock or unlock: what follows, and the reason the person reads. */
function ReasonDialog({ user, action, onClose }: { user: AdminUser; action: Asking; onClose: () => void }) {
  const toasts = useToasts()
  const command = useUserCommand(user.id)
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()
  const reasonId = useId()

  function submit(event: FormEvent) {
    event.preventDefault()
    if (reason.trim() === '') {
      return
    }
    command.mutate(
      { action, reason: reason.trim() },
      {
        onSuccess: () => {
          toasts.success(t(`screen.admin.users.done.${action}` as MessageKey))
          setReason('')
          onClose()
        },
        onError: (failure) => setError(problemMessage(failure, { module: 'identity' }).text),
      },
    )
  }

  return (
    // Not closed while the request runs: its outcome is told by callbacks that an unmounted dialog never gets.
    <Dialog.Root open onOpenChange={(next) => !next && !command.isPending && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup>
          <form onSubmit={submit} className="flex flex-col gap-4">
            <Dialog.Title className="text-h2 wrap-anywhere">
              {t(`screen.admin.users.ask.${action}` as MessageKey, { name: nameOf(user) })}
            </Dialog.Title>
            <p className="text-body-sm">{t(`screen.admin.users.effects.${action}` as MessageKey)}</p>
            <label htmlFor={reasonId} className="text-label">
              {t('screen.admin.users.reason')}
            </label>
            <textarea
              id={reasonId}
              value={reason}
              maxLength={500}
              required
              onChange={(event) => setReason(event.target.value)}
              className={cn(inputClass, 'min-h-24')}
            />
            {error && (
              <p role="alert" className="text-body-sm text-destructive">
                {error}
              </p>
            )}
            <div className="flex flex-wrap justify-end gap-2">
              <Dialog.Close disabled={command.isPending} render={<Button type="button" variant="secondary" />}>
                {t('screen.admin.users.back')}
              </Dialog.Close>
              <Button
                type="submit"
                variant={action === 'unlock' ? 'primary' : 'destructive'}
                disabled={command.isPending || reason.trim() === ''}
              >
                {t(`screen.admin.users.confirm.${action}` as MessageKey)}
              </Button>
            </div>
          </form>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
