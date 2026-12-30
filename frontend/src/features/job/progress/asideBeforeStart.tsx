import type { ReactNode } from 'react'
import type { Job } from '@/features/job/jobApi'
import { OverviewInfoCard } from './JobInfoAside'

/**
 * The side column of a Customer's tab other than Tổng quan while the Job has not started: the same one card, so the
 * Mentor is named beside the Agreement they sent and the main column keeps the overview's width. Nothing for a Job
 * that is only posted, and nothing once it has started, when the tab body draws the started Job's card itself.
 *
 * The Customer of a Self-mentored Job has it on Tổng quan and Thanh toán only. Their Thỏa thuận, Trao đổi nhóm and
 * Tuyển thành viên are the Mentor's pages, which keep the whole width (the Agreement editor needs it), and the card
 * would name nobody but the reader.
 */
export function asideBeforeStart(job: Job | undefined): ReactNode {
  return job && ['SELECTING', 'AGREEMENT', 'STARTING'].includes(job.state) ? <OverviewInfoCard job={job} /> : undefined
}
