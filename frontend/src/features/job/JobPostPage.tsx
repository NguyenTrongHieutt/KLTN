import { jobAside, jobHeaderCard } from '@/features/job/jobFrame'
import { UserRoundX } from 'lucide-react'
import { Fragment, type ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestTag } from '@/components/TestTag'
import { Alert } from '@/components/ui/alert'
import { buttonVariants } from '@/components/ui/button-variants'
import { ReportAbuseMenu, type ReportTarget } from '@/features/abuse/ReportAbuseMenu'
import { personPath } from '@/features/identity/personText'
import { useSession } from '@/features/identity/useSession'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { formatCalendarDayMonth, formatDayMonth, formatMonthYear } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { BidPanel } from '@/features/matching/BidPanel'
import { CommitmentPanel } from '@/features/matching/CommitmentPanel'
import { CrewApplicationState } from '@/features/matching/CrewApplicationState'
import { useMyCrewApplications, type CrewApplication } from '@/features/matching/crewApplicationApi'
import { crewApplicationStateText, runningCrewJob } from '@/features/matching/crewText'
import { useMentorInvitation, type MentorInvitation } from '@/features/matching/invitationApi'
import { FindWorkGate } from './FindWorkGate'
import { useJobRole, useMyJobs, youAreText, type JobRoleView } from './jobRoleApi'
import { useCustomerRating, useJobPost, type JobPost } from './jobPostApi'
import { PhaseBadge } from './PhaseBadge'
import { PostRepository } from './PostRepository'
import { PostScreenshots } from './PostScreenshots'
import { needText } from './phaseText'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { EmptyState } from '@/components/ui/empty-state'
import { ClampedText } from '@/components/ui/clamped-text'

const STANDALONE_LINK = 'inline-flex min-h-tap-min items-center text-primary underline-offset-4 hover:underline md:min-h-6'

/**
 * MEN-3 Chi tiết công việc (`/tim-viec/{jobId}`, FR-12, FR-13, UX-DR98) for every user: a listed Job's Post (the
 * answers, Job Types, Skills with their plain hints, deadline, budget, and screenshots), its phase and what it
 * needs, the Customer's kind, month joined and Rating summary (never their name or contact details), and the
 * Product. One action area follows the phase and the user's relation to the Job: "Chào giá làm người hướng dẫn",
 * which opens FND-1, or the user's bid with "Xem" and "Rút", while the Job looks for a Mentor (Story 21.2); "Xin vào nhóm",
 * which opens FND-2, with what the Mentor's recruitment seeks, or the user's Crew Application state with "Xem" and
 * "Rút", or the gate of a member who left the Job or is on another running Crew, while its Mentor recruits (Story
 * 21.4); and for the Job's own people "Bạn là {role} của công việc này" with the way to the Job. A Job no longer listed
 * shows the plain "no longer open" gate, or the role notice to its own people, or the user's Crew Application state
 * (lapsed, not picked), or a lapsed invitation's card (FR-14, UX-DR27, UX-DR95, UX-DR103). Without GitHub linked, the
 * GitHub gate stands in for the Job Post (X1).
 */
export function JobPostPage() {
  const { postId } = useParams()
  const account = useSession().data?.account
  if (account && !account.capabilities.githubVerified) {
    return <GatedJobPost returnTo={`/tim-viec/${postId ?? ''}`} />
  }
  return <JobPostDetail postId={postId} />
}

/** MEN-3 behind the GitHub gate, titled as the page. */
function GatedJobPost({ returnTo }: { returnTo: string }) {
  usePageTitle(t('screen.jobPost.title'))
  return <FindWorkGate returnTo={returnTo} />
}

