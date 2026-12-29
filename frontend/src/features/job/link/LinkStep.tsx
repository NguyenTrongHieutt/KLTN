import { Check, CircleAlert, CircleCheck, ExternalLink, TriangleAlert, X, GitFork } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TermHint } from '@/components/TermHint'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'
import { cardInteractive, cardSurface } from '@/components/ui/card-surface'
import {
  useRepositoryCheck,
  useSourceAppInstallLink,
  useWorkflowCheck,
  useWorkflowFile,
  type RepositoryCheck,
} from '@/features/product/productApi'
import { checkProblem, megabytes } from '@/features/product/productText'
import { SecretGuidance, WorkflowFileActions } from '@/features/product/WorkflowSetup'
import { rich } from '@/i18n/rich'
import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth } from '@/lib/dates'
import { redirectTo } from '@/lib/redirect'
import { cn } from '@/lib/utils'
import type { Job } from '../jobApi'
import { LINK_NOTICE_VERSION, useLinkRepository } from './linkApi'
import { rememberLinkStart, type Returned } from './linkReturn'
import {
  CHECKS,
  GATE_REASON,
  SOURCE_APP_REASONS,
  WORKFLOW_REASONS,
  closingLinkProblem,
  linkProblem,
  reasonOf,
  repositoryOf,
} from './linkText'

/** The outcome of the last repository check: passed, or refused with a reason. */
type Checked = { kind: 'passed'; repository: RepositoryCheck } | { kind: 'refused'; reason: string; message: string }

/** The outcome of the last workflow check: the file is the published one, or refused with a reason. */
type WorkflowOutcome = { kind: 'MATCHES' } | { kind: 'REFUSED'; reason: string; message: string; lineEndings: boolean }

/**
 * The link step (EXPERIENCE.md, "Job repository link step"; AD-13, AD-45, AD-49; the retired registration of Story
 * 23.5 moved into the Job, Story 26.5): the repository's address, the Source App installed on exactly that
 * repository, "Thêm file workflow" with `vibefix.yml`, "Kiểm tra" (the Source App, the repository's checks and the
 * workflow file, one answer), N-2's guidance, the three statements of N-1, N-1b and N-2, and "Liên kết". The command
 * checks all of it again, so each named refusal of it comes back to the part that fixes it.
 *
 * The address lives in the parent, so it survives the GitHub gate and the trip to GitHub; the install keeps the page
 * and the address in `sessionStorage` before the browser leaves (`/lien-ket-repo` returns to them).
 *
 * At the closing choice (R95, R96, Story 26.8) the step says first that the branch has its own history and that the
 * link is made once, leaves out the secrets guidance (nobody reads the repository at the end), and sends the command
 * only after a Confirmation dialog.
 * @param urlHint a line about the address in the field, tied to it with `aria-describedby`
 * @param returned what GitHub did on the return, from the Setup URL's marker
 * @param autoCheck the step came back from GitHub with this address: "Kiểm tra" runs again at once
 * @param beforeLeave what the page does before the install takes the browser away, such as saving the Draft
 * @param onGate the backend said GitHub is not linked: back to the gate (FR-80)
 * @param closing the step stands in the closing choice; `deadlineAt` is the date the dialog names
 */
