import { useIsMutating, useMutation, useQueryClient, type QueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { GITHUB_LINK_QUERY_KEY } from '@/features/identity/githubApi'
import { NOTIFICATION_QUERY_KEY } from '@/features/notification/api'
import { PRODUCTS_QUERY_KEY } from '@/features/product/productApi'
import vi from '@/i18n/vi.json'
import { ApiError, apiClient, unwrap } from '@/lib/apiClient'
import { JOBS_QUERY_KEY, type Job, type JobType } from '../jobApi'
import { reasonOf } from './linkText'

export type LinkRepositoryRequest = components['schemas']['JobRepositoryRequest']

/** N-1, N-1b and N-2's version as the SPA shows it; the link command names it for each statement (FR-7, NFR-9). */
export const LINK_NOTICE_VERSION = (vi as { notice: { product: { version: string } } }).notice.product.version

/**
 * AD-49's link window (R82): the Customer links, replaces or removes the repository while the Job is a Draft, Open,
 * Selecting, or in Agreement with no confirmed version. After that the link is fixed (`REPOSITORY_LINK_FIXED`).
 */
export function inLinkWindow(job: Pick<Job, 'state' | 'agreementConfirmed'>): boolean {
  switch (job.state) {
    case 'DRAFT':
    case 'OPEN':
    case 'SELECTING':
      return true
    case 'AGREEMENT':
      return !job.agreementConfirmed
    default:
      return false
  }
}

/** The Job Types that change a running Product (FR-9): with an Assessment, the form advises linking a repository (R81). */
const CHANGES_RUNNING_PRODUCT: JobType[] = [
  'BUG_FIX',
  'NEW_FEATURE',
  'MODIFICATION',
  'IMPROVEMENT',
  'SECURITY_TESTING',
  'DEPLOYMENT_OPERATIONS',
]

/** Whether "Nhóm có thể làm nhanh hơn và an toàn hơn khi có repo GitHub." goes beside the option (R81). */
export function linkAdvised(jobTypes: JobType[]): boolean {
  return jobTypes.some((type) => type === 'ASSESSMENT' || CHANGES_RUNNING_PRODUCT.includes(type))
}

/**
 * A change of link moves the Product (`['product']` covers its suggested Skills too), the Job (its version moves in
 * Agreement), both Agreement views and the to-dos.
 */
function refreshAfterChange(queryClient: QueryClient, jobId: string) {
  return Promise.all([
    queryClient.invalidateQueries({ queryKey: PRODUCTS_QUERY_KEY }),
    queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'detail', jobId] }),
    queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'list'] }),
    queryClient.invalidateQueries({ queryKey: ['agreement', jobId] }),
    queryClient.invalidateQueries({ queryKey: ['mentor-job'] }),
    // The old link's Source App and workflow to-dos close with it (`product`).
    queryClient.invalidateQueries({ queryKey: [...NOTIFICATION_QUERY_KEY, 'todos'] }),
  ])
}

/** The refusals at the closing choice after which the choice on screen may no longer stand (Story 26.8). */
const CHOICE_CHANGED = ['REPOSITORY_LINK_FIXED', 'WORKFLOW_FILES_CHANGED', 'REPOSITORY_HAS_RUNNING_JOB']

/**
 * "Liên kết": links the repository to the Job's Product, or replaces the link it had (`PUT`; no unlink first). The
 * command runs every check again and answers the repository it linked. At the closing choice a link gives the choice
 * its repository and moves the Job's version, so the choice and the closure step are read again (Story 26.8).
 */
export function useLinkRepository(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationKey: linkCommandKey(jobId),
    mutationFn: (body: LinkRepositoryRequest) =>
      unwrap(apiClient.PUT('/api/v1/jobs/{jobId}/repository', { params: { path: { jobId } }, body })),
    // Sent now or not at all: held back while the browser is offline, the command would go out by itself once the
    // connection returns, long after the person confirmed it, and the link at the closing choice cannot be taken back.
    networkMode: 'always',
    // A refusal may mean the window closed or GitHub is no longer linked: those reads are fresh too.
    onSettled: (_linked, error) => {
      const read = Promise.all([
        refreshAfterChange(queryClient, jobId),
        queryClient.invalidateQueries({ queryKey: GITHUB_LINK_QUERY_KEY }),
        // Neither is read while the link window is open, so these cost nothing there.
        ...(!error || CHOICE_CHANGED.includes(reasonOf(error))
          ? [
              queryClient.invalidateQueries({ queryKey: ['final-merge', jobId] }),
              queryClient.invalidateQueries({ queryKey: ['closure', jobId] }),
            ]
          : []),
      ])
      // No answer came, so the page has nothing new to show before the failure is said: the reads go on by
      // themselves. Waited for, they would hold the failure back for as long as the connection is away.
      return error && !(error instanceof ApiError) ? undefined : read
    },
  })
}

const linkCommandKey = (jobId: string) => ['link-repository', jobId]

/** Whether "Liên kết" is out for this Job, for what stands around the link step and must not take it away meanwhile. */
export function useLinkCommandOut(jobId: string): boolean {
  return useIsMutating({ mutationKey: linkCommandKey(jobId) }) > 0
}

/** "Bỏ liên kết", after its Confirmation dialog: the Job has no repository (204, also when none was linked). */
export function useUnlinkRepository(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () =>
      unwrap(apiClient.DELETE('/api/v1/jobs/{jobId}/repository', { params: { path: { jobId } } })),
    onSettled: () => refreshAfterChange(queryClient, jobId),
  })
}

/**
 * The Product's Skills suggested from its AI tools and its repository's languages, read again (the posting form's
 * cached answer is older than the link that was just made).
 */
export function fetchSkillSuggestions(queryClient: QueryClient, productId: string) {
  return queryClient.fetchQuery({
    queryKey: ['product', 'skill-suggestions', productId],
    queryFn: () =>
      unwrap(
        apiClient.GET('/api/v1/products/{productId}/skill-suggestions', { params: { path: { productId } } }),
      ),
    staleTime: 0,
  })
}
