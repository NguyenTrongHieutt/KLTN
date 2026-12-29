import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { TestTag } from '@/components/TestTag'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { CapacityBanners } from '@/features/job/CapacityBanners'
import { useMentorCapacity } from '@/features/job/jobPostApi'
import { t } from '@/i18n/t'
import { formatVnd } from '@/lib/money'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { useMyApplications, useWithdrawApplication, type Application } from './applicationApi'
import { bidStateText } from './bidText'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'

/**
 * MEN-3's bid action (FR-13, UX-DR98): "Chào giá làm người hướng dẫn" opens FND-1, or the Mentor Job limit's plain
 * reason stands in its place; after a bid, the user's bid state with "Xem" (FND-1 with the sent bid) and, while it
 * can still be withdrawn, "Rút" behind a confirmation. No Team and no free Student is asked for (Story 21.2).
 */
export function BidPanel({ postId }: { postId: string }) {
  const mine = useMyApplications()
  const capacity = useMentorCapacity()
  // A failed read of the user's own bids shows as such, never as "Chào giá" to someone who already sent one.
  if (mine.isPending || mine.isLoadingError) {
    return (
      <RegionState query={mine} skeleton={<Skeleton className="h-32 w-full" />}>
        {null}
      </RegionState>
    )
  }
  const existing = mine.data?.find((application) => application.jobId === postId)
  if (existing) {
    return <BidState application={existing} />
  }
  const atLimit = capacity.data?.reasons.includes('MENTOR_JOB_LIMIT') ?? false
  return (
    <Card as="section" aria-labelledby="bid-heading" className="flex flex-col gap-3">
      <h2 id="bid-heading" className="text-h3">
        {t('screen.matching.apply.heading')}
      </h2>
      {atLimit ? (
        <CapacityBanners capacity={capacity.data} />
      ) : (
        <>
          <p className="text-body-sm text-muted-foreground">{t('screen.matching.apply.lead')}</p>
          <Link to={`/tim-viec/${postId}/chao-gia`} className={cn(buttonVariants(), 'w-fit')}>
            {t('screen.matching.apply.heading')}
          </Link>
        </>
      )}
    </Card>
  )
}

/** The user's bid on MEN-3, with "Xem" and, before selection, "Rút". */
function BidState({ application }: { application: Application }) {
  return (
    <Card as="section" aria-labelledby="bid-heading" className="flex flex-col gap-2">
      <h2 id="bid-heading" className="text-h3">
        {t('screen.matching.applied.readTitle')}
      </h2>
      <p role="status" className="text-label font-semibold">
        {bidStateText(application)}
      </p>
      <p className="text-body-sm">
        {formatVnd(application.priceVnd)}{' '}
        <TestTag />
        {' · '}
        {t('screen.matching.days', { n: application.timelineDays })}
      </p>
      <div className="flex flex-wrap items-center gap-3">
        <Link to={`/tim-viec/${application.jobId}/chao-gia`} className={buttonVariants({ variant: 'secondary' })}>
          {t('screen.matching.applied.view')}
        </Link>
        <WithdrawBid application={application} />
      </div>
    </Card>
  )
}

/** "Rút" behind a confirmation while the bid can still be withdrawn, on MEN-3 and on the sent bid (FND-1). */
export function WithdrawBid({ application }: { application: Application }) {
  const [confirming, setConfirming] = useState(false)
  const withdraw = useWithdrawApplication()
  const toasts = useToasts()
  const confirm = () =>
    withdraw.mutate(application.id, {
      onSuccess: () => {
        setConfirming(false)
        toasts.success(t('screen.matching.applied.withdrawn'))
      },
      onError: (error) => {
        setConfirming(false)
        toasts.error(problemMessage(error, { module: 'matching' }).text)
      },
    })
  const withdrawable = application.status === 'SUBMITTED' || application.status === 'ON_HOLD'
  // The dialog stays mounted once the bid is withdrawn, so the withdrawal's own messages still arrive.
  return (
    <>
      {withdrawable && (
        <Button type="button" variant="secondary" onClick={() => setConfirming(true)}>
          {t('screen.matching.applied.withdraw')}
        </Button>
      )}
      <Dialog.Root open={confirming} onOpenChange={setConfirming}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="text-h2">{t('screen.matching.applied.withdrawTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
              >
                <X aria-hidden="true" />
              </Dialog.Close>
            </div>
            <Dialog.Description className="text-body-sm">{t('screen.matching.applied.withdrawBody')}</Dialog.Description>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.matching.applied.keep')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirm} disabled={withdraw.isPending}>
                {t('screen.matching.applied.withdraw')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </>
  )
}
