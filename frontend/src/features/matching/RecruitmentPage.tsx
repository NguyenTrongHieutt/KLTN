import { Dialog } from '@base-ui/react/dialog'
import { Inbox, Users, X } from 'lucide-react'
import { useId, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Sheet } from '@/components/Sheet'
import { Skeleton } from '@/components/Skeleton'
import { SkillPicker } from '@/components/SkillPicker'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { PersonProfileContent } from '@/features/identity/PersonProfile'
import { VerifiedFactLines } from '@/features/identity/VerifiedFacts'
import { useReputationHistories, type Histories } from '@/features/reputation/historyApi'
import { HistoryRegion, RoleSummaryLine } from '@/features/reputation/RoleHistories'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth } from '@/lib/dates'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  MAX_CREW_SKILLS,
  MAX_RECRUIT_NOTE,
  useDeclineCrewApplication,
  useJobCrewApplications,
  useRecruitment,
  useSetRecruitment,
  type ApplicantCard,
  type Recruitment,
  type RecruitmentMember,
} from './crewApplicationApi'
import { proofSummary } from './proofSummary'
import { compareApplicantsPath, MAX_COMPARED } from './compare'
import { PickDialog, WithdrawPickDialog } from './PickDialogs'
import { SkillChips } from './SkillChips'
import { FitMetricsList } from './FitMetrics'
import { MentorTabHeader } from './MentorTabHeader'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { useJobRole } from '@/features/job/jobRoleApi'
import { useMentorJob, type MentorJob } from './mentorJobApi'
import { ProofList } from './ProofList'
import { Page } from '@/components/ui/page'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'
import { EmptyState } from '@/components/ui/empty-state'

/**
 * JOB-9 Tuyển thành viên (`/cong-viec/{jobId}/tuyen-thanh-vien`, FR-75, FR-81, UX-DR102, Story 21.4), for the Job's
 * Mentor only: anyone else, the Customer included, gets the not-found screen. The switch "Nhận đơn xin vào nhóm" with
 * "Cần thêm {n} người" (1 up to the free places under the Crew cap), the Skills sought and a note, under N-20; turning
 * it off asks first, since the open applications lapse. In Agreement with no member signed, R7's warning. Then the
 * Crew Applications as Applicant cards, oldest first and never reordered, each with the applicant's Verified facts, a
 * note excerpt, Skills and the proof count, the histories as Mentor and as Crew member, and the Fit metrics against the
 * Skills sought, with "Chọn" (a confirmation with the signing deadline), "Không chọn" (no reason asked), "Xem hồ sơ"
 * (the whole note and proof, then PUB-4, in a Sheet) and "So sánh" (up to three, the CUS-13 component); a pick shows
 * "Đã chọn · chờ ký trước {date}" with "Rút lựa chọn" (R4, Story 21.5); the closed ones under "Đơn đã đóng"; and the Crew list with join and leave dates, the reason
 * a member gave when leaving, which only the Mentor reads (FR-82), and no remove action: nobody who signed is removed
 * (FR-75).
 */
export function RecruitmentPage() {
  const { jobId } = useParams()
  const recruitment = useRecruitment(jobId)
  const job = useMentorJob(jobId)
  usePageTitle(job.data ? `${t('screen.recruitment.title')} · ${job.data.title}` : t('screen.recruitment.title'))
  if ((recruitment.isError && isNotFound(recruitment.error)) || (job.isError && isNotFound(job.error))) {
    return <NotFoundScreen />
  }
  const both = {
    isPending: recruitment.isPending || job.isPending,
    isError: recruitment.isError || job.isError,
    isLoadingError: recruitment.isLoadingError || job.isLoadingError,
    error: recruitment.error ?? job.error,
    refetch: () => Promise.all([recruitment.refetch(), job.refetch()]),
  }
  return (
    <Page>
      <RegionState query={both} skeleton={<Skeleton className="h-96 w-full" />}>
        {recruitment.data && job.data && <Recruiting job={job.data} recruitment={recruitment.data} />}
      </RegionState>
    </Page>
  )
}

