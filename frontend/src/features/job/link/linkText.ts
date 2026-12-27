import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { problemMessage } from '@/lib/problemMessage'
import { checkProblem } from '@/features/product/productText'

/** The repository checklist, in the server's order; each item names the reasons that fail it (AD-13, FR-7). */
export const CHECKS: { label: MessageKey; reasons: string[] }[] = [
  { label: 'screen.job.link.checkSourceApp', reasons: ['SOURCE_APP_MISSING', 'SOURCE_APP_WRONG_REPOSITORY'] },
  { label: 'screen.job.link.checkFound', reasons: ['REPO_NOT_FOUND'] },
  { label: 'screen.job.link.checkAdmin', reasons: ['NO_ADMIN_PERMISSION'] },
  { label: 'screen.job.link.checkNotLinked', reasons: ['REPO_ALREADY_LINKED'] },
  { label: 'screen.job.link.checkContent', reasons: ['REPO_UNSUPPORTED_CONTENT'] },
  { label: 'screen.job.link.checkSize', reasons: ['REPO_TOO_LARGE'] },
]

/** The refusals about the Source App, which the install section answers. */
export const SOURCE_APP_REASONS = ['SOURCE_APP_MISSING', 'SOURCE_APP_WRONG_REPOSITORY']

/** The workflow file's refusals, which the workflow card answers. */
export const WORKFLOW_REASONS = ['WORKFLOW_MISSING', 'WORKFLOW_MISMATCH']

/** The answer that sends the step back to the GitHub gate: no linked account (FR-80). */
export const GATE_REASON = 'GITHUB_NOT_LINKED'

/** The reason of an API refusal, or none. */
export function reasonOf(error: unknown): string {
  return error instanceof ApiError ? (error.problem.reason ?? '') : ''
}

/**
 * The link's refusals that the Job words: the link window, and the team's contributors (FR-13, FR-81, the author's
 * decision of 2026-12-10).
 */
const JOB_REASONS = ['REPOSITORY_LINK_FIXED', 'TEAM_MEMBER_IS_CONTRIBUTOR', 'REPOSITORY_CONTRIBUTORS_UNKNOWN']

/**
 * A refused "Liên kết" or "Kiểm tra" in plain words: the Job's own refusals in the Job's words, every repository check
 * as `product` words it (the "Kiểm tra" limit with when to try again).
 */
export function linkProblem(error: unknown): string {
  return JOB_REASONS.includes(reasonOf(error)) ? problemMessage(error, { module: 'job' }).text : checkProblem(error)
}

/** The Job's own refusals of a link at the closing choice that no other link gives (R95, R96, Story 26.8). */
const CLOSING_REASONS = ['WORKFLOW_FILES_CHANGED', 'GITHUB_UNAVAILABLE']

/**
 * A refused "Liên kết" at the closing choice: the refusals of that step in its own words, every other as
 * {@link linkProblem} words it. Only the link command is worded here: "Kiểm tra" answers as `product` does.
 */
export function closingLinkProblem(error: unknown): string {
  const reason = reasonOf(error)
  if (reason === 'REPOSITORY_LINK_FIXED') {
    return t('screen.job.link.closing.fixed')
  }
  if (reason === 'REPOSITORY_HAS_RUNNING_JOB') {
    return t('screen.job.link.closing.runningJob')
  }
  return CLOSING_REASONS.includes(reason) ? problemMessage(error, { module: 'job' }).text : linkProblem(error)
}

/** The pasted address's `owner/name`, as the copy names it; empty for an address that is not GitHub's. */
export function repositoryOf(url: string): { owner: string; name: string } | undefined {
  const match = /github\.com\/([A-Za-z0-9-]+)\/([A-Za-z0-9._-]+?)(?:\.git)?(?:[/?#]|$)/i.exec(url.trim())
  return match ? { owner: match[1], name: match[2] } : undefined
}
