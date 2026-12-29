import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useState } from 'react'
import { useNavigate } from 'react-router'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import { useWithdrawJob, type Job } from './jobApi'
import { SelfMentorSwitch } from './SelfMentorSwitch'

/**
 * The header actions of an Open Job: "Chuyển sang tự hướng dẫn" and "Rút tin", the same two on Tổng quan, "Đơn ứng
 * tuyển" and "Tìm người hướng dẫn", so no button moves between tabs. Nothing on a Job that is not Open.
 *
 * @param openBids the Job's open bids as the page read them; `undefined` while they are unknown
 */
export function OpenJobActions({ job, openBids }: { job: Job; openBids: number | undefined }) {
  if (job.state !== 'OPEN') {
    return null
  }
  return (
    <>
      <SelfMentorSwitch job={job} openBids={openBids} />
      <Withdraw job={job} />
    </>
  )
}

/** "Rút tin" (J2): the Job Post returns to Draft, after a confirmation. */
function Withdraw({ job }: { job: Job }) {
  const [open, setOpen] = useState(false)
  const withdraw = useWithdrawJob()
  const toasts = useToasts()
  const navigate = useNavigate()
  const confirm = () =>
    withdraw.mutate(job.id, {
      onSuccess: () => {
        setOpen(false)
        toasts.success(t('screen.job.detail.withdrawn'))
        void navigate(`/cong-viec/${job.id}/sua`)
      },
      onError: (error) => {
        setOpen(false)
        toasts.error(problemMessage(error, { module: 'job' }).text)
      },
    })
  return (
    <>
      <Button type="button" variant="secondary" onClick={() => setOpen(true)}>
        {t('screen.job.detail.withdraw')}
      </Button>
      <Dialog.Root open={open} onOpenChange={setOpen}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.job.detail.withdrawTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">{t('screen.job.detail.withdrawBody')}</Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.job.detail.withdrawCancel')}</Dialog.Close>
              <Button type="button" onClick={confirm} disabled={withdraw.isPending}>
                {t(withdraw.isPending ? 'screen.job.detail.withdrawing' : 'screen.job.detail.withdrawConfirm')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
}
