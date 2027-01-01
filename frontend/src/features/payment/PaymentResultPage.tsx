import { CircleCheck, CircleX, LoaderCircle, TriangleAlert } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { useJobRole } from '@/features/job/jobRoleApi'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime, formatTime } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { isNotFound } from '@/lib/problemMessage'
import { FAST_POLL_FOR_MS, usePaymentOrder, type PaymentOrder } from './paymentApi'
import { RefundLine } from './RefundLine'
import { TestTag } from '@/components/TestTag'
import { TestModeBanner } from './TestModeBanner'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'
import { DescriptionList } from '@/components/ui/description-list'

/**
 * CUS-9 (`/thanh-toan/{paymentOrderId}`, AD-14, UX-DR25): VNPay's return URL. It only displays the
 * order's status read from the server, polling every 2 s for 2 minutes and then every 15 s, until the
 * order is final; nothing here changes state. An order stays open past its 15 minutes while the
 * platform asks VNPay whether it was paid, and the page then says so instead of naming a time that
 * has passed.
 */
export function PaymentResultPage() {
  const { paymentOrderId } = useParams()
  usePageTitle(t('screen.payment.result.title'))
  if (!paymentOrderId) {
    return <NotFoundScreen />
  }
  return <Result paymentOrderId={paymentOrderId} />
}

function Result({ paymentOrderId }: { paymentOrderId: string }) {
  const [startedAt] = useState(() => Date.now())
  const [slow, setSlow] = useState(false)
  const order = usePaymentOrder(paymentOrderId, startedAt)
  useEffect(() => {
    const timer = window.setTimeout(() => setSlow(true), FAST_POLL_FOR_MS)
    return () => window.clearTimeout(timer)
  }, [])
  if (order.isError && isNotFound(order.error)) {
    return <NotFoundScreen />
  }
  return (
    <Page width="focused">
      <TestModeBanner />
      <RegionState query={order} skeleton={<Skeleton className="h-64 w-full" />}>
        {order.data && <Outcome order={order.data} slow={slow} />}
      </RegionState>
    </Page>
  )
}

const OUTCOME: Record<string, { title: MessageKey; body: MessageKey; tone: 'ok' | 'bad' | 'warn' }> = {
  PAID: { title: 'screen.payment.result.paid', body: 'screen.payment.result.paidBody', tone: 'ok' },
  FAILED: { title: 'screen.payment.result.failed', body: 'screen.payment.result.failedBody', tone: 'bad' },
  EXPIRED: { title: 'screen.payment.result.expired', body: 'screen.payment.result.expiredBody', tone: 'bad' },
  VOIDED: { title: 'screen.payment.result.voided', body: 'screen.payment.result.voidedBody', tone: 'warn' },
  UNAPPLIED: { title: 'screen.payment.result.unapplied', body: 'screen.payment.result.unappliedBody', tone: 'warn' },
}

/** Whether the moment has come; the page draws again when it does. */
function usePassed(moment: string): boolean {
  const [passed, setPassed] = useState(() => Date.parse(moment) <= Date.now())
  useEffect(() => {
    const timer = window.setTimeout(() => setPassed(true), Math.max(0, Date.parse(moment) - Date.now()))
    return () => window.clearTimeout(timer)
  }, [moment])
  return passed
}

function Outcome({ order, slow }: { order: PaymentOrder; slow: boolean }) {
  const outcome = OUTCOME[order.status]
  const pastItsTime = usePassed(order.expiresAt)
  // A Self-mentored Job has no Mentor to tell, so the paid line waits for the reader's role.
  const role = useJobRole(order.status === 'PAID' ? order.jobId : undefined)
  const body = role.data?.role === 'CUSTOMER_MENTOR' ? 'screen.payment.result.paidBodySelfMentored' : outcome?.body
  return (
    <>
      <Card as="section" padding="none" aria-live="polite" className="flex flex-col items-center gap-3 text-center px-4 py-10">
        {outcome === undefined ? (
          <LoaderCircle aria-hidden="true" className="size-12 animate-spin text-primary" />
        ) : outcome.tone === 'ok' ? (
          <CircleCheck aria-hidden="true" className="size-12 text-success" />
        ) : outcome.tone === 'bad' ? (
          <CircleX aria-hidden="true" className="size-12 text-destructive" />
        ) : (
          <TriangleAlert aria-hidden="true" className="size-12 text-warning" />
        )}
        <PageHeading>{t(outcome?.title ?? 'screen.payment.result.pending')}</PageHeading>
        <p className="text-h3">
          {formatVnd(order.amountVnd)} <TestTag />
        </p>
        <p className="text-body-sm text-muted-foreground">
          {body === undefined
            ? pastItsTime
              ? t('screen.payment.result.checking')
              : slow
                ? t('screen.payment.result.slow', { time: formatTime(order.expiresAt) })
                : t('screen.payment.result.pendingBody')
            : role.isLoading
              ? null
              : t(body, { n: order.number })}
        </p>
        {order.refund && (
          <div className="w-full rounded-md bg-muted p-3 text-left">
            <RefundLine refund={order.refund} reason />
          </div>
        )}
        <DescriptionList
          className="mt-2 w-full border-t border-border pt-4 text-left text-body-sm"
          items={[
            { term: t('screen.payment.result.job'), value: order.jobTitle },
            { term: t('screen.payment.result.item'), value: t('screen.payment.result.itemValue', { n: order.number }) },
            {
              term: t('screen.payment.result.reference'),
              value: <span className="font-mono break-all">{order.reference}</span>,
            },
            { term: t('screen.payment.result.time'), value: formatDayMonthTime(order.createdAt) },
          ]}
        />
      </Card>
      <Link to={`/cong-viec/${order.jobId}/thanh-toan`} className={buttonVariants({ variant: 'secondary', className: 'self-center' })}>
        {t('screen.payment.result.backToJob')}
      </Link>
    </>
  )
}
