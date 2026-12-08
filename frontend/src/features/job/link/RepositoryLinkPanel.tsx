import { Lock } from 'lucide-react'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useId, useRef, useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { RegionState } from '@/components/RegionState'
import { Skeleton } from '@/components/Skeleton'
import { useToasts } from '@/components/toasts'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import { Card, CardHeader } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'
import { GitHubGate } from '@/features/identity/GitHubGate'
import { GITHUB_LINK_QUERY_KEY } from '@/features/identity/githubApi'
import { isLinked, useProduct, type LinkedProduct } from '@/features/product/productApi'
import { OutLink } from '@/features/product/WorkflowSetup'
import { t } from '@/i18n/t'
import { problemMessage } from '@/lib/problemMessage'
import type { Job, JobType } from '../jobApi'
import { inLinkWindow, linkAdvised, useUnlinkRepository } from './linkApi'
import { RETURNED_PARAM, clearLinkStart, readLinkStart, returnedMarker, type Returned } from './linkReturn'
import { LinkStep } from './LinkStep'

/**
 * "Liên kết kho GitHub (không bắt buộc)", the Customer's repository link as a part of the Job (EXPERIENCE.md "Job
 * repository link step", AD-49, R81 to R83, Story 26.5), on the posting form once the Draft is saved and on the Job's
 * page. While the window is open (a Draft, Open, Selecting, or an Agreement with no confirmed version) it offers the
 * option collapsed until chosen, and once linked the repository with "Đổi repo" (the same step; a link replaces) and
 * "Bỏ liên kết" (after a Confirmation dialog). Open and Selecting say that applicants are told; Agreement warns first
 * that a change clears the signatures. Past the window a linked repository shows as fixed ("đã chốt") with no
 * control, and no link shows nothing. The GitHub gate stands in for the step only after the option is chosen.
 * @param returnTo the page the step is on, where the GitHub gate and the Source App's install return to
 * @param onLinked called after a link, with the Product, so a Draft can take the Skills the repository suggests
 */
export function RepositoryLinkPanel({
  job,
  returnTo,
  jobTypes = job.jobTypes,
  onLinked,
}: {
  job: Job
  returnTo: string
  /** The Job Types the advice follows; the posting form passes the ones on screen, which may not be saved yet. */
  jobTypes?: JobType[]
  onLinked?: (productId: string) => void
}) {
  const open = inLinkWindow(job)
  const product = useProduct(job.productId)
  // A return from GitHub's install reopens the step with the address it kept; the marker says what GitHub did.
  const [params] = useSearchParams()
  const [start] = useState(() => {
    const kept = readLinkStart()
    return kept?.returned && kept.jobId === job.id ? kept : undefined
  })
  const [returned] = useState(() => (start ? returnedMarker(params.get(RETURNED_PARAM)) : undefined))
  const [stepOpen, setStepOpen] = useState(start !== undefined)
  const [url, setUrl] = useState(start?.url ?? '')
  const [autoCheck] = useState(start !== undefined && start.url.trim() !== '')
  useCleanReturn(start !== undefined, params.has(RETURNED_PARAM))

  if (!open) {
    return product.data && isLinked(product.data) ? <FixedLink product={product.data} /> : null
  }
  return (
    <RegionState query={product} skeleton={<Skeleton className="h-28 w-full" />}>
      {product.data && (
        <OpenLink
          job={job}
          returnTo={returnTo}
          linked={isLinked(product.data) ? product.data : undefined}
          stepOpen={stepOpen}
          onStep={setStepOpen}
          url={url}
          onUrl={setUrl}
          returned={returned}
          autoCheck={autoCheck}
          advised={linkAdvised(jobTypes)}
          onLinked={onLinked}
        />
      )}
    </RegionState>
  )
}

