import { useState } from 'react'
import { Inbox } from 'lucide-react'
import { Link, Navigate, useParams, useSearchParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { Button } from '@/components/ui/button'
import { useJob, type Job } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { customerMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
import { SelfMentorSwitch } from '@/features/job/SelfMentorSwitch'
import { useReputationHistories } from '@/features/reputation/historyApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { useJobApplications, type JobApplication } from './applicationApi'
import { BidCard, BidderSheet } from './BidCard'
import { ChooseDialog, StaleDialog } from './ChooseBid'
import { comparePath, MAX_COMPARED } from './compare'
import { Alert } from '@/components/ui/alert'
import { EmptyState } from '@/components/ui/empty-state'
import { Page } from '@/components/ui/page'

/** CUS-12's place in the URL (UX-DR100): `?ho-so={bidId}`. */
const PROFILE = 'ho-so'

/**
 * CUS-8 "Chào giá" (`/cong-viec/{jobId}/ung-tuyen`, FR-15, UX-DR100, Story 21.3): every bid on the Customer's Job as a
 * Bid card, oldest first and never reordered, not by a metric, a Rating, or an invitation. "Xem hồ sơ" opens CUS-12
 * (`?ho-so={bidId}`); "So sánh" ticks up to three cards in place, and the bar opens CUS-13 with them; "Chọn" applies J3
 * at the version the screen loaded. No Team size and no score anywhere. A Job past Open has no bids tab.
 */
export function JobApplicationsPage() {
  const { jobId } = useParams()
  const job = useJob(jobId)
  usePageTitle(job.data ? t('screen.matching.list.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data?.state === 'DRAFT') {
    return <Navigate to={`/cong-viec/${job.data.id}/sua`} replace />
  }
  if (job.data && job.data.state !== 'OPEN') {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Page>
      <RegionState query={job} skeleton={<Skeleton className="h-96 w-full" />}>
        {job.data && <BidList job={job.data} />}
      </RegionState>
    </Page>
  )
}

function BidList({ job }: { job: Job }) {
  const applications = useJobApplications(job.id)
  const items = applications.data ?? []
  const histories = useReputationHistories(
    items.map((item) => item.mentor.githubLogin).filter((login): login is string => !!login),
  )
  const [params, setParams] = useSearchParams()
  const [ticked, setTicked] = useState<string[]>([])
  const [choosing, setChoosing] = useState<JobApplication>()
  const [stale, setStale] = useState(false)
  const profile = items.find((item) => item.id === params.get(PROFILE))
  // A ticked bid that left the list (withdrawn, say) counts no more and blocks no other tick.
  const compared = ticked.filter((id) => items.some((item) => item.id === id))
  const toggle = (id: string) =>
    setTicked((current) => {
      const live = current.filter((other) => items.some((item) => item.id === other))
      return live.includes(id) ? live.filter((other) => other !== id) : live.length < MAX_COMPARED ? [...live, id] : live
    })
  const openProfile = (id: string | undefined) => {
    const next = new URLSearchParams(params)
    if (id) {
      next.set(PROFILE, id)
    } else {
      next.delete(PROFILE)
    }
    setParams(next, { replace: id === undefined })
  }
  const full = compared.length >= MAX_COMPARED
  return (
    <>
      <JobHeader
        title={job.title}
        state={job.state}
        meta={customerMeta(job)}
        actions={<SelfMentorSwitch job={job} openBids={applications.data?.length} />}
      >
        <JobTabs jobId={job.id} current="applications" applications={applications.data?.length ?? null} />
      </JobHeader>
      <RegionState query={applications} skeleton={<Skeleton className="h-48 w-full" />}>
        {items.length === 0 ? (
          <EmptyState
            icon={Inbox}
            title={t('screen.job.detail.applicationsTitle')}
            description={job.lapsesAt && t('screen.job.detail.lapseNote', { date: formatDayMonth(job.lapsesAt) })}
            action={
              <Link to={`/cong-viec/${job.id}/tim-nguoi`} className={buttonVariants({ variant: 'secondary' })}>
                {t('screen.matching.find.tab')}
              </Link>
            }
          />
        ) : (
          <>
            <p className="text-body-sm text-muted-foreground">{t('screen.matching.compare.lead')}</p>
            <ul className="flex flex-col gap-3">
              {items.map((application) => (
                <BidCard
                  key={application.id}
                  application={application}
                  histories={histories}
                  compared={compared.includes(application.id)}
                  compareFull={full}
                  onCompare={() => toggle(application.id)}
                  onProfile={() => openProfile(application.id)}
                  onChoose={() => setChoosing(application)}
                />
              ))}
            </ul>
            <div role="note">
              <Alert tone="info">{t('screen.matching.compare.note')}</Alert>
            </div>
          </>
        )}
      </RegionState>
      {compared.length > 0 && <CompareBar job={job} ids={compared} onClear={() => setTicked([])} />}
      <BidderSheet
        application={profile}
        histories={histories}
        compared={profile ? compared.includes(profile.id) : false}
        compareFull={full}
        onClose={() => openProfile(undefined)}
        onCompare={() => profile && toggle(profile.id)}
        onChoose={() => {
          if (profile) {
            openProfile(undefined)
            setChoosing(profile)
          }
        }}
      />
      {choosing && (
        <ChooseDialog
          job={job}
          application={choosing}
          others={items.length - 1}
          onClose={() => setChoosing(undefined)}
          onStale={() => {
            setChoosing(undefined)
            setStale(true)
          }}
        />
      )}
      <StaleDialog open={stale} onClose={() => setStale(false)} jobId={job.id} />
    </>
  )
}

/** The bar that opens CUS-13 with the ticked bids (UX-DR101): it waits for two of them. */
function CompareBar({ job, ids, onClear }: { job: Job; ids: string[]; onClear: () => void }) {
  const ready = ids.length >= 2
  return (
    <div
      role="region"
      aria-label={t('screen.matching.compare.toggle')}
      // Above the phone's fixed tab bar, at the window's bottom from 768 px.
      className="sticky bottom-[calc(var(--spacing-tab-bar-height)+env(safe-area-inset-bottom))] z-10 flex flex-wrap items-center justify-between gap-3 rounded-md border border-border bg-card px-4 py-3 shadow-raised md:bottom-0"
    >
      <span className="text-body-sm text-muted-foreground">
        {ids.length >= MAX_COMPARED ? t('screen.matching.compare.full') : t('screen.matching.compare.barHint')}
      </span>
      <span className="flex flex-wrap items-center gap-2">
        <Button type="button" variant="ghost" size="compact" onClick={onClear}>
          {t('screen.matching.compare.clear')}
        </Button>
        {ready ? (
          <Link to={comparePath(job.id, ids)} className={buttonVariants()}>
            {t('screen.matching.compare.bar', { n: ids.length })}
          </Link>
        ) : (
          <Button type="button" disabled>
            {t('screen.matching.compare.bar', { n: ids.length })}
          </Button>
        )}
      </span>
    </div>
  )
}
