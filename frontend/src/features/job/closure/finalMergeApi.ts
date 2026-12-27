import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { JOBS_QUERY_KEY } from '@/features/job/jobApi'
import { busyKey } from '@/features/job/jobBusy'
import { NOTIFICATION_QUERY_KEY } from '@/features/notification/api'
import { apiClient, unwrap } from '@/lib/apiClient'
import { redirectTo } from '@/lib/redirect'

export type FinalMerge = components['schemas']['FinalMergeView']

/** What a check of the accepted code waits for, and when it looks again (Story 24.5b). */
export type FinalMergeWait = components['schemas']['MergeWaitView']

/**
 * The Mentor and an active Crew member read the closing choice and its outcome alone (Story 26.8): none of the
 * Customer's own step, and nothing to wait for.
 */
export function readsOutcomeOnly(audience: string | undefined): boolean {
  return audience === 'MENTOR' || audience === 'CREW'
}

/** Where "Đăng công việc ghép mã" opens CUS-6, pre-filled to merge a Job's code (FR-38). */
export const MERGE_CODE_PARAM = 'ghep-ma'

/**
 * With {@link MERGE_CODE_PARAM}: the branch the code already lies in, for a repository linked at the closing choice
 * whose run pushed it (Story 26.8 Tier 2). The pre-filled post then names the branch instead of a failed copy.
 */
export const MERGE_BRANCH_PARAM = 'nhanh'

/** Only the Final Merge's own branch is taken from the address into a post's text. */
export function mergeBranch(value: string | null): string | undefined {
  return value !== null && /^vibefix\/final-[0-9a-zA-Z-]{1,64}$/.test(value) ? value : undefined
}

/** How often the step reads again while the accepted code is checked. */
const RUNNING_POLL_MS = 5_000

/** How often it reads again while a run is on the Customer's own Actions (EXPERIENCE.md, Polling). */
const RUN_POLL_MS = 3_000

/**
 * How long after the receipt the step is read once more: the receipt ends the Job, and the date the code is deleted
 * is set right after that, so the receipt's own answer does not hold it yet.
 */
const DELETION_DATE_MS = 2_000

/**
 * The closure step of the Job's Customer, its Mentor or an active Crew member (FR-37, FR-38, UX-DR116, Story 26.8);
 * everyone else, and an Assessment Job, finds nothing. For the Customer it reads again while the Final Merge is
 * checked and while its run is on their own GitHub Actions; the Mentor's and the Crew's read holds the choice and its
 * outcome alone, with no run to wait for, so it never polls. Nothing else is ever waited for: Story 23.10c retired the closure fallback, so a refused Final
 * Merge and a Job that simply ended -- at the closing choice's deadline, at J10, or with its proposal -- are final
 * as they are read.
 */
export function useFinalMerge(jobId: string) {
  return useQuery({
    queryKey: ['final-merge', jobId],
    queryFn: () => unwrap(apiClient.GET('/api/v1/jobs/{jobId}/final-merge', { params: { path: { jobId } } })),
    retry: false,
    refetchInterval: (query) => {
      if (readsOutcomeOnly(query.state.data?.audience)) {
        return false
      }
      const status = query.state.data?.merge?.status
      if (status === 'CONFIRMED' || status === 'RUNNING') {
        return RUN_POLL_MS
      }
      return status === 'CHECKING' ? RUNNING_POLL_MS : false
    },
  })
}

/** "Chép mã vào dự án của tôi" (N-18): the run starts, so the step and the busy banner refresh. */
export function useConfirmFinalMerge(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () =>
      unwrap(
        apiClient.POST('/api/v1/jobs/{jobId}/final-merge/confirm', {
          params: { path: { jobId } },
          body: { agreed: true },
        }),
      ),
    onSuccess: async (view) => {
      queryClient.setQueryData(['final-merge', jobId], view)
      await queryClient.invalidateQueries({ queryKey: busyKey(jobId) })
    },
  })
}

/**
 * "Tải mã về máy" (R97, Story 26.8): asks for GitHub's address of the archive of the accepted code and sends the
 * browser there at once, because the address stops working after a few minutes. GitHub answers with a file, so the
 * page stays where it is. The address opens with no sign-in, so it is kept nowhere: it is not the mutation's result
 * and never reaches the query cache. Nothing changes in the Job, so nothing is read again.
 */
export function useCodeDownload(jobId: string) {
  return useMutation({
    mutationFn: async () => {
      const view = await unwrap(apiClient.POST('/api/v1/jobs/{jobId}/code-download', { params: { path: { jobId } } }))
      redirectTo(view.url)
    },
  })
}

/**
 * "Tôi đã tự tải / clone từ GitHub" (FR-38, D10): the code receipt is recorded, the choice is spent, and the Job
 * ends. It cannot be undone.
 */
export function useConfirmCodeReceipt(jobId: string, version: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () =>
      unwrap(
        apiClient.POST('/api/v1/jobs/{jobId}/code-receipt', {
          params: { path: { jobId } },
          body: { confirmed: true, version },
        }),
      ),
    // The command ends the Job, so everything that end changes is read again: the closure section with the version
    // every other command carries, the overview, the Job, the to-dos it closed, and the busy marker it released.
    onSuccess: async (view) => {
      queryClient.setQueryData(['final-merge', jobId], view)
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['closure', jobId] }),
        queryClient.invalidateQueries({ queryKey: ['progress', jobId] }),
        queryClient.invalidateQueries({ queryKey: JOBS_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: NOTIFICATION_QUERY_KEY }),
        queryClient.invalidateQueries({ queryKey: busyKey(jobId) }),
      ])
      window.setTimeout(() => {
        void queryClient.invalidateQueries({ queryKey: ['final-merge', jobId] })
      }, DELETION_DATE_MS)
    },
  })
}
