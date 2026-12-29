import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { z } from 'zod'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { FormField } from '@/components/FormField'
import { fieldProps, inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { buttonVariants } from '@/components/ui/button-variants'
import { t, type MessageKey } from '@/i18n/t'
import { formatDate, formatDayMonthTime, formatTime } from '@/lib/dates'
import { zodFieldErrors } from '@/lib/formErrors'
import { cardSurface } from '@/components/ui/card-surface'
import { cn } from '@/lib/utils'
import { useAdministrators, useCreateAdministrator, type AdministratorRow } from './adminApi'
import { StepUpDialog } from './StepUpDialog'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'
import { StatusBadge, type StatusTone } from '@/components/ui/status-badge'

const schema = z.object({
  displayName: z.string().trim().min(1, 'required').max(100, 'tooLong'),
  email: z.string().trim().min(1, 'required').max(254, 'tooLong').pipe(z.email('email')),
})

const STATUS: Record<string, { label: MessageKey; tone: StatusTone }> = {
  ACTIVE: { label: 'screen.admin.administrators.active', tone: 'done' },
  ENROLLING: { label: 'screen.admin.administrators.enrolling', tone: 'waiting' },
  EXPIRED: { label: 'screen.admin.administrators.expired', tone: 'neutral' },
}

/** On a phone each row is a card with no header row in sight, so a stacked cell shows its column's name first. */
const CELL_LABEL = 'max-md:before:mr-2 max-md:before:text-caption max-md:before:text-muted-foreground max-md:before:content-[attr(data-label)]'

/**
 * ADM-11 (`/quan-tri/quan-tri-vien`, FR-2, SG-10): the Administrators with their two-factor state and
 * last sign-in, and "Tạo quản trị viên": the form, the confirmation of what will happen, then the
 * Step-up dialog. Every Administrator is alerted, and the new one gets the enrolment link by email.
 */
export function AdministratorsPage() {
  usePageTitle(t('screen.admin.administrators.title'))
  const administrators = useAdministrators()

  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.administrators.heading')}</PageHeading>
      <div className="flex flex-wrap items-start gap-6">
        {/* Below the width its one-line rows need, the form stands under the table instead of squeezing it. */}
        <div className="min-w-0 flex-[999_1_760px]">
          <RegionState query={administrators} skeleton={<Skeleton className="h-40 w-full" />}>
            <AdministratorTable rows={administrators.data ?? []} />
          </RegionState>
        </div>
        <aside className="max-w-reading-max flex-[1_1_300px]">
          <CreateAdministrator />
        </aside>
      </div>
    </div>
  )
}

