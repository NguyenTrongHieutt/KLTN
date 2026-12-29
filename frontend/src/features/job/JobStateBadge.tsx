import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'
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

/** The read-only Status badge of a Job's state. A long state text wraps inside its pill, in a narrow tile. */
export function JobStateBadge({
  state,
  audience = 'customer',
  className,
}: {
  state: JobState
  audience?: JobAudience
  className?: string
}) {
  return (
    <StatusBadge
      tone={audience === 'mentor' && state === 'SELECTING' ? 'waiting' : TONES[state]}
      className={cn('whitespace-normal', className)}
    >
      {jobStateText(state, audience)}
    </StatusBadge>
  )
}