export function LinkStep({
  job,
  returnTo,
  url,
  urlHint,
  onUrl,
  returned,
  autoCheck,
  beforeLeave,
  onGate,
  onLinked,
  onClose,
  closing,
}: {
  job: Pick<Job, 'id'>
  returnTo: string
  url: string
  /** A line about the address that stands with the field and describes it, such as the earlier Job's repository offered there. */
  urlHint?: string
  onUrl: (url: string) => void
  returned?: Returned
  autoCheck: boolean
  /** Runs before the browser leaves for the install; `false` keeps it here (the posting form saves its Draft first). */
  beforeLeave?: () => Promise<boolean>
  onGate: () => void
  onLinked: () => void
  onClose: () => void
  /**
   * `ended`: the closing choice read again no longer offers the link (a repository was linked meanwhile, the choice
   * was made, or the code can go into no repository). The form then gives way to the step's own refusal, if it holds
   * one, with "Đóng"; a step with nothing to say closes itself.
   */
  closing?: { deadlineAt?: string; ended?: boolean }
}) {
  const ids = useId()
  const toasts = useToasts()
  const repoCheck = useRepositoryCheck()
  const workflowCheck = useWorkflowCheck()
  const install = useSourceAppInstallLink()
  const link = useLinkRepository(job.id)
  const [checked, setChecked] = useState<Checked>()
  const [outcome, setOutcome] = useState<WorkflowOutcome>()
  // Past the "Kiểm tra" limit: when to try again, beside what the last check found, which stands.
  const [limited, setLimited] = useState<string>()
  const [installError, setInstallError] = useState<string>()
  const [error, setError] = useState<string>()
  // Whether the refusal held says why the closing choice no longer offers the link (below, `ended`).
  const [errorEnds, setErrorEnds] = useState(false)
  const closeButton = useRef<HTMLButtonElement>(null)
  const submitButton = useRef<HTMLButtonElement>(null)
  // At the closing choice the link cannot be taken back, so "Liên kết" asks first.
  const [asking, setAsking] = useState(false)
  // The Setup URL's marker holds until the next check says what is true now.
  const [marker, setMarker] = useState(returned)
  const [ticked, setTicked] = useState({ public: false, copy: false, detection: false })
  const autoRan = useRef(false)
  const field = useRef<HTMLInputElement>(null)
  // The address on screen: a check that comes back for another address is no answer to this one and is dropped.
  const latest = useRef(url.trim())

  const busy = repoCheck.isPending || workflowCheck.isPending || link.isPending

  /** Reads the default branch's `vibefix.yml` through the Source App. */
  function checkWorkflow(target: string) {
    workflowCheck.mutate(target, {
      onSuccess: () => {
        if (target !== latest.current) {
          return
        }
        setLimited(undefined)
        setOutcome({ kind: 'MATCHES' })
      },
      onError: (failure) => {
        if (target !== latest.current) {
          return
        }
        const reason = reasonOf(failure)
        if (reason === 'CHECK_LIMIT') {
          setLimited(checkProblem(failure))
          return
        }
        setLimited(undefined)
        if (reason === GATE_REASON) {
          onGate()
          return
        }
        setOutcome({
          kind: 'REFUSED',
          reason,
          message: checkProblem(failure),
          lineEndings: failure instanceof ApiError && failure.problem.lineEndings === true,
        })
      },
    })
  }

  /** "Kiểm tra": the repository's checks through the Source App, then, once they pass, the workflow file. */
  function run() {
    const target = url.trim()
    if (!target || busy) {
      return
    }
    setError(undefined)
    setOutcome(undefined)
    repoCheck.mutate(target, {
      onSuccess: (repository) => {
        if (target !== latest.current) {
          return
        }
        setLimited(undefined)
        setMarker(undefined)
        setChecked({ kind: 'passed', repository })
        checkWorkflow(target)
      },
      onError: (failure) => {
        if (target !== latest.current) {
          return
        }
        const reason = reasonOf(failure)
        if (reason === 'CHECK_LIMIT') {
          // The limit says nothing about the repository: the last result is kept.
          setLimited(checkProblem(failure))
          return
        }
        setLimited(undefined)
        if (reason === GATE_REASON) {
          onGate()
          return
        }
        setChecked({ kind: 'refused', reason, message: checkProblem(failure) })
      },
    })
  }

  // The option the Customer chose is replaced by its step: the focus goes to the first thing to fill.
  useEffect(() => {
    field.current?.focus()
  }, [])

  useEffect(() => {
    if (autoCheck && !autoRan.current) {
      autoRan.current = true
      run()
    }
    // Once, as the step opens after the return: the check reads the address the step kept.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  function changeUrl(next: string) {
    latest.current = next.trim()
    onUrl(next)
    setChecked(undefined)
    setOutcome(undefined)
    setError(undefined)
    setTicked({ public: false, copy: false, detection: false })
  }

  function startInstall() {
    const target = url.trim()
    if (!target) {
      return
    }
    setInstallError(undefined)
    install.mutate(target, {
      onSuccess: async (next) => {
        // The page saves what was typed before the browser leaves, and stays when it cannot.
        if ((await beforeLeave?.()) === false) {
          return
        }
        rememberLinkStart({ path: returnTo, jobId: job.id, url: target })
        redirectTo(next.url)
      },
      onError: (failure) => {
        if (reasonOf(failure) === GATE_REASON) {
          onGate()
          return
        }
        setInstallError(linkProblem(failure))
      },
    })
  }

  const passed = checked?.kind === 'passed' ? checked : undefined
  const refused = checked?.kind === 'refused' ? checked : undefined
  const ready = passed !== undefined && outcome?.kind === 'MATCHES'
  const all = ticked.public && ticked.copy && ticked.detection

  function submit() {
    if (!ready || !all || link.isPending) {
      return
    }
    if (closing) {
      setAsking(true)
      return
    }
    send()
  }

  function send() {
    setError(undefined)
    setErrorEnds(false)
    link.mutate(
      {
        repositoryUrl: url.trim(),
        publicNoticeVersion: LINK_NOTICE_VERSION,
        copyPermissionVersion: LINK_NOTICE_VERSION,
        detectionNoticeVersion: LINK_NOTICE_VERSION,
      },
      {
        onSuccess: (linked) => {
          setAsking(false)
          const done = closing ? 'screen.job.link.closing.linkedToast' : 'screen.job.link.linkedToast'
          toasts.success(t(done, { repo: linked.repositoryFullName }))
          onLinked()
        },
        onError: (failure) => {
          setAsking(false)
          const reason = reasonOf(failure)
          const message = closing ? closingLinkProblem(failure) : linkProblem(failure)
          setErrorEnds(ENDS_THE_CHOICE.includes(reason))
          if (reason === 'REPOSITORY_LINK_FIXED') {
            // The Job left the window while the step was open: the panel is about to become the fixed link or vanish
            // with this step, so the refusal is said where it stays.
            toasts.error(message)
            setError(message)
          } else if (reason === 'CHECK_LIMIT') {
            setLimited(message)
          } else if (reason === GATE_REASON) {
            onGate()
          } else if (WORKFLOW_REASONS.includes(reason)) {
            setOutcome({
              kind: 'REFUSED',
              reason,
              message,
              lineEndings: failure instanceof ApiError && failure.problem.lineEndings === true,
            })
          } else if (reason === 'NOT_GITHUB' || CHECKS.some((item) => item.reasons.includes(reason))) {
            setChecked({ kind: 'refused', reason, message })
            setOutcome(undefined)
          } else {
            setError(message)
          }
        },
      },
    )
  }

  // Never while the command is out: the choice is read again before the command's answer is handled here, and the
  // dialog and the form must stay until it is, or the answer would have nowhere to be shown.
  const ended = closing?.ended === true && !link.isPending
  // Only a refusal that says why the link is gone outlives the form: "try again" or "link another repository" would
  // ask for what the step no longer offers.
  const kept = errorEnds ? error : undefined
  useEffect(() => {
    if (ended && kept === undefined) {
      onClose()
    }
  }, [ended, kept, onClose])
  // The form, or the dialog, that held the focus is gone: "Đóng" takes it, unless the person is elsewhere on the page.
  useEffect(() => {
    if (ended && kept !== undefined && (document.activeElement === null || document.activeElement === document.body)) {
      closeButton.current?.focus()
    }
  }, [ended, kept])
  // Inside the closing choice the step's cards stand one level below the choice's own heading.
  const Heading = closing ? 'h4' : 'h3'

  const address = repositoryOf(url)
  const repo = address ? `${address.owner}/${address.name}` : url.trim()
  const org = address?.owner ?? ''
  const appRefused = refused !== undefined && SOURCE_APP_REASONS.includes(refused.reason)
  const showInstall = !passed && (refused === undefined || appRefused) && marker !== 'cho-duyet' && url.trim() !== ''
  const message = t('screen.job.link.message', { repo, org })
  const urlId = `${ids}-url`
  const urlHintId = `${urlId}-offered`
  // A refusal about the Source App is not the address's fault: the install section says it, and the field stays valid.
  const fieldError = refused && !appRefused ? refused.message : undefined
  const urlProps = fieldProps(urlId, fieldError, t('screen.job.link.urlHelper'))
  if (ended) {
    // Nothing is left to link: what the step was refused stays readable until it is closed.
    return (
      <div className="flex flex-col gap-3">
        {kept && (
          <p role="alert" className="text-body-sm text-destructive">
            {kept}
          </p>
        )}
        <Button ref={closeButton} type="button" variant="ghost" className="w-fit" onClick={onClose}>
          {t('screen.job.link.cancel')}
        </Button>
      </div>
    )
  }
  return (
    <div className="flex flex-col gap-5" aria-busy={busy}>
      {closing && (
        <Alert tone="warning">
          <p>{t('screen.job.link.closing.history')}</p>
          <p className="font-semibold">{t('screen.job.link.closing.once')}</p>
        </Alert>
      )}
      <FormField id={urlId} label={t('screen.job.link.urlLabel')} helper={t('screen.job.link.urlHelper')} error={fieldError}>
        <div className="flex flex-wrap gap-2">
          <input
            {...urlProps}
            aria-describedby={[urlHint ? urlHintId : undefined, urlProps['aria-describedby']].filter(Boolean).join(' ') || undefined}
            ref={field}
            type="url"
            inputMode="url"
            autoComplete="off"
            maxLength={300}
            className={cn(inputClass, 'min-w-48 grow basis-0')}
            value={url}
            disabled={link.isPending}
            onChange={(event) => changeUrl(event.target.value)}
            onKeyDown={(event) => {
              // The step sits inside the posting form: Enter checks the address and never sends that form.
              if (event.key === 'Enter') {
                event.preventDefault()
                run()
              }
            }}
          />
          <Button type="button" variant="secondary" disabled={!url.trim() || busy} onClick={run}>
            {repoCheck.isPending || workflowCheck.isPending ? t('screen.job.link.checking') : t('screen.job.link.check')}
          </Button>
        </div>
        {urlHint && (
          <p id={urlHintId} className="text-caption text-muted-foreground break-all">
            {urlHint}
          </p>
        )}
      </FormField>
      {/* What the check found, said once to a screen reader; the same words stand beside the field and in the list. */}
      <p role="status" className="sr-only">
        {refused ? refused.message : ready ? t('screen.job.link.allPassed') : ''}
      </p>
      {limited && (
        <p role="alert" className="text-body-sm text-destructive">
          {limited}
        </p>
      )}
      {marker === 'cho-duyet' && !passed && (
        <Card as="section" aria-label={t('screen.job.link.waitingBadge')} className="flex flex-col gap-2">
          <StatusBadge tone="waiting">{t('screen.job.link.waitingBadge')}</StatusBadge>
          <p className="text-body-sm">{t('screen.job.link.waiting', { org, repo })}</p>
          <div className="flex flex-col gap-2 rounded-md bg-muted p-3">
            <p className="text-caption font-semibold">{t('screen.job.link.messageTitle')}</p>
            <p className="text-body-sm wrap-anywhere">{message}</p>
            <Button
              type="button"
              variant="secondary"
              size="compact"
              className="w-fit"
              onClick={() => {
                void navigator.clipboard
                  .writeText(message)
                  .then(() => toasts.success(t('screen.job.link.copied')))
                  .catch(() => toasts.error(t('screen.product.wizard.copyFailed')))
              }}
            >
              {t('screen.job.link.copyMessage')}
            </Button>
          </div>
        </Card>
      )}
      {marker === 'chua-thay' && !passed && (
        <p role="status" className="rounded-md bg-muted p-3 text-body-sm">
          {t('screen.job.link.notSeen', { org, repo })}
        </p>
      )}
      {checked && !(refused && refused.reason === 'NOT_GITHUB') && <Checklist checked={checked} headingAs={Heading} />}
      {showInstall && (
        <Card as="section" aria-labelledby={`${ids}-install`} className="flex flex-col gap-2 border-l-4 border-l-primary">
          <Heading id={`${ids}-install`} className="text-h3">
            {rich('screen.job.link.installHeading', { app: <TermHint term="ungDungVibefix" /> })}
          </Heading>
          {appRefused && <p className="text-body-sm wrap-anywhere">{refused.message}</p>}
          <p className="text-caption text-muted-foreground">{t('screen.job.link.installHint')}</p>
          {installError && (
            <p role="alert" className="text-body-sm text-destructive">
              {installError}
            </p>
          )}
          <Button type="button" className="w-fit gap-1.5" disabled={install.isPending || busy} onClick={startInstall}>
            <ExternalLink aria-hidden="true" className="size-4" />
            {install.isPending
              ? t('screen.job.link.opening')
              : t(
                  refused?.reason === 'SOURCE_APP_WRONG_REPOSITORY'
                    ? 'screen.product.wizard.reselect'
                    : marker === 'chua-thay'
                      ? 'screen.job.link.installAgain'
                      : 'screen.product.wizard.install',
                )}
            <span className="text-caption">{t('screen.product.domain', { domain: 'github.com' })}</span>
          </Button>
        </Card>
      )}
      {passed?.repository.forkParent && (
        <Alert tone="info" icon={GitFork} role="status" title={t('screen.job.link.forkAlert', { parent: passed.repository.forkParent })}>
          <p>{t('screen.job.link.forkBody')}</p>
        </Alert>
      )}
      {passed && (
        <WorkflowCard
          repository={passed.repository}
          outcome={outcome}
          checking={workflowCheck.isPending}
          disabled={busy}
          headingAs={Heading}
          onCheck={() => checkWorkflow(url.trim())}
        />
      )}
      {passed && !closing && (
        <Card as="section" aria-labelledby={`${ids}-secrets`} className="flex flex-col gap-2">
          <h3 id={`${ids}-secrets`} className="text-h3">
            {t('screen.job.link.secretsHeading')}
          </h3>
          <SecretGuidance htmlUrl={passed.repository.htmlUrl} />
        </Card>
      )}
      {ready && (
        <Statements ticked={ticked} onChange={setTicked} disabled={link.isPending} />
      )}
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <Button type="button" variant="ghost" disabled={link.isPending} onClick={onClose}>
          {t('screen.job.link.cancel')}
        </Button>
        <div className="flex flex-wrap items-center gap-3">
          {!(ready && all) && (
            <span id={`${ids}-why`} className="text-caption text-muted-foreground">
              {t(ready ? 'screen.job.link.tickAll' : 'screen.job.link.linkWhenPassed')}
            </span>
          )}
          <Button
            ref={submitButton}
            type="button"
            disabled={!ready || !all || link.isPending}
            aria-describedby={!(ready && all) ? `${ids}-why` : undefined}
            onClick={submit}
          >
            {t(link.isPending ? 'screen.job.link.submitting' : 'screen.job.link.submit')}
          </Button>
        </div>
      </div>
      {closing && (
        <ConfirmDialog
          open={asking}
          title={t('screen.job.link.closing.confirmTitle', { repo })}
          body={[
            t('screen.job.link.closing.confirmBody', { repo }),
            ...(closing.deadlineAt
              ? [t('screen.job.link.closing.confirmBefore', { date: formatDayMonth(closing.deadlineAt) })]
              : []),
          ].join(' ')}
          confirmLabel={t(link.isPending ? 'screen.job.link.submitting' : 'screen.job.link.submit')}
          pending={link.isPending}
          // The link cannot be taken back: while the command is out the dialog stays, so that leaving it is never
          // read as a cancellation and its answer is always shown. "Quay lại" says so by being disabled.
          locked={link.isPending}
          // Back to "Liên kết" while the form stands. Once the form is gone the dialog moves no focus: left to its
          // own rule it would hand it to whatever opened an earlier dialog on the page, such as the other card.
          finalFocus={() => (submitButton.current?.isConnected ? submitButton.current : false)}
          onClose={() => {
            if (!link.isPending) {
              setAsking(false)
            }
          }}
          onConfirm={send}
        />
      )}
    </div>
  )
}

/** The refusals that say why the closing choice offers no link any more: they stay readable once the form is gone. */
const ENDS_THE_CHOICE = ['REPOSITORY_LINK_FIXED', 'WORKFLOW_FILES_CHANGED']

/** The checks: passed ones, the refused one with how to fix it, and those not reached. */
function Checklist({ checked, headingAs: Heading = 'h3' }: { checked: Checked; headingAs?: 'h3' | 'h4' }) {
  const failedAt = checked.kind === 'refused' ? CHECKS.findIndex((item) => item.reasons.includes(checked.reason)) : -1
  if (checked.kind === 'refused' && failedAt < 0) {
    return null
  }
  return (
    <Card as="section" aria-label={t('screen.job.link.resultHeading')} className="flex flex-col gap-2">
      <Heading className="text-label font-semibold">{t('screen.job.link.resultHeading')}</Heading>
      {checked.kind === 'passed' && <p className="text-body-sm font-semibold break-all">{checked.repository.fullName}</p>}
      <ul className="flex flex-col gap-1.5">
        {CHECKS.map((item, index) => {
          const done = checked.kind === 'passed' || index < failedAt
          const failed = index === failedAt
          const label =
            item.reasons.includes('REPO_TOO_LARGE') && checked.kind === 'passed'
              ? t('screen.job.link.checkSizePassed', { size: megabytes(checked.repository.sizeKb) })
              : t(item.label)
          return (
            <li key={item.label} className="flex items-start gap-2 text-body-sm">
              {done ? (
                <Check aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-success" />
              ) : failed ? (
                <X aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-destructive" />
              ) : (
                <span aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-center text-muted-foreground">
                  ·
                </span>
              )}
              {(done || failed) && (
                <span className="sr-only">{t(done ? 'screen.job.link.resultPassed' : 'screen.job.link.resultFailed')}: </span>
              )}
              <span className={cn(!done && !failed && 'text-muted-foreground', failed && 'font-semibold')}>
                {label}
                {!done && !failed && ` · ${t('screen.job.link.notChecked')}`}
              </span>
            </li>
          )
        })}
      </ul>
    </Card>
  )
}

/**
 * The Workflow setup card (AD-45, UX-DR113): "Thêm file workflow ↗" with the copy and the download as the fallback,
 * and "Kiểm tra lại", which reads the default branch's file again; the repository's own checks already passed.
 */
function WorkflowCard({
  repository,
  outcome,
  checking,
  disabled,
  headingAs: Heading = 'h3',
  onCheck,
}: {
  repository: RepositoryCheck
  outcome?: WorkflowOutcome
  checking: boolean
  disabled: boolean
  headingAs?: 'h3' | 'h4'
  onCheck: () => void
}) {
  const ids = useId()
  const file = useWorkflowFile()
  return (
    <Card as="section" aria-labelledby={`${ids}-workflow`} className="flex flex-col gap-3">
      <Heading id={`${ids}-workflow`} className="text-h3">
        {rich('screen.job.link.workflowCardHeading', { file: <TermHint term="fileWorkflow" /> })}
      </Heading>
      <p className="text-body-sm text-muted-foreground">{t('screen.job.link.workflowLead', { repo: repository.fullName })}</p>
      <RegionState query={file} skeleton={<Skeleton className="h-24 w-full" />}>
        {file.data && (
          // A file that differs is already on the branch: GitHub's new-file page would refuse its path.
          <WorkflowFileActions
            file={file.data}
            htmlUrl={repository.htmlUrl}
            branch={repository.defaultBranch}
            repo={repository.fullName}
            existing={outcome?.kind === 'REFUSED' && outcome.reason === 'WORKFLOW_MISMATCH'}
            recheck
          />
        )}
      </RegionState>
      <div className="flex flex-wrap items-center gap-3">
        <Button type="button" variant="secondary" disabled={disabled} onClick={onCheck}>
          {checking ? t('screen.product.setup.rechecking') : t('screen.product.setup.recheck')}
        </Button>
        {!outcome && <span className="text-caption text-muted-foreground">{t('screen.job.link.workflowNotChecked')}</span>}
      </div>
      {outcome && <WorkflowResult outcome={outcome} repo={repository.fullName} />}
    </Card>
  )
}

function WorkflowResult({ outcome, repo }: { outcome: WorkflowOutcome; repo: string }) {
  if (outcome.kind === 'MATCHES') {
    return (
      <p role="status" className="flex items-center gap-2 text-body-sm font-semibold text-success">
        <CircleCheck aria-hidden="true" className="size-4 shrink-0" />
        {t('screen.job.link.workflowMatches')}
      </p>
    )
  }
  const title =
    outcome.reason === 'WORKFLOW_MISSING'
      ? t('screen.product.wizard.workflowMissing', { repo })
      : outcome.reason === 'WORKFLOW_MISMATCH'
        ? t('screen.product.wizard.workflowMismatch')
        : undefined
  return (
    <div role="alert" className="flex gap-3 rounded-md border-l-4 border-destructive bg-destructive-soft p-4">
      <CircleAlert aria-hidden="true" className="size-5 shrink-0 text-destructive" />
      <div className="flex min-w-0 flex-col gap-1">
        {title && <p className="text-label font-semibold wrap-anywhere">{title}</p>}
        <p className="text-body-sm wrap-anywhere">{outcome.message}</p>
        {outcome.lineEndings && (
          <p className="flex gap-2 text-body-sm">
            <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
            {t('screen.product.wizard.workflowLineEndings')}
          </p>
        )}
      </div>
    </div>
  )
}

type Ticked = { public: boolean; copy: boolean; detection: boolean }

/** N-1, N-1b and N-2's checkbox: the three statements of FR-7, each its own checkbox, kept with the link (NFR-9). */
function Statements({ ticked, onChange, disabled }: { ticked: Ticked; onChange: (ticked: Ticked) => void; disabled: boolean }) {
  const ids = useId()
  const items: { key: keyof Ticked; text: MessageKey }[] = [
    { key: 'public', text: 'notice.product.public' },
    { key: 'copy', text: 'notice.product.copy' },
    { key: 'detection', text: 'notice.product.detection' },
  ]
  return (
    <fieldset className="flex flex-col gap-3" aria-describedby={`${ids}-lead`}>
      <legend className="mb-1 text-h3">{t('screen.job.link.noticesHeading')}</legend>
      <p id={`${ids}-lead`} className="text-caption text-muted-foreground">
        {t('screen.job.link.noticesLead')} {t('notice.product.versionLine', { version: LINK_NOTICE_VERSION })}
      </p>
      {items.map((item) => (
        <label key={item.key} className={cn('flex cursor-pointer items-start gap-3 p-4 md:p-5', cardSurface, cardInteractive)}>
          <input
            type="checkbox"
            checked={ticked[item.key]}
            disabled={disabled}
            onChange={(event) => onChange({ ...ticked, [item.key]: event.target.checked })}
            className="mt-0.5 size-5 shrink-0 accent-primary"
          />
          <span className="text-body-sm">{t(item.text)}</span>
        </label>
      ))}
    </fieldset>
  )
}
