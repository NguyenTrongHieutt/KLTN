import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage } from '@/lib/problemMessage'

/**
 * What a refused command says: a Self-mentored submit past the Drafts the day still allows (`429 FOLLOW_UP_LIMIT`, R80,
 * the author's decision of 2026-12-10) its own sentence. With none left today it says from when (`Retry-After`), since
 * deleting cannot help; with some left it says to keep that many, which also covers more follow-ups than a whole day
 * allows. Anything else as the shared mapping says.
 */
export function followUpProblem(error: unknown, now: Date = new Date()): string {
  if (error instanceof ApiError && error.problem.reason === 'FOLLOW_UP_LIMIT') {
    const problem = error.problem
    const time = error.retryAfter
      ? formatDayMonthTime(new Date(now.getTime() + error.retryAfter * 1000).toISOString())
      : ''
    const remaining = problem.remaining ?? 0
    const perDay = problem.perDay ?? 0
    if (remaining === 0) {
      return t('screen.followUps.limitToday', { perDay, time })
    }
    return t('reason.delivery.FOLLOW_UP_LIMIT', { remaining, count: problem.count ?? 0, perDay })
  }
  return problemMessage(error, { module: 'delivery' }).text
}
