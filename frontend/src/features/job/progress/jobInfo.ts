import type { JobProgress } from './progressApi'

/**
 * Whether "Thông tin công việc" has anything to say. An ended Job has no deadline ahead, and a Self-mentored Job
 * whose Customer has no name to show has no people line: with neither there is no card, and no column is kept for it.
 */
export function hasJobInfo(progress: JobProgress, selfMentored: boolean): boolean {
  const over = progress.state === 'CLOSED' || progress.state === 'CANCELLED'
  return !over || !selfMentored || progress.mentorName !== ''
}
