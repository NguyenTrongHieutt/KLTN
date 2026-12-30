import { Dialog } from '@base-ui/react/dialog'
import { ExternalLink, X } from 'lucide-react'
import { useId, useState } from 'react'
import { useNavigate } from 'react-router'
import { useToasts } from '@/components/toasts'
import { Button } from '@/components/ui/button'
import { useJobs, type JobState } from '@/features/job/jobApi'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import { useDeleteProduct, type Product, type SourceApp } from './productApi'
import { domainOf } from './productText'
import { DialogBackdrop, DialogPopup } from '@/components/ui/dialog'
import { Card } from '@/components/ui/card'

/** The Job states that pin their Product, so the server refuses its deletion (`PRODUCT_HAS_ACTIVE_JOB`). */
const PINNING_STATES: readonly JobState[] = ['SELECTING', 'AGREEMENT', 'STARTING', 'ACTIVE', 'CLOSING']

/** What CUS-2 shows once a Product is gone: its name, and the Source App guidance (R23). */
export interface DeletedProduct {
  name: string
  /** The linked repository's `owner/name`; none for a Product with no linked repository. */
  repository?: string
  sourceApp?: SourceApp
}

/**
 * CUS-4 "Xóa sản phẩm" (FR-7, UX-DR41, R23): a destructive Confirmation dialog lists what is deleted
 * before anything happens; the Product's information, its acknowledgments, and its Source App binding go with
 * it, and the repository on GitHub is not touched. vibefix never uninstalls the Customer's Source App, so the
 * dialog, and CUS-2 after the deletion, tell them to deselect the repository on GitHub, or to uninstall the App
 * when no other live Product uses it, with GitHub's installation settings link; a Product with no Source App (no linked
 * repository, 2026-12-02) shows no such guidance. While its Job pins the Product, the button is disabled and the card
 * says why; the server refuses such a deletion either way.
 */
export function DeleteProduct({ product }: { product: Product }) {
  const [open, setOpen] = useState(false)
  const remove = useDeleteProduct(product.id)
  const toasts = useToasts()
  const navigate = useNavigate()
  const jobs = useJobs()
  const pinned = (jobs.data ?? []).some((job) => job.productId === product.id && PINNING_STATES.includes(job.state))
  const noteId = useId()
  const confirm = () =>
    remove.mutate(undefined, {
      onSuccess: () => {
        setOpen(false)
        toasts.success(t('screen.product.detail.deleted', { product: product.name }))
        const deleted: DeletedProduct = {
          name: product.name,
          repository: product.repositoryFullName,
          sourceApp: product.sourceApp,
        }
        void navigate('/san-pham', { state: { deleted } })
      },
      onError: (error) => {
        setOpen(false)
        toasts.error(problemMessage(error, { module: 'product' }).text)
      },
    })
  return (
    <Card as="section" aria-labelledby="delete-heading" className="flex flex-col gap-2">
      <h2 id="delete-heading" className="text-h3">
        {t('screen.product.detail.deleteHeading')}
      </h2>
      <p id={noteId} className="text-body-sm text-muted-foreground">
        {t(pinned ? 'screen.product.detail.deleteBlocked' : 'screen.product.detail.deleteBody')}
        {!pinned && product.repositoryFullName && ` ${t('screen.product.detail.deleteBodyGithub')}`}
      </p>
      <Button
        type="button"
        variant="destructive"
        className="w-fit"
        disabled={pinned}
        aria-describedby={pinned ? noteId : undefined}
        onClick={() => setOpen(true)}
      >
        {t('screen.product.detail.delete')}
      </Button>
      <Dialog.Root open={open} onOpenChange={setOpen}>
        <Dialog.Portal>
          <DialogBackdrop />
          <DialogPopup tone="danger">
            <div className="flex items-start justify-between gap-3">
              <Dialog.Title className="min-w-0 text-h2 wrap-anywhere">
                {t('screen.product.detail.deleteTitle', { product: product.name })}
              </Dialog.Title>
              <Dialog.Close
                aria-label={t('screen.shared.close')}
                className="-mt-2 -mr-2 flex size-tap-min shrink-0 items-center justify-center rounded-md text-muted-foreground hover:bg-muted md:mt-0 md:mr-0 md:size-9"
              >
                <X aria-hidden="true" className="size-5" />
              </Dialog.Close>
            </div>
            <div className="flex flex-col gap-1.5">
              <p className="text-label font-semibold">{t('screen.product.detail.deleteWhat')}</p>
              <ul className="flex list-disc flex-col gap-1 pl-5 text-body-sm">
                <li>{t('screen.product.detail.deleteInfo')}</li>
                {product.sourceApp && <li>{t('screen.product.detail.deleteBinding')}</li>}
              </ul>
              {product.repositoryFullName && (
                <p className="text-body-sm text-muted-foreground">{t('screen.product.detail.deleteGithub')}</p>
              )}
            </div>
            {product.sourceApp && product.repositoryFullName && (
              <SourceAppGuidance repository={product.repositoryFullName} sourceApp={product.sourceApp} />
            )}
            <div className="flex flex-wrap justify-between gap-3">
              <Dialog.Close render={<Button variant="secondary" />}>{t('screen.product.detail.deleteBack')}</Dialog.Close>
              <Button type="button" variant="destructive" onClick={confirm} disabled={remove.isPending}>
                {t('screen.product.detail.delete')}
              </Button>
            </div>
          </DialogPopup>
        </Dialog.Portal>
      </Dialog.Root>
    </Card>
  )
}

/**
 * R23: deselect the repository from the Source App when another live Product uses its installation, else
 * uninstall the App; both on GitHub's installation settings page (the user or the organization form).
 */
export function SourceAppGuidance({ repository, sourceApp }: { repository: string; sourceApp: SourceApp }) {
  const safe = /^https:\/\//i.test(sourceApp.settingsUrl)
  return (
    <div className="flex flex-col gap-1.5 rounded-md bg-muted p-3">
      <p className="text-label font-semibold">{t('screen.product.detail.appGuidanceHeading')}</p>
      <p className="text-body-sm">
        {sourceApp.otherProducts > 0
          ? t('screen.product.detail.appDeselect', { repo: repository })
          : t('screen.product.detail.appUninstall')}
      </p>
      {safe && (
        <a
          href={sourceApp.settingsUrl}
          target="_blank"
          rel="noopener noreferrer"
          className="inline-flex w-fit max-w-full flex-wrap items-center gap-1 text-body-sm text-primary underline-offset-4 wrap-anywhere hover:underline"
        >
          {t('screen.product.detail.appSettings')}
          <ExternalLink aria-hidden="true" className="size-3.5" />
          <span className="text-caption text-muted-foreground">
            {t('screen.product.domain', { domain: domainOf(sourceApp.settingsUrl) })}
          </span>
          <span className="sr-only">{t('screen.product.newTab')}</span>
        </a>
      )}
    </div>
  )
}
