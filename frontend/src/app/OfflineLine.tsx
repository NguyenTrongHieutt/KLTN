import { t } from '@/i18n/t'

/** The quiet line under a signed-in shell's top bar while the polls do not reach the server (UX-DR26). */
export function OfflineLine() {
  return (
    <p role="status" className="border-b border-border bg-muted px-gutter-mobile py-1 text-center text-caption text-muted-foreground">
      {t('state.offline')}
    </p>
  )
}