function Recruiting({ job, recruitment }: { job: MentorJob; recruitment: Recruitment }) {
  // The Customer of a Self-mentored Job recruits here too, under N-20's own variant (UX-DR124, Story 25.3).
  const role = useJobRole(job.id)
  return (
    <>
      <MentorTabHeader job={job} current="recruitment" />
      <JobTabBody jobId={job.id} state={job.state}>
        {recruitment.state === 'AGREEMENT' && !recruitment.signedMember && (
          <Alert tone="warning">
            {/* In a Self-mentored Job the reader is the Customer, who pays Milestone 1 themselves. */}
            <p className="wrap-anywhere">
              {t(role.data?.role === 'CUSTOMER_MENTOR' ? 'screen.recruitment.r7SelfMentored' : 'screen.recruitment.r7')}
            </p>
          </Alert>
        )}
        <Settings
          key={recruitment.crewVersion}
          jobId={job.id}
          recruitment={recruitment}
          selfMentored={role.data?.role === 'CUSTOMER_MENTOR'}
        />
        <Applicants jobId={job.id} />
        <CrewList crew={recruitment.crew} />
      </JobTabBody>
    </>
  )
}

/**
 * "Nhận đơn xin vào nhóm" under N-20 (UX-DR102, R2); off while on asks first, since the open applications lapse. With
 * `selfMentored` the notice is the Customer's: they read the applications, and take no part of the money.
 */
