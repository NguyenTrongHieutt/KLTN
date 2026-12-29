import type { ReactNode } from 'react'
import { headerCard } from '@/components/ui/card-surface'
import { Link, Navigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useCrewMe } from '@/features/crew/crewApi'
import { ByJobRole, JobRoleLine } from '@/features/job/ByJobRole'
import { JobHeader } from '@/features/job/JobHeader'
import { useJobRole } from '@/features/job/jobRoleApi'
import { mentorMeta } from '@/features/job/jobMeta'
import { MentorJobTabs } from '@/features/matching/MentorJobTabs'
import { useMentorJob } from '@/features/matching/mentorJobApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t } from '@/i18n/t'
import { isNotFound } from '@/lib/problemMessage'
import { ChatPanel } from './ChatPanel'
import { mayHaveChat, useCrewChat, type CrewChat } from './chatApi'
import { Page } from '@/components/ui/page'
import { JobTabBody } from '@/features/job/progress/JobInfoAside'

/**
 * JOB-8 "Trao đổi nhóm" (`/cong-viec/{jobId}/trao-doi-nhom`, FR-77, UX-DR17, UX-DR80): the Crew Chat
 * between the Job's Mentor and its Crew, never shown to the Customer. The Mentor reaches it from the
 * Job's tabs, a Crew member from "Việc tôi tham gia"; a former member, one whose lock counted as leaving
 * included, reads only the messages of their time on the Crew. Anyone else sees the not-found screen.
 */
export function CrewChatPage() {
  const { jobId } = useParams()
  return (
    <ByJobRole
      jobId={jobId}
      mentor={() => <MentorCrewChat jobId={jobId ?? ''} />}
      customerMentor={() => <MentorCrewChat jobId={jobId ?? ''} />}
      crew={() => <StudentCrewChat jobId={jobId ?? ''} />}
    />
  )
}

function MentorCrewChat({ jobId }: { jobId: string }) {
  const job = useMentorJob(jobId)
  const chat = useCrewChat(job.data && mayHaveChat(job.data.state) ? jobId : undefined)
  // In a Self-mentored Job the reader is the Customer, and nobody else is outside the team.
  const alone = useJobRole(jobId).data?.role === 'CUSTOMER_MENTOR'
  const audience = t(alone ? 'screen.crewChat.audienceSelfMentor' : 'screen.crewChat.audience')
  usePageTitle(job.data ? t('screen.crewChat.title', { job: job.data.title }) : t('screen.job.title'))
  if (job.isError && isNotFound(job.error)) {
    return <NotFoundScreen />
  }
  // A Cancelled Job keeps its Crew Chat, to read only (UX-DR17), until its data is deleted: then this read is not-found.
  const noChat = job.data?.state === 'CANCELLED' && chat.isError && isNotFound(chat.error)
  if (job.data && (!mayHaveChat(job.data.state) || noChat)) {
    return <Navigate to={`/cong-viec/${job.data.id}`} replace />
  }
  return (
    <Frame>
      <RegionState query={job} skeleton={<Skeleton className="h-44 w-full" />}>
        {job.data && (
          <JobHeader title={job.data.title} state={job.data.state} meta={mentorMeta(job.data)}>
            <MentorJobTabs jobId={job.data.id} state={job.data.state} current="crewChat" payment={job.data.agreementConfirmed} />
          </JobHeader>
        )}
      </RegionState>
      {job.data && (
        <JobTabBody jobId={jobId} state={job.data.state}>
          <RegionState query={chat} skeleton={<Skeleton className="h-96 w-full" />}>
            {/* The Job's state closes the thread too: a cancellation made on this page refreshes the Job, while the
                chat's own read may still say it is open. */}
            {chat.data && (
              <CrewThread
                jobId={jobId}
                chat={job.data.state === 'CANCELLED' ? { ...chat.data, closed: true } : chat.data}
                audience={audience}
              />
            )}
          </RegionState>
        </JobTabBody>
      )}
    </Frame>
  )
}

function StudentCrewChat({ jobId }: { jobId: string }) {
  const chat = useCrewChat(jobId)
  const me = useCrewMe(jobId)
  // Said only once the Job's mode is known, so never on a failed read: the line tells who reads what is written.
  const audience = me.data
    ? t(me.data.selfMentored ? 'screen.crewChat.audienceSelfMentorMember' : 'screen.crewChat.audience')
    : ''
  usePageTitle(chat.data ? t('screen.crewChat.title', { job: chat.data.title }) : t('screen.crewChat.tab'))
  if (chat.isError && isNotFound(chat.error)) {
    return <NotFoundScreen />
  }
  return (
    <Frame>
      <div className={headerCard}>
        <Link to={`/cong-viec/${jobId}`} className="w-fit text-label text-muted-foreground underline-offset-4 hover:underline">
          {t('screen.agreement.crew.backJob')}
        </Link>
        {/* The thread's own heading says "Trao đổi trong nhóm thực hiện": no second line for it under the title. */}
        <PageHeading>{chat.data?.title ?? t('screen.crewChat.tab')}</PageHeading>
        <JobRoleLine jobId={jobId} />
      </div>
      <RegionState query={chat} skeleton={<Skeleton className="h-96 w-full" />}>
        {chat.data && <CrewThread jobId={jobId} chat={chat.data} audience={audience} />}
      </RegionState>
    </Frame>
  )
}

function CrewThread({ jobId, chat, audience }: { jobId: string; chat: CrewChat; audience: string }) {
  let note: string | undefined
  if (chat.closed) {
    note = t('screen.chat.readOnly')
  } else if (chat.readOnly) {
    note = t('screen.crewChat.formerNote')
  }
  return (
    <ChatPanel
      target={{ kind: 'crew', jobId, chatId: chat.chatId }}
      heading={t('screen.crewChat.heading')}
      audience={audience}
      placeholder={t('screen.crewChat.placeholder')}
      empty={t('screen.crewChat.empty')}
      readOnlyNote={note}
      archives={chat.archives}
    />
  )
}

function Frame({ children }: { children: ReactNode }) {
  return (
    <Page>
      {children}
    </Page>
  )
}
