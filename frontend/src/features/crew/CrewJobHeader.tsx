import type { ComponentProps, ReactNode } from 'react'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { JobHeader } from '@/features/job/JobHeader'
import { CrewJobTabs } from '@/features/job/JobTabs'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'
import { useCrewMe } from './crewApi'

/**
 * The top of a Crew member's Job tab other than Tổng quan: the Job header every role has, with the member's own tabs.
 * `status` is the line that says what this page lets them do.
 */
export function CrewJobHeader({
  jobId,
  current,
  status,
  formerNote,
}: {
  jobId: string
  current: ComponentProps<typeof CrewJobTabs>['current']
  status?: ComponentProps<typeof JobHeader>['status']
  formerNote?: boolean
}) {
  const me = useCrewMe(jobId)
  return (
    <RegionState query={me} skeleton={<Skeleton className="h-44 w-full" />}>
      {me.data && (
        <JobHeader
          title={me.data.title}
          state={me.data.state}
          meta={me.data.productName}
          status={status}
          formerNote={formerNote}
        >
          <CrewJobTabs jobId={jobId} state={me.data.state} former={me.data.former} current={current} />
        </JobHeader>
      )}
    </RegionState>
  )
}

/** Under it, the body every Job tab has: the content and, once the Job has started, the side column. */
export function CrewTabBody({ jobId, children }: { jobId: string; children: ReactNode }) {
  const me = useCrewMe(jobId)
  return (
    <JobTabBody jobId={jobId} state={me.data?.state}>
      {children}
    </JobTabBody>
  )
}
