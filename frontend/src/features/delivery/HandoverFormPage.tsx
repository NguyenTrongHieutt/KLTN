import { TriangleAlert } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { CheckSteps } from '@/features/agreement/AgreementContent'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { isNotFound, problemMessage, reasonMessage, sentence } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { CopyRunBanner } from './CopyRunBanner'
import {
  TEAM_CODE_NOTICE_VERSION,
  useHandOver,
  useHandoverPreflight,
  useHandoverSubmission,
  useUploadingHandoverFile,
  type HandoverPreflight,
  type HandoverSubmission,
} from './deliveryApi'
import { EvidenceFields } from './HandoverEvidence'
import { MAX_SCREENSHOTS, NO_EVIDENCE, evidenceBody, evidenceReady, missingObjects, newLink, partsOf, type Evidence, type Parts } from './evidenceRules'
import { SensitiveChangeList } from './SensitiveChangeList'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { Alert } from '@/components/ui/alert'

interface Mark {
  met?: boolean
  note: string
}

/**
 * Why the copy was refused, in the module's own words: the submission names the module its reason belongs to
 * (AD-23), and a reason the catalog has no text for reads as the plain fallback, never as a code.
 */
function refusal(submission: HandoverSubmission): string {
  const own = submission.reason && submission.reasonModule
    ? reasonMessage(submission.reasonModule, submission.reason)
    : undefined
  return own ? sentence(own) : t('screen.handover.form.copyFailed')
}

/**
 * "Tạo bàn giao" (FR-10, FR-32, AD-23, AD-50, UX-DR54, R90 to R93), a focused route for the Mentor: the preflight of the
 * Milestone waiting for its handover: every Acceptance Criterion "Đạt" or "Chưa đạt" with a note, next to "Cách kiểm tra" -- on an Assessment
 * Job those criteria are the Assessment Report's own sections (Story 24.1). The form then asks for exactly the objects
 * the Milestone names (Story 26.4): "Mã nguồn" (its new commits and the Sensitive change preview, the preview link or a
 * reason with a "Bản ghi / video" link, and N-33's Mentor checkbox, the duty to keep credentials and real data out of
 * the handover's commits, since vibefix scans no team code: FR-25, R28, Story 23.8b; the request names the version of
 * that text, and a reworded one answers `NOTICE_REQUIRED` and offers a reload), "Tệp" (uploads with their limits) and
 * "Liên kết" (at least one "Sản phẩm bàn giao" link). A handover without code asks for none of the code parts and sends
 * no N-33 version. Every handover may carry up to ten links in all, each with its kind, label and domain and never
 * opened by vibefix, and up to five images (Story 24.3). "Gửi bàn giao" enables only when all of it passes, and sends
 * the Job version the form loaded; a refusal that names files or links reads beside them. While the runner copies a
 * handover of code, the Actions run status row says where the run stands; a handover without code is done at once.
 */
export function HandoverFormPage() {
  const { jobId } = useParams()
  const preflight = useHandoverPreflight(jobId)
  usePageTitle(t('screen.handover.form.title'))
  if (!jobId || (preflight.isError && isNotFound(preflight.error))) {
    return <NotFoundScreen />
  }
  return (
    <Page width="focused">
      <RegionState query={preflight} skeleton={<Skeleton className="h-96 w-full" />}>
        {preflight.data && <Form jobId={jobId} preflight={preflight.data} onStale={() => void preflight.refetch()} />}
      </RegionState>
    </Page>
  )
}

/**
 * A refusal of "Gửi bàn giao" that belongs beside the file field or the "Sản phẩm bàn giao" rows (R91, R92): a missing
 * or unnamed object (the answer's `object`), too many files, or a file that is no longer waiting. `undefined` when the
 * form has no such part to put it beside, or the refusal is another one, which reads under the form.
 */
function besideField(failure: unknown, parts: Parts): { object: 'FILE' | 'LINK'; text: string } | undefined {
  if (!(failure instanceof ApiError)) {
    return undefined
  }
  const { reason, object } = failure.problem
  const named = reason === 'HANDOVER_OBJECT_MISSING' || reason === 'HANDOVER_OBJECT_NOT_NAMED'
  const target = named ? object : reason === 'TOO_MANY_FILES' || reason === 'FILE_UNKNOWN' ? 'FILE' : undefined
  if ((target !== 'FILE' || !parts.file) && (target !== 'LINK' || !parts.link)) {
    return undefined
  }
  const text = reason ? reasonMessage('delivery', reason) : undefined
  return text ? { object: target, text } : undefined
}

