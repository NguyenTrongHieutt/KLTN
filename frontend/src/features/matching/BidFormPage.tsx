import { FileText, Link2, Paperclip, X } from 'lucide-react'
import { useEffect, useId, useRef, useState, type ComponentProps, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { ErrorSummary } from '@/components/ErrorSummary'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { TestTag } from '@/components/TestTag'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { MAX_UPLOAD_BYTES } from '@/features/files/uploadRules'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { useProfile } from '@/features/identity/profileApi'
import { useSession } from '@/features/identity/useSession'
import { CapacityBanners } from '@/features/job/CapacityBanners'
import { ReadSessionAgain } from '@/features/job/FindWorkGate'
import { useJobPost, useMentorCapacity, type JobPost } from '@/features/job/jobPostApi'
import { useJobRole, useMyJobs, type JobRoleView } from '@/features/job/jobRoleApi'
import { t } from '@/i18n/t'
import { formatSize } from '@/lib/fileSize'
import { formatVnd, groupDigits, parseVnd } from '@/lib/money'
import { isNotFound, type ProblemLink } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  MAX_CAPTION,
  MAX_PROOF,
  isProofLink,
  useAddProofFile,
  useApply,
  useMyApplications,
  useProofUploads,
  useRemoveProofFile,
  type Application,
  type BidProofRequest,
  type BidProofUpload,
} from './applicationApi'
import { WithdrawBid } from './BidPanel'
import { bidRefusal, bidRefusalLink, bidStateText, proofUploadRefusal } from './bidText'
import { ProofList } from './ProofList'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

const ALERT_LINK = 'inline-flex min-h-tap-min w-fit items-center text-primary underline-offset-4 hover:underline md:min-h-6'

/**
 * FND-1 Chào giá (`/tim-viec/{jobId}/chao-gia`, FR-13, UX-DR99), a focused task route: the bid, called "Đơn chào
 * giá", with the price in whole VND (test money), the days, the approach, and "Bằng chứng năng lực" (at most five
 * files or `https` links shown with their domain, each with a caption) under N-27, then the required N-5 and "Gửi
 * chào giá". The GitHub gate stands in for the form while GitHub is not linked (X1); the Job's own people see their
 * role, and a Job no longer Open its plain reason. Once sent, FND-1 shows the bid as sent, read-only.
 */
export function BidFormPage() {
  const { postId } = useParams()
  usePageTitle(t('screen.matching.apply.title'))
  const account = useSession().data?.account
  return (
    <Page width="focused">
      {account && !account.capabilities.githubVerified ? (
        <>
          <PageHeading>{t('screen.matching.apply.heading')}</PageHeading>
          <GitHubGate
            action={t('screen.githubGate.action.bid')}
            returnTo={`/tim-viec/${postId ?? ''}/chao-gia`}
            keepsInput={false}
            onLeave={() => undefined}
          >
            <ReadSessionAgain />
          </GitHubGate>
        </>
      ) : (
        postId && <BidRoute postId={postId} />
      )}
    </Page>
  )
}

