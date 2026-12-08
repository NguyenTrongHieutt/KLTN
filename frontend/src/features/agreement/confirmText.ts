import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { problemMessage } from '@/lib/problemMessage'

/**
 * What a refused confirmation says: a stale page, a draft that changed since it was shared (R82: the Customer's change of
 * the repository link counts, so the Agreement must be sent again), or the usual sentence.
 */
export function confirmFailed(error: unknown, alone = false): string {
  if (error instanceof ApiError && error.problem.code === 'STALE') {
    return t('error.STALE')
  }
  if (error instanceof ApiError && error.problem.reason === 'DRAFT_CHANGED') {
    return t(alone ? 'screen.agreement.alone.draftChanged' : 'screen.agreement.review.draftChangedMentor')
  }
  return problemMessage(error, { module: 'job', action: t('screen.agreement.review.confirmAction') }).text
}
