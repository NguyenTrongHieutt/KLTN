import { useEffect, useId, useRef, useState } from 'react'
import { CrewJobHeader } from '@/features/crew/CrewJobHeader'
import { useCrewMe } from '@/features/crew/crewApi'
import { jobHeaderCard } from '@/features/job/jobFrame'
import { useJobRole } from '@/features/job/jobRoleApi'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { Dialog } from '@base-ui/react/dialog'
import { Link, Navigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestColumn, TestTag } from '@/components/TestTag'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'
import { MentorTabHeader } from '@/features/matching/MentorTabHeader'
import { useMentorJob } from '@/features/matching/mentorJobApi'
import { DeadlineChip } from '@/features/notification/DeadlineChip'
import { TestModeBanner } from '@/features/payment/TestModeBanner'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDate, formatDayMonth } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { isNotFound, problemMessage, sentence } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { ResolutionPanel } from './ResolutionPanel'
import {
  openCase,
  useConfirmSplit,
  useJobSplits,
  useSaveSplit,
  useSplitPreview,
  useSplitResolutions,
  type SplitCard,
  type SplitParty,
  type SplitShare,
  type SplitVersion,
} from './splitApi'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card as UiCard } from '@/components/ui/card'

/** The Problem Details members a split's refusal carries beside its reason. */
type SplitProblem = ApiError['problem'] & { cap?: number; n?: number; pastDue?: boolean }

/**
 * JOB-10 "Phân chia tiền" (FR-83, FR-84, UX-DR105, UX-DR106): one card per accepted Milestone, newest first, for the
 * Mentor and the split's parties, leavers included, with the Split Resolutions of its Milestone. It stands on the
 * split's own rows, not on the role in the Job, since it stays open for a former member and after the Job is gone.
 * Every amount comes from the server. It reads every 30 s while a split is open. Never reachable by the Customer of a
 * normal Job, whose answer is the not-found screen. In a Self-mentored Job (`selfMentored`, UX-DR131) the Customer is
 * the drafter, in the Mentor's place and in no party: the card has no Mentor line and no cap, the members' words name
 * the customer, and nothing here looks for "the Mentor party".
 */
