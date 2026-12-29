import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { useWithdrawCrewApplication, type CrewApplication } from './crewApplicationApi'
import { crewApplicationStateText } from './crewText'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * The applicant's state (UX-DR103): "Đã gửi · chờ người hướng dẫn xem · hết hạn ngày {date}" with "Xem" (FND-2) and
 * "Rút" behind a confirmation while the application is pending, wherever it shows (MEN-3 while the Job is listed or
 * after it left the listing, and FND-2); an application that ended shows only why. A Self-mentored Job's application
 * is read by the Customer, so `selfMentored` words it so.
 */
export function CrewApplicationState({
  application,
  view = true,
  selfMentored = false,
}: {
  application: CrewApplication
  view?: boolean
  selfMentored?: boolean
}) {
  const [confirming, setConfirming] = useState(false)
  const withdraw = useWithdrawCrewApplication()
  const toasts = useToasts()
  const confirm = () =>
    withdraw.mutate(application.id, {
      onSuccess: () => {
        setConfirming(false)
        toasts.success(t('screen.crewApply.withdrawn'))
      },
      onError: (error) => {
        setConfirming(false)
        toasts.error(problemMessage(error, { module: 'matching' }).text)
      },
    })
  return (
    <div className="flex flex-col gap-2">
      <p role="status" className="text-label font-semibold">
        {crewApplicationStateText(application, selfMentored)}
      </p>
      {application.status === 'PENDING' && (
        <div className="flex flex-wrap items-center gap-3">
          {view && (
            <Link to={`/tim-viec/${application.jobId}/xin-vao-nhom`} className={buttonVariants({ variant: 'secondary' })}>
              {t('screen.crewApply.view')}
            </Link>
          )}
          <Button type="button" variant="secondary" onClick={() => setConfirming(true)}>
            {t('screen.crewApply.withdraw')}
          </Button>
        </div>
      )}
      <Dialog.Root open={confirming} onOpenChange={setConfirming}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.crewApply.withdrawTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
              >
                <X aria-hidden="true" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">
              {t(selfMentored ? 'screen.crewApply.withdrawBodySelfMentored' : 'screen.crewApply.withdrawBody')}
            </Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.crewApply.keep')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirm} disabled={withdraw.isPending}>
                {t('screen.crewApply.withdraw')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </div>
  )
}
