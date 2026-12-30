import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiClient, formBody, unwrap } from '@/lib/apiClient'

export type Application = components['schemas']['ApplicationView']
export type JobApplication = components['schemas']['JobApplicationView']
export type Bidder = components['schemas']['ApplicantView']
export type FitMetrics = components['schemas']['FitMetricsView']
export type ApplyRequest = components['schemas']['ApplyRequest']
export type ApplicationStatus = Application['status']
export type BidProof = components['schemas']['BidProofView']
export type BidProofRequest = components['schemas']['BidProofRequest']
export type BidProofUpload = components['schemas']['BidProofUploadView']

/** Proof items per bid, files and links together (SG-58). */
export const MAX_PROOF = 5

/** The longest caption of a proof item. */
export const MAX_CAPTION = 200

const KEY = ['application'] as const

/** FND-1: the user's proof uploads waiting for their bid on the Job, oldest first. */
export function useProofUploads(postId: string | undefined, enabled = true) {
  return useQuery({
    queryKey: [...KEY, 'proof-files', postId],
    queryFn: () =>
      unwrap(apiClient.GET('/api/v1/mentor/job-posts/{postId}/proof-files', { params: { path: { postId: postId ?? '' } } })),
    enabled: postId !== undefined && enabled,
    retry: false,
  })
}

/** FND-1 "Thêm tệp": an image or a PDF, checked and kept for the bid (AD-21); the waiting list shows it at once. */
export function useAddProofFile(postId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (file: File) => {
      const form = new FormData()
      form.append('file', file)
      return unwrap(
        apiClient.POST('/api/v1/mentor/job-posts/{postId}/proof-files', {
          params: { path: { postId } },
          body: formBody(form),
        }),
      )
    },
    onSuccess: (upload) =>
      queryClient.setQueryData<BidProofUpload[]>([...KEY, 'proof-files', postId], (uploads) => [...(uploads ?? []), upload]),
  })
}

/** FND-1: removes an upload no bid carries yet. */
export function useRemoveProofFile(postId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (fileId: string) =>
      unwrap(
        apiClient.DELETE('/api/v1/mentor/job-posts/{postId}/proof-files/{fileId}', {
          params: { path: { postId, fileId } },
        }),
      ),
    onSuccess: (_, fileId) =>
      queryClient.setQueryData<BidProofUpload[]>([...KEY, 'proof-files', postId], (uploads) =>
        (uploads ?? []).filter((upload) => upload.fileId !== fileId),
      ),
  })
}

