import type { ReactNode } from 'react'
import { StatusBadge } from '@/components/ui/status-badge'
import { initials } from '@/features/identity/personText'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'

/**
 * One person of a Job's Crew, drawn the same wherever the Crew is listed by name (DESIGN.md, Crew line): the avatar, the
 * name with their state as a Status badge, and under it the GitHub username and the join and leave dates, each as far as
 * the page's read gives them. A current member reads as in progress; a pick and one who left read neutral.
 *
 * @param children what the page adds under the line, such as the reason a member gave when leaving
 */
export function CrewLine({
  name,
  state,
  githubLogin,
  joinedAt,
  leftAt,
  children,
}: {
  name: string
  /** `ASSIGNED`, `ACTIVE` or `RELEASED` (AD-41). */
  state: string
  githubLogin?: string | null
  joinedAt?: string | null
  leftAt?: string | null
  children?: ReactNode
}) {
  return (
    <div className="flex items-start gap-3 text-body-sm">
      <span
        aria-hidden="true"
        className="flex size-10 shrink-0 items-center justify-center rounded-full bg-primary-soft text-label font-semibold text-primary"
      >
        {initials(name)}
      </span>
      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
          <span className="min-w-0 text-label font-semibold wrap-anywhere">{name}</span>
          <StatusBadge tone={state === 'ACTIVE' ? 'progress' : 'neutral'}>
            {t(`screen.crew.state.${state}` as MessageKey)}
          </StatusBadge>
        </div>
        {(githubLogin || joinedAt || leftAt) && (
          <p className="flex flex-wrap gap-x-3 text-caption text-muted-foreground">
            {githubLogin && <span className="min-w-0 font-mono break-all">@{githubLogin}</span>}
            {joinedAt && <span>{t('screen.crew.joined', { date: formatDayMonth(joinedAt) })}</span>}
            {leftAt && <span>{t('screen.crew.left', { date: formatDayMonth(leftAt) })}</span>}
          </p>
        )}
        {children}
      </div>
    </div>
  )
}
