import { useEffect, useId, useState } from 'react'
import { Link } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { Alert } from '@/components/ui/alert'
import { Card } from '@/components/ui/card'
import { Page } from '@/components/ui/page'
import { CrewJobHeader, CrewTabBody } from '@/features/crew/CrewJobHeader'
import { jobHeaderCard } from '@/features/job/jobFrame'
import type { CrewKind } from '@/features/job/jobRoleApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { AgreementContentView, ConfirmedCard } from './AgreementContent'
import { ChangeRequestSection } from './ChangeRequestSection'
import {
  useCrewAgreement,
  useMarkCrewAgreementRead,
  type CrewAgreement as CrewAgreementData,
  type CrewAgreementOption,
} from './agreementApi'

/**
 * JOB-6 read-only for the Crew (FR-75, FR-81, AD-41, UX-DR125, Story 25.1b): a picked applicant, coming from "Đọc thỏa
 * thuận" in the Commitment panel, and an active member read the Agreement they sign for and work under. Until the
 * Agreement is confirmed that is the latest draft the Mentor shared with the Customer, or in a Self-mentored Job the
 * Customer's current draft as it was last saved (Story 25.3); then every confirmed version.
 * Never a comment or the quote, and nothing to act on in the Agreement. The page says which version it shows, and tells a
 * reader who opened an earlier one that the Agreement changed since. A member who left, and anyone else, sees the
 * not-found screen, as the API answers.
 *
 * Once the Agreement is confirmed an active member also reads the Change Request section below it (Story 25.7b): in a
 * Self-mentored Job it shows the request waiting for the members and lets them answer it; in a normal Job the API
 * answers a member not-found and the section renders nothing.
 */
export function CrewAgreement({ jobId, kind }: { jobId: string; kind?: CrewKind }) {
  const [pick, setPick] = useState<CrewAgreementOption>()
  const agreement = useCrewAgreement(jobId, pick)
  // The version on screen is the one read: a reader who opened one is told when a newer one becomes readable.
  const { mutate: markRead } = useMarkCrewAgreementRead(jobId)
  const shown = agreement.isPlaceholderData ? undefined : agreement.data?.shown
  const shownConfirmed = shown?.confirmed
  const shownVersion = shown?.versionNo
  useEffect(() => {
    if (shownConfirmed !== undefined && shownVersion !== undefined) {
      markRead({ confirmed: shownConfirmed, versionNo: shownVersion })
    }
  }, [markRead, shownConfirmed, shownVersion])
  // "Đã thay đổi từ lần bạn đọc trước" stays for the visit (UX-DR125): once the read above is noted, a reload or
  // another version answers that nothing changed, which would take the line away while the reader still compares.
  const [changed, setChanged] = useState(false)
  if (!changed && !agreement.isPlaceholderData && agreement.data?.changedSinceRead) {
    setChanged(true)
  }
  usePageTitle(agreement.data ? t('screen.agreement.title', { job: agreement.data.jobTitle }) : t('screen.agreement.tab'))
  if (agreement.isError && isNotFound(agreement.error)) {
    if (pick) {
      // The version picked cannot be read any more. The page asks for the newest instead, once: a reader who has lost
      // their way in gets the not-found screen from that read.
      setPick(undefined)
      return null
    }
    return <NotFoundScreen />
  }
  // A pick not yet signed has no Job page, so no Job header: the way back is the Job Post, where the Commitment
  // panel is (MEN-3).
  const picked = kind === 'ASSIGNED'
  const body = (
    <div className="flex w-full max-w-reading-max flex-col gap-6">
      <RegionState query={agreement} skeleton={<Skeleton className="h-96 w-full" />}>
        {agreement.data && (
          <Versions
            agreement={agreement.data}
            pick={pick}
            loading={agreement.isPlaceholderData}
            changed={changed}
            onPick={setPick}
          />
        )}
      </RegionState>
      {kind === 'ACTIVE' && agreement.data?.versions.some((version) => version.confirmed) && (
        <ChangeRequestSection jobId={jobId} />
      )}
    </div>
  )
  return (
    <Page>
      {picked ? (
        <>
          <div className={jobHeaderCard}>
            <Link
              to={`/tim-viec/${jobId}`}
              className="inline-flex min-h-tap-min w-fit items-center text-caption text-primary underline-offset-4 hover:underline md:min-h-6"
            >
              {t('screen.agreement.crew.backPost')}
            </Link>
            <PageHeading className="text-h2 md:text-h1">{agreement.data?.jobTitle ?? t('screen.agreement.tab')}</PageHeading>
            <p className="text-caption text-muted-foreground">{t('screen.agreement.crew.readOnlyPicked')}</p>
          </div>
          {body}
        </>
      ) : (
        // An active member's "Thỏa thuận" is one of their Job tabs: the same header and column as the others.
        <>
          <CrewJobHeader
            jobId={jobId}
            current="agreement"
            status={<p className="text-caption text-muted-foreground">{t('screen.agreement.crew.readOnly')}</p>}
          />
          <CrewTabBody jobId={jobId}>{body}</CrewTabBody>
        </>
      )}
    </Page>
  )
}

function Versions({
  agreement,
  pick,
  loading,
  changed,
  onPick,
}: {
  agreement: CrewAgreementData
  /** The version picked in the selector, which may still be loading. */
  pick?: CrewAgreementOption
  /** The picked version is loading, and the one before it is still shown. */
  loading: boolean
  /** The reader opened an earlier version before this visit, and a newer one became readable since. */
  changed: boolean
  onPick: (option: CrewAgreementOption) => void
}) {
  const ids = useId()
  const { shown, content } = agreement
  if (!shown || !content) {
    return (
      <Card role="status">
        <p className="text-body-sm text-muted-foreground">{t('screen.agreement.crew.empty')}</p>
      </Card>
    )
  }
  return (
    <div aria-busy={loading} className={cn('flex w-full flex-col gap-5', loading && 'opacity-60')}>
      {changed && <Alert tone="warning">{t('screen.agreement.crew.changed')}</Alert>}
      {agreement.versions.length > 1 && (
        <div className="flex flex-col gap-1">
          <label htmlFor={`${ids}-version`} className="text-label">
            {t('screen.agreement.version')}
          </label>
          <select
            id={`${ids}-version`}
            value={pick?.versionNo ?? shown.versionNo}
            onChange={(event) => {
              const option = agreement.versions.find((version) => version.versionNo === Number(event.target.value))
              if (option) {
                onPick(option)
              }
            }}
            className={inputClass}
          >
            {[...agreement.versions].reverse().map((version) => (
              <option key={version.versionNo} value={version.versionNo}>
                {t('screen.agreement.review.confirmedOption', { n: version.versionNo, date: formatDayMonth(version.at) })}
              </option>
            ))}
          </select>
        </div>
      )}
      {shown.confirmed ? (
        <ConfirmedCard
          versionNo={shown.versionNo}
          meta={t('screen.agreement.review.confirmedAt', { time: formatDayMonthTime(shown.at) })}
        />
      ) : (
        <Alert role="status">
          {agreement.selfMentored
            ? t('screen.agreement.crew.liveDraft', { time: formatDayMonthTime(shown.at) })
            : t('screen.agreement.crew.shared', { n: shown.versionNo, time: formatDayMonthTime(shown.at) })}
        </Alert>
      )}
      <AgreementContentView
        content={content}
        reworkDays={agreement.reworkDays}
        review={{
          jobId: '',
          versionNo: shown.versionNo,
          comments: [],
          canComment: false,
          live: new Set(agreement.liveAccessIds),
        }}
      />
    </div>
  )
}
