import { Dialog } from '@base-ui/react/dialog'
import { TriangleAlert, X } from 'lucide-react'
import { useId, useState } from 'react'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import { MAX_LEFT_NOTE, useLeaveJob, type CrewMe } from './crewApi'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * "Rời công việc" on a member's JOB-1 (FR-82, UX-DR104): the Leave dialog with N-28, in the words of this Job: a Job
 * with no code has no repository to speak of, and the split sentence names the Milestones the member stays a party of,
 * or with none only their post-Job duties (R9). The optional reason follows, marked as read by the Mentor alone. It
 * takes effect at once and cannot be undone. In a Self-mentored Job the Customer is the Mentor: the dialog says the
 * Customer reads the reason, and is told the member's name with the username (B-16, AD-47 exception 12 c). There a
 * member who leaves before a Held Milestone is accepted has no part of its money (R72): the dialog warns of it in its
 * own block, by an icon and words as well as colour, inside the description a screen reader reads with the title.
 */
export function LeaveJob({ me }: { me: CrewMe }) {
  const [open, setOpen] = useState(false)
  return (
    <>
      <Button type="button" variant="secondary" className="w-fit" onClick={() => setOpen(true)}>
        {t('screen.crew.leave.action')}
      </Button>
      {open && <LeaveDialog me={me} onClose={() => setOpen(false)} />}
    </>
  )
}

function LeaveDialog({ me, onClose }: { me: CrewMe; onClose: () => void }) {
  const ids = useId()
  const toasts = useToasts()
  const leave = useLeaveJob(me.jobId)
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()
  const reasonHint = t(me.selfMentored ? 'screen.crew.leave.reasonHintSelfMentored' : 'screen.crew.leave.reasonHint')
  const confirm = () => {
    setError(undefined)
    leave.mutate(reason, {
      onSuccess: () => {
        toasts.success(t('screen.crew.leave.done'))
        onClose()
      },
      onError: (failure) =>
        setError(problemMessage(failure, { module: 'job', operation: t('screen.crew.leave.busyOperation') }).text),
    })
  }
  return (
    <Dialog.Root open onOpenChange={(next) => !next && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup>
          <div className="flex items-start justify-between gap-3">
            <Dialog.Title className="min-w-0 text-h2 wrap-anywhere">
              {t('screen.crew.leave.title', { job: me.title })}
            </Dialog.Title>
            <Dialog.Close
              aria-label={t('screen.shared.close')}
              className="inline-flex min-h-tap-min min-w-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:min-h-control-compact md:min-w-control-compact"
            >
              <X aria-hidden="true" className="size-5" />
            </Dialog.Close>
          </div>
          <Dialog.Description className="flex flex-col gap-3 text-body-sm">
            <span>{notice(me)}</span>
            {me.forfeitMilestones.length > 0 && (
              <span className="flex gap-3 rounded-md border-l-4 border-warning bg-warning-soft p-4">
                <TriangleAlert aria-hidden="true" className="mt-0.5 size-5 shrink-0 text-warning" />
                <span className="wrap-anywhere">{t('screen.crew.leave.forfeit', { n: me.forfeitMilestones.join(', ') })}</span>
              </span>
            )}
          </Dialog.Description>
          <FormField
            id={`${ids}-reason`}
            label={t('screen.crew.leave.reason')}
            helper={reasonHint}
          >
            <textarea
              {...fieldProps(`${ids}-reason`, undefined, reasonHint)}
              rows={3}
              maxLength={MAX_LEFT_NOTE}
              value={reason}
              onChange={(event) => setReason(event.target.value)}
              className={inputClass}
            />
          </FormField>
          {error && (
            <p role="alert" className="text-body-sm text-destructive">
              {error}
            </p>
          )}
          <div className="flex flex-wrap justify-between gap-3">
            <Dialog.Close render={<Button variant="secondary" />}>{t('screen.crew.leave.back')}</Dialog.Close>
            <Button type="button" variant="destructive" onClick={confirm} disabled={leave.isPending}>
              {t('screen.crew.leave.action')}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}

/** N-28 (FR-82, R3, R9, R15). */
function notice(me: CrewMe): string {
  const sentences = [t(me.codeJob ? 'screen.crew.leave.repository' : 'screen.crew.leave.noRepository')]
  sentences.push(
    me.partyMilestones.length > 0
      ? t('screen.crew.leave.split', { n: me.partyMilestones.join(', ') })
      : t('screen.crew.leave.duties'),
  )
  sentences.push(t(me.selfMentored ? 'screen.crew.leave.customerSelfMentored' : 'screen.crew.leave.customer'))
  return sentences.join(' ')
}
