import { CircleCheck } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { Link } from 'react-router'
import { Card, CardHeader } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { useGitHubLink } from '@/features/identity/githubApi'
import { OutLink } from '@/features/product/WorkflowSetup'
import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonth, formatDayMonthTime } from '@/lib/dates'
import { problemMessage, type ProblemText } from '@/lib/problemMessage'
import { rememberReadSwitch, takeReadSwitch } from './readSwitchReturn'
import {
  customerRead,
  readSettled,
  useSetIntermediaryRead,
  useSetup,
  type Setup,
} from './setupApi'

/** GitHub's own page for turning on two-factor authentication, which accepting the read invitation needs. */
const TWO_FACTOR_SETTINGS = 'https://github.com/settings/security'

/** The states of the Customer's read row once they accepted the invitation, as the Setup names them. */
const ACCEPTED = ['ACCEPTED', 'TWO_FACTOR_MISSING', 'WRITE']

/** The API refused a turn-on because no GitHub account is linked: the gate is what the Customer needs, not a message. */
function isNotLinked(error: unknown): boolean {
  return error instanceof ApiError && error.problem.reason === 'GITHUB_NOT_LINKED'
}

/**
 * What a refused change says: past three switch-ons in 24 hours (`429 READ_SWITCH_LIMIT`, the author's decision of
 * 2026-12-10) the switch's own sentence with the time `Retry-After` gives; anything else as the shared mapping says.
 */
export function switchProblem(error: unknown, now: Date = new Date()): ProblemText {
  if (error instanceof ApiError && error.problem.reason === 'READ_SWITCH_LIMIT' && error.retryAfter) {
    const time = formatDayMonthTime(new Date(now.getTime() + error.retryAfter * 1000).toISOString())
    return { text: t('reason.repo.READ_SWITCH_LIMIT', { time }) }
  }
  return problemMessage(error, { module: 'repo' })
}

/**
 * "Xem mã trên GitHub" on JOB-1 (Story 26.6, UX-DR147, R84), the Customer's switch for reading the Intermediary
 * Repository on GitHub, in the Job of the Customer and of the Customer who mentors (the switch controls the
 * Intermediary Repository's read only, never the Working Repository). It shows from the Job's first Setup attempt until
 * the repositories are gone, wherever the Setup says the viewer has the switch (`intermediaryRead`); a Job with no
 * repositories, and anyone else, has none.
 *
 * - Off: the switch and its help text (EXPERIENCE.md, "Read switch"); the Delivery Report on vibefix is enough.
 * - Turning it on without a linked GitHub account shows the GitHub gate first, back to this page; the Customer who
 *   comes back linked has the invitation sent once, as the gate said it would. The API's own refusal for a missing
 *   link (`GITHUB_NOT_LINKED`) shows the same gate, so a click made before the link was read ends there too.
 * - On: "đang gửi" while the invitation is being sent (no row yet, or `INVITING`); "chờ chấp nhận" with its expiry, the
 *   link to the invitation and the two-factor guidance (JOB-1 `can-2fa-doc`) while `INVITED`; the link to the
 *   repository once `ACCEPTED`. Nothing waits for the Customer's read, so the pending state is never a block (R5, R84).
 *   While the Job is Starting the step tracker above already shows the Customer's own row, its link and the
 *   two-factor hint, so the card only says where to look.
 * - Turning it off needs no dialog: turning it on again sends a new invitation. The read is revoked on GitHub. It turns
 *   on at most three times in 24 hours; the next refusal says from when it can be turned on again.
 * - With `canChange` false (the repositories are going away) the state shows as text, with no control.
 * - While a request runs the switch stays focusable (`aria-disabled`) and ignores another change; its error is
 *   tied to it. The polite live region says one short sentence, never the whole block with its links.
 */
