import { Dialog } from '@base-ui/react/dialog'
import type { ComponentProps } from 'react'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * The Confirmation dialog (DESIGN.md): the action's effect in a sentence, "Quay lại", and the
 * action itself, which waits for the server.
 */
export function ConfirmDialog({
  open,
  title,
  body,
  confirmLabel,
  destructive = false,
  pending,
  locked = false,
  finalFocus,
  onConfirm,
  onClose,
}: {
  open: boolean
  title: string
  body: string
  confirmLabel: string
  destructive?: boolean
  pending: boolean
  /**
   * The command is out and cannot be taken back: the dialog stays, and "Quay lại" says so. It is marked disabled and
   * does nothing, yet keeps the focus it can take: with both buttons natively disabled the dialog would hold nothing
   * to focus, and the keyboard would walk out of it into the page behind.
   */
  locked?: boolean
  /** Where the focus goes as the dialog closes, when its opener may be gone by then (Base UI's `finalFocus`). */
  finalFocus?: ComponentProps<typeof Dialog.Popup>['finalFocus']
  onConfirm: () => void
  onClose: () => void
}) {
  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && !locked && onClose()}>
      <Dialog.Portal>
        <DialogBackdrop className="z-[60]" />
        <DialogPopup size="sm" className="z-[70]" finalFocus={finalFocus}>
          <Dialog.Title className="text-h2 wrap-anywhere">{title}</Dialog.Title>
          <Dialog.Description className="text-body-sm wrap-anywhere">{body}</Dialog.Description>
          <div className="flex flex-wrap justify-between gap-3">
            <Dialog.Close aria-disabled={locked || undefined} render={<Button type="button" variant="secondary" />}>
              {t('screen.shared.back')}
            </Dialog.Close>
            <Button type="button" variant={destructive ? 'destructive' : 'primary'} disabled={pending} onClick={onConfirm}>
              {confirmLabel}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
