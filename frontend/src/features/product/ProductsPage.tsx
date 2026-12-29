import { Package } from 'lucide-react'
import { cardInteractive } from '@/components/ui/card-surface'
import { cn } from '@/lib/utils'
import { Link, useLocation } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { SourceAppGuidance, type DeletedProduct } from './DeleteProduct'
import { useJobs, type JobSummary } from '@/features/job/jobApi'
import { JobStateBadge } from '@/features/job/JobStateBadge'
import { NEW_JOB_PATH } from '@/features/job/newJobRoute'
import { isLinked, useProducts, type Product } from './productApi'
import { SourceStatusBadge } from './WorkflowSetup'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

/**
 * CUS-2 (`/san-pham`, FR-7, UX-DR66; rewritten 2026-12-02): the user's own Products, with no role needed (Story 20.3), one
 * card per Product with its one Job's title and state (joined from the user's own Job list). A Product whose Job has a
 * linked repository also shows it and its Workflow status badge (the recorded status, read with no GitHub call, Story
 * 23.5c). With none, the empty state and "Đăng công việc", which opens CUS-6; a Product is created there, with its Job.
 * vibefix scans no code, so no scan state is shown.
 */
export function ProductsPage() {
  usePageTitle(t('screen.product.title'))
  return <ProductList />
}

function ProductList() {
  const products = useProducts()
  const jobs = useJobs()
  const items = products.data ?? []
  // R23: after a deletion, the Source App guidance stays on CUS-2 until the page is left.
  const deleted = (useLocation().state as { deleted?: DeletedProduct } | null)?.deleted
  return (
    <Page>
      <PageHeading inNavigation>{t('screen.product.heading')}</PageHeading>
      {items.length > 0 && (
        <div className="flex justify-end">
          <Link to={NEW_JOB_PATH} className={buttonVariants()}>
            {t('screen.product.post')}
          </Link>
        </div>
      )}
      {deleted?.sourceApp && deleted.repository && (
        <section role="status" className="flex flex-col gap-2 rounded-md border-l-4 border-info bg-info-soft p-4">
          <p className="text-label font-semibold wrap-anywhere">
            {t('screen.product.detail.deletedGuidance', { product: deleted.name })}
          </p>
          <SourceAppGuidance repository={deleted.repository} sourceApp={deleted.sourceApp} />
        </section>
      )}
      <RegionState query={products} skeleton={<Skeleton className="h-48 w-full" />}>
        {items.length === 0 ? (
          <Card padding="none" dashed className="flex flex-col items-center gap-3 px-4 py-10 text-center">
            <Package aria-hidden="true" className="size-8 text-muted-foreground" />
            <p className="text-h3">{t('screen.product.empty')}</p>
            <p className="max-w-md text-body-sm text-muted-foreground">{t('screen.product.emptyHint')}</p>
            <Link to={NEW_JOB_PATH} className={buttonVariants()}>
              {t('screen.product.post')}
            </Link>
          </Card>
        ) : (
          <ul aria-label={t('screen.product.listLabel')} className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
            {items.map((product) => (
              <ProductCard key={product.id} product={product} jobs={jobs.data} />
            ))}
          </ul>
        )}
      </RegionState>
    </Page>
  )
}

/** One Product with its Job (a Product has one): the Job's title and state, and the repository when one is linked. */
function ProductCard({ product, jobs }: { product: Product; jobs?: JobSummary[] }) {
  const job = jobs?.find((candidate) => candidate.productId === product.id)
  return (
    <Card as="li" className={cn('relative flex h-full flex-col gap-2', cardInteractive)}>
      <div className="flex items-start gap-3">
        <span aria-hidden="true" className="flex size-10 shrink-0 items-center justify-center rounded-lg bg-primary-soft text-primary">
          <Package className="size-5" />
        </span>
        <div className="flex min-w-0 grow flex-col items-start gap-1">
          {/* The whole card opens the Product: the link's hit area covers it. */}
          <Link
            to={`/san-pham/${product.id}`}
            className="text-h3 wrap-anywhere text-inherit no-underline after:absolute after:inset-0 after:rounded-lg hover:underline"
          >
            {product.name}
          </Link>
          {isLinked(product) && <SourceStatusBadge status={product.sourceStatus} />}
        </div>
      </div>
      <p className="text-body-sm wrap-anywhere text-muted-foreground">{product.description}</p>
      {job ? (
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span className="text-body-sm font-semibold wrap-anywhere">{job.title}</span>
          <JobStateBadge state={job.state} />
        </div>
      ) : (
        jobs && <p className="text-caption text-muted-foreground">{t('screen.product.noJobs')}</p>
      )}
      {product.repositoryFullName && (
        <p className="text-caption text-muted-foreground">
          {t('screen.product.source', { name: product.repositoryFullName })} {t('screen.product.domain', { domain: 'github.com' })}
        </p>
      )}
      <p className="text-caption text-muted-foreground">{t('screen.product.createdOn', { date: formatDayMonth(product.createdAt) })}</p>
    </Card>
  )
}
