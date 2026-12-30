import { FileText, Link2, Paperclip, X } from 'lucide-react'
import { useId, useRef, useState, type ComponentProps, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { ErrorSummary } from '@/components/ErrorSummary'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { SkillPicker } from '@/components/SkillPicker'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { MAX_UPLOAD_BYTES } from '@/features/files/uploadRules'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { useProfile, type Profile } from '@/features/identity/profileApi'
import { useSession } from '@/features/identity/useSession'
import { ReadSessionAgain } from '@/features/job/FindWorkGate'
import { useJobPost, type JobPost } from '@/features/job/jobPostApi'
import { useJobRole, useMyJobs, type JobRoleView, type MyJob } from '@/features/job/jobRoleApi'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { formatSize } from '@/lib/fileSize'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { MAX_CAPTION, MAX_PROOF, isProofLink, type BidProofRequest, type BidProofUpload } from './applicationApi'
import {
  MAX_APPLICATION_NOTE,
  MAX_CREW_SKILLS,
  useAddCrewProofFile,
  useApplyToCrew,
  useCrewProofUploads,
  useMyCrewApplications,
  useRemoveCrewProofFile,
  type CrewApplication,
} from './crewApplicationApi'
import { CrewApplicationState } from './CrewApplicationState'
import { crewRefusal, crewUploadRefusal, runningCrewJob } from './crewText'
import { SkillChips } from './SkillChips'
import { ProofList } from './ProofList'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

/**
 * FND-2 Xin vào nhóm (`/tim-viec/{jobId}/xin-vao-nhom`, FR-81, UX-DR103, Story 21.4), a focused task route: the Mentor's
 * ask first ("Người hướng dẫn cần: {skills}" and their note), then a note to the Mentor, the Skills pre-filled from
 * ACC-1, and at most five files or `https` links under N-27 ({who} is "người hướng dẫn"), the required N-5, and "Gửi
 * đơn". No price and no share (R5). The GitHub gate stands in for the form while GitHub is not linked; the Job's own
 * people see their role, a member who left it, or who is on another running Crew, the plain reason (UX-DR95), and a Job
 * no longer recruiting says so. With a pending application, FND-2 shows it, read-only.
 */
export function CrewApplyPage() {
  const { postId } = useParams()
  usePageTitle(t('screen.crewApply.title'))
  const account = useSession().data?.account
  return (
    <Page width="focused">
      {account && !account.capabilities.githubVerified ? (
        <>
          <PageHeading>{t('screen.crewApply.heading')}</PageHeading>
          <GitHubGate
            action={t('screen.githubGate.action.join')}
            returnTo={`/tim-viec/${postId ?? ''}/xin-vao-nhom`}
            keepsInput={false}
            onLeave={() => undefined}
          >
            <ReadSessionAgain />
          </GitHubGate>
        </>
      ) : (
        postId && <CrewApplyRoute postId={postId} />
      )}
    </Page>
  )
}

/** What FND-2 shows for this Job and user: the pending application, a gate, or the form. */
function CrewApplyRoute({ postId }: { postId: string }) {
  const mine = useMyCrewApplications()
  const post = useJobPost(postId)
  const role = useJobRole(postId)
  const jobs = useMyJobs()
  if (mine.isPending || post.isPending || role.isPending || jobs.isPending) {
    return <Skeleton className="h-96 w-full" />
  }
  // A failed read of the user's own applications must not pass for "none yet" and show the form again.
  if (mine.isLoadingError) {
    return <LoadFailed heading={t('screen.crewApply.heading')} query={mine} />
  }
  const pending = mine.data?.find((application) => application.jobId === postId && application.status === 'PENDING')
  if (pending) {
    return <SentApplication application={pending} selfMentored={post.data?.selfMentored === true} />
  }
  if (role.data) {
    const title = jobs.data?.find((job) => job.jobId === postId)?.title
    return <RoleGate jobId={postId} role={role.data} title={title} />
  }
  if (post.isError && isNotFound(post.error)) {
    return <Gate text={t('reason.matching.RECRUITMENT_CLOSED')} />
  }
  // A later read that fails keeps the form and what was typed into it.
  if (!post.data) {
    return <LoadFailed heading={t('screen.crewApply.heading')} query={post} />
  }
  if (!post.data.recruitment) {
    return <Gate text={t('reason.matching.RECRUITMENT_CLOSED')} />
  }
  const busy = runningCrewJob(jobs.data, postId)
  if (busy) {
    return <Gate title={t('reason.matching.ON_ANOTHER_CREW', { job: busy.title })} />
  }
  return <CrewApplyForm post={post.data} jobs={jobs.data} />
}

/** A first read that failed: the screen's heading, then the region's error with "Thử lại" (UX-DR26). */
function LoadFailed({ heading, query }: { heading: string; query: ComponentProps<typeof RegionState>['query'] }) {
  return (
    <>
      <PageHeading>{heading}</PageHeading>
      <RegionState query={query} skeleton={null}>
        {null}
      </RegionState>
    </>
  )
}

/** A plain reason with "Tìm việc khác" (UX-DR95). */
function Gate({ title = t('screen.crewApply.notRecruiting'), text }: { title?: string; text?: string }) {
  return (
    <Card padding="none" role="status" className="flex flex-col items-center gap-3 text-center px-4 py-10">
      <PageHeading className="text-h3">{title}</PageHeading>
      {text && <p className="text-body-sm text-muted-foreground">{text}</p>}
      <Link to="/tim-viec" className={buttonVariants()}>
        {t('screen.jobPost.detail.findOther')}
      </Link>
    </Card>
  )
}

/**
 * The Job's own people never join its Crew (AD-43): "Đây là công việc bạn đăng.", their role, or for a member who left
 * "Bạn đã rời công việc này nên không xin vào lại được." (R3), with the way to the Job.
 */
function RoleGate({ jobId, role, title }: { jobId: string; role: JobRoleView; title?: string }) {
  const text =
    role.crewKind === 'FORMER'
      ? t('reason.matching.CREW_REJOIN_REFUSED')
      : role.role === 'CUSTOMER' || role.role === 'CUSTOMER_MENTOR'
        ? t('reason.matching.ROLE_TAKEN')
        : t('reason.matching.ROLE_IN_JOB_TAKEN', { role: t(`screen.shared.todo.role.${role.role}`) })
  return (
    <Card role="status" className="flex flex-col gap-3">
      {title && <p className="text-body-sm wrap-anywhere text-muted-foreground">{title}</p>}
      <PageHeading className="text-h3">{text}</PageHeading>
      <Link to={`/cong-viec/${jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
        {t('screen.jobPost.detail.openJob')}
      </Link>
    </Card>
  )
}

/** FND-2 with the pending application, read-only ("Xem" on MEN-3), with its state and "Rút". */
function SentApplication({ application, selfMentored }: { application: CrewApplication; selfMentored: boolean }) {
  return (
    <section aria-label={t('screen.crewApply.readTitle')} className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <PageHeading>{t('screen.crewApply.readTitle')}</PageHeading>
        <p className="text-body-sm wrap-anywhere text-muted-foreground">{application.jobTitle}</p>
      </div>
      <CrewApplicationState application={application} view={false} selfMentored={selfMentored} />
      <p className="text-body-sm text-muted-foreground">{t('screen.crewApply.readLead')}</p>
      <Card className="flex flex-col gap-3 text-body-sm">
        <div className="flex flex-col gap-1">
          <p className="text-label font-semibold">
            {t(selfMentored ? 'screen.crewApply.noteSelfMentored' : 'screen.crewApply.note')}
          </p>
          <p className="wrap-anywhere whitespace-pre-line">{application.note}</p>
        </div>
        {application.skills.length > 0 && (
          <div className="flex flex-col gap-1.5">
            <p className="text-label font-semibold">{t('screen.crewApply.skills')}</p>
            <SkillChips names={application.skills.map((skill) => skill.name)} />
          </div>
        )}
        <div className="flex flex-col gap-1.5">
          <h2 className="text-label font-semibold">{t('screen.matching.proof.heading')}</h2>
          <ProofList proof={application.proof} />
        </div>
      </Card>
      <Link to={`/tim-viec/${application.jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
        {t('screen.crewApply.back')}
      </Link>
    </section>
  )
}

function CrewApplyForm({ post, jobs }: { post: JobPost; jobs: MyJob[] | undefined }) {
  const profile = useProfile()
  if (profile.isPending) {
    return <Skeleton className="h-96 w-full" />
  }
  return <CrewApplyFields post={post} profile={profile.data} jobs={jobs} />
}

/** One link proof item the applicant added on this page; files come from the waiting uploads. */
interface LinkDraft {
  url: string
  caption: string
}

/** A proof item in the applicant's order: a waiting upload's file, or a link. */
type ProofItem =
  | { key: string; kind: 'FILE'; upload: BidProofUpload }
  | { key: string; kind: 'LINK'; url: string }

function CrewApplyFields({
  post,
  profile,
  jobs,
}: {
  post: JobPost
  profile: Profile | undefined
  jobs: MyJob[] | undefined
}) {
  const ids = useId()
  const navigate = useNavigate()
  const toasts = useToasts()
  const apply = useApplyToCrew(post.id)
  const uploads = useCrewProofUploads(post.id)
  const add = useAddCrewProofFile(post.id)
  const remove = useRemoveCrewProofFile(post.id)
  const fileInput = useRef<HTMLInputElement>(null)
  const recruitment = post.recruitment
  const [note, setNote] = useState('')
  const [prefilled] = useState<string[]>(() =>
    (profile?.skills ?? []).filter((skill) => skill.active).map((skill) => skill.id).slice(0, MAX_CREW_SKILLS),
  )
  const [skillIds, setSkillIds] = useState(prefilled)
  // The hint says the Skills came from the profile only when some did, and that the profile has none only when it
  // holds none: one whose Skills are all inactive still shows them there. An unread profile claims neither.
  const skillsHint =
    prefilled.length > 0
      ? 'screen.crewApply.skillsHint'
      : profile?.skills.length === 0
        ? 'screen.crewApply.skillsHintEmpty'
        : 'screen.crewApply.skillsHintMax'
  const [acknowledged, setAcknowledged] = useState(false)
  const [order, setOrder] = useState<string[]>([])
  const [links, setLinks] = useState<Record<string, LinkDraft>>({})
  const [captions, setCaptions] = useState<Record<string, string>>({})
  const [linkUrl, setLinkUrl] = useState('')
  const [linkCaption, setLinkCaption] = useState('')
  const [errors, setErrors] = useState<Record<string, string>>({})
  // Set at each send, not while typing. `attempt` mounts the summary afresh at each send, so it takes the focus even
  // when the same fields are still wrong.
  const [summary, setSummary] = useState<{ id: string; label: string; message: string }[]>([])
  const [attempt, setAttempt] = useState(0)
  const [proofError, setProofError] = useState<string>()
  const [refusal, setRefusal] = useState<string>()

  // Waiting uploads not placed yet (after a reload) come first, in their upload order; then the items as added.
  const fileKeys = (uploads.data ?? []).map((upload) => `file:${upload.fileId}`)
  const keys = [
    ...fileKeys.filter((key) => !order.includes(key)),
    ...order.filter((key) => (key.startsWith('file:') ? fileKeys.includes(key) : key in links)),
  ]
  const items: ProofItem[] = keys.flatMap((key): ProofItem[] => {
    if (!key.startsWith('file:')) {
      return [{ key, kind: 'LINK', url: links[key].url }]
    }
    const upload = (uploads.data ?? []).find((waiting) => `file:${waiting.fileId}` === key)
    return upload ? [{ key, kind: 'FILE', upload }] : []
  })
  const caption = (item: ProofItem) => (item.kind === 'LINK' ? links[item.key].caption : (captions[item.key] ?? ''))
  const roomLeft = () => {
    if (items.length >= MAX_PROOF) {
      setProofError(t('screen.crewApply.refusal.PROOF_LIMIT'))
      return false
    }
    setProofError(undefined)
    return true
  }
  // The route has already checked this Job's role and the caller's Jobs; the form must not refetch either on mount.
  const context = () => ({ busyJob: runningCrewJob(jobs, post.id)?.title })
  const refusalText = (error: unknown) => crewRefusal(error, context())

  const addFile = (file: File) => {
    if (!roomLeft()) {
      return
    }
    if (file.size > MAX_UPLOAD_BYTES) {
      setProofError(t('reason.files.FILE_TOO_LARGE'))
      return
    }
    add.mutate(file, {
      onSuccess: (upload) => setOrder((current) => [...current, `file:${upload.fileId}`]),
      onError: (error) => setProofError(crewUploadRefusal(error, context())),
    })
  }

  const addLink = () => {
    if (!roomLeft()) {
      return
    }
    if (!isProofLink(linkUrl)) {
      setProofError(t('reason.matching.LINK_INVALID'))
      return
    }
    if (linkCaption.trim() === '') {
      setProofError(t('screen.matching.apply.captionRequired'))
      return
    }
    const key = `link:${Date.now()}:${keys.length}`
    setLinks((current) => ({ ...current, [key]: { url: linkUrl.trim(), caption: linkCaption.slice(0, MAX_CAPTION) } }))
    setOrder((current) => [...current, key])
    setLinkUrl('')
    setLinkCaption('')
  }

  const removeItem = (item: ProofItem) => {
    setProofError(undefined)
    if (item.kind === 'LINK') {
      setOrder((current) => current.filter((key) => key !== item.key))
      setLinks((current) => {
        const next = { ...current }
        delete next[item.key]
        return next
      })
      return
    }
    remove.mutate(item.upload.fileId, {
      onSuccess: () => setOrder((current) => current.filter((key) => key !== item.key)),
      onError: (error) => setProofError(crewUploadRefusal(error, context())),
    })
  }

  // UX-DR124: in a Self-mentored Job the form names the Customer, who reads the application.
  const own = post.selfMentored === true

  const submit = (event: FormEvent) => {
    event.preventDefault()
    setRefusal(undefined)
    setAttempt((n) => n + 1)
    const found: Record<string, string> = {}
    if (note.trim() === '') {
      found.note = t(own ? 'screen.crewApply.noteRequiredSelfMentored' : 'screen.crewApply.noteRequired')
    }
    const uncaptioned = items.find((item) => caption(item).trim() === '')
    if (uncaptioned) {
      found.caption = t('screen.matching.apply.captionRequired')
    }
    if (items.length > MAX_PROOF) {
      found.proof = t('screen.crewApply.refusal.PROOF_LIMIT')
    }
    if (!acknowledged) {
      found.acknowledged = t('screen.crewApply.acknowledgeRequired')
    }
    setErrors(found)
    const fields: [key: string, id: string, label: string][] = [
      ['note', `${ids}-note`, t(own ? 'screen.crewApply.noteSelfMentored' : 'screen.crewApply.note')],
      [
        'caption',
        `${ids}-${uncaptioned?.key}`,
        t('screen.matching.apply.caption', {
          name: uncaptioned?.kind === 'FILE' ? uncaptioned.upload.fileName : (uncaptioned?.url ?? ''),
        }),
      ],
      ['proof', `${ids}-link`, t('screen.matching.apply.proofHeading')],
      ['acknowledged', `${ids}-acknowledged`, t('screen.matching.apply.acknowledgeLabel')],
    ]
    setSummary(fields.flatMap(([key, id, label]) => (found[key] ? [{ id, label, message: found[key] }] : [])))
    if (Object.keys(found).length > 0) {
      return
    }
    const proof: BidProofRequest[] = items.map((item) =>
      item.kind === 'FILE'
        ? { kind: 'FILE', fileId: item.upload.fileId, caption: caption(item).trim() }
        : { kind: 'LINK', url: item.url, caption: caption(item).trim() },
    )
    apply.mutate(
      { note: note.trim(), skillIds, publicCodeAcknowledged: true, proof },
      {
        onSuccess: (sent) => {
          toasts.success(
            t(own ? 'screen.crewApply.sentSelfMentored' : 'screen.crewApply.sent', { date: formatDayMonth(sent.lapsesAt) }),
          )
          void navigate(`/tim-viec/${post.id}`)
        },
        onError: (error) => setRefusal(refusalText(error)),
      },
    )
  }

  return (
    <form onSubmit={submit} noValidate aria-label={t('screen.crewApply.heading')} className="flex flex-col gap-5">
      <div className="flex flex-col gap-1">
        <PageHeading>{t('screen.crewApply.heading')}</PageHeading>
        <p className="text-body-sm wrap-anywhere text-muted-foreground">{post.title}</p>
        <p className="text-body-sm text-muted-foreground">
          {t(own ? 'screen.crewApply.leadSelfMentored' : 'screen.crewApply.lead')}
        </p>
      </div>
      <ErrorSummary key={attempt} errors={summary} />
      {recruitment && (
        <Card as="section" aria-label={t('screen.jobPost.detail.crewNote')} className="flex flex-col gap-2 text-body-sm">
          <p className="font-semibold wrap-anywhere">
            {recruitment.skills.length > 0
              ? t(own ? 'screen.crewApply.askSelfMentored' : 'screen.crewApply.ask', {
                  skills: recruitment.skills.join(', '),
                })
              : t(own ? 'screen.crewApply.askAnySelfMentored' : 'screen.crewApply.askAny')}
          </p>
          {recruitment.note && <p className="wrap-anywhere whitespace-pre-line">{recruitment.note}</p>}
        </Card>
      )}
      <FormField
        id={`${ids}-note`}
        label={t(own ? 'screen.crewApply.noteSelfMentored' : 'screen.crewApply.note')}
        helper={t('screen.crewApply.noteHint')}
        error={errors.note}
      >
        <textarea
          {...fieldProps(`${ids}-note`, errors.note, t('screen.crewApply.noteHint'))}
          rows={4}
          maxLength={MAX_APPLICATION_NOTE}
          value={note}
          onChange={(event) => setNote(event.target.value)}
          className={cn(inputClass, 'min-h-24')}
        />
      </FormField>
      <div className="flex flex-col gap-1.5">
        <div className="flex flex-wrap items-baseline gap-x-2">
          <label htmlFor={`${ids}-skills`} className="text-label">
            {t('screen.crewApply.skills')}
          </label>
          <span id={`${ids}-skills-optional`} className="text-caption text-muted-foreground">
            {t('screen.matching.apply.optional')}
          </span>
        </div>
        <SkillPicker
          id={`${ids}-skills`}
          value={skillIds}
          onChange={setSkillIds}
          known={profile?.skills}
          max={MAX_CREW_SKILLS}
          describedBy={`${ids}-skills-optional ${ids}-skills-hint`}
        />
        <p id={`${ids}-skills-hint`} className="text-caption text-muted-foreground">
          {t(skillsHint)}
        </p>
      </div>
      <Card as="section" aria-labelledby={`${ids}-proof`} className="flex flex-col gap-3">
        <div className="flex flex-wrap items-baseline gap-x-2">
          <h2 id={`${ids}-proof`} className="text-h3">
            {t('screen.matching.apply.proofHeading')}
          </h2>
          <span className="text-caption text-muted-foreground">{t('screen.matching.apply.optional')}</span>
        </div>
        <p className="text-caption text-muted-foreground">{t('screen.matching.apply.proofHint')}</p>
        <div role="note">
          <Alert tone="info">
            {/* N-27's variant (Story 25.3): in a Self-mentored Job the Customer is the one who reads the application. */}
            {own
              ? `${t('notice.proofConfidentialitySelfMentored')} ${t('screen.crewApply.proofSelfMentored')}`
              : t('notice.proofConfidentiality', { who: t('screen.crewApply.proofWho') })}
          </Alert>
        </div>
        {items.length > 0 && (
          <ul className="flex flex-col gap-3">
            {items.map((item) => {
              const name = item.kind === 'FILE' ? item.upload.fileName : item.url
              const captionId = `${ids}-${item.key}`
              const captionError = caption(item).trim() === '' ? errors.caption : undefined
              return (
                <li key={item.key} className="flex min-w-0 flex-col gap-2 rounded-md border border-border p-3 wrap-anywhere">
                  <div className="flex items-start gap-2 text-body-sm">
                    {item.kind === 'FILE' ? (
                      <FileText aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-muted-foreground" />
                    ) : (
                      <Link2 aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-muted-foreground" />
                    )}
                    <span className="min-w-0 flex-1 break-all">
                      {item.kind === 'FILE'
                        ? t('screen.matching.proof.file', { name, size: formatSize(item.upload.sizeBytes) })
                        : `${name} (${new URL(item.url).hostname.toLowerCase()})`}
                    </span>
                    <Button
                      type="button"
                      variant="ghost"
                      size="compact"
                      aria-label={t('screen.matching.apply.removeItem', { name })}
                      className="min-w-tap-min md:min-w-0"
                      disabled={remove.isPending}
                      onClick={() => removeItem(item)}
                    >
                      <X aria-hidden="true" className="size-4" />
                    </Button>
                  </div>
                  {item.kind === 'FILE' ? (
                    <FormField id={captionId} label={t('screen.matching.apply.caption', { name })} error={captionError}>
                      <input
                        {...fieldProps(captionId, captionError)}
                        maxLength={MAX_CAPTION}
                        value={captions[item.key] ?? ''}
                        onChange={(event) => setCaptions((current) => ({ ...current, [item.key]: event.target.value }))}
                        className={inputClass}
                      />
                    </FormField>
                  ) : (
                    <p className="text-body-sm wrap-anywhere text-muted-foreground">{links[item.key].caption}</p>
                  )}
                </li>
              )
            })}
          </ul>
        )}
        <p className="text-caption text-muted-foreground">{t('screen.matching.apply.proofCount', { n: items.length })}</p>
        <div className="grid gap-3 sm:grid-cols-2">
          <FormField id={`${ids}-link`} label={t('screen.matching.apply.linkUrl')}>
            <input
              {...fieldProps(`${ids}-link`)}
              aria-describedby={(proofError ?? errors.proof) ? `${ids}-proof-error` : undefined}
              type="url"
              inputMode="url"
              maxLength={2000}
              placeholder="https://"
              value={linkUrl}
              onChange={(event) => setLinkUrl(event.target.value)}
              className={inputClass}
            />
          </FormField>
          <FormField id={`${ids}-link-caption`} label={t('screen.matching.apply.linkCaption')}>
            <input
              {...fieldProps(`${ids}-link-caption`)}
              maxLength={MAX_CAPTION}
              value={linkCaption}
              onChange={(event) => setLinkCaption(event.target.value)}
              className={inputClass}
            />
          </FormField>
        </div>
        <div className="flex flex-wrap gap-3">
          <Button type="button" variant="secondary" onClick={addLink}>
            <Link2 aria-hidden="true" className="size-4" />
            {t('screen.matching.apply.addLink')}
          </Button>
          <input
            ref={fileInput}
            type="file"
            accept="image/png,image/jpeg,image/gif,image/bmp,application/pdf"
            className="sr-only"
            tabIndex={-1}
            aria-hidden="true"
            onChange={(event) => {
              const file = event.target.files?.[0]
              event.target.value = ''
              if (file) {
                addFile(file)
              }
            }}
          />
          <Button type="button" variant="secondary" disabled={add.isPending} onClick={() => fileInput.current?.click()}>
            <Paperclip aria-hidden="true" className="size-4" />
            {t(add.isPending ? 'screen.matching.apply.uploading' : 'screen.matching.apply.addFile')}
          </Button>
        </div>
        {(proofError ?? errors.proof) && (
          <p id={`${ids}-proof-error`} role="alert" className="text-body-sm text-destructive">
            {proofError ?? errors.proof}
          </p>
        )}
      </Card>
      <div className="flex flex-col gap-1">
        <label className="flex items-start gap-2 text-body-sm">
          <input
            id={`${ids}-acknowledged`}
            type="checkbox"
            className="mt-1"
            checked={acknowledged}
            onChange={(event) => setAcknowledged(event.target.checked)}
            aria-invalid={errors.acknowledged ? true : undefined}
            aria-describedby={errors.acknowledged ? `${ids}-acknowledged-error` : undefined}
          />
          <span>{t('screen.matching.apply.n5')}</span>
        </label>
        {errors.acknowledged && (
          <p id={`${ids}-acknowledged-error`} role="alert" className="text-body-sm text-destructive">
            {errors.acknowledged}
          </p>
        )}
      </div>
      {refusal && (
        <Alert tone="danger" role="alert">
          <p className="wrap-anywhere">{refusal}</p>
        </Alert>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Link to={`/tim-viec/${post.id}`} className={buttonVariants({ variant: 'secondary' })}>
          {t('screen.crewApply.back')}
        </Link>
        <Button type="submit" disabled={apply.isPending}>
          {t(apply.isPending ? 'screen.crewApply.sending' : 'screen.crewApply.submit')}
        </Button>
      </div>
    </form>
  )
}
