import { Alert } from '@/components/ui/alert'
import { t } from '@/i18n/t'
import type { MentorCapacity } from './jobPostApi'

/**
 * Why the user cannot bid right now (FR-13, UX-DR27, UX-DR95), in MEN-3's bid action area in place of "Chào giá làm
 * người hướng dẫn": the Mentor Job limit with its number, the only capacity reason left (Story 21.2: no Team and no
 * free Student is asked for). Browsing stays open.
 */
export function CapacityBanners({ capacity }: { capacity: MentorCapacity | undefined }) {
  if (!capacity || capacity.reasons.length === 0) {
    return null
  }
  return (
    <>
      {capacity.reasons.includes('MENTOR_JOB_LIMIT') && (
        <Alert tone="warning" role="status" title={t('screen.jobPost.jobLimit', { n: capacity.jobLimit })}>
          <p>{t('screen.jobPost.jobLimitBody')}</p>
        </Alert>
      )}
    </>
  )
}