export function SplitPage() {
  const { jobId, milestoneId } = useParams()
  const splits = useJobSplits(jobId, true)
  usePageTitle(t('screen.split.title'))
  const cards = splits.data ?? []
  // Read from the list itself, not from its last answer: a read that fails over a list still in hand keeps the header.
  const mentor = splits.data !== undefined && (cards.length === 0 || cards[0].viewerIsMentor)
  // The Mentor of a Job that still has its row reads this as one of the Job's tabs, under the same top as the others.
  const job = useMentorJob(mentor ? jobId : undefined)
  const roleRead = useJobRole(jobId)
  const role = roleRead.data?.role
  // So does a member of a live Job, under their own tabs; once the Job is gone there are none, and the page names itself.
  const member = !mentor && role === 'CREW' && cards[0]?.jobLive === true
  const me = useCrewMe(jobId ?? '', member)
  // With no split there is no "Phân chia tiền" tab (EXPERIENCE.md: a hidden tab's route goes to Tổng quan). The
  // server answers a Crew member of no split as not-found, and the Mentor of none with an empty list.
  const notFound = splits.isError && isNotFound(splits.error)
  if (notFound && roleRead.isPending) {
    return (
      <Page>
        <Skeleton className="h-24 w-full" />
      </Page>
    )
  }
  const noParts = notFound && role === 'CREW' && roleRead.data?.crewKind !== 'ASSIGNED'
  // An empty list from the cache is not an answer: the tab row read it before the first Milestone was accepted, and
  // the to-do that leads here is raised by that acceptance. Only an empty list read on this visit sends the reader away.
  if (noParts || (splits.isSuccess && splits.isFetchedAfterMount && cards.length === 0)) {
    return <Navigate to={`/cong-viec/${jobId ?? ''}`} replace />
  }
  if (splits.isSuccess && cards.length === 0) {
    return (
      <Page>
        <Skeleton className="h-24 w-full" />
        {/* The region's own skeleton: it says it is busy, and after 10 s offers to try again. */}
        <RegionState query={{ ...splits, isPending: true }} skeleton={<Skeleton className="h-48 w-full" />}>
          {null}
        </RegionState>
      </Page>
    )
  }
  // A read of this visit that failed over an empty list from the cache has nothing to show but the failure.
  const failed = splits.isLoadingError || (splits.isError && cards.length === 0)
  // The stand-in header leads back to the Job while it is live: a card says so, or else a role the reader holds in it.
  const live = cards[0] ? cards[0].jobLive : roleRead.data !== undefined
  if (notFound) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      {/* The header's place is held until it is known which header this reader gets, so the page does not jump. */}
      {splits.isPending || (mentor ? job.isPending : roleRead.isPending) ? (
        <Skeleton className="h-24 w-full" />
      ) : job.data ? (
        <MentorTabHeader job={job.data} current="split" />
      ) : member ? (
        // Without the former member's read-only banner: here they may still confirm the split or ask for a review.
        <CrewJobHeader jobId={jobId ?? ''} current="split" formerNote={false} />
      ) : (
        <div className={jobHeaderCard}>
          {/*
            The Job is gone, so it has no tabs: the page names itself, and the way back is "Công việc". The same card
            stands in when the reader's role or the Job could not be read; a live Job is then still one click away.
          */}
          <Link
            to={live ? `/cong-viec/${jobId ?? ''}` : '/cong-viec'}
            className="inline-flex min-h-tap-min w-fit items-center text-caption text-primary underline-offset-4 hover:underline md:min-h-6"
          >
            {t(live ? 'screen.split.back' : 'screen.job.detail.breadcrumb')}
          </Link>
          <PageHeading className="text-h2 md:text-h1">{t('screen.split.title')}</PageHeading>
          {cards[0]?.jobTitle && <p className="text-caption text-muted-foreground wrap-anywhere">{cards[0].jobTitle}</p>}
        </div>
      )}
      {/* One tree whichever header is drawn, so a card keeps the typed percentages when the Job's read arrives. */}
      <JobTabBody jobId={jobId ?? ''} state={job.data?.state ?? (member ? me.data?.state : undefined)}>
        <TestModeBanner />
        {/* A failed poll keeps the cards and the Mentor's typed percentages; only a failed first load shows. */}
        <RegionState
          // Over an empty list the query stays in its error state while it is read again: the retry shows as a load.
          query={{
            ...splits,
            isPending: splits.isPending || (cards.length === 0 && splits.isFetching),
            isError: failed,
            isLoadingError: failed,
          }}
          skeleton={<Skeleton className="h-48 w-full" />}
        >
          <div className="flex flex-col gap-4">
            {cards.map((card) => (
              <Card key={card.splitId} jobId={jobId ?? ''} card={card} focused={card.milestoneId === milestoneId} />
            ))}
          </div>
        </RegionState>
      </JobTabBody>
    </Page>
  )
}

function Card({ jobId, card, focused }: { jobId: string; card: SplitCard; focused: boolean }) {
  const ref = useRef<HTMLElement>(null)
  useEffect(() => {
    if (focused) {
      ref.current?.scrollIntoView?.({ block: 'start' })
    }
  }, [focused])
  const state = stateOf(card)
  return (
    <UiCard
      as="section"
      ref={ref}
      aria-labelledby={`split-${card.splitId}`}
      className={cn('flex flex-col gap-3', focused && 'ring-2 ring-primary')}
    >
      <header className="flex flex-wrap items-center justify-between gap-2">
        <h2 id={`split-${card.splitId}`} className="text-h3">
          {t('screen.split.milestone', { n: card.milestoneNumber })}
        </h2>
        {/* A split's state is a whole sentence (EXPERIENCE.md), so this badge alone may break onto a second line. */}
        <StatusBadge tone={state.tone} className="rounded-2xl whitespace-normal">
          {state.text}
        </StatusBadge>
      </header>
      <p className="text-body-sm">
        <span className="text-label font-bold tabular-nums">{formatVnd(card.pooledVnd)}</span> <TestTag />{' '}
        {t(card.status === 'FINAL' ? 'screen.split.ofMilestone' : 'screen.split.ofMilestonePending', {
          n: card.milestoneNumber,
        })}
      </p>
      <Chip card={card} />
      <Body jobId={jobId} card={card} />
      <EarlierVersions card={card} />
    </UiCard>
  )
}

