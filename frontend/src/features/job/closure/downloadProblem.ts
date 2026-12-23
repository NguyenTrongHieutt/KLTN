import { t } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { problemMessage, type ProblemText } from '@/lib/problemMessage'

/** How long a Job waits after ten addresses when the answer names no `Retry-After`: the window itself. */
const WINDOW_SECONDS = 600

/**
 * What a refused "Tải mã về máy" says (Story 26.8): past ten addresses in ten minutes (`429 DOWNLOAD_LIMIT`) the
 * download's own sentence with the time `Retry-After` gives, since the shared sentence for a rate limit names no
 * reason; anything else as the shared mapping says.
 */
export function downloadProblem(error: unknown, now: Date = new Date()): ProblemText {
  if (error instanceof ApiError && error.problem.reason === 'DOWNLOAD_LIMIT') {
    const seconds = error.retryAfter ?? WINDOW_SECONDS
    const time = formatDayMonthTime(new Date(now.getTime() + seconds * 1000).toISOString())
    return { text: t('reason.repo.DOWNLOAD_LIMIT', { time }) }
  }
  return problemMessage(error, { module: 'repo' })
}
