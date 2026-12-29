import { BriefcaseBusiness, ExternalLink } from 'lucide-react'
import { useId } from 'react'
import { Link, useParams } from 'react-router'
import { PageHeading } from '@/app/PageHeading'
import { usePageTitle } from '@/app/usePageTitle'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { buttonVariants } from '@/components/ui/button-variants'
import { EmptyState } from '@/components/ui/empty-state'
import { useJob, useJobs, type Job, type JobState } from '@/features/job/jobApi'
import { JobStateBadge } from '@/features/job/JobStateBadge'
import { continueJobPath } from '@/features/job/newJobRoute'
import { NotFoundScreen } from '@/features/shared/NotFoundScreen'
import { t, type MessageKey } from '@/i18n/t'
import { formatDate } from '@/lib/dates'
import { isNotFound } from '@/lib/problemMessage'
import { cn } from '@/lib/utils'
import { isLinked, useProduct, type Product } from './productApi'
import { DeleteProduct } from './DeleteProduct'
import { domainOf } from './productText'
import { ProductDelivered } from './ProductDelivered'
import { SourceSetupCard } from './SourceSetupCard'
import { Page } from '@/components/ui/page'
import { Card } from '@/components/ui/card'

/**
 * CUS-4 (`/san-pham/{productId}`, FR-7; rewritten 2026-12-02): the Product, its one Job with the Job's state, and its
 * information. The Product is created with its Job on CUS-6, so there is no "Đăng công việc" here. Its repository, and the
 * compact Workflow setup card with the Source App and workflow status and "Kiểm tra lại" (Story 23.5c), show only when
 * a repository is linked. vibefix does not scan code (FR-8, rewritten 2026-11-12), so CUS-4 shows no scan result and no
 * re-scan. "Xóa sản phẩm" deletes it after a destructive Confirmation dialog.
 */
export function ProductPage() {
  const { productId } = useParams()
  const product = useProduct(productId)
  usePageTitle(product.data?.name ?? t('screen.product.title'))
  if (product.isError && isNotFound(product.error)) {
    return <NotFoundScreen />
  }
  return (
    <Page>
      <RegionState query={product} skeleton={<Skeleton className="h-64 w-full" />}>
        {product.data && <ProductDetail product={product.data} />}
      </RegionState>
    </Page>
  )
}

/** The Job states whose Milestones the Customer can read as delivered (the progress read serves exactly these). */
const DELIVERED_STATES: JobState[] = ['ACTIVE', 'CLOSING', 'CLOSED', 'CANCELLED']

/**
 * The Product's Job (a Product has one): its title as a link to the Job, its state and Mentor, the Jobs it continues
 * or is continued by, and, once it is Closed, "Đăng công việc tiếp nối" (Story 26.9). "Đã bàn giao" follows for a Job
 * that has started. The title and state come from the Customer's list, the rest from the Job's own read, each with its
 * own loading and error state.
 */
function ProductJob({ product }: { product: Product }) {
  const jobs = useJobs()
  const job = (jobs.data ?? []).find((candidate) => candidate.productId === product.id)
  return (
    <>
      <section aria-labelledby="product-jobs-heading" className="flex flex-col gap-3">
        <h2 id="product-jobs-heading" className="text-h2">
          {t('screen.product.detail.jobHeading')}
        </h2>
        <RegionState query={jobs} skeleton={<Skeleton className="h-20 w-full rounded-lg" />}>
          {job ? (
            <Card className="flex flex-col gap-3">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <Link
                  to={`/cong-viec/${job.id}`}
                  className="min-w-0 text-label font-semibold wrap-anywhere text-primary underline-offset-4 hover:underline"
                >
                  {job.title}
                </Link>
                <JobStateBadge state={job.state} />
              </div>
              <JobRecord jobId={job.id} closed={job.state === 'CLOSED'} />
            </Card>
          ) : (
            <EmptyState compact icon={BriefcaseBusiness} title={t('screen.product.detail.jobsEmpty')} />
          )}
        </RegionState>
      </section>
      {job && DELIVERED_STATES.includes(job.state) && <ProductDelivered jobId={job.id} jobState={job.state} />}
    </>
  )
}

/** What only the Job's own read says: its Mentor and the Jobs around it. The follow-up button needs only the state. */
function JobRecord({ jobId, closed }: { jobId: string; closed: boolean }) {
  const job = useJob(jobId)
  const hintId = useId()
  return (
    <>
      <RegionState query={job} skeleton={<Skeleton className="h-10 w-full" />}>
        {job.data && <JobRelations job={job.data} />}
      </RegionState>
      {closed && (
        <div className="flex flex-col items-start gap-1">
          <Link to={continueJobPath(jobId)} aria-describedby={hintId} className={buttonVariants({ variant: 'secondary' })}>
            {t('screen.product.detail.followUp')}
          </Link>
          <p id={hintId} className="text-caption text-muted-foreground">
            {t('screen.product.detail.followUpHint')}
          </p>
        </div>
      )}
    </>
  )
}