function Settings({ jobId, recruitment, selfMentored }: { jobId: string; recruitment: Recruitment; selfMentored: boolean }) {
  const ids = useId()
  const toasts = useToasts()
  const save = useSetRecruitment(jobId)
  const [on, setOn] = useState(recruitment.recruiting)
  const [slots, setSlots] = useState(String(recruitment.recruiting ? recruitment.openSlots : Math.min(1, recruitment.maxSlots)))
  const [skillIds, setSkillIds] = useState(recruitment.skills.map((skill) => skill.id))
  const [note, setNote] = useState(recruitment.note ?? '')
  const [confirmingOff, setConfirmingOff] = useState(false)
  const [error, setError] = useState<string>()
  // A wrong number of places is said at its field; anything else under the form.
  const [slotsError, setSlotsError] = useState<string>()
  const full = recruitment.maxSlots === 0

  if (!recruitment.available) {
    return (
      <Card as="section" aria-labelledby={`${ids}-heading`} className="flex flex-col gap-2">
        <h2 id={`${ids}-heading`} className="text-h3">
          {t('screen.recruitment.settings')}
        </h2>
        <p role="status" className="text-body-sm text-muted-foreground">
          {t('screen.recruitment.unavailable')}
        </p>
      </Card>
    )
  }

  const send = (turnOn: boolean) => {
    setError(undefined)
    setSlotsError(undefined)
    const openSlots = Number.parseInt(slots, 10)
    if (turnOn && (!Number.isInteger(openSlots) || openSlots < 1 || openSlots > recruitment.maxSlots)) {
      setSlotsError(t('screen.recruitment.slotsInvalid', { max: recruitment.maxSlots }))
      return
    }
    save.mutate(
      {
        on: turnOn,
        openSlots: turnOn ? openSlots : undefined,
        skillIds,
        note: note.trim() === '' ? undefined : note.trim(),
        crewVersion: recruitment.crewVersion,
      },
      {
        onSuccess: () => {
          setConfirmingOff(false)
          toasts.success(t('screen.recruitment.saved'))
        },
        onError: (failed) => {
          setConfirmingOff(false)
          if (failed instanceof ApiError && failed.problem.reason === 'SLOTS_INVALID') {
            setSlotsError(t('screen.recruitment.slotsInvalid', { max: (failed.problem as { max?: number }).max ?? 0 }))
            return
          }
          if (failed instanceof ApiError && failed.problem.code === 'STALE') {
            // The recruitment is read again and the form starts over at the new Crew version: a toast outlives it.
            toasts.error(t('screen.recruitment.stale'))
            return
          }
          setError(problemMessage(failed, { module: 'job' }).text)
        },
      },
    )
  }

  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!on && recruitment.recruiting) {
      setConfirmingOff(true)
      return
    }
    send(on)
  }

  return (
    <Card as="section" aria-labelledby={`${ids}-heading`} className="flex flex-col gap-4">
      <h2 id={`${ids}-heading`} className="text-h3">
        {t('screen.recruitment.settings')}
      </h2>
      <div role="note">
        <Alert tone="info">{t(selfMentored ? 'screen.recruitment.n20SelfMentored' : 'screen.recruitment.n20')}</Alert>
      </div>
      {/* A full Crew is why no application is taken: that one sentence says both, where two stood before. */}
      <p role="status" className="text-label font-semibold">
        {recruitment.recruiting
          ? t('screen.recruitment.summaryOn', { n: recruitment.openSlots })
          : full
            ? t('screen.recruitment.full', { n: recruitment.cap })
            : t('screen.recruitment.summaryOff')}
      </p>
      <form onSubmit={submit} noValidate className="flex flex-col gap-4">
        <label className="flex items-center gap-3 text-body-sm">
          <input
            type="checkbox"
            role="switch"
            aria-checked={on}
            checked={on}
            disabled={full && !recruitment.recruiting}
            onChange={(event) => setOn(event.target.checked)}
          />
          <span className="text-label">{t('screen.recruitment.switch')}</span>
        </label>
        {on && (
          <>
            <FormField
              id={`${ids}-slots`}
              label={t('screen.recruitment.slots')}
              helper={t('screen.recruitment.slotsHint', { max: recruitment.maxSlots })}
              error={slotsError}
            >
              <input
                {...fieldProps(`${ids}-slots`, slotsError, t('screen.recruitment.slotsHint', { max: recruitment.maxSlots }))}
                type="number"
                inputMode="numeric"
                min={1}
                max={recruitment.maxSlots}
                value={slots}
                onChange={(event) => setSlots(event.target.value)}
                className={cn(inputClass, 'max-w-32')}
              />
            </FormField>
            <div className="flex flex-col gap-1.5">
              <label htmlFor={`${ids}-skills`} className="text-label">
                {t('screen.recruitment.skills')}
              </label>
              <SkillPicker
                id={`${ids}-skills`}
                value={skillIds}
                onChange={setSkillIds}
                known={recruitment.skills}
                max={MAX_CREW_SKILLS}
                describedBy={`${ids}-skills-hint`}
              />
              <p id={`${ids}-skills-hint`} className="text-caption text-muted-foreground">
                {t('screen.recruitment.skillsHint')}
              </p>
            </div>
            <FormField id={`${ids}-note`} label={t('screen.recruitment.note')} helper={t('screen.recruitment.noteHint')}>
              <textarea
                {...fieldProps(`${ids}-note`, undefined, t('screen.recruitment.noteHint'))}
                rows={3}
                maxLength={MAX_RECRUIT_NOTE}
                value={note}
                onChange={(event) => setNote(event.target.value)}
                className={cn(inputClass, 'min-h-20')}
              />
            </FormField>
          </>
        )}
        {error && (
          <p role="alert" className="text-body-sm text-destructive">
            {error}
          </p>
        )}
        <Button type="submit" className="w-fit" disabled={save.isPending || (!on && !recruitment.recruiting)}>
          {t(save.isPending ? 'screen.recruitment.saving' : 'screen.recruitment.save')}
        </Button>
      </form>
      <ConfirmDialog
        open={confirmingOff}
        title={t('screen.recruitment.offTitle')}
        body={t('screen.recruitment.offBody')}
        back={t('screen.recruitment.offKeep')}
        confirm={t('screen.recruitment.offConfirm')}
        pending={save.isPending}
        onClose={() => setConfirmingOff(false)}
        onConfirm={() => send(false)}
      />
    </Card>
  )
}