/**
 * The chip of the deadline that decides next. A Dispute pauses neither; only a Split Resolution stops the confirmation
 * deadline, and it shows no time left, because a withdrawal gives a full period.
 */
function Chip({ card }: { card: SplitCard }) {
  if (card.status === 'IN_RESOLUTION') {
    return <StatusBadge tone="neutral">{t('screen.split.paused')}</StatusBadge>
  }
  // The state badge beside the card's title already says this date ("Soạn phân chia trước 01/12", "… hạn 27/11"),
  // so the chip stands only when the deadline is near, where its warning colour says something new (2026-11-24).
  if (card.status === 'AWAITING_DRAFT' && !card.draftLate && card.draftNear) {
    return <DeadlineChip deadlineAt={card.draftDueAt} near />
  }
  if (card.status === 'PROPOSED' && card.confirmationDueAt && !card.pastDue && card.confirmationNear) {
    return <DeadlineChip deadlineAt={card.confirmationDueAt} near />
  }
  return null
}

function Body({ jobId, card }: { jobId: string; card: SplitCard }) {
  if (card.finality === 'MENTOR_ONLY' || card.finality === 'SOLE_MEMBER') {
    return (
      <>
        <p className="text-body-sm">
          {t(card.finality === 'SOLE_MEMBER' ? 'screen.split.soleMember' : 'screen.split.mentorOnly')}
        </p>
        <Lines card={card} version={card.latest} />
      </>
    )
  }
  if (card.status === 'AWAITING_DRAFT') {
    return card.viewerIsMentor && !card.draftLate ? (
      <>
        <NoMemberNotice card={card} />
        <Draft jobId={jobId} card={card} shownVersionNo={0} />
      </>
    ) : (
      <>
        <NoMemberNotice card={card} />
        {card.draftLate && <p className="text-body-sm">{t('screen.split.draftLate')}</p>}
        <Parties card={card} />
      </>
    )
  }
  return (
    <>
      <NoMemberNotice card={card} />
      <VersionNotices card={card} />
      <Lines card={card} version={card.latest} />
      {card.status === 'PROPOSED' && !card.pastDue && (
        <>
          {card.viewerIsMentor && <MentorActions jobId={jobId} card={card} />}
          {!card.viewerIsMentor && !card.viewerConfirmed && <PartyActions jobId={jobId} card={card} />}
        </>
      )}
      {card.status === 'IN_RESOLUTION' && card.viewerIsMentor && card.latest?.kind === 'DRAFT' && (
        <div className="flex flex-col gap-1">
          <Button type="button" variant="secondary" size="compact" className="w-fit" disabled>
            {t('screen.split.edit')}
          </Button>
          <p className="text-caption text-muted-foreground">{sentence(t('reason.job.SPLIT_IN_RESOLUTION'))}</p>
        </div>
      )}
      <ResolutionPanel jobId={jobId} card={card} />
    </>
  )
}

/**
 * X5, for the Mentor and the leavers, whose rules change when nobody was in the Crew at acceptance. A Self-mentored
 * card has no cap to lift, and its Customer has no share to speak of, so it never shows this.
 */
function NoMemberNotice({ card }: { card: SplitCard }) {
  return card.capApplies || card.selfMentored ? null : (
    <Alert tone="info">
      <p>{t('screen.split.noMember')}</p>
    </Alert>
  )
}

function VersionNotices({ card }: { card: SplitCard }) {
  const version = card.latest
  if (!version) {
    return null
  }
  return (
    <>
      {version.kind === 'DEFAULT' && <p className="text-body-sm">{defaultText(card, version)}</p>}
      {card.status === 'IN_RESOLUTION' && <p className="text-body-sm">{t('screen.split.inResolution')}</p>}
      {card.status === 'FINAL' && (
        <p className="text-body-sm">
          {t('screen.split.final', { date: formatDate(card.finalAt ?? ''), how: howOf(card) })}
        </p>
      )}
      {card.status === 'PROPOSED' &&
        !card.pastDue &&
        !card.viewerIsMentor &&
        !card.viewerConfirmed &&
        version.kind === 'DRAFT' &&
        version.versionNo > 1 && (
          <p className="text-body-sm">
            {t(card.selfMentored ? 'screen.split.editedCustomer' : 'screen.split.edited', {
              k: card.editsUsed,
              n: card.editLimit,
              date: formatDayMonth(card.confirmationDueAt ?? ''),
            })}
          </p>
        )}
    </>
  )
}

