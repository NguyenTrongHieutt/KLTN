import { Dialog } from '@base-ui/react/dialog'
import { Clock, X } from 'lucide-react'
import { useId, useState } from 'react'
import { Link } from 'react-router'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { TestTag } from '@/components/TestTag'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { t, type MessageKey } from '@/i18n/t'
import { formatCalendarDayMonth, formatDayMonthTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import {
  COMMITMENT_VERSION,
  SELF_MENTORED_CREW_NOTICE_VERSION,
  useCommitment,
  useDeclineCommitment,
  useSignCommitment,
  type Commitment,
  type CommitmentPanel as Panel,
} from './crewApplicationApi'
import { signRefusal } from './crewText'
import { NDA_VERSION } from './nda'
import { CommitEmailNotice, NdaText } from './NdaText'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

/** How an ended pick reads (UX-DR103): withdrawn, lapsed, ended by J8, declined, or joined. */
const ENDED: Partial<Record<string, MessageKey>> = {
  PICK_WITHDRAWN: 'screen.commitment.ended.PICK_WITHDRAWN',
  COMMITMENT_LAPSED: 'screen.commitment.ended.COMMITMENT_LAPSED',
  PICK_ENDED: 'screen.commitment.ended.PICK_ENDED',
  COMMITMENT_DECLINED: 'screen.commitment.ended.COMMITMENT_DECLINED',
  APPLICANT_UNAVAILABLE: 'screen.commitment.ended.APPLICANT_UNAVAILABLE',
}

/**
 * MEN-3's Commitment panel for a picked person (FR-81, AD-41, UX-DR103, Story 21.5), with no share in it: N-19 with
 * the GitHub username the Customer will learn, the assignment projection (the scope and the Milestones with their
 * prices), the split rules, N-14 with the NDA text, the commitment text with its version, N-5,
 * N-23 for a Code Job (asked once per notice version), and the chip "Ký trước {date}", with "Ký và tham gia" or "Từ
 * chối". Once the pick ended, it gives way to why, with "Tìm việc khác"; once signed, to the way into the Job. Nothing
 * else of the Job is read here.
 *
 * In a Self-mentored Job (FR-85, UX-DR124, R68, Story 25.3) the panel names the Customer, who picked the person; N-19's
 * variant and N-35 take the place of the disclosure sentences; the Agreement shown is the Customer's saved draft; and
 * the signature names N-35's version.
 */
export function CommitmentPanel({ jobId }: { jobId: string }) {
  const commitment = useCommitment(jobId)
  return (
    <RegionState query={commitment} skeleton={<Skeleton className="h-96 w-full" />}>
      {commitment.data &&
        (commitment.data.status === 'PICKED' && commitment.data.panel ? (
          <Signing commitment={commitment.data} panel={commitment.data.panel} />
        ) : (
          <Ended commitment={commitment.data} />
        ))}
    </RegionState>
  )
}

function Signing({ commitment, panel }: { commitment: Commitment; panel: Panel }) {
  const ids = useId()
  const toasts = useToasts()
  const sign = useSignCommitment(commitment.jobId)
  const decline = useDeclineCommitment(commitment.jobId)
  const [publicCode, setPublicCode] = useState(false)
  const [understood, setUnderstood] = useState(false)
  const [declining, setDeclining] = useState(false)
  const [error, setError] = useState<string>()
  const needsNotice = panel.codeJob && !panel.commitEmailNoticeAcknowledged
  const ready = publicCode && (!needsNotice || understood)
  const due = formatDayMonthTime(commitment.signDueAt)
  const own = commitment.selfMentored
  const submit = () => {
    setError(undefined)
    sign.mutate(
      {
        ndaVersion: NDA_VERSION,
        commitmentVersion: COMMITMENT_VERSION,
        publicCodeAcknowledged: publicCode,
        commitEmailNoticeAcknowledged: understood || panel.commitEmailNoticeAcknowledged,
        // The version of the N-35 text this page shows, never the server's own number sent back to it.
        selfMentoredNoticeVersion: own ? SELF_MENTORED_CREW_NOTICE_VERSION : undefined,
      },
      {
        onSuccess: () => toasts.success(t('screen.commitment.signed', { job: commitment.jobTitle })),
        onError: (failed) => setError(signRefusal(failed)),
      },
    )
  }
  const confirmDecline = () =>
    decline.mutate(undefined, {
      onSuccess: () => {
        setDeclining(false)
        toasts.success(t(own ? 'screen.commitment.declinedSelfMentored' : 'screen.commitment.declined'))
      },
      onError: (failed) => {
        setDeclining(false)
        toasts.error(problemMessage(failed, { module: 'matching' }).text)
      },
    })
  return (
    <Card as="section" aria-labelledby={`${ids}-heading`} className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 id={`${ids}-heading`} className="text-h3">
          {t('screen.commitment.title')}
        </h2>
        <StatusBadge tone="waiting" className="flex gap-1.5">
          <Clock aria-hidden="true" className="size-3.5" />
          {t('screen.commitment.due', { date: due })}
        </StatusBadge>
      </div>
      <div role="note">
        <Alert tone="info">
          {t(
            own
              ? 'screen.commitment.n19SelfMentored'
              : panel.githubLogin
                ? 'screen.commitment.n19'
                : 'screen.commitment.n19NoLogin',
            { mentor: commitment.mentorName, job: commitment.jobTitle, date: due, login: panel.githubLogin ?? '' },
          )}
        </Alert>
      </div>
      {own && (
        <div className="flex flex-col gap-2">
          <h3 className="text-label font-semibold">
            {t('screen.commitment.n35Title', { version: SELF_MENTORED_CREW_NOTICE_VERSION })}
          </h3>
          <p className="text-body-sm">{t('screen.commitment.n35', { name: commitment.mentorName })}</p>
        </div>
      )}
      <div className="flex flex-col gap-2">
        <h3 id={`${ids}-scope`} className="text-label font-semibold">
          {t('screen.commitment.scope')}
        </h3>
        {panel.scope ? (
          <div
            tabIndex={0}
            role="region"
            aria-labelledby={`${ids}-scope`}
            className="max-h-48 overflow-auto rounded-md border border-border bg-background p-4 text-body-sm"
          >
            <p className="wrap-anywhere whitespace-pre-line">{panel.scope}</p>
          </div>
        ) : (
          <p className="text-body-sm">{t(own ? 'screen.commitment.noScopeSelfMentored' : 'screen.commitment.noScope')}</p>
        )}
      </div>
      <div className="flex flex-col gap-2">
        <h3 className="text-label font-semibold">{t('screen.commitment.milestones')}</h3>
        {panel.milestones.length === 0 ? (
          <p className="text-body-sm text-muted-foreground">
            {t(own ? 'screen.commitment.noMilestonesSelfMentored' : 'screen.commitment.noMilestones')}
          </p>
        ) : (
          <ol className="flex flex-col divide-y divide-border rounded-md border border-border">
            {panel.milestones.map((milestone, index) => (
              <li key={`${index}-${milestone.title}`} className="flex flex-wrap items-baseline justify-between gap-2 px-4 py-2.5 text-body-sm">
                <span className="min-w-0 font-semibold wrap-anywhere">
                  {t('screen.commitment.milestone', { n: index + 1, title: milestone.title })}
                </span>
                <span className="flex flex-wrap items-center gap-2 text-muted-foreground">
                  {milestone.dueOn && t('screen.commitment.milestoneDue', { date: formatCalendarDayMonth(milestone.dueOn) })}
                  {milestone.priceVnd != null && (
                    <span className="text-foreground">
                      {formatVnd(milestone.priceVnd)} <TestTag />
                    </span>
                  )}
                </span>
              </li>
            ))}
          </ol>
        )}
        <p className="text-caption text-muted-foreground">
          {t(own ? 'screen.commitment.noShareSelfMentored' : 'screen.commitment.noShare')}
        </p>
        <Link
          to={`/cong-viec/${commitment.jobId}/thoa-thuan`}
          className={cn(buttonVariants({ variant: 'secondary', size: 'compact' }), 'w-fit')}
        >
          {t('screen.commitment.readAgreement')}
        </Link>
      </div>
      <div className="flex flex-col gap-2">
        <h3 className="text-label font-semibold">{t('screen.commitment.splitRules')}</h3>
        <ul className="flex list-disc flex-col gap-1 pl-5 text-body-sm">
          <li>
            {own
              ? t('screen.commitment.ruleCapSelfMentored')
              : t('screen.commitment.ruleCap', { n: panel.splitRules.mentorShareCapPercent })}
          </li>
          <li>
            {t(own ? 'screen.commitment.ruleDraftSelfMentored' : 'screen.commitment.ruleDraft', {
              n: panel.splitRules.draftDays,
            })}
          </li>
          <li>{t('screen.commitment.ruleConfirm', { n: panel.splitRules.confirmationDays })}</li>
          <li>
            {t(own ? 'screen.commitment.ruleEditsSelfMentored' : 'screen.commitment.ruleEdits', {
              n: panel.splitRules.editLimit,
            })}
          </li>
        </ul>
      </div>
      <div className="flex flex-col gap-2">
        <h3 className="text-label font-semibold">{t('screen.nda.title', { version: panel.ndaVersion })}</h3>
        <NdaText />
      </div>
      <div className="flex flex-col gap-2">
        <h3 className="text-label font-semibold">{t('screen.commitment.textTitle', { version: panel.commitmentVersion })}</h3>
        <div
          tabIndex={0}
          role="region"
          aria-label={t('screen.commitment.textLabel')}
          className="max-h-48 overflow-auto rounded-md border border-border bg-background p-4 text-body-sm"
        >
          <p>
            {own
              ? t('screen.commitment.textSelfMentored', { version: SELF_MENTORED_CREW_NOTICE_VERSION })
              : t(panel.githubLogin ? 'screen.commitment.text' : 'screen.commitment.textNoLogin', {
                  login: panel.githubLogin ?? '',
                })}
          </p>
          <p className="mt-2">{t('screen.nda.pending')}</p>
        </div>
      </div>
      <label className="flex items-start gap-2 text-body-sm">
        <input type="checkbox" className="mt-1" checked={publicCode} onChange={(event) => setPublicCode(event.target.checked)} />
        <span>{t('screen.matching.apply.n5')}</span>
      </label>
      {needsNotice && <CommitEmailNotice understood={understood} onChange={setUnderstood} />}
      {error && (
        <p role="alert" className="text-body-sm text-destructive">
          {error}
        </p>
      )}
      <div className="flex flex-wrap items-center gap-3">
        <Button type="button" onClick={submit} disabled={!ready || sign.isPending} aria-describedby={`${ids}-why`}>
          {t('screen.commitment.sign')}
        </Button>
        <Button type="button" variant="secondary" onClick={() => setDeclining(true)} disabled={sign.isPending}>
          {t('screen.commitment.decline')}
        </Button>
      </div>
      {!ready && (
        <p id={`${ids}-why`} className="text-caption text-muted-foreground">
          {t(needsNotice ? 'screen.commitment.whyNotice' : 'screen.commitment.why')}
        </p>
      )}
      <Dialog.Root open={declining} onOpenChange={setDeclining}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.commitment.declineTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
              >
                <X aria-hidden="true" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">
              {t(own ? 'screen.commitment.declineBodySelfMentored' : 'screen.commitment.declineBody')}
            </Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.commitment.declineBack')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirmDecline} disabled={decline.isPending}>
                {t('screen.commitment.decline')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </Card>
  )
}

/** A pick that ended, or was signed: why, and the one way forward (UX-DR95, UX-DR103). */
function Ended({ commitment }: { commitment: Commitment }) {
  const joined = commitment.status === 'JOINED'
  const withdrawnByCustomer = commitment.selfMentored && commitment.endReason === 'PICK_WITHDRAWN'
  const key = joined
    ? 'screen.commitment.joined'
    : withdrawnByCustomer
      ? 'screen.commitment.ended.PICK_WITHDRAWN_SELF_MENTORED'
      : (ENDED[commitment.endReason ?? ''] ?? 'screen.commitment.ended.other')
  return (
    <Card role="status" className="flex flex-col gap-3">
      <p className="text-label font-semibold">{t(key, { job: commitment.jobTitle })}</p>
      {joined ? (
        <Link to={`/cong-viec/${commitment.jobId}`} className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
          {t('screen.jobPost.detail.openJob')}
        </Link>
      ) : (
        <Link to="/tim-viec" className={cn(buttonVariants({ variant: 'secondary' }), 'w-fit')}>
          {t('screen.jobPost.detail.findOther')}
        </Link>
      )}
    </Card>
  )
}