/** How a closed application ended, under "Đơn đã đóng": not picked, a pick that ended or joined, or lapsed. */
const CLOSED: Partial<Record<string, MessageKey>> = {
  DECLINED: 'screen.recruitment.closedDECLINED',
  COMMITMENT_DECLINED: 'screen.recruitment.closedCOMMITMENT_DECLINED',
  COMMITMENT_LAPSED: 'screen.recruitment.closedCOMMITMENT_LAPSED',
  PICK_WITHDRAWN: 'screen.recruitment.closedPICK_WITHDRAWN',
  PICK_ENDED: 'screen.recruitment.closedPICK_ENDED',
  SIGNED: 'screen.recruitment.closedSIGNED',
}

function closedLabel(application: ApplicantCard): string {
  return t(CLOSED[application.endReason ?? ''] ?? 'screen.recruitment.closedLAPSED')
}

/** An application still open on JOB-9: pending, or picked and waiting for its signature. */
function isOpen(item: ApplicantCard): boolean {
  return item.status === 'PENDING' || item.status === 'PICKED'
}

/**
 * JOB-9's Applicant cards (UX-DR101, UX-DR102): the open ones (pending and picked) oldest first, then "Đơn đã đóng";
 * "So sánh" ticks up to three for the comparison.
 */
function Applicants({ jobId }: { jobId: string }) {
  const ids = useId()
  const applications = useJobCrewApplications(jobId)
  const items = applications.data ?? []
  const open = items.filter(isOpen)
  const closed = items.filter((item) => !isOpen(item))
  const histories = useReputationHistories(
    open.map((item) => item.applicant.githubLogin).filter((login): login is string => !!login),
  )
  const [profile, setProfile] = useState<ApplicantCard>()
  const [declining, setDeclining] = useState<ApplicantCard>()
  const [picking, setPicking] = useState<ApplicantCard>()
  const [withdrawing, setWithdrawing] = useState<ApplicantCard>()
  const [compared, setCompared] = useState<string[]>([])
  const comparing = compared.filter((id) => open.some((item) => item.id === id))
  const toggle = (id: string) =>
    setCompared((current) => (current.includes(id) ? current.filter((other) => other !== id) : [...current, id]))
  return (
    <section aria-labelledby={`${ids}-heading`} className="flex flex-col gap-3">
      <h2 id={`${ids}-heading`} className="text-h2">
        {t('screen.recruitment.applications')}
      </h2>
      <RegionState query={applications} skeleton={<Skeleton className="h-48 w-full" />}>
        {open.length === 0 ? (
          <EmptyState
            compact
            icon={Inbox}
            title={t(closed.length > 0 ? 'screen.recruitment.applicationsNoneOpen' : 'screen.recruitment.applicationsEmpty')}
          />
        ) : (
          <>
            <ul className="flex flex-col gap-4">
              {open.map((application) => (
                <ApplicantCardItem
                  key={application.id}
                  application={application}
                  histories={histories}
                  compared={comparing.includes(application.id)}
                  compareFull={comparing.length >= MAX_COMPARED}
                  onCompare={() => toggle(application.id)}
                  onProfile={() => setProfile(application)}
                  onPick={() => setPicking(application)}
                  onWithdrawPick={() => setWithdrawing(application)}
                  onDecline={() => setDeclining(application)}
                />
              ))}
            </ul>
            {/* Under the list, stuck to the window's bottom, so ticking a card moves nothing: above the phone's tab bar. */}
            {comparing.length > 0 && (
              <div
                role="status"
                className="sticky bottom-[calc(var(--spacing-tab-bar-height)+env(safe-area-inset-bottom))] z-10 flex flex-wrap items-center justify-between gap-3 rounded-md border border-border bg-card px-4 py-3 shadow-raised md:bottom-0"
              >
                <span className="text-body-sm">
                  {t('screen.recruitment.compareCount', { n: comparing.length, max: MAX_COMPARED })}
                </span>
                <span className="flex flex-wrap items-center gap-2">
                  <Button type="button" variant="ghost" size="compact" onClick={() => setCompared([])}>
                    {t('screen.matching.compare.clear')}
                  </Button>
                  {comparing.length >= 2 ? (
                    <Link to={compareApplicantsPath(jobId, comparing)} className={buttonVariants({ size: 'compact' })}>
                      {t('screen.recruitment.compareOpen')}
                    </Link>
                  ) : (
                    <span className="text-caption text-muted-foreground">{t('screen.recruitment.compareMore')}</span>
                  )}
                </span>
              </div>
            )}
          </>
        )}
        {closed.length > 0 && (
          <div className="flex flex-col gap-2">
            <h3 className="text-h3">{t('screen.recruitment.closed')}</h3>
            <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
              {closed.map((application) => (
                <li key={application.id} className="flex flex-wrap items-center justify-between gap-2 px-4 py-3 text-body-sm">
                  <span className="min-w-0 font-semibold wrap-anywhere">{application.applicant.displayName}</span>
                  <StatusBadge tone="neutral">{closedLabel(application)}</StatusBadge>
                </li>
              ))}
            </Card>
          </div>
        )}
      </RegionState>
      <Sheet
        open={profile !== undefined}
        onClose={() => setProfile(undefined)}
        title={profile?.applicant.displayName ?? t('screen.recruitment.sheetTitle')}
        description={t('screen.recruitment.sheetTitle')}
      >
        {profile && (
          <>
            {/* What the card only excerpts: the whole note, the Skills and every proof item. */}
            <section aria-labelledby={`${ids}-posted`} className="flex flex-col gap-2">
              <h3 id={`${ids}-posted`} className="text-h3">
                {t('screen.recruitment.posted')}
              </h3>
              <p className="text-body-sm wrap-anywhere whitespace-pre-line">{profile.note}</p>
              {profile.skills.length > 0 ? (
                <SkillChips names={profile.skills.map((skill) => skill.name)} />
              ) : (
                <p className="text-caption text-muted-foreground">{t('screen.recruitment.noSkills')}</p>
              )}
              <p className="text-caption text-muted-foreground">{t('screen.matching.proof.heading')}</p>
              <ProofList proof={profile.proof} />
            </section>
            {profile.applicant.githubLogin && (
              <section aria-labelledby={`${ids}-person`} className="flex flex-col gap-2 border-t border-border pt-4">
                <h3 id={`${ids}-person`} className="text-h3">
                  {t('screen.matching.bid.sheetPerson')}
                </h3>
                <PersonProfileContent username={profile.applicant.githubLogin} level={4} />
              </section>
            )}
          </>
        )}
      </Sheet>
      {declining && <DeclineDialog jobId={jobId} application={declining} onClose={() => setDeclining(undefined)} />}
      {picking && <PickDialog jobId={jobId} application={picking} onClose={() => setPicking(undefined)} />}
      {withdrawing && (
        <WithdrawPickDialog jobId={jobId} application={withdrawing} onClose={() => setWithdrawing(undefined)} />
      )}
    </section>
  )
}

