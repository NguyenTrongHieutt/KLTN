import { uploadMessage } from '@/features/files/uploadRules'
import { roleLabel, type MyJob, type RoleInJob } from '@/features/job/jobRoleApi'
import { t, type MessageKey } from '@/i18n/t'
import vi from '@/i18n/vi.json'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { SIGN_DAYS, type CrewApplication } from './crewApplicationApi'

/** The refusals of a Crew Application that FND-2 words itself (FR-81, SG-58), each in its own plain sentence. */
const OWN_WORDS = [
  'ALREADY_APPLIED',
  'APPLICANT_IS_CONTRIBUTOR',
  'CONTRIBUTORS_UNKNOWN',
  'CONFLICT_OF_INTEREST',
  'PROOF_LIMIT',
  'PROOF_FILE_UNKNOWN',
]

const MATCHING_REASONS = (vi as { reason: { matching: Record<string, string> } }).reason.matching

/** The `VALIDATION` reasons that say themselves in the bid's words, which an application shares (AD-21). */
const SHARED_VALIDATION = ['LINK_INVALID', 'PUBLIC_CODE_NOT_ACKNOWLEDGED']

/** The states that name who reads and picks, which in a Self-mentored Job is the Customer. */
const SELF_MENTORED_STATES = ['PENDING', 'EXPIRED', 'RECRUITMENT_CLOSED', 'PICK_WITHDRAWN']

/**
 * An application's state as MEN-3, FND-2 and CUS-7 show it to its applicant (UX-DR103): sent with its lapse date,
 * picked with its signing deadline (Story 21.5), not picked, withdrawn, lapsed with why, a pick that ended, or joined.
 * `selfMentored` is the Job post's, where the caller holds it: the application itself does not say.
 */
export function crewApplicationStateText(
  application: Pick<CrewApplication, 'status' | 'endReason' | 'lapsesAt' | 'signDueAt'>,
  selfMentored = false,
): string {
  const words = (state: string) =>
    selfMentored && SELF_MENTORED_STATES.includes(state) ? 'stateSelfMentored' : 'state'
  if (application.status === 'PENDING') {
    return t(`screen.crewApply.${words('PENDING')}.PENDING` as MessageKey, {
      date: formatDayMonth(application.lapsesAt),
    })
  }
  if (application.status === 'PICKED') {
    return t('screen.crewApply.state.PICKED', {
      date: application.signDueAt ? formatDayMonthTime(application.signDueAt) : '',
    })
  }
  const ended = application.endReason ?? application.status
  return t(`screen.crewApply.${words(ended)}.${ended}` as MessageKey)
}

/** What a refused Crew Application needs to say itself: the user's role in the Job, and their running Crew Job. */
export interface CrewRefusalContext {
  role?: RoleInJob
  busyJob?: string
}

/**
 * A refused Crew Application in plain words (FR-81, UX-DR95): the role already held (`OWN_JOB` for the Customer,
 * `ROLE_IN_JOB_TAKEN` otherwise), left before (`LEFT_THIS_JOB`), busy on another running Job (`CREW_MEMBER_BUSY`, naming
 * it), recruitment closed or full, a contributor, a conflict of interest with no reason, and the daily limit with when
 * to try again.
 */
export function crewRefusal(error: unknown, context: CrewRefusalContext = {}): string {
  if (!(error instanceof ApiError)) {
    return problemMessage(error, { module: 'matching' }).text
  }
  if (error.status === 429) {
    const at = new Date(Date.now() + (error.retryAfter ?? 0) * 1000).toISOString()
    return t('screen.crewApply.refusal.tooMany', { time: formatDayMonthTime(at) })
  }
  const reason = error.problem.reason
  switch (reason) {
    case 'ROLE_TAKEN':
      return context.role && context.role !== 'CUSTOMER' && context.role !== 'CUSTOMER_MENTOR'
        ? t('reason.matching.ROLE_IN_JOB_TAKEN', { role: roleLabel(context.role) })
        : t('reason.matching.ROLE_TAKEN')
    case 'ON_ANOTHER_CREW':
      return context.busyJob
        ? t('reason.matching.ON_ANOTHER_CREW', { job: context.busyJob })
        : t('screen.crewApply.refusal.busyElsewhere')
    case 'CREW_FULL':
      return t('reason.matching.CREW_FULL', { n: (error.problem as { n?: number }).n ?? 1 })
    case 'CREW_REJOIN_REFUSED':
    case 'RECRUITMENT_CLOSED':
      return t(`reason.matching.${reason}` as MessageKey)
    default:
      if (reason && OWN_WORDS.includes(reason)) {
        return t(`screen.crewApply.refusal.${reason}` as MessageKey)
      }
      if (reason && SHARED_VALIDATION.includes(reason)) {
        return t(`reason.matching.${reason}` as MessageKey)
      }
      return problemMessage(error, { module: 'matching' }).text
  }
}