/** Takes the return's marker off the address and forgets the kept start, once the step has read them. */
function useCleanReturn(hadStart: boolean, hadMarker: boolean) {
  const navigate = useNavigate()
  const location = useLocation()
  useEffect(() => {
    if (hadStart) {
      clearLinkStart()
    }
    if (hadMarker) {
      const params = new URLSearchParams(location.search)
      params.delete(RETURNED_PARAM)
      const search = params.toString()
      void navigate({ pathname: location.pathname, search: search ? `?${search}` : '' }, { replace: true, state: location.state })
    }
    // Once, as the page opens after the return.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])
}

/** The link as it stands once the window is closed: the repository, fixed, with nothing to change it (R82). */
function FixedLink({ product }: { product: LinkedProduct }) {
  const heading = useId()
  return (
    <Card as="section" aria-labelledby={heading} className="flex flex-col gap-2">
      <CardHeader
        id={heading}
        title={t('screen.job.link.linkedHeading')}
        aside={
          <StatusBadge tone="neutral">
            <Lock aria-hidden="true" className="size-3.5" />
            {t('screen.job.link.fixedBadge')}
          </StatusBadge>
        }
      />
      <p className="text-body-sm font-semibold break-all">
        <OutLink href={product.repositoryUrl}>{product.repositoryFullName}</OutLink>
      </p>
      <p className="text-body-sm text-muted-foreground">{t('screen.job.link.fixed')}</p>
    </Card>
  )
}

function OpenLink({
  job,
  returnTo,
  linked,
  stepOpen,
  onStep,
  url,
  onUrl,
  returned,
  autoCheck,
  advised,
  onLinked,
}: {
  job: Job
  returnTo: string
  linked?: LinkedProduct
  stepOpen: boolean
  onStep: (open: boolean) => void
  url: string
  onUrl: (url: string) => void
  returned?: Returned
  autoCheck: boolean
  advised: boolean
  onLinked?: (productId: string) => void
}) {
  const ids = useId()
  const queryClient = useQueryClient()
  const unlink = useUnlinkRepository(job.id, job.productId)
  const toasts = useToasts()
  const [removing, setRemoving] = useState(false)
  const agreement = job.state === 'AGREEMENT'
  const applicants = job.state === 'OPEN' || job.state === 'SELECTING'
  const headingId = `${ids}-heading`
  // The step replaces the buttons while it is open; when it closes, the focus goes back to the first of them.
  const actions = useRef<HTMLDivElement>(null)
  const wasOpen = useRef(stepOpen)
  useEffect(() => {
    if (wasOpen.current && !stepOpen) {
      actions.current?.querySelector('button')?.focus()
    }
    wasOpen.current = stepOpen
  }, [stepOpen])

  function remove() {
    unlink.mutate(undefined, {
      onSuccess: () => {
        setRemoving(false)
        toasts.success(t('screen.job.link.removed'))
      },
      onError: (error) => {
        setRemoving(false)
        toasts.error(problemMessage(error, { module: 'job' }).text)
      },
    })
  }

  return (
    <Card as="section" aria-labelledby={headingId} className="flex flex-col gap-4">
      <CardHeader
        id={headingId}
        title={t('screen.job.link.title')}
        description={linked ? undefined : t('screen.job.link.lead')}
        aside={linked && <StatusBadge tone="done">{t('screen.job.link.linkedBadge')}</StatusBadge>}
      />
      {!linked && advised && (
        <p className="text-body-sm font-semibold">{t('screen.job.link.advice')}</p>
      )}
      {/* The Agreement names the link: the warning stands before any action, as the frame shows. */}
      {agreement && (
        <Alert tone="warning" title={t('screen.job.link.agreementWarnTitle')}>
          <p>{t(job.selfMentored ? 'screen.job.link.agreementWarnSelf' : 'screen.job.link.agreementWarn')}</p>
        </Alert>
      )}
      {linked && (
        <div className="flex flex-col gap-1">
          <p className="text-body-sm font-semibold break-all">
            <OutLink href={linked.repositoryUrl}>{linked.repositoryFullName}</OutLink>
          </p>
          {linked.forkParent && (
            <p className="text-caption text-muted-foreground break-all">
              {t('screen.job.link.forkOf', { parent: linked.forkParent })}
            </p>
          )}
        </div>
      )}
      {applicants && (stepOpen || linked) && (
        <p className="text-caption text-muted-foreground">{t('screen.job.link.notifyApplicants')}</p>
      )}
      {!stepOpen && (
        <div ref={actions} className="flex flex-wrap items-center gap-2">
          {linked ? (
            <>
              <Button type="button" variant="secondary" onClick={() => onStep(true)}>
                {t('screen.job.link.change')}
              </Button>
              <Button type="button" variant="ghost" disabled={unlink.isPending} onClick={() => setRemoving(true)}>
                {t('screen.job.link.remove')}
              </Button>
            </>
          ) : (
            <Button type="button" variant="secondary" onClick={() => onStep(true)}>
              {t('screen.job.link.choose')}
            </Button>
          )}
        </div>
      )}
      {stepOpen && (
        <div className="flex flex-col gap-4 border-t border-border pt-4">
          <GitHubGate
            action={t('screen.githubGate.action.linkRepository')}
            returnTo={returnTo}
            keepsInput={false}
            onLeave={() => undefined}
          >
            <LinkStep
              job={job}
              returnTo={returnTo}
              url={url}
              onUrl={onUrl}
              returned={returned}
              autoCheck={autoCheck}
              onGate={() => void queryClient.invalidateQueries({ queryKey: GITHUB_LINK_QUERY_KEY })}
              onLinked={() => {
                onStep(false)
                onUrl('')
                onLinked?.(job.productId)
              }}
              onClose={() => onStep(false)}
            />
          </GitHubGate>
        </div>
      )}
      <ConfirmDialog
        open={removing}
        title={t('screen.job.link.removeTitle')}
        body={[
          t('screen.job.link.removeBody'),
          ...(applicants ? [t('screen.job.link.removeApplicants')] : []),
          ...(agreement ? [t(job.selfMentored ? 'screen.job.link.removeAgreementSelf' : 'screen.job.link.removeAgreement')] : []),
        ].join(' ')}
        confirmLabel={t(unlink.isPending ? 'screen.job.link.removing' : 'screen.job.link.removeConfirm')}
        destructive
        pending={unlink.isPending}
        onConfirm={remove}
        onClose={() => setRemoving(false)}
      />
    </Card>
  )
}
