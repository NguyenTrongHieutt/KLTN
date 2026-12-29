import { Dialog } from '@base-ui/react/dialog'
import { X } from 'lucide-react'
import { useRef, useSyncExternalStore } from 'react'
import { useLocation } from 'react-router'
import { buttonVariants } from '@/components/ui/button-variants'
import { t } from '@/i18n/t'
import { cn } from '@/lib/utils'
import { signInUrl } from './api'
import { sessionExpiry } from './sessionExpiry'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * "Phiên đăng nhập đã hết" (UX-DR26, frame CHUNG-het-phien): shown when a command answers 401. The
 * screen behind it keeps its input; "Đăng nhập lại" goes through GitHub and back to this route, or to
 * PUB-6 from the Admin shell.
 */
export function SessionExpiredDialog() {
  const open = useSyncExternalStore(sessionExpiry.subscribe, sessionExpiry.isExpired, () => false)
  const location = useLocation()
  const titleRef = useRef<HTMLHeadingElement>(null)

  return (
    <Dialog.Root open={open} onOpenChange={(next) => !next && sessionExpiry.dismiss()}>
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup size="sm" initialFocus={titleRef}>
          <div className="flex items-start justify-between gap-4">
            <Dialog.Title ref={titleRef} tabIndex={-1} className="text-h2 focus:outline-none">
              {t('screen.shared.sessionExpired.title')}
            </Dialog.Title>
            <Dialog.Close
              aria-label={t('screen.shared.sessionExpired.close')}
              className={cn(buttonVariants({ variant: 'ghost', size: 'compact' }), 'min-w-tap-min px-2 md:min-w-0')}
            >
              <X aria-hidden="true" />
            </Dialog.Close>
          </div>
          <Dialog.Description className="text-body-sm">{t('screen.shared.sessionExpired.body')}</Dialog.Description>
          <div className="flex justify-end">
            <a
              href={
                location.pathname.startsWith('/quan-tri')
                  ? '/quan-tri/dang-nhap'
                  : signInUrl(location.pathname + location.search)
              }
              className={buttonVariants()}
            >
              {t('screen.shared.sessionExpired.signIn')}
            </a>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