/** What the System did when no draft came: the Mentor's share and the cap, or in the mode an equal split of members. */
function defaultText(card: SplitCard, version: SplitVersion): string {
  const date = formatDayMonth(card.draftDueAt)
  if (card.selfMentored) {
    // Equal percentages, the leftover points one each to those who signed first: the table shows each exact figure.
    return t(card.viewerIsMentor ? 'screen.split.defaultSelfCm' : 'screen.split.defaultSelfMember', { date })
  }
  const mentorLine = version.lines.find((line) => partyOf(card, line.partyId)?.mentor)
  return t(version.capPercent === undefined ? 'screen.split.defaultNoCap' : 'screen.split.default', {
    date,
    pct: mentorLine?.percent ?? 0,
    cap: version.capPercent ?? 0,
  })
}

function howOf(card: SplitCard): string {
  const how =
    card.finality === 'CONFIRMED'
      ? t('screen.split.how.confirmed')
      : card.finality === 'DEADLINE'
        ? t('screen.split.how.deadline')
        : t('screen.split.how.decision')
  return card.latest?.kind === 'DEFAULT' ? `${how} · ${t('screen.split.how.default')}` : how
}

/** What the state badge says (EXPERIENCE.md's split states), the tone following who waits on whom. */
function stateOf(card: SplitCard): { text: string; tone: StatusTone } {
  if (card.finality === 'MENTOR_ONLY') {
    return { text: t('screen.split.state.mentorOnly'), tone: 'done' }
  }
  if (card.finality === 'SOLE_MEMBER') {
    return {
      text: t(card.viewerIsMentor ? 'screen.split.state.soleMemberCm' : 'screen.split.state.soleMember'),
      tone: 'done',
    }
  }
  if (card.status === 'FINAL') {
    return { text: t('screen.split.state.final', { date: formatDayMonth(card.finalAt ?? '') }), tone: 'done' }
  }
  if (card.status === 'IN_RESOLUTION') {
    return { text: t('screen.split.state.inResolution'), tone: 'problem' }
  }
  if (card.pastDue) {
    return { text: t('screen.split.state.pastDue'), tone: 'progress' }
  }
  if (card.status === 'AWAITING_DRAFT') {
    const date = formatDayMonth(card.draftDueAt)
    if (card.draftLate) {
      return { text: t('screen.split.state.draftLate'), tone: 'progress' }
    }
    return card.viewerIsMentor
      ? { text: t('screen.split.state.draftMentor', { date }), tone: 'waiting' }
      : {
          text: t(card.selfMentored ? 'screen.split.state.draftCustomer' : 'screen.split.state.draftParty', { date }),
          tone: 'progress',
        }
  }
  const date = formatDayMonth(card.confirmationDueAt ?? '')
  const isDefault = card.latest?.kind === 'DEFAULT'
  if (card.viewerIsMentor) {
    const key = !isDefault
      ? 'screen.split.state.sentMentor'
      : card.selfMentored
        ? 'screen.split.state.defaultCm'
        : 'screen.split.state.defaultMentor'
    return { text: t(key, { k: card.k, n: card.n, date }), tone: 'progress' }
  }
  if (card.viewerConfirmed) {
    return { text: t('screen.split.state.confirmed'), tone: 'progress' }
  }
  return {
    text: t(isDefault ? 'screen.split.state.defaultParty' : 'screen.split.state.waitingParty', { date }),
    tone: 'waiting',
  }
}

function partyOf(card: SplitCard, partyId: string): SplitParty | undefined {
  return card.parties.find((party) => party.partyId === partyId)
}