function JobPostDetail({ postId }: { postId: string | undefined }) {
  const post = useJobPost(postId)
  const invitation = useMentorInvitation(postId)
  const role = useJobRole(postId)
  const crewApplications = useMyCrewApplications()
  const application = crewApplications.data?.find((found) => found.jobId === postId)
  usePageTitle(post.data?.title ?? invitation.data?.jobTitle ?? application?.jobTitle ?? t('screen.jobPost.title'))
  if (post.isError && isNotFound(post.error)) {
    if (invitation.isPending || role.isPending || crewApplications.isPending) {
      return (
        <Page>
          <Skeleton className="h-48 w-full" />
        </Page>
      )
    }
    if (role.data && postId) {
      return <RoleOnly jobId={postId} role={role.data} />
    }
    if (application) {
      return <ApplicationOnly application={application} />
    }
    return invitation.data?.status === 'LAPSED' ? <LapsedInvitation invitation={invitation.data} /> : <NoLongerOpen />
  }
  return (
    <Page>
      <RegionState query={post} skeleton={<Skeleton className="h-96 w-full" />}>
        {post.data && <Post post={post.data} invitation={invitation.data ?? undefined} />}
      </RegionState>
    </Page>
  )
}

/**
 * "Tìm việc / {title}": the way back to the list, at a touch height on the phone, beside a title that may wrap. With
 * `repeated`, the page's h1 says the same title right below, so the phone shows it there alone.
 */
function Breadcrumb({ title, repeated = false }: { title?: string; repeated?: boolean }) {
  return (
    <nav aria-label={t('screen.jobPost.detail.breadcrumb')} className="flex items-baseline gap-1 text-caption text-muted-foreground">
      <Link to="/tim-viec" className={cn(STANDALONE_LINK, 'shrink-0')}>
        {t('screen.jobPost.detail.breadcrumb')}
      </Link>
      {title && <span className={cn('min-w-0 wrap-anywhere', repeated && 'hidden md:inline')}>/ {title}</span>}
    </nav>
  )
}

/** A page of MEN-3 with nothing but a breadcrumb back to "Tìm việc" and its content. */
function GatePage({ title, children }: { title?: string; children: ReactNode }) {
  return (
    <Page>
      <Breadcrumb title={title} />
      {children}
    </Page>
  )
}

/** "Lời mời này đã hết hiệu lực…" with "Tìm việc khác" (MEN-3, FR-14). */
function LapsedInvitation({ invitation }: { invitation: MentorInvitation }) {
  return (
    <GatePage title={invitation.jobTitle}>
      <Card padding="none" role="status" className="flex flex-col items-center gap-3 text-center px-4 py-10">
        <PageHeading className="text-h3">{t('screen.jobPost.invitation.lapsedTitle')}</PageHeading>
        <p className="text-body-sm text-muted-foreground">{t('screen.jobPost.invitation.lapsedBody')}</p>
        <Link to="/tim-viec" className={buttonVariants()}>
          {t('screen.jobPost.invitation.findOther')}
        </Link>
      </Card>
    </GatePage>
  )
}

/** The plain "no longer open" gate (UX-DR95): a Job "Tìm việc" no longer lists, with "Tìm việc khác". */
function NoLongerOpen() {
  return (
    <GatePage>
      <div role="status">
        <EmptyState
          icon={UserRoundX}
          titleAs="div"
          title={<PageHeading className="text-h3">{t('screen.jobPost.detail.goneTitle')}</PageHeading>}
          description={t('screen.jobPost.detail.goneBody')}
          action={
            <Link to="/tim-viec" className={buttonVariants()}>
              {t('screen.jobPost.detail.findOther')}
            </Link>
          }
        />
      </div>
    </GatePage>
  )
}

/**
 * A Job no longer listed whose Crew the user applied to: their application's state, lapsed or not picked, or still
 * pending with "Rút", and "Tìm việc khác" (UX-DR103).
 */