/**
 * One Applicant card in the Bid card's order (UX-DR101): the Verified facts; a note excerpt, Skills and the proof count;
 * the histories as Mentor and as Crew member; then the Fit metrics against the Skills sought. No score, rank or
 * highlight. A pending one offers "Chọn" and "Không chọn"; a pick waits for its signature with "Rút lựa chọn" (R4).
 */
function ApplicantCardItem({
  application,
  histories,
  compared,
  compareFull,
  onCompare,
  onProfile,
  onPick,
  onWithdrawPick,
  onDecline,
}: {
  application: ApplicantCard
  histories: Histories
  compared: boolean
  compareFull: boolean
  onCompare: () => void
  onProfile: () => void
  onPick: () => void
  onWithdrawPick: () => void
  onDecline: () => void
}) {
  const picked = application.status === 'PICKED'
  const ids = useId()
  const applicant = application.applicant
  const login = applicant.githubLogin
  const history = login ? histories.byUsername.get(login) : undefined
  const lines = (
    <div className="grid gap-2 sm:grid-cols-2">
      <RoleSummaryLine role="mentor" summary={history?.mentor} newcomer={history?.newcomer ?? false} />
      <RoleSummaryLine role="crew" summary={history?.crew} newcomer={false} />
    </div>
  )
  return (
    <Card
      as="li"
      aria-labelledby={`${ids}-name`}
      className={cn('flex flex-col gap-4', compared && 'border-primary dark:border-primary')}
    >
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <span id={`${ids}-name`} className="min-w-0 text-label font-semibold wrap-anywhere">
          {applicant.displayName}
        </span>
        {picked && application.signDueAt ? (
          <StatusBadge tone="neutral" role="status">
            {t('screen.recruitment.pickedChip', { date: formatDayMonth(application.signDueAt) })}
          </StatusBadge>
        ) : (
          <span className="text-caption text-muted-foreground">
            {t('screen.recruitment.sentOn', {
              date: formatDayMonth(application.submittedAt),
              lapse: formatDayMonth(application.lapsesAt),
            })}
          </span>
        )}
      </div>
      <section aria-label={t('screen.matching.bid.facts')} className="flex flex-col gap-1.5">
        <p className="text-caption font-semibold text-muted-foreground">{t('screen.matching.bid.facts')}</p>
        <VerifiedFactLines facts={applicant.verified} compact />
      </section>
      <section aria-label={t('screen.recruitment.posted')} className="flex flex-col gap-2">
        <p className="text-caption font-semibold text-muted-foreground">{t('screen.recruitment.posted')}</p>
        <p className="line-clamp-3 text-body-sm wrap-anywhere whitespace-pre-line">{application.note}</p>
        {application.skills.length > 0 ? (
          <SkillChips names={application.skills.map((skill) => skill.name)} />
        ) : (
          <p className="text-caption text-muted-foreground">{t('screen.recruitment.noSkills')}</p>
        )}
        <p className="text-caption text-muted-foreground">{proofSummary(application.proof)}</p>
      </section>
      <section aria-label={t('screen.matching.bid.history')} className="flex flex-col gap-2">
        <p className="text-caption font-semibold text-muted-foreground">{t('screen.matching.bid.history')}</p>
        {login ? <HistoryRegion histories={histories}>{lines}</HistoryRegion> : lines}
      </section>
      <section aria-label={t('screen.matching.bid.metrics')} className="flex flex-col gap-2">
        <p className="text-caption font-semibold text-muted-foreground">{t('screen.matching.bid.metrics')}</p>
        <FitMetricsList
          metrics={application.fitMetrics ?? undefined}
          histories={histories}
          username={login ?? undefined}
          memberSince={applicant.memberSince ?? undefined}
        />
      </section>
      <div className="flex flex-wrap items-center gap-3">
        {picked ? (
          <Button type="button" variant="secondary" onClick={onWithdrawPick}>
            {t('screen.recruitment.withdrawPick')}
          </Button>
        ) : (
          <>
            <Button type="button" onClick={onPick}>
              {t('screen.recruitment.pick')}
            </Button>
            <Button type="button" variant="secondary" onClick={onDecline}>
              {t('screen.recruitment.decline')}
            </Button>
          </>
        )}
        <Button type="button" variant="secondary" onClick={onProfile}>
          {t('screen.recruitment.profile')}
        </Button>
        <label
          className={cn('flex min-h-tap-min items-center gap-2 text-body-sm md:min-h-0', compareFull && !compared && 'opacity-60')}
        >
          <input type="checkbox" checked={compared} disabled={compareFull && !compared} onChange={onCompare} />
          {t('screen.recruitment.compareToggle')}
        </label>
      </div>
    </Card>
  )
}

