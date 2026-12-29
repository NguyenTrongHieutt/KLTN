import { Dialog } from '@base-ui/react/dialog'
import { Eye } from 'lucide-react'
import { useId, useState, type FormEvent } from 'react'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { inputClass } from '@/components/formField-props'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { ClampedText } from '@/components/ui/clamped-text'
import { EmptyState } from '@/components/ui/empty-state'
import { t, type MessageKey } from '@/i18n/t'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { AbuseReportsPanel } from './AbuseReportsPanel'
import { useHideContent, useModerationItems, type ContentKind, type ModerationItem } from './adminModerationApi'
import { chipClass } from './listStyles'
import { PanelTabs } from './PanelTabs'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'

const KINDS: ContentKind[] = ['PRODUCT', 'JOB_POST', 'RATING']

type Tab = ContentKind | 'REPORTS'

const TABS: Tab[] = [...KINDS, 'REPORTS']

/**
 * ADM-6 (`/quan-tri/kiem-duyet`, FR-60, FR-69, UX-DR16): per kind, the newest visible or hidden items with
 * their author, and "Ẩn" with the reason the author reads. Hiding never deletes, and running Jobs continue.
 * The "Báo cáo vi phạm" tab holds the Abuse Report queue (Story 16.1).
 */
export function AdminModerationPage() {
  usePageTitle(t('screen.admin.moderation.title'))
  const [tab, setTab] = useState<Tab>('PRODUCT')

  return (
    <div className="flex flex-col gap-6 px-gutter-mobile py-section-gap md:px-gutter-desktop">
      <PageHeading>{t('screen.admin.moderation.heading')}</PageHeading>
      <PanelTabs
        label={t('screen.admin.moderation.kinds')}
        items={TABS.map((option) => ({ value: option, label: t(`screen.admin.moderation.kind.${option}` as MessageKey) }))}
        value={tab}
        onChange={setTab}
        panelClassName="flex min-w-0 flex-col gap-6"
      >
        {tab === 'REPORTS' ? <AbuseReportsPanel /> : <ModerationList key={tab} kind={tab} />}
      </PanelTabs>
    </div>
  )
}

/** One FR-60 kind's newest visible or hidden items, and "Ẩn". */
function ModerationList({ kind }: { kind: ContentKind }) {
  const [hidden, setHidden] = useState(false)
  const items = useModerationItems(kind, hidden)
  const [hiding, setHiding] = useState<ModerationItem>()

  return (
    <>
      <div role="group" aria-label={t('screen.admin.moderation.show')} className="flex flex-wrap gap-2">
        {[false, true].map((option) => (
          <button
            key={String(option)}
            type="button"
            aria-pressed={hidden === option}
            onClick={() => setHidden(option)}
            className={chipClass(hidden === option)}
          >
            {t(option ? 'screen.admin.moderation.hidden' : 'screen.admin.moderation.visible')}
          </button>
        ))}
      </div>
      <RegionState query={items} skeleton={<Skeleton className="h-64 w-full" />}>
        {items.data &&
          (items.data.length === 0 ? (
            <EmptyState compact icon={Eye} title={t('screen.admin.moderation.empty')} />
          ) : (
            <Card as="ul" padding="none"
              aria-label={t('screen.admin.moderation.listLabel')}
              className="flex flex-col divide-y divide-border overflow-hidden"
            >
              {items.data.map((item) => (
                <li key={item.id} className="flex flex-wrap items-start justify-between gap-3 p-4 text-body-sm">
                  <div className="flex min-w-0 flex-[1_1_15rem] flex-col gap-1">
                    <span className="text-label font-semibold wrap-anywhere">{item.title}</span>
                    {item.excerpt && (
                      <ClampedText lines={3} className="text-muted-foreground">
                        {item.excerpt}
                      </ClampedText>
                    )}
                    <span className="text-caption text-muted-foreground">
                      {[item.authorName, formatDayMonthTime(item.createdAt)].filter(Boolean).join(' · ')}
                    </span>
                    {item.hiddenReason && (
                      <span className="text-caption text-destructive wrap-anywhere">
                        {t('screen.admin.moderation.hiddenBecause', { reason: item.hiddenReason })}
                      </span>
                    )}
                  </div>
                  {!item.hiddenAt && (
                    <Button type="button" variant="secondary" size="compact" onClick={() => setHiding(item)}>
                      {t('screen.admin.moderation.hide')}
                    </Button>
                  )}
                </li>
              ))}
            </Card>
          ))}
      </RegionState>
      {/* Mounted only while open: a reason typed for one item is not there for the next. */}
      {hiding && <HideDialog key={hiding.id} kind={kind} item={hiding} onClose={() => setHiding(undefined)} />}
    </>
  )
}

function HideDialog({ kind, item, onClose }: { kind: ContentKind; item: ModerationItem; onClose: () => void }) {
  const toasts = useToasts()
  const hide = useHideContent(kind)
  const [reason, setReason] = useState('')
  const [error, setError] = useState<string>()
  const reasonId = useId()

  function submit(event: FormEvent) {
    event.preventDefault()
    if (reason.trim() === '') {
      return
    }
    hide.mutate(
      { contentId: item.id, reason: reason.trim() },
      {
        onSuccess: () => {
          toasts.success(t('screen.admin.moderation.done'))
          onClose()
        },
        onError: (failure) => setError(problemMessage(failure, { module: 'admin' }).text),
      },
    )
  }

  return (
    // Not closed while the request runs: its outcome is told by callbacks that an unmounted dialog never gets.
    <Dialog.Root open onOpenChange={(next) => !next && !hide.isPending && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup>
          <form onSubmit={submit} className="flex flex-col gap-4">
            <Dialog.Title className="text-h2 wrap-anywhere">
              {t('screen.admin.moderation.ask', { title: item.title })}
            </Dialog.Title>
            <p className="text-body-sm">{t(`screen.admin.moderation.effects.${kind}` as MessageKey)}</p>
            <label htmlFor={reasonId} className="text-label">
              {t('screen.admin.moderation.reason')}
            </label>
            <textarea
              id={reasonId}
              value={reason}
              maxLength={500}
              required
              onChange={(event) => setReason(event.target.value)}
              className={cn(inputClass, 'min-h-24')}
            />
            {error && (
              <p role="alert" className="text-body-sm text-destructive">
                {error}
              </p>
            )}
            <div className="flex flex-wrap justify-end gap-2">
              <Dialog.Close disabled={hide.isPending} render={<Button type="button" variant="secondary" />}>
                {t('screen.admin.moderation.back')}
              </Dialog.Close>
              <Button type="submit" variant="destructive" disabled={hide.isPending || reason.trim() === ''}>
                {t('screen.admin.moderation.hide')}
              </Button>
            </div>
          </form>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
