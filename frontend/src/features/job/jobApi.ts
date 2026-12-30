import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { PRODUCTS_QUERY_KEY } from '@/features/product/productApi'
import { apiClient, formBody, unwrap } from '@/lib/apiClient'

export type Job = components['schemas']['JobView']
export type JobSummary = components['schemas']['JobSummaryView']
export type JobDraft = components['schemas']['JobDraftRequest']
export type JobType = JobDraft['jobTypes'][number]
/** The Product a Draft creates with it (the first step of CUS-6). */
export type JobProduct = JobDraft['product']
export type WantedObject = NonNullable<JobDraft['wantedObjects']>[number]
export type Budget = NonNullable<JobDraft['budget']>
export type JobState = Job['state']
export type SuggestedSkill = components['schemas']['SuggestedSkillView']

export const JOBS_QUERY_KEY = ['job'] as const

/** The eight Job Types in the frame's order (FR-9). */
export const JOB_TYPES: JobType[] = [
  'ASSESSMENT',
  'BUG_FIX',
  'NEW_FEATURE',
  'MODIFICATION',
  'IMPROVEMENT',
  'SECURITY_TESTING',
  'DEPLOYMENT_OPERATIONS',
  'DOCUMENTATION',
]

/** What a Customer may say they want to receive, in the form's order (FR-9): a hint for the Agreement, binding nobody. */
export const WANTED_OBJECTS: WantedObject[] = ['CODE', 'FILE', 'LINK']

export const BUDGETS: Budget[] = ['UNDER_2M', 'FROM_2M_TO_5M', 'FROM_5M_TO_10M', 'OVER_10M']

/** CUS-7: the Customer's Jobs. */
export function useJobs() {
  return useQuery({ queryKey: [...JOBS_QUERY_KEY, 'list'], queryFn: () => unwrap(apiClient.GET('/api/v1/jobs')) })
}

/** CUS-6 on a saved Job. */
export function useJob(jobId: string | undefined) {
  return useQuery({
    queryKey: [...JOBS_QUERY_KEY, 'detail', jobId],
    queryFn: () => unwrap(apiClient.GET('/api/v1/jobs/{jobId}', { params: { path: { jobId: jobId ?? '' } } })),
    enabled: jobId !== undefined,
    retry: false,
  })
}

/** CUS-6's Skills suggested from the AI tools of a saved Draft's Product (and its repository's languages, when linked). */
export function useSkillSuggestions(productId: string | undefined) {
  return useQuery({
    queryKey: ['product', 'skill-suggestions', productId],
    queryFn: () =>
      unwrap(
        apiClient.GET('/api/v1/products/{productId}/skill-suggestions', {
          params: { path: { productId: productId ?? '' } },
        }),
      ),
    enabled: productId !== undefined,
    retry: false,
    staleTime: Infinity,
  })
}

/** CUS-6 "Lưu nháp": creates the Draft, or saves it. */
export function useSaveJob(jobId: string | undefined) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (body: JobDraft): Promise<string> => {
      if (jobId === undefined) {
        return (await unwrap(apiClient.POST('/api/v1/jobs', { body }))).id
      }
      await unwrap(apiClient.PUT('/api/v1/jobs/{jobId}', { params: { path: { jobId } }, body }))
      return jobId
    },
    // A save creates or changes the Draft's Product too (AD-49): CUS-2, CUS-4 and the next edit read it again.
    onSuccess: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: JOBS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: PRODUCTS_QUERY_KEY }),
      ]),
  })
}

/** CUS-6 screenshots: an image or a PDF, sent as one multipart file. */
export function useAddScreenshot(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (file: File) => {
      const form = new FormData()
      form.append('file', file)
      return unwrap(
        apiClient.POST('/api/v1/jobs/{jobId}/screenshots', { params: { path: { jobId } }, body: formBody(form) }),
      )
    },
    onSuccess: () => queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'detail', jobId] }),
  })
}

export function useRemoveScreenshot(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (screenshotId: string) =>
      unwrap(
        apiClient.DELETE('/api/v1/jobs/{jobId}/screenshots/{screenshotId}', {
          params: { path: { jobId, screenshotId } },
        }),
      ),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'detail', jobId] }),
  })
}

/** A transition's answer is the Job as it is now: the screens read it at once, and the lists reload. */
function useJobChanged() {
  const queryClient = useQueryClient()
  return (job: Job) => {
    queryClient.setQueryData([...JOBS_QUERY_KEY, 'detail', job.id], job)
    return Promise.all([
      queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'list'] }),
      // Publishing a Self-mentored Job changes the user's role in it (FR-85). No screen may be reading the role at
      // that moment, and the Job's page must not open on the role cached before: it is read again in any case.
      queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'role', job.id], refetchType: 'all' }),
      queryClient.invalidateQueries({ queryKey: [...JOBS_QUERY_KEY, 'mine'] }),
    ])
  }
}

/**
 * CUS-6 "Đăng tin", after N-3: J1 makes a normal Job's Draft an Open Job Post (FR-9). A Self-mentored Job's Draft
 * names the version of notice N-34 the Customer acknowledged, and J11 puts it in Agreement (FR-85).
 */
export function usePublishJob() {
  const changed = useJobChanged()
  return useMutation({
    mutationFn: ({ jobId, selfMentoredNoticeVersion }: { jobId: string; selfMentoredNoticeVersion?: string }) =>
      unwrap(
        apiClient.POST('/api/v1/jobs/{jobId}/publish', {
          params: { path: { jobId } },
          body: selfMentoredNoticeVersion === undefined ? undefined : { selfMentoredNoticeVersion },
        }),
      ),
    onSuccess: changed,
  })
}

/** JOB-1 "Rút tin": J2 returns the Open Job Post to Draft (FR-9). */
export function useWithdrawJob() {
  const changed = useJobChanged()
  return useMutation({
    mutationFn: (jobId: string) =>
      unwrap(apiClient.POST('/api/v1/jobs/{jobId}/withdraw', { params: { path: { jobId } } })),
    // The reloads are not waited for: the actions leave the page as soon as the Job reads Draft, and TanStack Query
    // skips what was given to `mutate` once its component is gone, the toast that says the Post was withdrawn included.
    onSuccess: (job) => {
      void changed(job)
    },
  })
}