/** "Không chọn" asks for no reason; the applicant is told only that they were not picked. */
function DeclineDialog({ jobId, application, onClose }: { jobId: string; application: ApplicantCard; onClose: () => void }) {
  const decline = useDeclineCrewApplication(jobId)
  const toasts = useToasts()
  const name = application.applicant.displayName
  const confirm = () =>
    decline.mutate(application.id, {
      onSuccess: () => {
        onClose()
        toasts.success(t('screen.recruitment.declined', { name }))
      },
      onError: (error) => {
        onClose()
        toasts.error(problemMessage(error, { module: 'matching' }).text)
      },
    })
  return (
    <ConfirmDialog
      open
      title={t('screen.recruitment.declineTitle', { name })}
      body={t('screen.recruitment.declineBody', { name })}
      back={t('screen.recruitment.declineBack')}
      confirm={t('screen.recruitment.decline')}
      pending={decline.isPending}
      onClose={onClose}
      onConfirm={confirm}
    />
  )
}

/** JOB-9's Crew list (UX-DR102): who joined and when, who left and when (a lock reads the same), no remove action. */
function CrewList({ crew }: { crew: RecruitmentMember[] }) {
  const ids = useId()
  return (
    <section aria-labelledby={`${ids}-heading`} className="flex flex-col gap-2">
      <h2 id={`${ids}-heading`} className="text-h2">
        {t('screen.recruitment.crew')}
      </h2>
      {crew.length === 0 ? (
        <EmptyState compact icon={Users} title={t('screen.recruitment.crewEmpty')} />
      ) : (
        <Card as="ul" padding="none" className="flex flex-col divide-y divide-border">
          {crew.map((member) => (
            <li key={member.rowId} className="flex flex-col gap-1 px-4 py-3 text-body-sm">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="min-w-0 font-semibold wrap-anywhere">{member.name}</span>
                <StatusBadge tone={member.status === 'ACTIVE' ? 'progress' : 'neutral'}>{memberText(member)}</StatusBadge>
              </div>
              {member.leftNote && (
                <p className="text-caption text-muted-foreground wrap-anywhere whitespace-pre-line">
                  {t('screen.recruitment.memberLeftNote', { note: member.leftNote })}
                </p>
              )}
            </li>
          ))}
        </Card>
      )}
    </section>
  )
}

