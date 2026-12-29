import { CircleCheck, Download, GitMerge } from 'lucide-react'
import { useEffect, useId, useRef, useState, type RefObject } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useRetrying } from '@/components/useRetrying'
import { TermHint } from '@/components/TermHint'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { GITHUB_LINK_QUERY_KEY, useGitHubLink } from '@/features/identity/githubApi'
import { useLinkCommandOut } from '@/features/job/link/linkApi'
import { LinkStep } from '@/features/job/link/LinkStep'
import { rememberLinkStart } from '@/features/job/link/linkReturn'
import { useLinkReturn } from '@/features/job/link/useLinkReturn'
import { DeadlineChip } from '@/features/notification/DeadlineChip'
import { OutLink } from '@/features/product/WorkflowSetup'
import { t } from '@/i18n/t'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { isNotFound, problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { DownloadCode } from './DownloadCode'
import { readsOutcomeOnly, useConfirmCodeReceipt, useFinalMerge, type FinalMerge } from './finalMergeApi'

/** The anchor the Final Merge card points at: the Final Merge's own states, right below the cards. */
export const FINAL_MERGE_ANCHOR = 'hop-nhat-cuoi'

/**
 * The Closing choice cards on JOB-1 (FR-37, FR-38, D10, UX-DR116, Story 23.10a). From J8 the Customer reads two
 * cards under the Deadline chip "Chọn trước {date}", neither preselected and neither recommended: "Hợp nhất vào dự
 * án của bạn" first, which leads into the Final Merge's own step below, and "Tôi đã tự tải / clone từ GitHub", which
 * offers "Tải mã về máy" and asks the Customer to run nothing (FR-38). Confirming the second one records the code
 * receipt and ends the Job.
 * <p>
 * Story 26.8 (R95, R97): "Tải mã về máy" sends the browser to GitHub's archive of the accepted code, with no GitHub
 * account. The Intermediary Repository's link and the steps for GitHub's own "Download ZIP" or a clone show only to
 * a Customer whose "Xem mã trên GitHub" is on and accepted, which is when the server names the link. A Job with no
 * linked repository reads the self-download card alone; the download stays after the receipt, until the
 * repositories are deleted.
 * <p>
 * Picking one does not close the other: the self-download stays while the Final Merge is dispatched, running, or
 * failed with its reason, and the Final Merge stays until the receipt is recorded; the server says which is open.
 * Once the branch is read back or the receipt recorded, the outcome stands alone. A Job Cancelled with accepted work
 * keeps the self-download card only, until its repositories are deleted.
 * <p>
 * Story 23.10b: a deadline that passed with neither path taken ends the Job anyway, and the Customer reads that
 * above the self-download card, with the date the repositories are deleted; the card stays open until then.
 * <p>
 * Story 26.8 Tier 2 (R95, R96): a Job that has repositories and no linked repository offers "Liên kết kho GitHub để
 * nhận mã" first, beside the self-download card; its button opens the link step below the cards, and the return from
 * GitHub reopens it there. When the accepted code can be pushed into no repository, a note says why in the card's
 * place.
 * <p>
 * The Mentor and an active Crew member read one line instead -- the Customer's choice with its deadline, then the
 * outcome, which may be that the Customer never confirmed -- and never the Customer's own actions, link or date.
 */
export function ClosingChoice({ jobId, version }: { jobId: string; version: number }) {
  const view = useFinalMerge(jobId)
  // Not found is a normal answer (a Job with no closing choice). Any other failed first read says so, with Retry, since
  // the choice's deadline runs on. No skeleton on a first load: it would flash on every Job that answers not-found.
  // While that Retry runs the region holds its place, or the block would vanish under the button just pressed.
  const retrying = useRetrying(view)
  if ((view.isLoadingError && !isNotFound(view.error)) || retrying) {
    return (
      <RegionState query={view} skeleton={<Skeleton className="h-10 w-full" />}>
        {null}
      </RegionState>
    )
  }
  if (!view.data) {
    return null
  }
  return readsOutcomeOnly(view.data.audience) ? (
    <MentorLine view={view.data} />
  ) : (
    <Cards jobId={jobId} version={version} view={view.data} />
  )
}

/**
 * "Khách hàng đang chọn cách nhận mã (hạn {date})" while the choice really is open, then the outcome -- the code
 * merged, taken by the Customer, or, since Story 23.10b, never confirmed as received -- then nothing: a Job that
 * ended another way, such as a cancellation at J10, has no choice left to report and no outcome of its own.
 * Read-only: no link, no action and no date of the Customer's own.
 */
function MentorLine({ view }: { view: FinalMerge }) {
  const outcome = view.outcome
  // The server reports the deadline only while the Job is Closing, which is while the choice is the Customer's to make.
  const deadline = view.choice.deadlineAt
  const choosing = deadline != null && (view.choice.finalMerge || view.choice.selfDownload)
  if (!outcome && !choosing) {
    return null
  }
  return (
    <p className="text-body-sm text-muted-foreground">
      {outcome === 'MERGED'
        ? t('screen.closure.choice.mentor.MERGED')
        : outcome === 'SELF_DOWNLOAD'
          ? t('screen.closure.choice.mentor.SELF_DOWNLOAD')
          : outcome === 'UNCONFIRMED'
            ? t('screen.closure.choice.mentor.UNCONFIRMED')
            : t('screen.closure.choice.mentor.open', { date: formatDayMonth(deadline ?? '') })}
    </p>
  )
}

function Cards({ jobId, version, view }: { jobId: string; version: number; view: FinalMerge }) {
  const ids = useId()
  const choice = view.choice
  const receipt = view.receipt
  // Where the focus goes as the link step opens and closes.
  const heading = useRef<HTMLHeadingElement>(null)
  const linkButton = useRef<HTMLButtonElement>(null)
  const region = useRef<HTMLElement>(null)
  const link = useClosingLink(jobId, choice.link, { heading, button: linkButton, region })
  // While "Liên kết" is out nothing here takes the step away: its answer is said in the step, and a step that is
  // gone when the answer comes has nowhere to say it.
  const sending = useLinkCommandOut(jobId)
  if (receipt && !(sending && link.open)) {
    return (
      <div className="flex flex-col gap-2">
        <p className="flex items-center gap-2 text-body-sm font-semibold">
          <CircleCheck aria-hidden="true" className="size-4 shrink-0 text-success" />
          {t('screen.closure.choice.done', { time: formatDayMonthTime(receipt.confirmedAt) })}
        </p>
        {/* R98: the code stays downloadable after the receipt, until the repositories are deleted. */}
        {choice.download && <DownloadCode jobId={jobId} deletionAt={choice.deletionAt} />}
      </div>
    )
  }
  // Story 23.10b: the deadline passed with neither path taken, so there is no choice left to offer but there is
  // still something to say -- and, while the repositories stand, still something to download.
  const unconfirmed = view.outcome === 'UNCONFIRMED'
  // An open step stays, with what it was refused, even when the choice read again no longer offers the link.
  if (!unconfirmed && !choice.finalMerge && !choice.selfDownload && !choice.link && !link.open) {
    return null
  }
  const repositoryAction = choice.link || choice.finalMerge
  const linkTitle = t('screen.closure.choice.link.title')
  return (
    <section aria-labelledby={`${ids}-choice`} className="flex flex-col gap-3">
      {unconfirmed ? (
        <div className="flex flex-col gap-1">
          {/* Takes the focus when a link step still open is closed after the deadline. */}
          <h3 id={`${ids}-choice`} ref={heading} tabIndex={-1} className="text-label font-semibold">
            {t('screen.closure.choice.unconfirmed.title')}
          </h3>
          <p className="text-body-sm">
            {/* Nothing left to download means the repositories are gone: a date to fetch by would read as a promise. */}
            {!choice.selfDownload
              ? t('screen.closure.choice.unconfirmed.leadDeleted')
              : choice.deletionAt
                ? t('screen.closure.choice.unconfirmed.lead', { date: formatDayMonth(choice.deletionAt) })
                : t('screen.closure.choice.unconfirmed.leadUntilDeletion')}
          </p>
        </div>
      ) : (
        <div className="flex flex-wrap items-center gap-2">
          <h3 id={`${ids}-choice`} ref={heading} tabIndex={-1} className="text-label font-semibold">
            <TermHint term="closingChoice" />
          </h3>
          {choice.deadlineAt && (
            <DeadlineChip
              deadlineAt={choice.deadlineAt}
              near={choice.near}
              text={t('screen.closure.choice.deadline', { date: formatDayMonth(choice.deadlineAt) })}
            />
          )}
        </div>
      )}
      {choice.linkRefusal === 'WORKFLOW_FILES_CHANGED' && (
        <Alert tone="warning">
          <h4 className="text-label font-semibold">{linkTitle}</h4>
          <p>{t('screen.closure.choice.link.workflowFiles')}</p>
        </Alert>
      )}
      {/* One card alone takes the row: a Job that takes no repository, or one that ended, has no repository card. */}
      <div
        className={
          repositoryAction && choice.selfDownload ? 'grid grid-cols-1 gap-3 md:grid-cols-2' : 'grid grid-cols-1 gap-3'
        }
      >
        {choice.link && (
          <div className="flex min-w-0 flex-col gap-2 rounded-md border border-border p-4">
            <GitMerge aria-hidden="true" className="size-6 shrink-0 text-primary" />
            <h4 className="text-label font-semibold">{linkTitle}</h4>
            <p className="text-body-sm">{t('screen.closure.choice.link.lead')}</p>
            <Button
              ref={linkButton}
              type="button"
              variant="secondary"
              className="mt-auto w-fit"
              aria-expanded={link.open}
              aria-controls={link.open ? `${ids}-link` : undefined}
              disabled={sending}
              onClick={link.open ? link.close : link.show}
            >
              {t('screen.closure.choice.link.action')}
            </Button>
          </div>
        )}
        {choice.finalMerge && (
          <div className="flex min-w-0 flex-col gap-2 rounded-md border border-border p-4">
            <GitMerge aria-hidden="true" className="size-6 shrink-0 text-primary" />
            <h4 className="text-label font-semibold">
              <TermHint term="finalMerge" />
            </h4>
            <p className="text-body-sm wrap-anywhere">
              {t(
                view.linkedAtClosing
                  ? 'screen.closure.choice.finalMerge.leadAtClosing'
                  : 'screen.closure.choice.finalMerge.lead',
                { repo: view.repository },
              )}
            </p>
            <a
              href={`#${FINAL_MERGE_ANCHOR}`}
              className={cn(buttonVariants({ variant: 'secondary' }), 'mt-auto w-fit no-underline')}
            >
              {t('screen.closure.choice.finalMerge.action')}
            </a>
          </div>
        )}
        {choice.selfDownload && (
          // The unconfirmed lead above already names the date the code is deleted.
          <SelfDownload jobId={jobId} version={version} choice={choice} datedDownload={!unconfirmed} />
        )}
      </div>
      {link.open && (
        // Below the sticky header when the return from GitHub scrolls it into view.
        <section
          id={`${ids}-link`}
          ref={region}
          tabIndex={-1}
          aria-label={linkTitle}
          className="flex scroll-mt-24 flex-col gap-4 border-t border-border pt-4"
        >
          <ClosingLinkStep jobId={jobId} deadlineAt={choice.deadlineAt} ended={!choice.link} link={link} />
        </section>
      )}
    </section>
  )
}

/**
 * The link step of the closing choice (R95, Story 26.8 Tier 2): whether it is open, the address, what a return from
 * GitHub brought, and where the focus goes. The return is taken once the choice is read: with the link still offered
 * the step reopens with the kept address, checks it again and scrolls into view; otherwise the kept start is forgotten
 * and nothing opens.
 */
function useClosingLink(
  jobId: string,
  offered: boolean,
  {
    heading,
    button,
    region,
  }: {
    heading: RefObject<HTMLHeadingElement | null>
    button: RefObject<HTMLButtonElement | null>
    region: RefObject<HTMLElement | null>
  },
) {
  const { start, returned } = useLinkReturn(jobId, true, true)
  const [url, setUrl] = useState(start?.url ?? '')
  const [open, setOpen] = useState(start !== undefined && offered)
  // What GitHub's return brought holds for the step it reopened, not for one opened again by hand.
  const [arrival, setArrival] = useState(() =>
    start && offered ? { returned, autoCheck: start.url.trim() !== '' } : undefined,
  )

  // What just opened takes the focus; the step's own first field takes it over once it is there.
  useEffect(() => {
    if (open && !region.current?.contains(document.activeElement)) {
      region.current?.focus()
    }
  }, [open, region])
  // Open as the choice appears: only a return from GitHub does that.
  useEffect(() => {
    region.current?.scrollIntoView?.({ block: 'start' })
  }, [region])
  // The step that closed held the focus, in itself or in a dialog of its own, and both are gone now: the card that
  // opened the step takes the focus back, and once that is gone too, the choice's heading does.
  const orphaned = useRef(false)
  useEffect(() => {
    if (!open && orphaned.current) {
      orphaned.current = false
      if (document.activeElement === null || document.activeElement === document.body) {
        ;(button.current ?? heading.current)?.focus()
      }
    }
  }, [open, button, heading])

  function hide() {
    setOpen(false)
    setArrival(undefined)
  }

  return {
    url,
    setUrl,
    open,
    arrival,
    show: () => setOpen(true),
    close: () => {
      // Closed by hand, the focus is in the step. Closed because the choice ended, it may be anywhere on the page:
      // it is moved only when it would otherwise be lost with the step or with a dialog the step had open.
      const active = document.activeElement
      orphaned.current =
        active === null ||
        active === document.body ||
        region.current?.contains(active) === true ||
        active.closest('[role="dialog"], [role="alertdialog"]') !== null
      hide()
    },
    linked: () => {
      hide()
      setUrl('')
      // The link card gives way to the Final Merge's: the heading of the choice is what stays.
      heading.current?.focus()
    },
  }
}

/** The Job page's own link step, behind the same GitHub gate, in its closing form. */
function ClosingLinkStep({
  jobId,
  deadlineAt,
  ended,
  link,
}: {
  jobId: string
  deadlineAt?: string
  /** The choice read again no longer offers the link: the step keeps only what it was refused. */
  ended: boolean
  link: ReturnType<typeof useClosingLink>
}) {
  const queryClient = useQueryClient()
  // The page the closing choice is on: the GitHub gate and the Source App's install return here.
  const returnTo = `/cong-viec/${jobId}`
  // While GitHub is not linked the gate stands in place of the step, which closes itself when the choice ends
  // (LinkStep, `ended`); the gate has no such rule of its own, and would go on inviting a link that is not offered.
  const github = useGitHubLink()
  // The same when that read is out or failed: its region stands in place of the step then, with nothing to close it.
  const gated = github.isPending || github.isError || !github.data.linked
  const { close } = link
  useEffect(() => {
    if (ended && gated) {
      close()
    }
  }, [ended, gated, close])
  return (
    <GitHubGate
      action={t('screen.githubGate.action.linkRepository')}
      returnTo={returnTo}
      keepsInput={false}
      headingAs="h4"
      onBack={link.close}
      onLeave={() => rememberLinkStart({ path: returnTo, jobId, url: link.url, returned: true })}
    >
      <LinkStep
        job={{ id: jobId }}
        returnTo={returnTo}
        url={link.url}
        onUrl={link.setUrl}
        returned={link.arrival?.returned}
        autoCheck={link.arrival?.autoCheck ?? false}
        onGate={() => void queryClient.invalidateQueries({ queryKey: GITHUB_LINK_QUERY_KEY })}
        onLinked={link.linked}
        onClose={link.close}
        closing={{ deadlineAt, ended }}
      />
    </GitHubGate>
  )
}

/**
 * "Tôi đã tự tải / clone từ GitHub": "Tải mã về máy", then, for a Customer who reads the Intermediary Repository on
 * GitHub, its link and the numbered steps for GitHub's own "Download ZIP" or a clone, and the Confirmation dialog
 * that records the receipt. Nothing here asks for a command.
 */
function SelfDownload({
  jobId,
  version,
  choice,
  datedDownload,
}: {
  jobId: string
  version: number
  choice: FinalMerge['choice']
  /** Whether the download's hint names the date the code is deleted, once the Job has ended. */
  datedDownload: boolean
}) {
  const confirm = useConfirmCodeReceipt(jobId, version)
  const [asking, setAsking] = useState(false)
  const [error, setError] = useState<string>()
  const steps = ['step1', 'step2', 'step3', 'step4'] as const
  return (
    <div className="flex min-w-0 flex-col gap-2 rounded-md border border-border p-4">
      <Download aria-hidden="true" className="size-6 shrink-0 text-primary" />
      {/* The Plain-Term List's own label, as plain text: the action below carries the same words, and two buttons
          of one name would read alike to a screen reader. */}
      <h4 className="text-label font-semibold">{t('term.selfDownload.label')}</h4>
      {/* A choice the earlier rule opened for a Job with no accepted code has nothing to download. */}
      <p className="text-body-sm">
        {t(choice.download ? 'screen.closure.choice.selfDownload.lead' : 'screen.closure.choice.selfDownload.leadNoCode')}
      </p>
      {choice.download && <DownloadCode jobId={jobId} deletionAt={datedDownload ? choice.deletionAt : undefined} />}
      {choice.intermediaryUrl && (
        <>
          <p className="text-body-sm font-semibold">{t('screen.closure.choice.selfDownload.stepsTitle')}</p>
          <OutLink href={choice.intermediaryUrl}>{t('screen.closure.choice.selfDownload.open')}</OutLink>
          <ol className="flex list-decimal flex-col gap-1 ps-5 text-body-sm">
            {steps.map((step) => (
              <li key={step}>{t(`screen.closure.choice.selfDownload.${step}`)}</li>
            ))}
          </ol>
        </>
      )}
      <p className="text-caption text-muted-foreground">{t('screen.closure.choice.selfDownload.noRun')}</p>
      {/* Pinned to the card's foot, level with the action of the card beside it. */}
      <div className="mt-auto flex flex-col items-start gap-2">
        {error && (
          <p role="alert" className="text-body-sm text-destructive">
            {error}
          </p>
        )}
        <Button type="button" variant="secondary" className="w-fit" onClick={() => setAsking(true)}>
          {t('screen.closure.choice.selfDownload.action')}
        </Button>
      </div>
      <ConfirmDialog
        open={asking}
        title={t('screen.closure.choice.dialogTitle')}
        body={
          choice.deletionAt
            ? t('screen.closure.choice.dialogBody', { date: formatDayMonth(choice.deletionAt) })
            : t('screen.closure.choice.dialogBodyUntilDeletion')
        }
        confirmLabel={t('screen.closure.choice.selfDownload.action')}
        pending={confirm.isPending}
        onClose={() => setAsking(false)}
        onConfirm={() => {
          setError(undefined)
          confirm.mutate(undefined, {
            onSuccess: () => setAsking(false),
            onError: (failure) => {
              setAsking(false)
              setError(problemMessage(failure, { module: 'repo' }).text)
            },
          })
        }}
      />
    </div>
  )
}