function ApplicationOnly({ application }: { application: CrewApplication }) {
  return (
    <GatePage title={application.jobTitle}>
      <Card padding="none" className="flex flex-col items-center gap-3 text-center px-4 py-10">
        <PageHeading className="text-h3">{t('screen.crewApply.readTitle')}</PageHeading>
        <CrewApplicationState application={application} />
        <Link to="/tim-viec" className={buttonVariants()}>
          {t('screen.jobPost.detail.findOther')}
        </Link>
      </Card>
    </GatePage>
  )
}

/**
 * A Job no longer listed, opened by one of its own people: their role, with the way to the Job (UX-DR98); a picked
 * person signs here in the Commitment panel, since the pick may have filled the last place (Story 21.5).
 */
function RoleOnly({ jobId, role }: { jobId: string; role: JobRoleView }) {
  // The Post is gone, so the Job's name comes from the user's own Jobs: the page says which Job it is.
  const title = useMyJobs().data?.find((job) => job.jobId === jobId)?.title
  return (
    <Page>
      <div className={jobHeaderCard}>
        <Breadcrumb title={title} repeated />
        <PageHeading className={title ? 'text-h2 md:text-h1' : 'sr-only'}>{title ?? t('screen.jobPost.title')}</PageHeading>
      </div>
      {role.crewKind === 'ASSIGNED' ? <CommitmentPanel jobId={jobId} /> : <RoleNotice jobId={jobId} role={role} />}
    </Page>
  )
}

/**
 * "Bạn là {role} của công việc này" with "Mở công việc" (JOB-1), in place of an action (AD-43, UX-DR98); a member who
 * left reads "Bạn là: Thành viên nhóm · đã rời" (UX-DR87, UX-DR104), as JOB-H reads it.
 */