function PartyName({ party }: { party: SplitParty | undefined }) {
  return (
    <>
      <span className="wrap-anywhere">
        {party?.name || (party?.erased ? t('screen.split.erased') : t('screen.split.noName'))}
      </span>
      {party?.mentor && <span className="text-caption text-muted-foreground"> · {t('screen.split.mentorMark')}</span>}
      {party?.leftAt && (
        <span className="block text-caption text-muted-foreground">
          {t('screen.split.left', { date: formatDayMonth(party.leftAt) })}
        </span>
      )}
    </>
  )
}

/** The parties of a split with no version yet: who it is shared among, leavers marked. */
function Parties({ card }: { card: SplitCard }) {
  return (
    <ul className="flex flex-col gap-1 text-body-sm">
      {card.parties.map((party) => (
        <li key={party.partyId}>
          <PartyName party={party} />
        </li>
      ))}
    </ul>
  )
}

/** Every line of a version (X11), each with its VND from the server, read-only. */
function Lines({ card, version }: { card: SplitCard; version: SplitVersion | undefined }) {
  // Read beside the panel below it, which polls: one query, whose open case says who asked for the review.
  const resolutions = useSplitResolutions(card.splitId, card.status === 'IN_RESOLUTION', false)
  if (!version) {
    return null
  }
  const current = version.versionNo === card.latest?.versionNo
  const raiser = openCase(resolutions.data)?.raiserPartyId
  const statuses = version.lines.map((line) => lineStatus(card, partyOf(card, line.partyId), line, raiser))
  // With nothing to say on any line (a final split not yet paid), the column would be a heading over blank cells.
  const withStatus = current && statuses.some((status) => status !== null)
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full border-collapse text-body-sm">
        <caption className="sr-only">{t('screen.split.linesCaption', { n: version.versionNo })}</caption>
        <thead>
          <tr className="text-left text-caption text-muted-foreground">
            <th scope="col" className="border-b border-border py-2 pr-3 font-normal">
              {t('screen.split.column.party')}
            </th>
            <th scope="col" className="border-b border-border py-2 pr-3 font-normal">
              {t('screen.split.column.percent')}
            </th>
            <th scope="col" className="border-b border-border py-2 pr-3 font-normal">
              <TestColumn>{t('screen.split.column.amount')}</TestColumn>
            </th>
            {withStatus && (
              <th scope="col" className="border-b border-border py-2 font-normal">
                {t('screen.split.column.status')}
              </th>
            )}
          </tr>
        </thead>
        <tbody>
          {version.lines.map((line, index) => {
            const party = partyOf(card, line.partyId)
            return (
              <tr key={line.partyId} className="align-top">
                <td className="border-b border-border py-2 pr-3">
                  <PartyName party={party} />
                </td>
                <td className="border-b border-border py-2 pr-3">{line.percent}%</td>
                <td className="border-b border-border py-2 pr-3 whitespace-nowrap tabular-nums">{formatVnd(line.amountVnd)}</td>
                {withStatus && <td className="border-b border-border py-2 text-caption">{statuses[index]}</td>}
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}

function lineStatus(
  card: SplitCard,
  party: SplitParty | undefined,
  line: SplitVersion['lines'][number],
  raiser: string | undefined,
): string | null {
  if (card.status === 'FINAL') {
    return card.paid && line.amountVnd > 0 ? t('screen.split.paid') : null
  }
  if (party?.mentor) {
    return null
  }
  if (line.partyId === raiser) {
    return t('screen.split.resolution.asked')
  }
  return line.confirmed ? t('screen.split.confirmed') : t('screen.split.waiting')
}

/** PRD's version history: every earlier version, read-only and collapsed, for every party to check. */
function EarlierVersions({ card }: { card: SplitCard }) {
  if (card.earlier.length === 0) {
    return null
  }
  return (
    <details className="text-body-sm">
      <summary className="cursor-pointer py-3 text-label md:py-1.5">{t('screen.split.earlier')}</summary>
      <div className="mt-2 flex flex-col gap-3">
        {card.earlier.map((version) => (
          <div key={version.versionNo} className="flex flex-col gap-1">
            <p className="text-caption text-muted-foreground">
              {t(version.kind === 'DEFAULT' ? 'screen.split.earlierDefault' : 'screen.split.earlierVersion', {
                n: version.versionNo,
                date: formatDate(version.createdAt),
              })}
            </p>
            <Lines card={card} version={version} />
          </div>
        ))}
      </div>
    </details>
  )
}

/** The Mentor's view of a sent split: "Sửa phân chia" while edits remain, never for the default (X4). */
function MentorActions({ jobId, card }: { jobId: string; card: SplitCard }) {
  // The version the form opened on: a poll may bring a newer one, and the save must then answer STALE.
  const [from, setFrom] = useState<SplitVersion | null>(null)
  const version = card.latest
  if (!version || version.kind !== 'DRAFT') {
    return null
  }
  if (from) {
    return (
      <Draft
        key={from.versionNo}
        jobId={jobId}
        card={card}
        shownVersionNo={from.versionNo}
        initial={from}
        onDone={() => setFrom(null)}
        onReloaded={() => setFrom(version)}
      />
    )
  }
  const spent = card.editsLeft === 0
  return (
    <div className="flex flex-col gap-1">
      <Button
        type="button"
        variant="secondary"
        size="compact"
        className="w-fit"
        disabled={spent}
        onClick={() => setFrom(version)}
      >
        {t('screen.split.edit')}
      </Button>
      <p className="text-caption text-muted-foreground">
        {spent
          ? t('screen.split.editsSpent', { n: card.editLimit })
          : t('screen.split.editsLeft', { k: card.editsLeft, n: card.editLimit })}
      </p>
    </div>
  )
}

/** A party's confirmation: N-30 above "Xác nhận"; the panel below the lines offers "Nhờ quản trị viên xem xét". */
function PartyActions({ jobId, card }: { jobId: string; card: SplitCard }) {
  const confirm = useConfirmSplit(jobId, card.splitId)
  const version = card.latest
  const [stale, setStale] = useState(false)
  const [asking, setAsking] = useState(false)
  if (!version) {
    return null
  }
  const date = formatDayMonth(card.confirmationDueAt ?? '')
  return (
    <div className="flex flex-col gap-2">
      <p className="text-body-sm">{t('screen.split.n30', { date })}</p>
      <Button type="button" className="w-fit" disabled={confirm.isPending} onClick={() => setAsking(true)}>
        {t('screen.split.confirm')}
      </Button>
      {confirm.isError && !stale && (
        <p role="alert" className="text-body-sm text-destructive">
          {refusal(confirm.error, card)}
        </p>
      )}
      <ConfirmDialog
        open={asking}
        title={t('screen.split.confirmDialog.title', { n: card.milestoneNumber })}
        body={t('screen.split.confirmDialog.body')}
        confirmLabel={t('screen.split.confirm')}
        pending={confirm.isPending}
        onConfirm={() =>
          confirm.mutate(version.versionNo, {
            onError: (error) => setStale(isStale(error)),
            onSettled: () => setAsking(false),
          })
        }
        onClose={() => setAsking(false)}
      />
      <StaleDialog
        open={stale}
        onClose={() => {
          setStale(false)
          confirm.reset()
        }}
      />
    </div>
  )
}

/** The Mentor's draft: whole percentages with a live sum, the server's preview, N-29 above "Gửi để xác nhận". */
function Draft({
  jobId,
  card,
  shownVersionNo,
  initial,
  onDone,
  onReloaded,
}: {
  jobId: string
  card: SplitCard
  shownVersionNo: number
  initial?: SplitVersion
  onDone?: () => void
  /** The Stale dialog closed: start the form again from the newer version. */
  onReloaded?: () => void
}) {
  const ids = useId()
  const save = useSaveSplit(jobId, card.splitId)
  const [stale, setStale] = useState(false)
  const [asking, setAsking] = useState(false)
  const [typed, setTyped] = useState<Record<string, string>>(() =>
    Object.fromEntries(
      card.parties.map((party) => [
        party.partyId,
        String(initial?.lines.find((line) => line.partyId === party.partyId)?.percent ?? ''),
      ]),
    ),
  )
  const percents = card.parties.map((party) => Number(typed[party.partyId] ?? ''))
  const filled = card.parties.every((party) => (typed[party.partyId] ?? '') !== '')
  const sum = percents.reduce((total, percent) => total + percent, 0)
  const problems = Object.fromEntries(
    card.parties.map((party) => [party.partyId, lineProblem(card, party, typed[party.partyId] ?? '')]),
  )
  const valid = filled && sum === 100 && Object.values(problems).every((problem) => problem === null)
  const shares: SplitShare[] | undefined = valid
    ? card.parties.map((party) => ({ partyId: party.partyId, percent: Number(typed[party.partyId]) }))
    : undefined
  // An unchanged edit would use an edit, void every confirmation and restart the clock for nothing.
  const unchanged = initial?.lines.every((line) => Number(typed[line.partyId]) === line.percent) ?? false
  const preview = useSplitPreview(card.splitId, shares)
  const dialogBody = t('screen.split.sendDialog.body', { date: formatDayMonth(card.nextConfirmationDueAt) })
  return (
    <form
      className="flex flex-col gap-3"
      onSubmit={(event) => {
        event.preventDefault()
        if (shares && !unchanged) {
          setAsking(true)
        }
      }}
    >
      <div className="flex flex-col gap-2">
        {card.parties.map((party) => {
          const problem = problems[party.partyId]
          const amount = preview.data?.lines.find((line) => line.partyId === party.partyId)?.amountVnd
          const hint = `${ids}-${party.partyId}-hint`
          return (
            <div key={party.partyId} className="flex flex-wrap items-center gap-3 border-b border-border py-2">
              <label htmlFor={`${ids}-${party.partyId}`} className="min-w-48 flex-1 text-body-sm">
                <PartyName party={party} />
              </label>
              <span className="flex items-center gap-1">
                <input
                  id={`${ids}-${party.partyId}`}
                  inputMode="numeric"
                  value={typed[party.partyId] ?? ''}
                  aria-invalid={problem !== null}
                  aria-describedby={hint}
                  onChange={(event) =>
                    setTyped({ ...typed, [party.partyId]: event.target.value.replace(/[^0-9]/g, '').slice(0, 3) })
                  }
                  className={cn(inputClass, 'w-20', problem !== null && 'border-destructive')}
                />
                <span aria-hidden="true">%</span>
              </span>
              {/* Wide enough for any amount with its tag, so the percentage fields of every row line up. */}
              <span className="w-full text-left text-body-sm whitespace-nowrap tabular-nums sm:w-auto sm:min-w-52 sm:text-right">
                {amount !== undefined && valid && (
                  <>
                    {formatVnd(amount)} <TestTag />
                  </>
                )}
              </span>
              <span
                id={hint}
                className={cn('w-full text-caption', problem !== null ? 'text-destructive' : 'text-muted-foreground')}
              >
                {problem ?? hintOf(card, party)}
              </span>
            </div>
          )
        })}
      </div>
      <p
        className={cn('text-label', filled && sum !== 100 ? 'text-destructive' : 'text-muted-foreground')}
        aria-live="polite"
      >
        {t('screen.split.sum', { sum })}
      </p>
      {card.selfMentored && <RemainderNote card={card} />}
      {/* N-29 says how many edits are left, so no line of its own repeats the count above it. */}
      <p className="text-body-sm">{n29(card)}</p>
      {save.isError && !stale && (
        <p role="alert" className="text-body-sm text-destructive">
          {refusal(save.error, card)}
        </p>
      )}
      {preview.isError && (
        <p role="alert" className="text-body-sm text-destructive">
          {refusal(preview.error, card)}
        </p>
      )}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={!valid || unchanged || save.isPending}>
          {t('screen.split.send')}
        </Button>
        {onDone && (
          <Button type="button" variant="ghost" onClick={onDone}>
            {t('screen.split.cancelEdit')}
          </Button>
        )}
      </div>
      <ConfirmDialog
        open={asking}
        title={t('screen.split.sendDialog.title')}
        body={initial ? `${t('screen.split.sendDialog.edit')} ${dialogBody}` : dialogBody}
        confirmLabel={t('screen.split.send')}
        pending={save.isPending}
        onConfirm={() => {
          if (shares) {
            save.mutate(
              { shownVersionNo, shares },
              {
                onSuccess: () => onDone?.(),
                onError: (error) => setStale(isStale(error)),
                onSettled: () => setAsking(false),
              },
            )
          }
        }}
        onClose={() => setAsking(false)}
      />
      <StaleDialog
        open={stale}
        onClose={() => {
          setStale(false)
          save.reset()
          onReloaded?.()
        }}
      />
    </form>
  )
}

/** A line's broken rule, which turns it red and disables the send; the server checks again on every save. */
function lineProblem(card: SplitCard, party: SplitParty, text: string): string | null {
  if (text === '') {
    return null
  }
  const percent = Number(text)
  if (percent > 100) {
    return t('screen.split.lineTooMuch')
  }
  if (party.mentor && card.cap !== undefined && percent > card.cap) {
    return t('screen.split.lineOverCap', { cap: card.cap })
  }
  // The floor: a member there the whole Milestone gets more than 0. In a normal Job it holds while the cap does; in a
  // Self-mentored Job there is no cap, and it holds always.
  if (!party.mentor && (card.capApplies || card.selfMentored) && party.wholeInterval && percent === 0) {
    return t('screen.split.lineZero')
  }
  return null
}

/** What stands under a line while it is in order: the Mentor's cap, or in the mode a whole-Milestone member's floor. */
function hintOf(card: SplitCard, party: SplitParty): string | null {
  if (party.mentor && card.cap !== undefined) {
    return t('screen.split.capHint', { cap: card.cap })
  }
  return card.selfMentored && party.wholeInterval ? t('screen.split.floorHint') : null
}

/**
 * Who gets the dong that does not divide, in the mode: the member who joined first, which the server names
 * (`remainderPartyId`), not a Mentor line, for there is none.
 */
function RemainderNote({ card }: { card: SplitCard }) {
  const party = partyOf(card, card.remainderPartyId)
  if (!party) {
    return null
  }
  return (
    <p className="text-caption text-muted-foreground">
      {t('screen.split.remainder', {
        name: party.name || (party.erased ? t('screen.split.erased') : t('screen.split.noName')),
      })}
    </p>
  )
}

/**
 * N-29, with the sentence of X5 in place of the cap's when nobody was in the Crew at acceptance, and in a
 * Self-mentored Job its variant: no cap, no share for the drafter, and nothing about the customer not seeing the split.
 */
function n29(card: SplitCard): string {
  const values = {
    date: formatDayMonth(card.nextConfirmationDueAt),
    k: card.editsLeft,
    n: card.editLimit,
    cap: card.cap ?? 0,
  }
  if (card.selfMentored) {
    return t('screen.split.n29Self', values)
  }
  return card.cap === undefined ? t('screen.split.n29NoCap', values) : t('screen.split.n29', values)
}

function isStale(error: unknown): boolean {
  return error instanceof ApiError && error.problem.code === 'STALE'
}

/** A refusal in plain words (AD-23): the split's reasons name the figures the server sends beside them. */
function refusal(error: unknown, card: SplitCard): string {
  if (error instanceof ApiError) {
    const problem: SplitProblem = error.problem
    switch (problem.reason) {
      case 'SPLIT_INVALID':
        return sentence(
          problem.cap === undefined
            ? t('reason.job.SPLIT_INVALID_NO_CAP')
            : t('reason.job.SPLIT_INVALID', { cap: problem.cap }),
        )
      case 'SPLIT_EDIT_LIMIT':
        return sentence(t('reason.job.SPLIT_EDIT_LIMIT', { n: problem.n ?? card.editLimit }))
      case 'SPLIT_FINAL':
        return sentence(problem.pastDue ? t('reason.job.SPLIT_FINAL_PAST_DUE') : t('reason.job.SPLIT_FINAL'))
      default:
        break
    }
  }
  return problemMessage(error, { module: 'job' }).text
}

/** The Stale dialog (UX-DR26): the command was not sent; the card has already reloaded, so decide again. */
function StaleDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup size="sm">
          <Dialog.Title className="text-h2">{t('error.STALE')}</Dialog.Title>
          <Dialog.Description className="text-body-sm">{t('screen.split.staleBody')}</Dialog.Description>
          <div className="flex justify-end">
            <Button type="button" onClick={onClose}>
              {t('screen.split.staleReload')}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
