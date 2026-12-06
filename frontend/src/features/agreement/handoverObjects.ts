import { t, type MessageKey } from '@/i18n/t'
import { ApiError } from '@/lib/apiClient'
import { reasonMessage } from '@/lib/problemMessage'
import { orderedObjects, type HandoverObject } from './agreementChecks'

/** "Mã nguồn · Tệp": what a Milestone hands over, in the server's order, with `separator` between the names. */
export function objectNames(objects: readonly HandoverObject[], separator = ' · '): string {
  return orderedObjects(objects)
    .map((object) => t(`screen.agreement.objects.${object}` as MessageKey))
    .join(separator)
}

/**
 * The sentence for a refused `CODE` (`400 VALIDATION`, reason `CODE_NEEDS_REPOSITORY`): `problemMessage` answers a
 * validation with a count of marked fields, so the screens that save objects read this reason first.
 */
export function codeRefusal(error: unknown): string | undefined {
  return error instanceof ApiError && error.problem.code === 'VALIDATION' && error.problem.reason === 'CODE_NEEDS_REPOSITORY'
    ? reasonMessage('job', error.problem.reason)
    : undefined
}