/** The Mentor, "Tiếp nối từ" and "Được tiếp nối bởi"; nothing before a Mentor is chosen and when nothing is linked. */
function JobRelations({ job }: { job: Job }) {
  // A Self-mentored Job stores the Customer as its Mentor, so that is checked first: `mentor` may be the Customer's own name.
  const mentor =
    job.selfMentored && job.state !== 'DRAFT'
      ? t('screen.product.detail.mentorSelf')
      : job.mentor
        ? t('screen.product.detail.mentor', { name: job.mentor.displayName })
        : undefined
  if (mentor === undefined && !job.continuesFrom && job.continuedBy.length === 0) {
    return null
  }
  return (
    <div className="flex flex-col gap-2 text-body-sm">
      {mentor !== undefined && <p className="wrap-anywhere">{mentor}</p>}
      {(job.continuesFrom || job.continuedBy.length > 0) && (
        <dl className="grid gap-x-4 gap-y-2 sm:grid-cols-[max-content_1fr]">
          {job.continuesFrom && (
            <>
              <dt className="text-muted-foreground">{t('screen.product.detail.continuesFrom')}</dt>
              <dd>
                <Continuation job={job.continuesFrom} />
              </dd>
            </>
          )}
          {job.continuedBy.length > 0 && (
            <>
              <dt className="text-muted-foreground">{t('screen.product.detail.continuedBy')}</dt>
              <dd>
                <ul className="flex flex-col gap-1">
                  {job.continuedBy.map((next) => (
                    <li key={next.jobId}>
                      <Continuation job={next} />
                    </li>
                  ))}
                </ul>
              </dd>
            </>
          )}
        </dl>
      )}
    </div>
  )
}

/** A Job on the other side of a continuation: its Product's name as the link to that Product, and the Job's title. */
function Continuation({ job }: { job: NonNullable<Job['continuesFrom']> }) {
  return (
    <span className="flex flex-wrap items-baseline gap-x-2 wrap-anywhere">
      <Link to={`/san-pham/${job.productId}`} className="font-semibold text-primary underline-offset-4 hover:underline">
        {job.productName}
      </Link>
      <span className="text-muted-foreground">{job.title}</span>
    </span>
  )
}

function ProductDetail({ product }: { product: Product }) {
  return (
    <>
      <nav aria-label={t('screen.product.detail.breadcrumb')} className="text-caption text-muted-foreground">
        <Link to="/san-pham" className="text-primary underline-offset-4 hover:underline">
          {t('screen.product.detail.breadcrumb')}
        </Link>{' '}
        / <span className="wrap-anywhere">{product.name}</span>
      </nav>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-1">
          <PageHeading className="wrap-anywhere">{product.name}</PageHeading>
        </div>
        {isLinked(product) && (
          <div className="flex flex-wrap items-start gap-3">
            <a
              href={product.repositoryUrl}
              target="_blank"
              rel="noopener noreferrer"
              className={cn(buttonVariants({ variant: 'secondary' }), 'gap-1.5')}
            >
              <ExternalLink aria-hidden="true" className="size-4" />
              {t('screen.product.detail.openSource')}
              <span className="text-caption text-muted-foreground">{t('screen.product.domain', { domain: 'github.com' })}</span>
              <span className="sr-only">{t('screen.product.newTab')}</span>
            </a>
          </div>
        )}
      </div>
      <p className="text-body-sm wrap-anywhere">{product.description}</p>
      {/* From 1024 px: the Job and the setup in the main column, the information and the deletion beside them. */}
      <div className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_320px]">
        <div className="flex min-w-0 flex-col gap-6">
          <ProductJob product={product} />
          {isLinked(product) && <SourceSetupCard product={product} />}
        </div>
        <div className="flex min-w-0 flex-col gap-6 lg:self-start">
          <Card as="section" aria-labelledby="product-info-heading" className="flex flex-col gap-2">
            <h2 id="product-info-heading" className="text-h3">
              {t('screen.product.detail.info')}
            </h2>
            <dl className="grid gap-x-4 gap-y-2 text-body-sm sm:grid-cols-[max-content_1fr]">
              <dt className="text-muted-foreground">{t('screen.product.detail.madeWith')}</dt>
              <dd>{product.tools.map((tool) => t(`screen.product.tools.${tool}` as MessageKey)).join(', ')}</dd>
              <dt className="text-muted-foreground">{t('screen.product.detail.demo')}</dt>
              <dd className="break-all">
                {product.demoUrl ? (
                  <a href={product.demoUrl} target="_blank" rel="noopener noreferrer nofollow" className="text-primary underline-offset-4 hover:underline">
                    {domainOf(product.demoUrl)}
                    <span className="sr-only">{t('screen.product.newTab')}</span>
                  </a>
                ) : (
                  t('screen.product.detail.noDemo')
                )}
              </dd>
              {product.forkParent && (
                <>
                  <dt className="text-muted-foreground">{t('screen.product.detail.forkOf')}</dt>
                  <dd className="break-all">{product.forkParent}</dd>
                </>
              )}
              <dt className="text-muted-foreground">{t('screen.product.detail.created')}</dt>
              <dd>{formatDate(product.createdAt)}</dd>
            </dl>
          </Card>
          <DeleteProduct product={product} />
        </div>
      </div>
    </>
  )
}
