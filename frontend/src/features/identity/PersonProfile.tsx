import { UserX } from 'lucide-react'
import { useId, type ReactNode } from 'react'
import { Card } from '@/components/ui/card'
import { cardSurface } from '@/components/ui/card-surface'
import { ClampedText } from '@/components/ui/clamped-text'
import { EmptyState } from '@/components/ui/empty-state'
import { cn } from '@/lib/utils'
import { Link } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { ReportUserMenu } from '@/features/abuse/ReportAbuseMenu'
import { OutsideLink, OutsideWarning } from '@/features/delivery/OutsideLink'
import { SkillChips } from '@/features/matching/SkillChips'
import type { HeadingLevel } from '@/features/reputation/headingLevel'
import { usePersonReputation } from '@/features/reputation/historyApi'
import { LevelHeading } from '@/features/reputation/LevelHeading'
import { RoleHistories } from '@/features/reputation/RoleHistories'
import { t } from '@/i18n/t'
import { formatMonthYear } from '@/lib/dates'
import { usePublicPerson, type PublicPerson } from './personApi'
import { experienceText, initials } from './personText'
import { VerifiedFactLines } from './VerifiedFacts'

/** A typed link's host, shown beside it; a link that is not a URL shows whole. */
function domainOf(url: string): string {
  try {
    return new URL(url).hostname
  } catch {
    return url
  }
}

/**
 * PUB-4's content (UX-DR96, Story 21.3), on its page and in the Sheets of CUS-8, CUS-12 and the people search: the
 * SPA composes it from `identity`'s read and `reputation`'s (AD-3). The display name, the Verified facts in their fixed
 * order, the typed profile marked "Tự khai", the Skills by Skill Category, the month joined, and the two histories.
 * Never contact details, a Balance, the school email, or private feedback; a locked person shows only that they are not
 * active; on one's own page, "Đây là hồ sơ người khác thấy" with "Sửa hồ sơ".
 */
export function PersonProfileContent({
  username,
  onPage = false,
  level = 2,
}: {
  username: string
  onPage?: boolean
  /** Its sections' heading level: 2 on PUB-4's page, deeper inside a Sheet and its sections. */
  level?: HeadingLevel
}) {
  const person = usePublicPerson(username)
  return (
    <RegionState query={person} skeleton={<Skeleton className="h-96 w-full" />}>
      {person.data &&
        (person.data.locked ? (
          <Locked onPage={onPage} />
        ) : (
          <Person person={person.data} username={username} onPage={onPage} level={level} />
        ))}
    </RegionState>
  )
}

/** A locked person: only that they are not active, under the page's heading on PUB-4 and bare inside a Sheet. */
function Locked({ onPage }: { onPage: boolean }) {
  const state = (
    <div role="status">
      <EmptyState icon={UserX} title={t('screen.person.locked')} bare={!onPage} />
    </div>
  )
  if (!onPage) {
    return state
  }
  return (
    <div className="flex flex-col gap-6">
      <PageHeading>{t('screen.person.titleFallback')}</PageHeading>
      {state}
    </div>
  )
}

/** One part of the profile: a card on PUB-4's page, bare inside a Sheet, which is already a surface. */
function Part({
  card,
  labelledBy,
  className,
  children,
}: {
  card: boolean
  labelledBy: string
  className: string
  children: ReactNode
}) {
  if (card) {
    return (
      <Card as="section" aria-labelledby={labelledBy} className={className}>
        {children}
      </Card>
    )
  }
  return (
    <section aria-labelledby={labelledBy} className={className}>
      {children}
    </section>
  )
}