function memberText(member: RecruitmentMember): string {
  if (member.status === 'RELEASED') {
    return t('screen.recruitment.memberLeft', { date: member.leftAt ? formatDayMonth(member.leftAt) : '' })
  }
  if (member.status === 'ACTIVE') {
    return t('screen.recruitment.memberActive', { date: member.joinedAt ? formatDayMonth(member.joinedAt) : '' })
  }
  return t('screen.recruitment.memberPicked')
}

function ConfirmDialog({
  open,
  title,
  body,
  back,
  confirm,
  pending,
  onClose,
  onConfirm,
}: {
  open: boolean
  title: string
  body: string
  back: string
  confirm: string
  pending: boolean
  onClose: () => void
  onConfirm: () => void
}) {
  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup>
          <div className="flex items-start justify-between gap-3">
            <Dialog.Title className="text-h2">{title}</Dialog.Title>
            <Dialog.Close
              aria-label={t('screen.shared.close')}
              className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
            >
              <X aria-hidden="true" />
            </Dialog.Close>
          </div>
          <Dialog.Description className="text-body-sm">{body}</Dialog.Description>
          <div className="flex flex-wrap justify-between gap-3">
            <Dialog.Close render={<Button variant="secondary" />}>{back}</Dialog.Close>
            <Button type="button" variant="destructive" onClick={onConfirm} disabled={pending}>
              {confirm}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