function RoleNotice({ jobId, role }: { jobId: string; role: JobRoleView }) {
  return (
    <Card role="status" className="flex flex-col gap-3">
      <p className="text-h3">
        {role.left ? youAreText(role) : t('screen.jobPost.detail.role', { role: t(`screen.shared.todo.role.${role.role}`) })}
      </p>
      <Link to={`/cong-viec/${jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
        {t('screen.jobPost.detail.openJob')}
      </Link>
    </Card>
  )
}

function Post({ post, invitation }: { post: JobPost; invitation: MentorInvitation | undefined }) {
  const role = useJobRole(post.id)
  const reportTargets: ReportTarget[] = [
    { kind: 'JOB_POST', targetId: post.id, item: 'screen.report.post' },
    { kind: 'PRODUCT', targetId: post.productId, item: 'screen.report.product' },
  ]
  // The recruitment's note, for those ActionArea shows it to: no role in the Job, or a former member (FR-69, Story 21.7).
  // In a Self-mentored Job the note is the Customer's.
  if (post.recruitment?.note && !role.isPending && (!role.data || role.data.crewKind === 'FORMER')) {
    reportTargets.push({
      kind: 'RECRUITMENT_NOTE',
      targetId: post.id,
      item: post.selfMentored ? 'screen.report.recruitmentNoteSelfMentored' : 'screen.report.recruitmentNote',
    })
  }
  const types = post.jobTypes.map((type) => t(`term.jobType${type}.label` as MessageKey)).join(', ')
  const meta: ReactNode[] = [
    t('screen.jobPost.detail.meta', { product: post.productName, types }),
    // FR-45, UX-DR20: the test-money tag stands after every amount.
    post.budget && (
      <>
        {t(`screen.job.form.budget${post.budget}` as MessageKey)} <TestTag />
      </>
    ),
    post.deadline && t('screen.jobPost.detail.deadline', { date: formatCalendarDayMonth(post.deadline) }),
    t('screen.jobPost.detail.opened', { date: formatDayMonth(post.openedAt) }),
  ].filter(Boolean)
  // What the Customer wants to receive, a hint for the Agreement that the Post shows too (FR-9).
  const wanted = (post.wantedObjects ?? []).map((object) => t(`screen.job.form.wanted${object}` as MessageKey)).join(', ')
  const answers = [
    ['problem', post.problem],
    ['expected', post.expected],
    ['appUsers', post.appUsers],
    ['doneCheck', post.doneCheck],
  ] as const
  return (
    <>
      <div className={jobHeaderCard}>
        <Breadcrumb title={post.title} repeated />
        <div className="flex flex-wrap items-center gap-2">
          <PageHeading className="text-h2 md:text-h1">{post.title}</PageHeading>
          <PhaseBadge phase={post.phase} />
          <ReportAbuseMenu targets={reportTargets} label={t('screen.report.postMore')} />
        </div>
        {/* The phase badge already says a Mentor is sought; the line stays only for the Crew's open places. */}
        {post.need !== 'MENTOR' && (
          <p className="text-body-sm font-semibold">{needText(post.need, post.recruitment?.openSlots)}</p>
        )}
        <p className="text-caption text-muted-foreground wrap-anywhere">
          {meta.map((part, index) => (
            <Fragment key={index}>
              {index > 0 && ' · '}
              {part}
            </Fragment>
          ))}
        </p>
      </div>
      {invitation?.status === 'OPEN' && (
        <Alert tone="info">
          <p className="wrap-anywhere">{t('screen.jobPost.invitation.note')}</p>
        </Alert>
      )}
      <div className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_300px]">
        <div className="flex min-w-0 flex-col gap-6">
          <Card as="section" aria-label={post.title} className="flex flex-col gap-4">
            {answers.map(
              ([field, answer]) =>
                answer && (
                  <div key={field} className="flex flex-col gap-1 text-body-sm">
                    <h2 className="text-label font-semibold">{t(`screen.jobPost.detail.${field}`)}</h2>
                    <ClampedText>{answer}</ClampedText>
                  </div>
                ),
            )}
            {wanted !== '' && (
              <div className="flex flex-col gap-1 text-body-sm">
                <h2 className="text-label font-semibold">{t('screen.jobPost.detail.wanted')}</h2>
                <p>{wanted}</p>
              </div>
            )}
            {post.skills.length > 0 && (
              <div className="flex flex-col gap-1.5">
                <h2 className="text-label font-semibold">{t('screen.jobPost.detail.skills')}</h2>
                <ul className="flex flex-col gap-3 md:gap-1.5">
                  {post.skills.map((skill) => (
                    // Phone: every description under its chip. From 768 px: beside it.
                    <li key={skill.id} className="flex flex-col gap-0.5 text-body-sm md:flex-row md:items-baseline md:gap-2">
                      <span className="w-fit shrink-0 rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
                        {skill.name}
                      </span>
                      {skill.hint && <span className="text-caption text-muted-foreground">{skill.hint}</span>}
                    </li>
                  ))}
                </ul>
              </div>
            )}
            {post.screenshots.length > 0 && <PostScreenshots screenshots={post.screenshots} labelAs="h2" />}
          </Card>
          <ActionArea post={post} />
        </div>
        <aside className={jobAside}>
          <CustomerCard postId={post.id} />
          <Card as="section" aria-labelledby="post-product" className="flex flex-col gap-1.5 text-body-sm">
            <h2 id="post-product" className="text-h3">
              {t('screen.jobPost.detail.product')}
            </h2>
            <p className="wrap-anywhere">
              {t('screen.jobPost.detail.builtWith', {
                product: post.productName,
                tools: post.productTools.map((tool) => t(`screen.product.tools.${tool}` as MessageKey)).join(', '),
              })}
            </p>
            {/* Before the description, so a long one does not hide it at the bottom of the side column. */}
            <PostRepository repository={post.repository} />
            <ClampedText className="text-muted-foreground">{post.productDescription}</ClampedText>
          </Card>
        </aside>
      </div>
    </>
  )
}

/**
 * The one action area (UX-DR98): a picked person signs in the Commitment panel (UX-DR103, Story 21.5); the Job's own
 * people see their role; otherwise the bid while the Job looks for a Mentor, or what the Mentor's recruitment seeks
 * while it is on.
 */
function ActionArea({ post }: { post: JobPost }) {
  const role = useJobRole(post.id)
  if (role.isPending) {
    return <Skeleton className="h-40 w-full" />
  }
  if (role.data?.crewKind === 'ASSIGNED') {
    return <CommitmentPanel jobId={post.id} />
  }
  if (role.data?.crewKind === 'FORMER' && post.recruitment) {
    return (
      <>
        <RoleNotice jobId={post.id} role={role.data} />
        <CrewAction post={post} recruitment={post.recruitment} left />
      </>
    )
  }
  if (role.data) {
    return <RoleNotice jobId={post.id} role={role.data} />
  }
  if (post.phase === 'FINDING_MENTOR') {
    return <BidPanel postId={post.id} />
  }
  if (post.recruitment) {
    return <CrewAction post={post} recruitment={post.recruitment} />
  }
  return (
    <div role="status">
      <EmptyState compact icon={UserRoundX} title={t('screen.jobPost.detail.notTaking')} />
    </div>
  )
}

/**
 * "Xin vào nhóm" while the Mentor recruits (UX-DR98, UX-DR103): the Mentor's name linked to their public profile, "Còn
 * {n} chỗ", the Skills sought and the Mentor's note; then the button to FND-2. A pending application comes first
 * instead, under "Đơn xin vào nhóm của bạn", with "Xem" and "Rút". An application that ended shows its state above the
 * button when a new one is possible. A member who left this Job (R3) or is on another running Crew (X8) reads that
 * gate in place of the button.
 */
function CrewAction({
  post,
  recruitment,
  left = false,
}: {
  post: JobPost
  recruitment: NonNullable<JobPost['recruitment']>
  left?: boolean
}) {
  const mentor = post.mentor
  const selfMentored = post.selfMentored === true
  const mine = useMyCrewApplications()
  const jobs = useMyJobs()
  const latest = mine.data?.find((application) => application.jobId === post.id)
  // The same condition as CrewApplicationArea, which would otherwise show this application at the card's end.
  const sent =
    !left && !jobs.isPending && !runningCrewJob(jobs.data, post.id) && latest?.status === 'PENDING' ? latest : undefined
  return (
    <Card as="section" aria-labelledby="crew-heading" className="flex flex-col gap-3">
      <h2 id="crew-heading" className="text-h3">
        {t(sent ? 'screen.crewApply.readTitle' : 'screen.jobPost.detail.crewHeading')}
      </h2>
      {sent && <CrewApplicationState application={sent} selfMentored={selfMentored} />}
      {mentor && (
        <p className="text-body-sm wrap-anywhere">
          {rich(post.selfMentored ? 'screen.jobPost.detail.crewSelfMentor' : 'screen.jobPost.detail.crewMentor', {
            name: mentor.githubLogin ? (
              <Link to={personPath(mentor.githubLogin)} className={cn(STANDALONE_LINK, 'max-w-full')}>
                {mentor.displayName}
              </Link>
            ) : (
              mentor.displayName
            ),
          })}
        </p>
      )}
      <p className="text-label font-semibold">{t('screen.jobPost.detail.slotsLeft', { n: recruitment.openSlots })}</p>
      {recruitment.skills.length > 0 && (
        <div className="flex flex-col gap-1.5">
          <p className="text-label font-semibold">{t('screen.jobPost.detail.crewSkills')}</p>
          <ul className="flex flex-wrap gap-1.5">
            {recruitment.skills.map((skill) => (
              <li key={skill} className="rounded-full bg-muted px-2.5 py-0.5 text-caption font-semibold">
                {skill}
              </li>
            ))}
          </ul>
        </div>
      )}
      {recruitment.note && (
        <div className="flex flex-col gap-1 text-body-sm">
          <p className="text-label font-semibold">
            {t(post.selfMentored ? 'screen.jobPost.detail.crewNoteSelfMentored' : 'screen.jobPost.detail.crewNote')}
          </p>
          <p className="wrap-anywhere whitespace-pre-line">{recruitment.note}</p>
        </div>
      )}
      {left ? (
        <p role="status" className="text-body-sm font-semibold">
          {t('reason.matching.CREW_REJOIN_REFUSED')}
        </p>
      ) : (
        !sent && <CrewApplicationArea jobId={post.id} selfMentored={selfMentored} />
      )}
    </Card>
  )
}

/**
 * The user's place in the recruitment: busy elsewhere, their application, or the way to FND-2. With `selfMentored` the
 * application's state and the way there say who reads it: the Customer (UX-DR124).
 */
function CrewApplicationArea({ jobId, selfMentored }: { jobId: string; selfMentored: boolean }) {
  const mine = useMyCrewApplications()
  const jobs = useMyJobs()
  if (mine.isPending || jobs.isPending) {
    return <Skeleton className="h-12 w-full" />
  }
  const busy = runningCrewJob(jobs.data, jobId)
  if (busy) {
    return (
      <p role="status" className="text-body-sm font-semibold wrap-anywhere">
        {t('reason.matching.ON_ANOTHER_CREW', { job: busy.title })}
      </p>
    )
  }
  const latest = mine.data?.find((application) => application.jobId === jobId)
  if (latest?.status === 'PENDING') {
    return <CrewApplicationState application={latest} selfMentored={selfMentored} />
  }
  return (
    <div className="flex flex-col gap-2">
      {latest && (
        <p role="status" className="text-label font-semibold">
          {crewApplicationStateText(latest, selfMentored)}
        </p>
      )}
      <p className="text-body-sm text-muted-foreground">
        {t(selfMentored ? 'screen.crewApply.actionLeadSelfMentored' : 'screen.crewApply.actionLead')}
      </p>
      <Link to={`/tim-viec/${jobId}/xin-vao-nhom`} className={cn(buttonVariants(), 'w-fit')}>
        {t(latest ? 'screen.crewApply.again' : 'screen.crewApply.action')}
      </Link>
    </div>
  )
}

/**
 * The Customer's visible Rating summary (AD-33), with their kind and month joined ("Cá nhân · từ 07/2026");
 * a Job Post never names its Customer before selection (FR-12).
 */
function CustomerCard({ postId }: { postId: string }) {
  const rating = useCustomerRating(postId)
  return (
    <Card as="section" aria-labelledby="post-customer" className="flex flex-col gap-1.5 text-body-sm">
      <h2 id="post-customer" className="text-h3">
        {t('screen.jobPost.detail.customer')}
      </h2>
      <RegionState query={rating} skeleton={<Skeleton className="h-10 w-full" />}>
        {rating.data?.customerJoinedAt && (
          <p>
            {rating.data.customerKind
              ? t('screen.jobPost.detail.customerSince', {
                  kind: t(rating.data.customerKind === 'BUSINESS' ? 'screen.jobPost.detail.business' : 'screen.jobPost.detail.individual'),
                  month: formatMonthYear(rating.data.customerJoinedAt),
                })
              : t('screen.jobPost.detail.customerJoined', { month: formatMonthYear(rating.data.customerJoinedAt) })}
          </p>
        )}
        {rating.data &&
          (rating.data.count > 0 && rating.data.average != null ? (
            <p>
              <span className="font-semibold">
                {t('screen.jobPost.detail.rating', {
                  average: rating.data.average.toLocaleString('vi-VN', { maximumFractionDigits: 1 }),
                })}
              </span>{' '}
              <span className="text-muted-foreground">{t('screen.jobPost.detail.ratingCount', { n: rating.data.count })}</span>
            </p>
          ) : (
            <p className="text-muted-foreground">{t('screen.jobPost.detail.noRating')}</p>
          ))}
      </RegionState>
    </Card>
  )
}
