import { Dialog } from '@base-ui/react/dialog'
import { ExternalLink, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import { GITHUB_NOTICE_VERSION, leaveForGitHub, useStartGitHubLink } from './githubApi'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'

/**
 * N-24 (FR-80, NFR-9, UX-DR94), shown before the browser leaves for GitHub, from ACC-2's GitHub row and
 * from the GitHub gate: what vibefix receives from GitHub and what the link holds, with the notice's
 * version. Since version 1.1 (R31) it says that vibefix now keeps no GitHub access and revokes it right after
 * linking, and that anyone who linked earlier can remove vibefix on GitHub under Settings › Applications.
 * Going ahead records the version, then opens GitHub's page in this tab.
 */
export function GitHubNoticeDialog({
  open,
  onOpenChange,
  returnTo,
  beforeLeaving,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  returnTo?: string
  /** Runs once the link has started, just before the browser leaves: the gate keeps its draft here. */
  beforeLeaving?: () => void | boolean | Promise<void | boolean>
}) {
  const start = useStartGitHubLink()
  const error = start.isError ? problemMessage(start.error, { module: 'identity' }).text : undefined
  return (
    <Dialog.Root
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          start.reset()
        }
        onOpenChange(next)
      }}
    >
      <Dialog.Portal>
        <DialogBackdrop />
        <DialogPopup size="lg" tone="primary">
          <div className="flex items-start justify-between gap-3">
            <Dialog.Title className="text-h2">{t('notice.github.title')}</Dialog.Title>
            <Dialog.Close
              aria-label={t('notice.github.cancel')}
              className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
            >
              <X aria-hidden="true" className="size-5" />
            </Dialog.Close>
          </div>
          <Dialog.Description render={<div />} className="flex flex-col gap-2 text-body-sm">
            <p>{t('notice.github.body')}</p>
            <p>{t('notice.github.emails')}</p>
            <p>{t('notice.github.repository')}</p>
            <p>{t('notice.github.revokeYourself')}</p>
          </Dialog.Description>
          <p className="text-caption text-muted-foreground">
            {t('notice.github.versionLine', { version: GITHUB_NOTICE_VERSION })}
          </p>
          {error && (
            <p role="alert" className="text-body-sm text-destructive">
              {error}
            </p>
          )}
          <div className="flex flex-wrap justify-between gap-3">
            <Dialog.Close render={<Button variant="secondary" />}>{t('notice.github.cancel')}</Dialog.Close>
            <Button
              type="button"
              disabled={start.isPending || start.isSuccess}
              onClick={() =>
                start.mutate(
                  { returnTo },
                  {
                    onSuccess: async (started) => {
                      // A page that must save its input first answers `false` when it could not, and the browser stays.
                      if ((await beforeLeaving?.()) === false) {
                        start.reset()
                        return
                      }
                      leaveForGitHub(started.authorizationUrl)
                    },
                  },
                )
              }
            >
              {start.isPending || start.isSuccess
                ? t('screen.verification.github.opening')
                : t('notice.github.button')}
              {!start.isPending && !start.isSuccess && <ExternalLink aria-hidden="true" className="size-4" />}
            </Button>
          </div>
        </DialogPopup>
      </Dialog.Portal>
    </Dialog.Root>
  )
}
