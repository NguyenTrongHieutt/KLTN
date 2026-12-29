import type { ComponentProps } from 'react'
import { JobHeader } from '@/features/job/JobHeader'
import { mentorMeta } from '@/features/job/jobMeta'
import { MentorJobTabs } from './MentorJobTabs'
import type { MentorJob } from './mentorJobApi'

/**
 * The top of a Mentor's Job tab "Tuyển thành viên" and "Phân chia tiền": `JobHeader` with the Mentor's meta line and
 * tabs, so these tabs keep the No-Crew, setup, busy and drift banners the Job's other tabs show. The tab's own name is
 * said by the tab alone, where it stood a second time as the page's heading before 2026-11-24.
 */
export function MentorTabHeader({
  job,
  current,
}: {
  job: MentorJob
  current: ComponentProps<typeof MentorJobTabs>['current']
}) {
  return (
    <JobHeader title={job.title} state={job.state} meta={mentorMeta(job)}>
      <MentorJobTabs jobId={job.id} state={job.state} current={current} payment={job.agreementConfirmed} />
    </JobHeader>
  )
}
