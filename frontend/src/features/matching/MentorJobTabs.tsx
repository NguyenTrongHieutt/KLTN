import { hasChat, mayHaveChat, useCrewChat, useJobChat } from '@/features/chat/chatApi'
import { JobTabRow, SelfMentoredJobTabs } from '@/features/job/JobTabs'
import { useJobRole } from '@/features/job/jobRoleApi'
import { useJobSplits } from '@/features/split/splitApi'
import { hasStarted } from '@/features/job/jobState'
import { t } from '@/i18n/t'

/** The states the Mentor recruits the Crew in: from J4 until J8 (AD-41). */
const RECRUITS = ['AGREEMENT', 'STARTING', 'ACTIVE']

/**
 * The Mentor's Job tabs (UX-DR17): "Tổng quan"; from Active on, "Bàn giao" (JOB-5); from
 * Agreement on, "Trò chuyện" and "Trao đổi nhóm" (JOB-8), each with its unread dot, and "Thỏa thuận";
 * "Tuyển thành viên" (JOB-9) from Agreement until Closing (Story 21.4); "Thanh toán" once the Agreement is confirmed
 * (JOB-7); "Phân chia tiền" (JOB-10) from the first split on, by asking for the splits itself (Story 22.2).
 * The Customer of a Self-mentored Job gets {@link SelfMentoredJobTabs} in its place: there is no "Trò chuyện".
 */
export function MentorJobTabs(props: Parameters<typeof MentorOnlyJobTabs>[0]) {
  const role = useJobRole(props.jobId).data?.role
  if (role === 'CUSTOMER_MENTOR') {
    return <SelfMentoredJobTabs jobId={props.jobId} state={props.state} current={props.current} payment={props.payment} />
  }
  return <MentorOnlyJobTabs {...props} />
}

function MentorOnlyJobTabs({
  jobId,
  state,
  current,
  payment = false,
}: {
  jobId: string
  state: string
  current:
    | 'overview'
    | 'handover'
    | 'chat'
    | 'crewChat'
    | 'agreement'
    | 'recruitment'
    | 'payment'
    | 'split'
  /** Whether the Agreement is confirmed (FR-17). */
  payment?: boolean
}) {
  // A Cancelled Job keeps what it had, to read only (UX-DR17): a tab shows when its page opens, so the chats are asked
  // for, and the Agreement shows once it was confirmed. The tab of the page that is open is always in the row.
  const live = hasChat(state)
  const ask = mayHaveChat(state)
  const chat = useJobChat(ask ? jobId : undefined)
  const crewChat = useCrewChat(ask ? jobId : undefined)
  const splits = useJobSplits(jobId)
  return (
    <JobTabRow
      current={current}
      tabs={[
        { key: 'overview', to: `/cong-viec/${jobId}`, label: t('screen.job.detail.overview') },
        ...(hasStarted(state)
          ? [{ key: 'handover', to: `/cong-viec/${jobId}/ban-giao`, label: t('screen.handover.tab') }]
          : []),
        ...(live || chat.data || current === 'chat'
          ? [{ key: 'chat', to: `/cong-viec/${jobId}/tro-chuyen`, label: t('screen.chat.tab'), dot: chat.data?.unread }]
          : []),
        ...(live || crewChat.data || current === 'crewChat'
          ? [
              {
                key: 'crewChat',
                to: `/cong-viec/${jobId}/trao-doi-nhom`,
                label: t('screen.crewChat.tab'),
                dot: crewChat.data?.unread,
              },
            ]
          : []),
        ...(live || (ask && payment) || current === 'agreement'
          ? [{ key: 'agreement', to: `/cong-viec/${jobId}/thoa-thuan`, label: t('screen.agreement.tab') }]
          : []),
        ...(RECRUITS.includes(state)
          ? [{ key: 'recruitment', to: `/cong-viec/${jobId}/tuyen-thanh-vien`, label: t('screen.recruitment.tab') }]
          : []),
        ...(payment ? [{ key: 'payment', to: `/cong-viec/${jobId}/thanh-toan`, label: t('screen.payment.tab') }] : []),
        ...(splits.data?.length
          ? [{ key: 'split', to: `/cong-viec/${jobId}/phan-chia`, label: t('screen.split.tab') }]
          : []),
      ]}
    />
  )
}
