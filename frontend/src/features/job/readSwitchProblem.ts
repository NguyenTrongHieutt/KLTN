import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage, type ProblemText } from '@/lib/problemMessage'

/**
 * What a refused change says: past three switch-ons in 24 hours (`429 READ_SWITCH_LIMIT`, the author's decision of
 * 2026-12-10) the switch's own sentence with the time `Retry-After` gives; anything else as the shared mapping says.
 */
export function switchProblem(error: unknown, now: Date = new Date()): ProblemText {
  if (error instanceof ApiError && error.problem.reason === 'READ_SWITCH_LIMIT' && error.retryAfter) {
    const time = formatDayMonthTime(new Date(now.getTime() + error.retryAfter * 1000).toISOString())
    return { text: t('reason.repo.READ_SWITCH_LIMIT', { time }) }
  }
  return problemMessage(error, { module: 'repo' })
}