function Form({ jobId, preflight, onStale }: { jobId: string; preflight: HandoverPreflight; onStale: () => void }) {
  const ids = useId()
  const toasts = useToasts()
  const navigate = useNavigate()
  const handOver = useHandOver(jobId)
  // Story 26.4: the parts the Milestone's objects name; a handover without code asks for none of the code parts.
  const parts = partsOf(preflight.objects, preflight.assessment)
  const [marks, setMarks] = useState<Record<string, Mark>>({})
  const [error, setError] = useState<string>()
  // A refusal of "Gửi bàn giao" that names files or the "Sản phẩm bàn giao" links reads beside them (R91, R92).
  // Each stands only while the files, or the links, are the ones it was said of: a change takes it away.
  const [fileRefusal, setFileRefusal] = useState<{ text: string; of: Evidence['files'] }>()
  const [linkRefusal, setLinkRefusal] = useState<{ text: string; of: Evidence['links'] }>()
  // N-33 (FR-25, R28, Story 23.8b): the Mentor's duty, which a Code Job's handover cannot go without.
  const [teamCode, setTeamCode] = useState(false)
  const [noticeChanged, setNoticeChanged] = useState(false)
  // Story 23.8a: a Code Job's handover waits while the runner copies it, so the form reads its submission.
  const [copying, setCopying] = useState<string>()
  const submission = useHandoverSubmission(jobId, copying !== undefined)
  // Only this send's own submission decides: an earlier one the cache still holds is not it.
  const copied = copying !== undefined && submission.data?.id === copying ? submission.data : undefined
  // A Milestone that names "Liên kết" (an Assessment's always does, its report being the link) starts with that row
  // (FR-10, R91); the files and images already waiting for this handover come with it.
  const [evidence, setEvidence] = useState<Evidence>(() => ({
    ...NO_EVIDENCE,
    links: parts.link ? [newLink('DELIVERABLE')] : [],
    screenshotIds: preflight.screenshots.slice(0, MAX_SCREENSHOTS).map((upload) => upload.fileId),
    files: parts.file ? preflight.files.map(({ fileId, fileName, size }) => ({ fileId, fileName, size })) : [],
  }))
  // The waiting files follow the preflight, as the images do: an upload whose answer was lost still shows, and a
  // removed one goes, once the list is read again after either (adjusted during render, not in an effect).
  const [seenFiles, setSeenFiles] = useState(preflight.files)
  if (seenFiles !== preflight.files) {
    setSeenFiles(preflight.files)
    if (parts.file) {
      setEvidence((prev) => ({
        ...prev,
        files: preflight.files.map(({ fileId, fileName, size }) => ({ fileId, fileName, size })),
      }))
    }
  }
  const uploadingFile = useUploadingHandoverFile(jobId)
  // Story 24.2: every criterion marked with a note is the whole of FR-32's enforcement.
  const unanswered = preflight.criteria.find((criterion) => {
    const mark = marks[criterion.criterionId]
    return mark?.met === undefined || mark.note.trim() === ''
  })
  const criteriaReady = unanswered === undefined
  // A handover without code (an Assessment's, or files and links only) has nothing for N-33 to say.
  const teamCodeReady = !parts.code || teamCode
  const ready =
    preflight.problems.length === 0 &&
    criteriaReady &&
    teamCodeReady &&
    evidenceReady(evidence, preflight.previewRequired, parts)
  // R91: once the criteria are answered and nothing else holds "Gửi bàn giao" off, a missing file or deliverable
  // link is said beside its field.
  const missing =
    preflight.problems.length === 0 && criteriaReady && teamCodeReady
      ? missingObjects(evidence, preflight.previewRequired, parts)
      : { file: false, link: false }
  const fileError =
    fileRefusal?.of === evidence.files ? fileRefusal.text : missing.file ? t('screen.handover.files.missing') : undefined
  const linkError =
    linkRefusal?.of === evidence.links ? linkRefusal.text : missing.link ? t('screen.handover.deliverable.missing') : undefined

  const objectNames = preflight.objects
    .filter((object) => object !== 'CODE' || !preflight.assessment)
    .map((object) => t(`screen.handover.object.${object}`))

  // The copy is over when this send's submission is no longer pending; a refusal names its reason inline.
  const waiting = copying !== undefined && !submission.isError && (copied === undefined || copied.state === 'PENDING')
  const notCopied = copied?.state === 'REFUSED' ? t('screen.handover.form.notCopied', { reason: refusal(copied) }) : undefined
  const unread = copying !== undefined && submission.isError ? t('screen.handover.form.notRead') : undefined
  // While the handover is being sent or copied, nothing on the form takes a change: it would not reach it.
  const busy = waiting || handOver.isPending

  // Told and opened once per submission, however often the read answers while the route changes.
  const opened = useRef<string>(undefined)
  useEffect(() => {
    if (copied?.state !== 'DONE' || !copied.handoverId || opened.current === copied.id) {
      return
    }
    opened.current = copied.id
    toasts.success(t('screen.handover.form.sent', { n: copied.number }))
    void navigate(`/cong-viec/${jobId}/ban-giao/${copied.handoverId}`)
  }, [copied, jobId, navigate, toasts])

  // D5 (Story 24.4b): the notes and the reason go as typed, and nothing checks or masks them.
  const send = () => {
    setError(undefined)
    setFileRefusal(undefined)
    setLinkRefusal(undefined)
    setNoticeChanged(false)
    setCopying(undefined)
    handOver.mutate(
      {
        milestoneId: preflight.milestone.milestoneId,
        version: preflight.version,
        criteria: preflight.criteria.map((criterion) => ({
          criterionId: criterion.criterionId,
          met: marks[criterion.criterionId]?.met ?? false,
          note: marks[criterion.criterionId]?.note.trim() ?? '',
        })),
        teamCodeNoticeVersion: parts.code ? TEAM_CODE_NOTICE_VERSION : undefined,
        ...evidenceBody(evidence, parts),
      },
      {
        onSuccess: (sent) => {
          if (sent.state === 'DONE' && sent.handoverId) {
            toasts.success(t('screen.handover.form.sent', { n: sent.number }))
            void navigate(`/cong-viec/${jobId}/ban-giao/${sent.handoverId}`)
            return
          }
          // The read is enabled by this state, so it starts on its own: one fetch per poll, no extra one here.
          setCopying(sent.id)
        },
        onError: (failure) => {
          if (failure instanceof ApiError && failure.problem.code === 'STALE') {
            setError(t('screen.handover.form.stale'))
            onStale()
            return
          }
          // N-33 was reworded while the form was open: the new text is read after a reload (Story 23.8b).
          if (failure instanceof ApiError && failure.problem.reason === 'NOTICE_REQUIRED') {
            setNoticeChanged(true)
            return
          }
          const beside = besideField(failure, parts)
          if (beside) {
            if (beside.object === 'FILE') {
              setFileRefusal({ text: beside.text, of: evidence.files })
            } else {
              setLinkRefusal({ text: beside.text, of: evidence.links })
            }
            return
          }
          setError(problemMessage(failure, { module: 'delivery' }).text)
        },
      },
    )
  }

  return (
    <div className="flex flex-col gap-6">
      <header className="flex flex-col gap-1">
        <PageHeading>
          {t('screen.handover.form.heading', { n: preflight.milestone.number, title: preflight.milestone.title })}
        </PageHeading>
        <p className="text-body-sm text-muted-foreground">{t('screen.handover.form.lead')}</p>
        {objectNames.length > 0 && (
          <p className="text-body-sm">{t('screen.handover.form.objects', { objects: objectNames.join(', ') })}</p>
        )}
      </header>
      {preflight.problems.length > 0 && (
        <ul className="flex flex-col gap-2">
          {preflight.problems.map((problem) => (
            <li key={problem} role="alert" className="flex gap-2 rounded-md border-l-4 border-destructive bg-destructive-soft p-4 text-body-sm">
              <TriangleAlert aria-hidden="true" className="size-5 shrink-0 text-destructive" />
              {t(`reason.delivery.${problem}` as MessageKey)}
            </li>
          ))}
        </ul>
      )}
      {/* The form stays as the server last described it (the send button waits on every check); this is the way out. */}
      {preflight.problems.length > 0 && (
        <Link to={`/cong-viec/${jobId}/ban-giao`} className={cn(buttonVariants({ variant: 'secondary' }), 'self-start')}>
          {t('screen.handover.form.back')}
        </Link>
      )}
      <section aria-labelledby={`${ids}-criteria`} className="flex flex-col gap-3">
        <h2 id={`${ids}-criteria`} className="text-h2">
          {t('screen.handover.form.criteria')}
        </h2>
        <ol className="flex flex-col gap-3">
          {preflight.criteria.map((criterion) => {
            const mark = marks[criterion.criterionId] ?? { note: '' }
            const set = (next: Partial<Mark>) => setMarks({ ...marks, [criterion.criterionId]: { ...mark, ...next } })
            return (
              <Card as="li" key={criterion.criterionId} className="flex flex-col gap-2 text-body-sm">
                <fieldset disabled={busy} className="flex min-w-0 flex-col gap-2">
                  <legend className="font-semibold wrap-anywhere">
                    {t('screen.handover.report.criterion', { n: criterion.number, statement: criterion.statement })}
                  </legend>
                  <div className="flex flex-col gap-1 rounded-md bg-muted p-2">
                    <p className="text-label">{t('screen.handover.report.checkSteps')}</p>
                    <CheckSteps steps={criterion.checkSteps} />
                  </div>
                  <div className="flex flex-wrap gap-4">
                    <label className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
                      <input
                        type="radio"
                        name={`${ids}-met-${criterion.criterionId}`}
                        checked={mark.met === true}
                        onChange={() => set({ met: true })}
                        className="size-4"
                      />
                      {t('screen.handover.form.met')}
                    </label>
                    <label className="flex min-h-tap-min md:min-h-control-compact items-center gap-2">
                      <input
                        type="radio"
                        name={`${ids}-met-${criterion.criterionId}`}
                        checked={mark.met === false}
                        onChange={() => set({ met: false })}
                        className="size-4"
                      />
                      {t('screen.handover.form.notMet')}
                    </label>
                  </div>
                  <label htmlFor={`${ids}-note-${criterion.criterionId}`} className="text-label">
                    {t('screen.handover.form.note', { n: criterion.number })}
                  </label>
                  <textarea
                    id={`${ids}-note-${criterion.criterionId}`}
                    value={mark.note}
                    maxLength={2000}
                    rows={2}
                    onChange={(event) => set({ note: event.target.value })}
                    className={inputClass}
                  />
                </fieldset>
              </Card>
            )
          })}
        </ol>
      </section>
      {parts.code && preflight.commitCount > 0 && (
        <Card as="section" aria-labelledby={`${ids}-code`} className="flex flex-col gap-3">
          <h2 id={`${ids}-code`} className="text-h3">
            {t('screen.handover.object.CODE')}
          </h2>
          <p className="text-body-sm">{t('screen.handover.code.formCommits', { n: preflight.commitCount })}</p>
          {preflight.sensitiveChanges.length > 0 && (
            <p className="text-caption text-muted-foreground">{t('screen.handover.code.formSensitiveLead')}</p>
          )}
          <SensitiveChangeList changes={preflight.sensitiveChanges} headingId={`${ids}-sensitive`} />
        </Card>
      )}
      <EvidenceFields
        jobId={jobId}
        required={preflight.previewRequired}
        parts={parts}
        assessment={preflight.assessment}
        uploads={preflight.screenshots}
        value={evidence}
        onChange={setEvidence}
        fileError={fileError}
        linkError={linkError}
        disabled={busy}
      />
      {parts.code && (
        <section
          aria-labelledby={`${ids}-team-code`}
          className="flex flex-col gap-2 rounded-lg border border-primary-border bg-background p-4"
        >
          <h2 id={`${ids}-team-code`} className="text-label font-semibold">
            {t('notice.teamCode.title')}
          </h2>
          <label className="flex cursor-pointer items-start gap-3">
            <input
              type="checkbox"
              checked={teamCode}
              disabled={busy}
              onChange={(event) => setTeamCode(event.target.checked)}
              className="mt-0.5 size-5 shrink-0 accent-primary"
            />
            <span className="text-body-sm wrap-anywhere">{t('notice.teamCode.checkbox')}</span>
          </label>
          <p className="text-caption text-muted-foreground">
            {t('notice.teamCode.versionLine', { version: TEAM_CODE_NOTICE_VERSION })}
          </p>
        </section>
      )}
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      {noticeChanged && (
        <Alert
          tone="warning"
          role="alert"
          action={
            <Button type="button" variant="secondary" onClick={() => window.location.reload()}>
              {t('screen.handover.form.reload')}
            </Button>
          }
        >
          <p>{t('screen.handover.form.noticeChanged')}</p>
        </Alert>
      )}
      {waiting && copied && <CopyRunBanner submission={copied} />}
      {(notCopied ?? unread) && (
        <Alert tone="danger" role="alert">
          <p className="wrap-anywhere">{notCopied ?? unread}</p>
        </Alert>
      )}
      <div className="flex flex-wrap items-center justify-end gap-3">
        {!ready && preflight.problems.length === 0 && (
          <p className="text-caption text-muted-foreground">
            {unanswered
              ? t('screen.handover.form.incompleteCriterion', { n: unanswered.number })
              : t('screen.handover.form.incomplete')}
          </p>
        )}
        {uploadingFile && (
          <p className="text-caption text-muted-foreground">{t('screen.handover.form.uploadingFile')}</p>
        )}
        {waiting && !copied && (
          <p role="status" aria-live="polite" className="text-body-sm text-muted-foreground">
            {t('screen.handover.form.copying', { n: preflight.milestone.number })}
          </p>
        )}
        <Button type="button" disabled={!ready || busy || uploadingFile} onClick={send}>
          {t('screen.handover.form.send')}
        </Button>
      </div>
    </div>
  )
}
