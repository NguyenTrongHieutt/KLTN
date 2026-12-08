import { CircleCheck } from 'lucide-react'
import { useEffect, useId, useState } from 'react'
import { Link } from 'react-router'
import { Card, CardHeader } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { useGitHubLink } from '@/features/identity/githubApi'
import { OutLink } from '@/features/product/WorkflowSetup'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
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

/**
 * "Xem mã trên GitHub" on JOB-1 (Story 26.6, UX-DR147, R84), the Customer's switch for reading the Intermediary
 * Repository on GitHub, in the Job of the Customer and of the Customer who mentors (the switch controls the
 * Intermediary Repository's read only, never the Working Repository). It shows from the Job's first Setup attempt until
 * the repositories are gone, wherever the Setup says the viewer has the switch (`intermediaryRead`); a Job with no
 * repositories, and anyone else, has none.
 *
 * - Off: the switch and its help text (EXPERIENCE.md, "Read switch"); the Delivery Report on vibefix is enough.
 * - Turning it on without a linked GitHub account shows the GitHub gate first, back to this page; the Customer who
 *   comes back linked has the invitation sent once, as the gate said it would.
 * - On: "đang gửi" while the invitation is being sent (no row yet, or `INVITING`); "chờ chấp nhận" with its expiry, the
 *   link to the invitation and the two-factor guidance (JOB-1 `can-2fa-doc`) while `INVITED`; the link to the
 *   repository once `ACCEPTED`. Nothing waits for the Customer's read, so the pending state is never a block (R5, R84).
 * - Turning it off needs no dialog: turning it on again sends a new invitation. The read is revoked on GitHub.
 * - With `canChange` false (the repositories are going away) the state shows as text, with no control.
 */
export function IntermediaryReadSwitch({ jobId }: { jobId: string }) {
  const setup = useSetup(jobId, readSettled)
  const link = useGitHubLink()
  const change = useSetIntermediaryRead(jobId)
  const ids = useId()
  const [gate, setGate] = useState(false)
  const read = setup.data?.intermediaryRead ?? undefined
  const { mutate } = change

  // Back from GitHub with the account linked: the Customer's turn-on, which the gate promised, is sent once.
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
  const on = read.on
  const stateText = t(on ? 'screen.job.readSwitch.on' : 'screen.job.readSwitch.off')

  function toggle(next: boolean) {
    // The API refuses a turn-on without a linked account too (`GITHUB_NOT_LINKED`), so the gate is never the only guard.
    if (next && link.data?.linked === false) {
      setGate(true)
      return
    }
    setGate(false)
    change.mutate(next)
  }

  const problem = change.isError ? problemMessage(change.error, { module: 'repo' }) : undefined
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
            type="checkbox"
            role="switch"
            checked={on}
            disabled={change.isPending}
            aria-labelledby={titleId}
            aria-describedby={helpId}
            onChange={(event) => toggle(event.target.checked)}
            className="size-5 shrink-0 accent-primary"
          />
          <span className="text-label">
            {change.isPending ? t(change.variables ? 'screen.job.readSwitch.turningOn' : 'screen.job.readSwitch.turningOff') : stateText}
          </span>
        </label>
      )}
      {problem && (
        <p role="alert" className="flex flex-wrap items-center gap-x-2 text-body-sm text-destructive">
          <span>{problem.text}</span>
          {problem.link && (
            <Link to={problem.link.href} className="text-primary underline-offset-4 hover:underline">
              {problem.link.label}
            </Link>
          )}
        </p>
      )}
      {gate && !on && (
        <GitHubGate
          action={t('screen.githubGate.action.readCode')}
          returnTo={`/cong-viec/${jobId}`}
          keepsInput={false}
          onLeave={() => {
            rememberReadSwitch(jobId)
            return true
          }}
          onBack={() => setGate(false)}
        >
          {null}
        </GitHubGate>
      )}
      {gate && !on && <p className="text-caption text-muted-foreground">{t('screen.job.readSwitch.gateAfter')}</p>}
      <div aria-live="polite" className="flex flex-col gap-3 empty:sr-only">
        {on && <ReadState setup={setup.data} />}
      </div>
    </Card>
  )
}

/**
 * Where the Customer's own read stands while the switch is on. The server gives the link of their own row only: the
 * invitation while `INVITED`, the repository once accepted. A row that is not there yet, or `INVITING`, is being sent.
 */
function ReadState({ setup }: { setup: Setup }) {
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