/** A host the server's link rule keeps (`java.net.URI`): an IPv4 address, or ASCII labels ending in a letter label. */
const PROOF_HOST = /^(\d{1,3}(\.\d{1,3}){3}|([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)*[a-z]([a-z0-9-]*[a-z0-9])?\.?)$/i

/**
 * Whether a link may be proof, by the server's rule (AD-21, `shared.HttpsLinks` on `java.net.URI`): `https`, at most
 * 2,000 characters, with an ASCII host (no `_`, no IDN) and no user info; no space, control character, stray `%`, or
 * any of `|^{}<>"\` and the backtick; `[` and `]` nowhere outside the host.
 */
export function isProofLink(url: string): boolean {
  const trimmed = url.trim()
  if (trimmed.length > 2000 || !/^https:\/\//i.test(trimmed)) {
    return false
  }
  // eslint-disable-next-line no-control-regex
  if (/[\u0000-\u0020\u007f|^{}<>"\\`]/.test(trimmed) || /%(?![0-9a-f]{2})/i.test(trimmed)) {
    return false
  }
  const rest = trimmed.slice('https://'.length)
  const end = rest.search(/[/?#]/)
  const authority = end === -1 ? rest : rest.slice(0, end)
  if (authority.includes('@') || /[[\]]/.test(end === -1 ? '' : rest.slice(end))) {
    return false
  }
  const host = authority.replace(/:\d*$/, '')
  return PROOF_HOST.test(host) || /^\[[0-9a-f:.]+\]$/i.test(host)
}

/** "Việc tôi hướng dẫn" on CUS-7, and MEN-3: the user's own bids, newest first. */
export function useMyApplications(enabled = true) {
  return useQuery({
    queryKey: [...KEY, 'mine'],
    queryFn: () => unwrap(apiClient.GET('/api/v1/mentor/applications')),
    enabled,
  })
}

/**
 * CUS-8 and CUS-13: the open bids on the Customer's Job as Bid cards, oldest first and never reordered, each with the
 * bidder's Verified facts, its proof, and the Fit metrics (UX-DR100).
 */
export function useJobApplications(jobId: string | undefined) {
  return useQuery({
    queryKey: [...KEY, 'job', jobId],
    queryFn: () => unwrap(apiClient.GET('/api/v1/jobs/{jobId}/applications', { params: { path: { jobId: jobId ?? '' } } })),
    enabled: jobId !== undefined,
    retry: false,
  })
}

/**
 * FND-1 "Gửi chào giá" (FR-13): the quote and the proof, in its order.
 *
 * @param onSent runs once the bid is in, even if the form has left the page by then; what is given to `mutate` does not
 */
export function useApply(postId: string, onSent: () => void) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (body: ApplyRequest) =>
      unwrap(apiClient.POST('/api/v1/mentor/job-posts/{postId}/applications', { params: { path: { postId } }, body })),
    onSuccess: () => {
      onSent()
      // The bid took the waiting uploads. Their reload is not waited for: answering after "my applications", it would
      // keep the send pending while the sent bid already stands in the form's place, and the way on would be skipped.
      void queryClient.invalidateQueries({ queryKey: [...KEY, 'proof-files'] })
      return queryClient.invalidateQueries({ queryKey: KEY, predicate: (query) => query.queryKey[1] !== 'proof-files' })
    },
  })
}

/**
 * CUS-8 "Chọn" (FR-15): J3 at the Job version the screen loaded; a 409 `STALE` means the Job moved on
 * and nothing changed (AD-23).
 */
export function useSelectApplication(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ applicationId, version }: { applicationId: string; version: number }) =>
      unwrap(
        apiClient.POST('/api/v1/jobs/{jobId}/applications/{applicationId}/select', {
          params: { path: { jobId, applicationId } },
          body: { version },
        }),
      ),
    onSuccess: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: KEY }),
        queryClient.invalidateQueries({ queryKey: ['job'] }),
      ]),
  })
}

/**
 * "Chuyển sang tự hướng dẫn" (FR-85, UX-DR121): J12 at the Job version the screen loaded, naming the version of notice
 * N-34 the Customer acknowledged. The Job, the caller's role in it and its bids are read again whatever the answer: a
 * refusal for an open bid means a bid arrived since the page loaded.
 */
export function useSwitchToSelfMentored(jobId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (body: { version: number; selfMentoredNoticeVersion: string }) =>
      unwrap(apiClient.POST('/api/v1/jobs/{jobId}/self-mentored', { params: { path: { jobId } }, body })),
    onSettled: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: KEY }),
        queryClient.invalidateQueries({ queryKey: ['job'], refetchType: 'all' }),
      ]),
  })
}

/** MEN-3's "Rút" before selection (FR-13): the Customer is told. */
export function useWithdrawApplication() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (applicationId: string) =>
      unwrap(
        apiClient.POST('/api/v1/mentor/applications/{applicationId}/withdraw', {
          params: { path: { applicationId } },
        }),
      ),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: KEY }),
  })
}

/** Whether an Application still counts: submitted, on hold, or selected. */
export function isLive(application: { status: ApplicationStatus }): boolean {
  return application.status === 'SUBMITTED' || application.status === 'ON_HOLD' || application.status === 'SELECTED'
}