function Person({
  person,
  username,
  onPage,
  level,
}: {
  person: PublicPerson
  username: string
  onPage: boolean
  level: HeadingLevel
}) {
  const reputation = usePersonReputation(username)
  const ids = useId()
  const name = person.displayName ?? `@${username}`
  return (
    <div className="flex flex-col gap-6">
      {person.own && (
        <div role="note" className="flex flex-wrap items-center justify-between gap-3 rounded-md bg-primary-soft p-3 text-body-sm">
          <span>{t('screen.person.own')}</span>
          <Link to="/ho-so" className="font-semibold text-primary underline-offset-4 hover:underline">
            {t('screen.person.edit')}
          </Link>
        </div>
      )}
      {/* On its own page the profile opens like a cover: a tinted band, and the avatar overlapping it. */}
      <section className={cn('flex flex-wrap items-start gap-4', onPage && cn('relative overflow-hidden p-4 pt-16 md:p-5 md:pt-20', cardSurface))}>
        {onPage && <span aria-hidden="true" className="absolute inset-x-0 top-0 h-12 bg-primary-soft md:h-16" />}
        <span
          aria-hidden="true"
          className={cn(
            'relative flex shrink-0 items-center justify-center rounded-full',
            onPage
              ? '-mt-12 size-20 border-4 border-card bg-primary text-h1 text-primary-foreground md:-mt-14'
              : 'size-14 bg-primary-soft text-h3 text-primary',
          )}
        >
          {initials(name)}
        </span>
        <div className="flex min-w-0 grow flex-col gap-1">
          {onPage ? (
            <div className="flex flex-wrap items-center gap-2">
              <PageHeading className="wrap-anywhere">{name}</PageHeading>
              {!person.own && <ReportUserMenu login={person.githubLogin ?? username} name={name} />}
            </div>
          ) : (
            <p className="text-h3 wrap-anywhere">{name}</p>
          )}
          {person.memberSince && (
            <p className="text-caption text-muted-foreground">
              {t('screen.person.joined', { month: formatMonthYear(person.memberSince) })}
            </p>
          )}
        </div>
      </section>
      <Part card={onPage} labelledBy={`${ids}-verified`} className="flex flex-col gap-2">
        <LevelHeading level={level} id={`${ids}-verified`} className="text-h3">
          {t('screen.person.verifiedHeading')}
        </LevelHeading>
        <VerifiedFactLines facts={person.verified} />
      </Part>
      <Part card={onPage} labelledBy={`${ids}-typed`} className="flex flex-col gap-2">
        <div className="flex flex-wrap items-baseline gap-2">
          <LevelHeading level={level} id={`${ids}-typed`} className="text-h3">
            {t('screen.person.typedHeading')}
          </LevelHeading>
          <span className="shrink-0 text-caption text-muted-foreground">{t('screen.person.selfDeclared')}</span>
        </div>
        <p className="text-body-sm">{experienceText(person.yearsOfExperience)}</p>
        {person.experience && <ClampedText className="text-body-sm">{person.experience}</ClampedText>}
        {person.links.length > 0 && (
          <div className="flex flex-col gap-1">
            <p className="text-caption text-muted-foreground">{t('screen.person.links')}</p>
            <ul className="flex flex-col gap-1.5">
              {person.links.map((link) => (
                <li key={link} className="text-body-sm wrap-anywhere">
                  {/* A long address is shortened on screen only; the link keeps all of it. */}
                  <OutsideLink
                    url={link}
                    domain={domainOf(link)}
                    label={link.length > 60 ? `${link.slice(0, 59)}…` : link}
                    warning={false}
                  />
                </li>
              ))}
            </ul>
            {/* N-11 once for the list, not once under every link; each link shows its domain. */}
            <OutsideWarning>{t('screen.person.linksWarning')}</OutsideWarning>
          </div>
        )}
        {person.repositories.length > 0 && (
          <div className="flex flex-col gap-1">
            <p className="text-caption text-muted-foreground">{t('screen.person.repositories')}</p>
            <ul className="flex flex-col gap-1.5">
              {person.repositories.map((repository) => (
                <li key={repository} className="text-body-sm wrap-anywhere">
                  <OutsideLink url={`https://github.com/${repository}`} domain="github.com" label={repository} warning={false} />
                </li>
              ))}
            </ul>
          </div>
        )}
      </Part>
      <Part card={onPage} labelledBy={`${ids}-skills`} className="flex flex-col gap-3">
        <LevelHeading level={level} id={`${ids}-skills`} className="text-h3">
          {t('screen.person.skills')}
        </LevelHeading>
        {person.skillGroups.length === 0 ? (
          <p className="text-body-sm text-muted-foreground">{t('screen.person.noSkills')}</p>
        ) : (
          person.skillGroups.map((group) => (
            <div key={group.category ?? 'other'} className="flex flex-col gap-1.5">
              <p className="text-caption text-muted-foreground">{group.category ?? t('screen.person.otherSkills')}</p>
              <SkillChips names={group.skills} />
            </div>
          ))
        )}
      </Part>
      <RegionState query={reputation} skeleton={<Skeleton className="h-40 w-full" />}>
        {reputation.data && <RoleHistories reputation={reputation.data} level={level} />}
      </RegionState>
      <p className="text-caption text-muted-foreground">{t('screen.person.privacy')}</p>
    </div>
  )
}
