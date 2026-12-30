import type { ReactNode } from 'react'
import type { Job } from '@/features/job/jobApi'
import { OverviewInfoCard } from './JobInfoAside'

/**
 * The side column of a Customer's tab other than Tổng quan while the Job has not started: the same one card, so the
 * Mentor is named beside the Agreement they sent and the main column keeps the overview's width. Nothing for a Job
 * that is only posted, and nothing once it has started, when the tab body draws the started Job's card itself.
 */
export function asideBeforeStart(job: Job | undefined): ReactNode {
  return job && ['SELECTING', 'AGREEMENT', 'STARTING'].includes(job.state) ? <OverviewInfoCard job={job} /> : undefined
}
