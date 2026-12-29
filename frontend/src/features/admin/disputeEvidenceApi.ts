import { keepPreviousData, useInfiniteQuery, useQuery } from '@tanstack/react-query'
import type { components } from '@/api/schema'
import { apiClient, unwrap } from '@/lib/apiClient'

export type EvidenceAgreementVersion = components['schemas']['EvidenceAgreementVersion']
export type EvidenceReport = components['schemas']['EvidenceReport']
export type EvidenceDecision = components['schemas']['EvidenceDecision']
export type EvidencePayments = components['schemas']['EvidencePayments']
export type EvidenceDriftWarning = components['schemas']['EvidenceDriftWarning']

const EVIDENCE_QUERY_KEY = ['admin', 'dispute-evidence'] as const

/**
 * The Evidence Package's tabs `dispute` assembles (FR-53, AD-31): each fetch is one audited view, so a tab is
 * read only when it opens, and never retried behind the Administrator's back.
 */
function evidenceQuery<T>(disputeId: string, tab: string, read: () => Promise<T>) {
  return { queryKey: [...EVIDENCE_QUERY_KEY, disputeId, tab], queryFn: read, retry: false, staleTime: Infinity }
}

/** "Phiên bản thỏa thuận". */
export function useAgreementEvidence(disputeId: string) {
  const path = { params: { path: { disputeId } } }
  return useQuery(
    evidenceQuery(disputeId, 'agreement', () => unwrap(apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/agreement', path))),
  )
}

/** "Tiêu chí trong báo cáo bàn giao". */
export function useCriteriaEvidence(disputeId: string) {
  const path = { params: { path: { disputeId } } }
  return useQuery(
    evidenceQuery(disputeId, 'criteria', () => unwrap(apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/criteria', path))),
  )
}

/** "Duyệt và yêu cầu sửa". */
export function useDecisionsEvidence(disputeId: string) {
  const path = { params: { path: { disputeId } } }
  return useQuery(
    evidenceQuery(disputeId, 'decisions', () => unwrap(apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/decisions', path))),
  )
}

/** "Thanh toán": totals and refunds, never per-party parts. */
export function usePaymentsEvidence(disputeId: string) {
  const path = { params: { path: { disputeId } } }
  return useQuery(
    evidenceQuery(disputeId, 'payments', () => unwrap(apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/payments', path))),
  )
}

/** "Cảnh báo thay đổi". */
export function useDriftEvidence(disputeId: string) {
  const path = { params: { path: { disputeId } } }
  return useQuery(
    evidenceQuery(disputeId, 'drift', () => unwrap(apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/drift', path))),
  )
}

/** "Nhật ký kiểm toán": the Job's Audit Log, 50 entries a page. */
export function useEvidenceAudit(disputeId: string, page: number) {
  return useQuery({
    queryKey: [...EVIDENCE_QUERY_KEY, disputeId, 'audit', page],
    queryFn: () =>
      unwrap(
        apiClient.GET('/api/v1/admin/disputes/{disputeId}/evidence/audit', {
          params: { path: { disputeId }, query: { page } },
        }),
      ),
    retry: false,
    staleTime: Infinity,
    // The pager stays while the next page loads.
    placeholderData: keepPreviousData,
  })
}

/** A chat's pages of 50, newest first; the next one holds what was said before this one's first message. */
export function olderPage(page: { hasOlder: boolean; items: { id: string }[] }): string | undefined {
  return page.hasOlder && page.items.length > 0 ? page.items[0].id : undefined
}

/**
 * "Trao đổi nhóm": in a Self-mentored Job there is no Job Chat, so the Dispute's grant reads the Crew Chat in its place
 * (Story 25.7c); the same audited read, kept as the other tabs are.
 */
export function useCrewChatDisputeEvidence(jobId: string) {
  return useInfiniteQuery({
    queryKey: [...EVIDENCE_QUERY_KEY, 'crew-chat', jobId],
    queryFn: ({ pageParam }) =>
      unwrap(
        apiClient.GET('/api/v1/boards/{boardId}/crew-chat/messages', {
          params: { path: { boardId: jobId }, query: { before: pageParam } },
        }),
      ),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: olderPage,
    retry: false,
    staleTime: Infinity,
  })
}

/** "Trò chuyện": the Job Chat, which `chat` serves under the assignee's grant and audits. */
export function useJobChatEvidence(jobId: string) {
  return useInfiniteQuery({
    queryKey: [...EVIDENCE_QUERY_KEY, 'job-chat', jobId],
    queryFn: ({ pageParam }) =>
      unwrap(
        apiClient.GET('/api/v1/jobs/{jobId}/chat/messages', {
          params: { path: { jobId }, query: { before: pageParam } },
        }),
      ),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: olderPage,
    retry: false,
    staleTime: Infinity,
  })
}