/** What FND-1 shows for this Job and user: the sent bid, a gate, or the form. */
function BidRoute({ postId }: { postId: string }) {
  const mine = useMyApplications()
  const post = useJobPost(postId)
  const role = useJobRole(postId)
  if (mine.isPending || post.isPending || role.isPending) {
    return <Skeleton className="h-96 w-full" />
  }
  // A failed read of the user's own bids must not pass for "no bid yet" and show the form again.
  if (mine.isLoadingError) {
    return <LoadFailed heading={t('screen.matching.apply.heading')} query={mine} />
  }
  const sent = mine.data?.find((application) => application.jobId === postId)
  if (sent) {
    return <SentBid application={sent} />
  }
  if (role.data) {
    return <RoleGate jobId={postId} role={role.data} />
  }
  if (post.isError && isNotFound(post.error)) {
    return <NotOpen />
  }
  // A later read that fails keeps the form and what was typed into it.
  if (!post.data) {
    return <LoadFailed heading={t('screen.matching.apply.heading')} query={post} />
  }
  // A listed Job no longer looking for a Mentor (its Mentor recruits the Crew) takes no bid.
  if (post.data.phase !== 'FINDING_MENTOR') {
    return <NotOpen />
  }
  return <BidForm post={post.data} />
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

/** A Job no longer Open, or hidden (UX-DR95): one plain reason and "Tìm việc khác". */
function NotOpen() {
  return (
    <Card padding="none" role="status" className="flex flex-col items-center gap-3 text-center px-4 py-10">
      <PageHeading className="text-h3">{t('screen.matching.apply.notOpen')}</PageHeading>
      <p className="text-body-sm text-muted-foreground">{t('screen.matching.apply.notOpenBody')}</p>
      <Link to="/tim-viec" className={buttonVariants()}>
        {t('screen.jobPost.detail.findOther')}
      </Link>
    </Card>
  )
}

/** The Job's own people bid on it never (AD-43): "Đây là công việc bạn đăng." or their role, with the way to the Job. */
function RoleGate({ jobId, role }: { jobId: string; role: JobRoleView }) {
  const title = useMyJobs().data?.find((job) => job.jobId === jobId)?.title
  return (
    <Card role="status" className="flex flex-col gap-3">
      {title && <p className="text-body-sm wrap-anywhere text-muted-foreground">{title}</p>}
      <PageHeading className="text-h3">
        {role.role === 'CUSTOMER' || role.role === 'CUSTOMER_MENTOR'
          ? t('reason.matching.ROLE_TAKEN')
          : t('screen.jobPost.detail.role', { role: t(`screen.shared.todo.role.${role.role}`) })}
      </PageHeading>
      <Link to={`/cong-viec/${jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
        {t('screen.jobPost.detail.openJob')}
      </Link>
    </Card>
  )
}

/** FND-1 with the sent bid, read-only ("Xem" on MEN-3). */
function SentBid({ application }: { application: Application }) {
  const open = application.status === 'SUBMITTED' || application.status === 'ON_HOLD'
  return (
    <section aria-label={t('screen.matching.applied.readTitle')} className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <PageHeading>{t('screen.matching.applied.readTitle')}</PageHeading>
        <p className="text-body-sm wrap-anywhere text-muted-foreground">{application.jobTitle}</p>
      </div>
      <div className="flex flex-col gap-2">
        <p role="status" className="text-label font-semibold">
          {bidStateText(application)}
        </p>
        <div className="flex flex-wrap items-center gap-3 empty:hidden">
          <WithdrawBid application={application} />
        </div>
      </div>
      <div className="flex flex-col gap-1 text-body-sm text-muted-foreground">
        {open && <p>{t('screen.matching.applied.readRule')}</p>}
        <p>{t('screen.matching.applied.readLead')}</p>
      </div>
      <Card className="flex flex-col gap-3 text-body-sm">
        <p>
          <span className="font-semibold">{formatVnd(application.priceVnd)}</span> <TestTag />
          {' · '}
          {t('screen.matching.days', { n: application.timelineDays })}
        </p>
        <div className="flex flex-col gap-1">
          <p className="text-label font-semibold">{t('screen.matching.apply.approach')}</p>
          <p className="wrap-anywhere whitespace-pre-line">{application.approach}</p>
        </div>
        <div className="flex flex-col gap-1.5">
          <h2 className="text-label font-semibold">{t('screen.matching.proof.heading')}</h2>
          <ProofList proof={application.proof} />
        </div>
      </Card>
      <Link to={`/tim-viec/${application.jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
        {t('screen.matching.apply.back')}
      </Link>
    </section>
  )
}

/** One link proof item the bidder added on this page; files come from the waiting uploads. */
interface LinkDraft {
  url: string
  caption: string
}

/** A proof item in the bidder's order: a waiting upload's file, or a link. */
type ProofItem =
  | { key: string; kind: 'FILE'; upload: BidProofUpload }
  | { key: string; kind: 'LINK'; url: string }

/** What the bidder typed, kept so that a trip to ACC-1 for a display name does not throw the bid away. */
interface BidDraft {
  price: string
  days: string
  approach: string
  acknowledged: boolean
  order: string[]
  links: Record<string, LinkDraft>
  captions: Record<string, string>
  linkUrl: string
  linkCaption: string
}

const EMPTY_DRAFT: BidDraft = {
  price: '',
  days: '',
  approach: '',
  acknowledged: false,
  order: [],
  links: {},
  captions: {},
  linkUrl: '',
  linkCaption: '',
}

/** Kept in `sessionStorage` per account and Job, as the Guided Check's draft is; never sent until "Gửi chào giá". */
function readDraft(key: string): BidDraft {
  try {
    const stored = window.sessionStorage.getItem(key)
    if (stored) {
      return { ...EMPTY_DRAFT, ...(JSON.parse(stored) as Partial<BidDraft>) }
    }
  } catch {
    // A blocked or full storage only loses the draft.
  }
  return EMPTY_DRAFT
}

function writeDraft(key: string, draft: BidDraft | undefined) {
  try {
    if (draft) {
      window.sessionStorage.setItem(key, JSON.stringify(draft))
    } else {
      window.sessionStorage.removeItem(key)
    }
  } catch {
    // As above.
  }
}

function BidForm({ post }: { post: JobPost }) {
  const ids = useId()
  const navigate = useNavigate()
  const toasts = useToasts()
  const apply = useApply(post.id)
  const capacity = useMentorCapacity()
  const uploads = useProofUploads(post.id)
  const add = useAddProofFile(post.id)
  const remove = useRemoveProofFile(post.id)
  const fileInput = useRef<HTMLInputElement>(null)
  const profile = useProfile()
  // The server refuses a bid without a display name (PROFILE_REQUIRED), so the form says it before anything is typed.
  const unnamed = profile.data !== undefined && !profile.data.displayName
  const accountId = useSession().data?.account?.id
  const draftKey = `vibefix.bid.${accountId ?? ''}.${post.id}`
  const [kept] = useState(() => readDraft(draftKey))
  const [price, setPrice] = useState(kept.price)
  const [days, setDays] = useState(kept.days)
  const [approach, setApproach] = useState(kept.approach)
  const [acknowledged, setAcknowledged] = useState(kept.acknowledged)
  const [order, setOrder] = useState(kept.order)
  const [links, setLinks] = useState(kept.links)
  const [captions, setCaptions] = useState(kept.captions)
  const [linkUrl, setLinkUrl] = useState(kept.linkUrl)
  const [linkCaption, setLinkCaption] = useState(kept.linkCaption)
  useEffect(
    () => writeDraft(draftKey, { price, days, approach, acknowledged, order, links, captions, linkUrl, linkCaption }),
    [draftKey, price, days, approach, acknowledged, order, links, captions, linkUrl, linkCaption],
  )
  const [errors, setErrors] = useState<Record<string, string>>({})
  // Set at each send, not while typing. `attempt` mounts the summary afresh at each send, so it takes the focus even
  // when the same fields are still wrong.
  const [summary, setSummary] = useState<{ id: string; label: string; message: string }[]>([])
  const [attempt, setAttempt] = useState(0)
  const [proofError, setProofError] = useState<string>()
  const [refusal, setRefusal] = useState<{ text: string; link?: ProblemLink }>()
  const atLimit = capacity.data?.reasons.includes('MENTOR_JOB_LIMIT') ?? false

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
      setProofError(t('reason.matching.PROOF_LIMIT'))
      return false
    }
    setProofError(undefined)
    return true
  }

  const addFile = (file: File) => {
    if (!roomLeft()) {
      return
    }
    // Only the size is checked here (NFR-3): the server reads the bytes, so a file the browser gives no type or another
    // image type goes to it, and its refusal says itself.
    if (file.size > MAX_UPLOAD_BYTES) {
      setProofError(t('reason.files.FILE_TOO_LARGE'))
      return
    }
    add.mutate(file, {
      onSuccess: (upload) => setOrder((current) => [...current, `file:${upload.fileId}`]),
      onError: (error) => setProofError(proofUploadRefusal(error)),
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
      onError: (error) => setProofError(proofUploadRefusal(error)),
    })
  }

  const submit = (event: FormEvent) => {
    event.preventDefault()
    setRefusal(undefined)
    setAttempt((n) => n + 1)
    const priceVnd = parseVnd(price)
    const timelineDays = Number.parseInt(days, 10)
    const found: Record<string, string> = {}
    if (priceVnd === undefined || priceVnd < 1000 || priceVnd > 1_000_000_000) {
      found.price = t('screen.matching.apply.priceInvalid')
    }
    if (!Number.isInteger(timelineDays) || timelineDays < 1 || timelineDays > 365) {
      found.days = t('screen.matching.apply.daysInvalid')
    }
    if (approach.trim() === '') {
      found.approach = t('screen.matching.apply.approachRequired')
    }
    const uncaptioned = items.find((item) => caption(item).trim() === '')
    if (uncaptioned) {
      found.caption = t('screen.matching.apply.captionRequired')
    }
    if (items.length > MAX_PROOF) {
      found.proof = t('reason.matching.PROOF_LIMIT')
    }
    if (!acknowledged) {
      found.acknowledged = t('screen.matching.apply.acknowledgeRequired')
    }
    setErrors(found)
    const fields: [key: string, id: string, label: string][] = [
      ['price', `${ids}-price`, t('screen.matching.apply.price')],
      ['days', `${ids}-days`, t('screen.matching.apply.days')],
      ['approach', `${ids}-approach`, t('screen.matching.apply.approach')],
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
    if (Object.keys(found).length > 0 || priceVnd === undefined) {
      return
    }
    const proof: BidProofRequest[] = items.map((item) =>
      item.kind === 'FILE'
        ? { kind: 'FILE', fileId: item.upload.fileId, caption: caption(item).trim() }
        : { kind: 'LINK', url: item.url, caption: caption(item).trim() },
    )
    apply.mutate(
      { priceVnd, timelineDays, approach: approach.trim(), publicCodeAcknowledged: true, proof },
      {
        onSuccess: () => {
          writeDraft(draftKey, undefined)
          toasts.success(t('screen.matching.apply.sent'))
          void navigate(`/tim-viec/${post.id}`)
        },
        onError: (error) => setRefusal({ text: bidRefusal(error), link: bidRefusalLink(error) }),
      },
    )
  }

  return (
    <form onSubmit={submit} noValidate aria-label={t('screen.matching.apply.heading')} className="flex flex-col gap-5">
      <div className="flex flex-col gap-1">
        <PageHeading>{t('screen.matching.apply.heading')}</PageHeading>
        <p className="text-body-sm wrap-anywhere text-muted-foreground">{post.title}</p>
        <p className="text-body-sm text-muted-foreground">{t('screen.matching.apply.lead')}</p>
      </div>
      <ErrorSummary key={attempt} errors={summary} />
      {/* The PROFILE_REQUIRED refusal below carries the same sentence and link, so only one of the two shows. */}
      {unnamed && refusal?.link?.href !== '/ho-so' && (
        <Alert
          tone="warning"
          action={
            <Link to="/ho-so" className={ALERT_LINK}>
              {t('screen.matching.apply.profileLink')}
            </Link>
          }
        >
          <p>{t('reason.matching.PROFILE_REQUIRED')}</p>
        </Alert>
      )}
      {atLimit && <CapacityBanners capacity={capacity.data} />}
      <div className="grid gap-4 sm:grid-cols-2">
        <FormField id={`${ids}-price`} label={t('screen.matching.apply.price')} error={errors.price}>
          <div className="relative">
            <input
              {...fieldProps(`${ids}-price`, errors.price)}
              type="text"
              inputMode="numeric"
              autoComplete="off"
              value={groupDigits(price)}
              onChange={(event) => setPrice(event.target.value.replace(/\D/g, '').slice(0, 10))}
              className={cn(inputClass, 'pr-10')}
            />
            <span aria-hidden="true" className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-muted-foreground">
              VND
            </span>
          </div>
          <p className="text-caption text-muted-foreground">
            <TestTag /> {t('screen.matching.apply.priceHint')}
          </p>
        </FormField>
        <FormField id={`${ids}-days`} label={t('screen.matching.apply.days')} error={errors.days}>
          <input
            {...fieldProps(`${ids}-days`, errors.days)}
            type="number"
            inputMode="numeric"
            min={1}
            max={365}
            value={days}
            onChange={(event) => setDays(event.target.value)}
            className={inputClass}
          />
        </FormField>
      </div>
      <FormField
        id={`${ids}-approach`}
        label={t('screen.matching.apply.approach')}
        helper={t('screen.matching.apply.approachHint')}
        error={errors.approach}
      >
        <textarea
          {...fieldProps(`${ids}-approach`, errors.approach, t('screen.matching.apply.approachHint'))}
          rows={4}
          maxLength={2000}
          value={approach}
          onChange={(event) => setApproach(event.target.value)}
          className={cn(inputClass, 'min-h-24')}
        />
      </FormField>
      <Card as="section" aria-labelledby={`${ids}-proof`} className="flex flex-col gap-3">
        <div className="flex flex-wrap items-baseline gap-x-2">
          <h2 id={`${ids}-proof`} className="text-h3">
            {t('screen.matching.apply.proofHeading')}
          </h2>
          <span className="text-caption text-muted-foreground">{t('screen.matching.apply.optional')}</span>
        </div>
        <p className="text-caption text-muted-foreground">{t('screen.matching.apply.proofHint')}</p>
        <div role="note">
          <Alert tone="info">{t('notice.proofConfidentiality', { who: t('screen.matching.apply.proofWho') })}</Alert>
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
        <Alert
          tone="danger"
          role="alert"
          action={
            refusal.link && (
              <Link to={refusal.link.href} className={ALERT_LINK}>
                {refusal.link.label}
              </Link>
            )
          }
        >
          <p className="wrap-anywhere">{refusal.text}</p>
        </Alert>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Link to={`/tim-viec/${post.id}`} className={buttonVariants({ variant: 'secondary' })}>
          {t('screen.matching.apply.back')}
        </Link>
        <Button type="submit" disabled={atLimit || apply.isPending}>
          {t(apply.isPending ? 'screen.matching.apply.sending' : 'screen.matching.apply.submit')}
        </Button>
      </div>
    </form>
  )
}