export function IntermediaryReadSwitch({ jobId }: { jobId: string }) {
  const setup = useSetup(jobId, readSettled)
  const link = useGitHubLink()
  const change = useSetIntermediaryRead(jobId)
  const ids = useId()
  const control = useRef<HTMLInputElement>(null)
  const [gate, setGate] = useState(false)
  const read = setup.data?.intermediaryRead ?? undefined
  const { mutate } = change

  // Back from GitHub with the account linked: the Customer's turn-on, which the gate promised, is sent once. A marker
  // that is too old, another Job's, or found with the switch on or fixed sends nothing.
  useEffect(() => {
    if (read === undefined || link.data === undefined) {
      return
    }
    if (takeReadSwitch(jobId) && link.data.linked && !read.on && read.canChange) {
      mutate(true)
    }
  }, [jobId, read, link.data, mutate])

  if (!setup.data || read === undefined) {
    return null
  }
  const titleId = `${ids}-title`
  const helpId = `${ids}-help`
  const errorId = `${ids}-error`
  const on = read.on
  const stateText = t(on ? 'screen.job.readSwitch.on' : 'screen.job.readSwitch.off')
  // The gate only once the link, read again, says so too: while it still reads linked the gate would show nothing,
  // so the refusal stays an alert with its ACC-2 link.
  const notLinked = change.isError && isNotLinked(change.error) && link.data?.linked !== true
  const showGate = (gate || notLinked) && !on
  const problem = change.isError && !notLinked ? switchProblem(change.error) : undefined
  const status = change.isPending
    ? t(change.variables ? 'screen.job.readSwitch.turningOn' : 'screen.job.readSwitch.turningOff')
    : on
      ? readStatus(setup.data)
      : ''

  function toggle(next: boolean) {
    if (change.isPending) {
      return
    }
    // The API refuses a turn-on without a linked account too (`GITHUB_NOT_LINKED`), so the gate is never the only guard.
    if (next && link.data?.linked === false) {
      setGate(true)
      return
    }
    setGate(false)
    change.mutate(next)
  }

  function leaveGate() {
    setGate(false)
    change.reset()
    control.current?.focus()
  }

  return (
    <Card as="section" aria-labelledby={titleId} className="flex flex-col gap-3">
      <CardHeader
        id={titleId}
        title={t('screen.job.readSwitch.title')}
        aside={<StatusBadge tone={on ? 'done' : 'neutral'}>{stateText}</StatusBadge>}
      />
      <p id={helpId} className="text-body-sm text-muted-foreground">
        {t('screen.job.readSwitch.help')}
      </p>
      {read.canChange && (
        <label className="flex min-h-11 w-fit cursor-pointer items-center gap-3 text-body-sm">
          <input
            ref={control}
            type="checkbox"
            role="switch"
            checked={on}
            aria-disabled={change.isPending || undefined}
            aria-labelledby={titleId}
            aria-describedby={problem ? `${helpId} ${errorId}` : helpId}
            onChange={(event) => toggle(event.target.checked)}
            className="size-5 shrink-0 accent-primary"
          />
          <span className="text-label">{change.isPending ? status : stateText}</span>
        </label>
      )}
      {problem && (
        <p id={errorId} role="alert" className="flex flex-wrap items-center gap-x-2 text-body-sm text-destructive">
          <span>{problem.text}</span>
          {problem.link && (
            <Link to={problem.link.href} className="text-primary underline-offset-4 hover:underline">
              {problem.link.label}
            </Link>
          )}
        </p>
      )}
      {showGate && (
        <GitHubGate
          action={t('screen.githubGate.action.readCode')}
          returnTo={`/cong-viec/${jobId}`}
          keepsInput={false}
          onLeave={() => {
            rememberReadSwitch(jobId)
            return true
          }}
          onBack={leaveGate}
        >
          {null}
        </GitHubGate>
      )}
      <p role="status" className="sr-only">
        {status}
      </p>
      {on && <ReadState setup={setup.data} />}
    </Card>
  )
}

/** The one short sentence the live region says for the Customer's read, as the Setup has it. */
function readStatus(setup: Setup): string {
  const row = customerRead(setup)
  if (row !== undefined && ACCEPTED.includes(row.state)) {
    return t('screen.job.readSwitch.statusAccepted')
  }
  return t(row?.state === 'INVITED' ? 'screen.job.readSwitch.statusPending' : 'screen.job.readSwitch.statusSending')
}

/**
 * Where the Customer's own read stands while the switch is on. The server gives the link of their own row only: the
 * invitation while `INVITED`, the repository once accepted. A row that is not there yet, or `INVITING`, is being sent.
 * While the Job is Starting the step tracker's "Mời trên GitHub" step shows all of it, so this says where to look.
 */
function ReadState({ setup }: { setup: Setup }) {
  if (setup.jobState === 'STARTING') {
    const step = t(setup.assessment ? 'screen.job.setup.stepINVITEAssessment' : 'screen.job.setup.stepINVITE')
    return <p className="text-body-sm text-muted-foreground">{t('screen.job.readSwitch.seeTracker', { step })}</p>
  }
  const row = customerRead(setup)
  if (row !== undefined && ACCEPTED.includes(row.state)) {
    return (
      <div className="flex flex-col gap-1.5 text-body-sm">
        <p className="flex items-start gap-2">
          <CircleCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-success" />
          <span>{t('screen.job.readSwitch.accepted')}</span>
        </p>
        {row.githubUrl && <OutLink href={row.githubUrl}>{t('screen.job.readSwitch.openRepository')}</OutLink>}
      </div>
    )
  }
  if (row?.state === 'INVITED') {
    return (
      <div className="flex flex-col gap-2 rounded-md border-l-4 border-info bg-info-soft p-3 text-body-sm">
        <p>
          {row.expiresAt
            ? t('screen.job.readSwitch.pendingUntil', { date: formatDayMonth(row.expiresAt) })
            : t('screen.job.readSwitch.pending')}
        </p>
        {row.githubUrl && <OutLink href={row.githubUrl}>{t('screen.job.readSwitch.openInvitation')}</OutLink>}
        <p>{t('screen.job.readSwitch.twoFactorHint')}</p>
        <OutLink href={TWO_FACTOR_SETTINGS}>{t('screen.job.readSwitch.twoFactorLink')}</OutLink>
        <p className="text-caption text-muted-foreground">{t('screen.job.readSwitch.optional')}</p>
      </div>
    )
  }
  return <p className="text-body-sm text-muted-foreground">{t('screen.job.readSwitch.sending')}</p>
}