function AdministratorTable({ rows }: { rows: AdministratorRow[] }) {
  return (
    <Card padding="none" className="relative overflow-x-auto">
      <table className="w-full text-left text-body-sm max-md:block" aria-label={t('screen.admin.administrators.listLabel')}>
        <thead className="border-b border-border bg-muted text-caption text-muted-foreground max-md:sr-only">
          <tr>
            <th className="px-4 py-2 font-semibold whitespace-nowrap">{t('screen.admin.administrators.name')}</th>
            <th className="px-4 py-2 font-semibold whitespace-nowrap">{t('screen.admin.administrators.email')}</th>
            <th className="px-4 py-2 font-semibold whitespace-nowrap">{t('screen.admin.administrators.twoFactor')}</th>
            <th className="px-4 py-2 font-semibold whitespace-nowrap">{t('screen.admin.administrators.createdOn')}</th>
            <th className="px-4 py-2 font-semibold whitespace-nowrap">{t('screen.admin.administrators.lastSignIn')}</th>
          </tr>
        </thead>
        <tbody className="divide-y divide-border max-md:block">
          {rows.map((row) => {
            const status = STATUS[row.status] ?? STATUS.EXPIRED
            return (
              <tr key={row.id} className="max-md:flex max-md:flex-col max-md:gap-1 max-md:p-4">
                <td className="px-4 py-3 font-semibold wrap-anywhere max-md:p-0 md:min-w-48 md:max-w-[14rem]">
                  {row.you ? t('screen.admin.administrators.you', { name: row.displayName }) : row.displayName}
                </td>
                <td className="px-4 py-3 wrap-anywhere max-md:p-0 md:min-w-48 md:max-w-[16rem]">{row.email}</td>
                <td data-label={t('screen.admin.administrators.twoFactor')} className={cn('px-4 py-3 max-md:p-0', CELL_LABEL)}>
                  <StatusBadge tone={status.tone}>{t(status.label)}</StatusBadge>
                </td>
                <td data-label={t('screen.admin.administrators.createdOn')} className={cn('px-4 py-3 whitespace-nowrap max-md:p-0', CELL_LABEL)}>
                  {formatDate(row.createdAt)}
                </td>
                <td data-label={t('screen.admin.administrators.lastSignIn')} className={cn('px-4 py-3 whitespace-nowrap max-md:p-0', CELL_LABEL)}>
                  {row.lockedUntil ? (
                    <StatusBadge tone="problem">
                      {t('screen.admin.administrators.lockedUntil', { time: formatTime(row.lockedUntil) })}
                    </StatusBadge>
                  ) : row.signedInAt ? (
                    formatDayMonthTime(row.signedInAt)
                  ) : (
                    t('screen.admin.administrators.neverSignedIn')
                  )}
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </Card>
  )
}

type Step = 'form' | 'confirm' | 'stepUp'

function CreateAdministrator() {
  const [values, setValues] = useState({ displayName: '', email: '' })
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [step, setStep] = useState<Step>('form')
  const create = useCreateAdministrator()
  const toasts = useToasts()

  function review(event: FormEvent) {
    event.preventDefault()
    const result = schema.safeParse(values)
    if (!result.success) {
      setErrors(zodFieldErrors(result.error))
      return
    }
    setErrors({})
    setValues(result.data)
    setStep('confirm')
  }

  return (
    <>
      <form noValidate onSubmit={review} className={cn('flex flex-col gap-3 p-4 md:p-5', cardSurface)}>
        <h2 className="text-h3">{t('screen.admin.administrators.formHeading')}</h2>
        <FormField id="newDisplayName" label={t('screen.admin.administrators.displayName')} error={errors.displayName}>
          <input
            {...fieldProps('newDisplayName', errors.displayName)}
            className={inputClass}
            placeholder={t('screen.admin.administrators.displayNamePlaceholder')}
            maxLength={100}
            value={values.displayName}
            onChange={(event) => setValues({ ...values, displayName: event.target.value })}
          />
        </FormField>
        <FormField
          id="newEmail"
          label={t('screen.admin.administrators.workEmail')}
          helper={t('screen.admin.administrators.workEmailHelper')}
          error={errors.email}
        >
          <input
            {...fieldProps('newEmail', errors.email, t('screen.admin.administrators.workEmailHelper'))}
            type="email"
            className={inputClass}
            placeholder="ten@vibefix.vn"
            value={values.email}
            onChange={(event) => setValues({ ...values, email: event.target.value })}
          />
        </FormField>
        <Alert tone="warning">
          <p>{t('screen.admin.administrators.notice')}</p>
        </Alert>
        <Button type="submit">{t('screen.admin.administrators.create')}</Button>
      </form>
      <Dialog.Root open={step === 'confirm'} onOpenChange={(open) => !open && setStep('form')}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup>
            <div className="flex items-start justify-between gap-4">
              <Dialog.Title className="text-h2">{t('screen.admin.administrators.confirmTitle')}</Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.admin.administrators.close')}
                className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
              >
                <X aria-hidden="true" />
              </Dialog.Close>
            </div>
            <dl className="flex flex-col gap-2 text-body-sm">
              <div>
                <dt className="text-label">{t('screen.admin.administrators.confirmName')}</dt>
                <dd>{values.displayName}</dd>
              </div>
              <div>
                <dt className="text-label">{t('screen.admin.administrators.email')}</dt>
                <dd>{values.email}</dd>
                <dd className="text-caption text-muted-foreground">{t('screen.admin.administrators.confirmEmailHelper')}</dd>
              </div>
            </dl>
            <div className="flex flex-col gap-1">
              <p className="text-label font-semibold">{t('screen.admin.administrators.whatHappens')}</p>
              <ul className="list-disc pl-5 text-body-sm">
                <li>{t('screen.admin.administrators.happens1')}</li>
                <li>{t('screen.admin.administrators.happens2')}</li>
                <li>{t('screen.admin.administrators.happens3')}</li>
              </ul>
            </div>
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.admin.administrators.cancel')}</Dialog.Close>
              <Button onClick={() => setStep('stepUp')}>{t('screen.admin.administrators.continue')}</Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
      <StepUpDialog
        open={step === 'stepUp'}
        onOpenChange={(open) => !open && setStep('confirm')}
        confirmLabel={t('screen.admin.administrators.create')}
        pending={create.isPending}
        summary={
          <p className="text-body-sm font-semibold wrap-anywhere">
            {t('screen.admin.administrators.createSummary', { email: values.email })}
          </p>
        }
        onConfirm={(code, refused) =>
          create.mutate(
            { ...values, stepUpCode: code },
            {
              onSuccess: () => {
                toasts.success(t('screen.admin.administrators.createdToast', { email: values.email }))
                setValues({ displayName: '', email: '' })
                setStep('form')
              },
              onError: refused,
            },
          )
        }
      />
    </>
  )
}