/** The Job where the user holds a Crew row not released, other than this one: "Bạn đang tham gia {job}" (X8). */
export function runningCrewJob(jobs: MyJob[] | undefined, jobId: string): MyJob | undefined {
  return jobs?.find(
    (job) => job.jobId !== jobId && job.role === 'CREW' && (job.crewKind === 'ACTIVE' || job.crewKind === 'ASSIGNED'),
  )
}

/**
 * A refused FND-2 proof upload in plain words: the application's own reasons (the role, the recruitment closed or
 * full, left before, busy elsewhere, applied already, the proof limit) as {@link crewRefusal} says them, else the shared
 * upload text (NFR-3), which also says the upload quota's `RATE_LIMITED`.
 */
export function crewUploadRefusal(error: unknown, context: CrewRefusalContext = {}): string {
  const reason = error instanceof ApiError ? error.problem.reason : undefined
  const own = reason !== undefined && (reason in MATCHING_REASONS || OWN_WORDS.includes(reason))
  return error instanceof ApiError && error.status !== 429 && own ? crewRefusal(error, context) : uploadMessage(error)
}

/**
 * A refused pick in plain words (FR-81, AD-23): the Mentor never learns why a person is unavailable (A-16), and the
 * Crew cap, a contributor and a conflict of interest name the person; anything else says itself.
 */
export function pickRefusal(error: unknown, name: string): string {
  if (error instanceof ApiError) {
    const reason = error.problem.reason
    if (reason === 'APPLICANT_UNAVAILABLE' || reason === 'APPLICANT_IS_CONTRIBUTOR' || reason === 'CONFLICT_OF_INTEREST') {
      return t(`screen.recruitment.pickRefusal.${reason}`, { name })
    }
    if (reason === 'CREW_FULL') {
      return t('reason.job.CREW_FULL', { n: (error.problem as { n?: number }).n ?? 1 })
    }
    if (reason === 'NOT_PICKABLE' || error.problem.code === 'STALE') {
      return t('screen.recruitment.pickRefusal.NOT_PICKABLE')
    }
    if (reason === 'RECRUITMENT_CLOSED') {
      return t('screen.recruitment.pickRefusal.RECRUITMENT_CLOSED')
    }
  }
  return problemMessage(error, { module: 'job', action: t('screen.recruitment.pickAction') }).text
}

/**
 * A signature's reasons that say themselves: the `VALIDATION` ones, since the panel marks no field for "kiểm tra lại", and
 * an ended pick, whichever way it ended, since the panel's re-read then shows precisely how.
 */
const SIGN_REASONS = [
  'COMMITMENT_VERSION_OUTDATED',
  'SELF_MENTORED_NOTICE_OUTDATED',
  'NDA_VERSION_OUTDATED',
  'COMMIT_EMAIL_NOT_ACKNOWLEDGED',
  'PUBLIC_CODE_NOT_ACKNOWLEDGED',
  'PICK_ENDED',
]

/**
 * A refused signature in the words of the person signing (FR-81, AD-23), never those written for the Mentor: an ended
 * pick, a version that changed under the open panel, then the applicant's own refusals. `APPLICANT_UNAVAILABLE` stays
 * neutral here too (A-16), not saying whether another Crew or a lock is why.
 */
export function signRefusal(error: unknown): string {
  if (error instanceof ApiError) {
    const reason = error.problem.reason
    if (reason && SIGN_REASONS.includes(reason)) {
      return t(`reason.matching.${reason}` as MessageKey)
    }
    if (reason === 'APPLICANT_UNAVAILABLE') {
      return t('screen.crewApply.refusal.CONFLICT_OF_INTEREST')
    }
  }
  return crewRefusal(error)
}

/** The signing deadline a pick made now has: {@link SIGN_DAYS} days on, as the server counts it. */
export function signDeadline(now: Date = new Date()): string {
  return new Date(now.getTime() + SIGN_DAYS * 24 * 60 * 60 * 1000).toISOString()
}
