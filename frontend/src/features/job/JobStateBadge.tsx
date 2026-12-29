import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'
import type { JobState } from './jobApi'
import { jobStateText, type JobAudience } from './jobStateText'

const TONES: Record<JobState, StatusTone> = {
  DRAFT: 'neutral',
  OPEN: 'progress',
  SELECTING: 'progress',
  AGREEMENT: 'progress',
  STARTING: 'progress',
  ACTIVE: 'progress',
  CLOSING: 'progress',
  CLOSED: 'done',
  CANCELLED: 'neutral',
}

/**
 * The read-only Status badge of a Job's state. A long state text wraps inside its pill. With `short`, on a Job tile, the
 * Mentor's Agreement text keeps its first step only, so the pill stays one line: the recruiting is the phase's to say.
 */
export function JobStateBadge({
  state,
  audience = 'customer',
  short = false,
  className,
}: {
  state: JobState
  audience?: JobAudience
  short?: boolean
  className?: string
}) {
  return (
    <StatusBadge
      tone={audience === 'mentor' && state === 'SELECTING' ? 'waiting' : TONES[state]}
      className={cn('whitespace-normal', className)}
    >
      {short && audience === 'mentor' && state === 'AGREEMENT'
        ? t('screen.job.mentorStateAGREEMENTShort')
        : jobStateText(state, audience)}
    </StatusBadge>
  )
}
