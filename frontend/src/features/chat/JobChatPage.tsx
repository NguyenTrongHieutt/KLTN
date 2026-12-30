import type { ReactNode } from 'react'
import { Navigate, useParams } from 'react-router'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { ByJobRole } from '@/features/job/ByJobRole'
import { useJob, type Job } from '@/features/job/jobApi'
import { JobHeader } from '@/features/job/JobHeader'
import { jobMeta } from '@/features/job/jobMeta'
import { JobTabs } from '@/features/job/JobTabs'
import { MentorJobTabs } from '@/features/matching/MentorJobTabs'
import { useMentorJob, type MentorJob } from '@/features/matching/mentorJobApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { isNotFound } from '@/lib/problemMessage'
import { ChatPanel } from './ChatPanel'
import { mayHaveChat, useJobChat } from './chatApi'
import { hasStarted } from '@/features/job/jobState'
import { Page } from '@/components/ui/page'
import { asideBeforeStart } from '@/features/job/progress/asideBeforeStart'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'

/**
 * JOB-4 "Trò chuyện" (`/cong-viec/{jobId}/tro-chuyen`, FR-46, UX-DR17): the Job Chat for its Customer
 * and its Mentor, from Agreement on and read-only once the Job ends; anyone else sees the not-found
 * screen, and a Job without a Chat goes back to its overview.
 */
export function JobChatPage() {
  const { jobId } = useParams()
  return (
    <ByJobRole
      jobId={jobId}
      customer={() => <CustomerChat jobId={jobId ?? ''} />}
      mentor={() => <MentorChat jobId={jobId ?? ''} />}
      // A Self-mentored Job has no Job Chat (AD-47): the Customer and the Crew talk in the Crew Chat.
      customerMentor={null}
    />
  )
}

/**
 * A Cancelled Job keeps its chat, to read only (UX-DR17), until its data is deleted. Only the chat's own read tells
 * that: its not-found answer sends the reader back to the overview.
 */
function useNoChat(jobId: string, state: string | undefined): boolean {
  const chat = useJobChat(state === 'CANCELLED' ? jobId : undefined)
  return chat.isError && isNotFound(chat.error)
}

function CustomerChat({ jobId }: { jobId: string }) {
  const job = useJob(jobId)
  const noChat = useNoChat(jobId, job.data?.state)
  usePageTitle(job.data ? t('screen.chat.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && (!mayHaveChat(job.data.state) || noChat)) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Frame>
      <RegionState query={job} skeleton={<Skeleton className="h-44 w-full" />}>
        {job.data && <CustomerHeader job={job.data} />}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state} aside={asideBeforeStart(job.data)}>
        <JobChatPanel jobId={jobId} side="customer" ended={job.data?.state === 'CANCELLED'} />
      </JobTabBody>
    </Frame>
  )
}

function CustomerHeader({ job }: { job: Job }) {
  return (
    <JobHeader title={job.title} state={job.state} meta={jobMeta(job)}>
      <JobTabs
        jobId={job.id}
        current="chat"
        chat={{ unread: false }}
        agreement={job.agreementShared}
        payment={job.agreementConfirmed}
        handover={hasStarted(job.state)}
      />
    </JobHeader>
  )
}

function MentorChat({ jobId }: { jobId: string }) {
  const job = useMentorJob(jobId)
  const noChat = useNoChat(jobId, job.data?.state)
  usePageTitle(job.data ? t('screen.chat.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  if (job.data && (!mayHaveChat(job.data.state) || noChat)) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Frame>
      <RegionState query={job} skeleton={<Skeleton className="h-44 w-full" />}>
        {job.data && <MentorHeader job={job.data} />}
      </RegionState>
      <JobTabBody jobId={jobId} state={job.data?.state}>
        <JobChatPanel jobId={jobId} side="mentor" ended={job.data?.state === 'CANCELLED'} />
      </JobTabBody>
    </Frame>
  )
}

function MentorHeader({ job }: { job: MentorJob }) {
  return (
    <JobHeader title={job.title} state={job.state} meta={jobMeta(job)}>
      <MentorJobTabs jobId={job.id} state={job.state} current="chat" payment={job.agreementConfirmed} />
    </JobHeader>
  )
}

function JobChatPanel({ jobId, side, ended }: { jobId: string; side: 'customer' | 'mentor'; ended: boolean }) {
  const chat = useJobChat(jobId)
  // The panel waits for the Chat, so a closed one never offers a composer first.
  return (
    <RegionState query={chat} skeleton={<Skeleton className="h-96 w-full" />}>
      <ChatPanel
        target={{ kind: 'job', jobId }}
        heading={t(side === 'customer' ? 'screen.chat.withMentor' : 'screen.chat.withCustomer')}
        audience={t(side === 'customer' ? 'screen.chat.onlyMentor' : 'screen.chat.onlyCustomer')}
        placeholder={t(side === 'customer' ? 'screen.chat.placeholderMentor' : 'screen.chat.placeholderCustomer')}
        // The Job's state closes the chat too: a cancellation made on this page refreshes the Job, while the chat's own
        // read may still say it is open.
        readOnlyNote={chat.data?.readOnly || ended ? t('screen.chat.readOnly') : undefined}
        archives={chat.data?.archives}
      />
    </RegionState>
  )
}

function Frame({ children }: { children: ReactNode }) {
  return (
    <Page>
      {children}
    </Page>
  )
}
