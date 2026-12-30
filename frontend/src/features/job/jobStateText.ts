import type { StatusTone } from '@/components/ui/status-badge'
import { t, type MessageKey } from '@/i18n/t'
import { formatCalendarDayMonth } from '@/lib/dates'
import type { JobState } from './jobApi'
import type { RoleInJob } from './jobRoleApi'

/** Whose words a state is said in (UX-DR19): the Customer's, or the Mentor's (which a Crew member reads for a Milestone). */
export type JobAudience = 'customer' | 'mentor'

/** The words a role reads for the Job's state (UX-DR87): the Mentor's for the Mentor, the Customer's neutral ones for everyone else. */
export function audienceOf(role: RoleInJob): JobAudience {
  // A Crew member neither drafts the Agreement nor recruits: they read the words everyone but the Mentor reads.
  return role === 'MENTOR' ? 'mentor' : 'customer'
}

/**
 * The single state-text mapping for Job states (UX-DR19, EXPERIENCE.md "Job and Milestone status
 * text"): every surface says the same thing, with the Customer's words or the Mentor's. A Mentor
 * never sees a Draft, so it reads as the Customer's.
 */
export function jobStateText(state: JobState, audience: JobAudience = 'customer'): string {
  if (audience === 'mentor' && state !== 'DRAFT') {
    return t(`screen.job.mentorState${state}` as MessageKey)
  }
  return t(`screen.job.state${state}` as MessageKey)
}

/** What a Milestone's status text needs besides its state (EXPERIENCE.md "Job and Milestone status text"). */
export interface MilestoneContext {
  /** The first Planned Milestone: the next one the Customer funds. */
  nextToFund: boolean
  dueOn?: string | null
  /** The Revision Rounds left (FR-34). */
  roundsLeft?: number
  /** How many criteria the latest revision request named (FR-33). */
  revisionCriteria?: number | null
  /** Accepted by Auto-acceptance (FR-35). */
  autoAccepted?: boolean
  /** Cancelled with its held money refunded (FR-40). */
  refunded?: boolean
}

/**
 * The single state-text mapping for Milestone states (UX-DR19): the Customer's words, or the Mentor's and
 * the Crew's. No label counts anything inside a Milestone: the platform no longer tracks the team's tasks
 * (Story 24.2a), so the state, the due date, the Revision Rounds and the decision are all a label has.
 */
export function milestoneStateText(state: string, audience: JobAudience, context: MilestoneContext): string {
  if (audience === 'customer') {
    switch (state) {
      case 'PLANNED':
        return t(context.nextToFund ? 'screen.milestoneState.customer.unpaid' : 'screen.milestoneState.notStarted')
      case 'FUNDED':
        return t('screen.milestoneState.customer.funded')
      case 'REVISION_REQUESTED':
        return t('screen.milestoneState.customer.revision')
      case 'SUBMITTED':
        return context.roundsLeft === undefined
          ? t('screen.milestoneState.customer.submitted')
          : `${t('screen.milestoneState.customer.submitted')} · ${t('screen.milestoneState.roundsLeft', { r: context.roundsLeft })}`
      case 'ACCEPTED':
        return t(context.autoAccepted ? 'screen.milestoneState.autoAccepted' : 'screen.milestoneState.ACCEPTED')
      case 'CANCELLED':
        return t(context.refunded ? 'screen.milestoneState.cancelledRefunded' : 'screen.milestoneState.CANCELLED')
      default:
        return t(`screen.milestoneState.${state}` as MessageKey)
    }
  }
  switch (state) {
    case 'PLANNED':
      return t(context.nextToFund ? 'screen.milestoneState.team.unpaid' : 'screen.milestoneState.notStarted')
    case 'FUNDED':
      return context.dueOn
        ? t('screen.milestoneState.team.fundedDue', { date: formatCalendarDayMonth(context.dueOn) })
        : t('screen.milestoneState.team.funded')
    case 'REVISION_REQUESTED':
      return context.revisionCriteria
        ? t('screen.milestoneState.team.revisionCount', { n: context.revisionCriteria, r: context.roundsLeft ?? 0 })
        : t('screen.milestoneState.team.revision')
    case 'SUBMITTED':
      return t('screen.milestoneState.team.submitted')
    case 'ACCEPTED':
      return t(context.autoAccepted ? 'screen.milestoneState.autoAccepted' : 'screen.milestoneState.ACCEPTED')
    case 'CANCELLED':
      return t(context.refunded ? 'screen.milestoneState.cancelledRefunded' : 'screen.milestoneState.CANCELLED')
    default:
      return t(`screen.milestoneState.${state}` as MessageKey)
  }
}

/** The tone of a Milestone's Status badge: waiting on the viewer, in progress, done, or neutral. */
export function milestoneStatusTone(state: string, audience: JobAudience, nextToFund: boolean): StatusTone {
  if ((state === 'PLANNED' && nextToFund && audience === 'customer') || (state === 'SUBMITTED' && audience === 'customer')) {
    return 'waiting'
  }
  if (state === 'REVISION_REQUESTED' && audience === 'mentor') {
    return 'waiting'
  }
  if (state === 'ACCEPTED') {
    return 'done'
  }
  if (state === 'FUNDED' || state === 'SUBMITTED' || state === 'REVISION_REQUESTED') {
    return 'progress'
  }
  return 'neutral'
}

const TONE_CLASSES: Partial<Record<StatusTone, string>> = {
  waiting: 'bg-warning-soft text-warning',
  progress: 'bg-primary-soft text-primary',
  done: 'bg-success-soft text-success',
}

/** The same tone as class names, for a pill drawn by hand. A card uses StatusBadge with {@link milestoneStatusTone}. */
export function milestoneTone(state: string, audience: JobAudience, nextToFund: boolean): string {
  return TONE_CLASSES[milestoneStatusTone(state, audience, nextToFund)] ?? 'bg-muted text-muted-foreground'
}
