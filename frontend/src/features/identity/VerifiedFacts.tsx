import { BadgeCheck } from 'lucide-react'
import type { ReactNode } from 'react'
import { StatusBadge } from '@/components/ui/status-badge'
import { t } from '@/i18n/t'
import { formatMonthYear } from '@/lib/dates'
import { cn } from '@/lib/utils'
import type { FactKind, VerifiedFact } from './personApi'

/** The fixed order of the Verified facts (UX-DR96): GitHub, then LinkedIn, then the student facts. */
const ORDER: FactKind[] = ['GITHUB', 'LINKEDIN', 'STUDENT']

/** Every kind once, in the fixed order: a kind the server left out reads "Chưa xác minh". */
function inOrder(facts: VerifiedFact[]): VerifiedFact[] {
  return ORDER.map((kind) => facts.find((fact) => fact.kind === kind) ?? { kind })
}

/**
 * One Verified fact line of one's own pages (DESIGN.md, Verified fact line): the check mark, the fact in body-sm, then
 * its source and month in muted caption. Wrapped text starts under the fact, never under the mark.
 */
export function VerifiedLine({ fact, source }: { fact: ReactNode; source?: ReactNode }) {
  return (
    <p className="flex items-start gap-2 text-body-sm">
      <BadgeCheck aria-hidden="true" className="size-4 shrink-0 translate-y-0.5 text-success" />
      <span className="min-w-0 wrap-anywhere">
        <span>{fact}</span>
        {source && (
          <>
            {' '}
            <span className="text-caption text-muted-foreground">{source}</span>
          </>
        )}
      </span>
    </p>
  )
}

/**
 * The Verified fact lines (UX-DR96, UX-DR108) of PUB-4, CUS-12, CUS-13 and the Bid card: one line per fact, in the fixed
 * order, each with its source and month or "Chưa xác minh". The student's school, declared name and major show with
 * "Khai khi xác minh" while the owner shows them (X9); the school email never shows. Facts are text, never a control,
 * and come from `identity` only: nothing here is derived.
 */
export function VerifiedFactLines({ facts, compact = false }: { facts: VerifiedFact[]; compact?: boolean }) {
  return (
    <ul className={cn('flex flex-col', compact ? 'gap-1' : 'gap-1.5')}>
      {inOrder(facts).map((fact) => (
        <li key={fact.kind} className="flex items-start gap-1.5 text-body-sm">
          {fact.verifiedAt && <BadgeCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-success" />}
          {/* A fact not verified has no mark, and keeps the text column of the lines that have one. */}
          <span className={cn('flex min-w-0 flex-col gap-0.5', !fact.verifiedAt && 'ps-5.5')}>
            <span className="flex flex-wrap items-center gap-x-1.5">
              {/* Not verified, the student fact is named by what would verify it, never "đã xác minh". */}
              <span className="font-semibold">
                {fact.kind === 'STUDENT' && !fact.verifiedAt
                  ? t('screen.profile.verified.student')
                  : t(`screen.person.fact.${fact.kind}`)}
              </span>
              {fact.kind === 'GITHUB' && fact.githubLogin && (
                <span className="break-all">{t('screen.person.fact.githubLogin', { login: fact.githubLogin })}</span>
              )}
              {/* "Xác minh qua {nguồn} · {tháng/năm}", or "Chưa xác minh" in the neutral tone (UX-DR108). */}
              {fact.verifiedAt ? (
                <span className="text-caption text-muted-foreground">
                  {t(`screen.person.fact.via${fact.kind}`, { month: formatMonthYear(fact.verifiedAt) })}
                </span>
              ) : (
                <StatusBadge tone="neutral">{t('screen.person.fact.unverified')}</StatusBadge>
              )}
            </span>
            {fact.kind === 'STUDENT' && fact.verifiedAt && (fact.school || fact.name || fact.major) && (
              <span className="text-caption wrap-anywhere">
                {[fact.school, fact.name, fact.major].filter((part): part is string => !!part).join(' · ')}{' '}
                <span className="text-muted-foreground">({t('screen.person.fact.declared')})</span>
              </span>
            )}
          </span>
        </li>
      ))}
    </ul>
  )
}

/**
 * The Profile result card's fact chips (UX-DR100): "GitHub · {tháng/năm}", LinkedIn verified or "Chưa xác minh", and
 * "Sinh viên đã xác minh" only when held.
 */
export function VerifiedFactChips({ facts }: { facts: VerifiedFact[] }) {
  const all = inOrder(facts)
  const chips: { key: string; text: string; held: boolean }[] = []
  for (const fact of all) {
    if (fact.kind === 'STUDENT') {
      if (fact.verifiedAt) {
        chips.push({ key: fact.kind, text: t('screen.person.fact.STUDENT'), held: true })
      }
      continue
    }
    chips.push({
      key: fact.kind,
      text: fact.verifiedAt
        ? t(`screen.person.chip.${fact.kind}`, { month: formatMonthYear(fact.verifiedAt) })
        : t(`screen.person.chip.${fact.kind}Unverified`),
      held: !!fact.verifiedAt,
    })
  }
  return (
    <ul className="flex flex-wrap gap-1.5">
      {chips.map((chip) => (
        <li key={chip.key} className="flex min-w-0">
          <StatusBadge tone={chip.held ? 'done' : 'neutral'}>{chip.text}</StatusBadge>
        </li>
      ))}
    </ul>
  )
}
