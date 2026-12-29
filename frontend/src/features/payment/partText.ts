import type { StatusTone } from '@/components/ui/status-badge'
import { t } from '@/i18n/t'
import { formatDate } from '@/lib/dates'
import type { BalanceLine } from './paymentApi'

/** Whether a line's split names the reader its Mentor: only such a line lists the Crew's parts. */
export function hasMentorLine(lines: BalanceLine[]): boolean {
  return lines.some((line) => line.role === 'MENTOR')
}

/**
 * EXPERIENCE.md's final state of a split: "Đã chốt ngày {date} · {how}", the Mentor alone's, or in a Self-mentored Job
 * the one member's, which reads "bạn nhận 100%" to that member (`member`) and "thành viên nhận 100%" to the reader of
 * the Job's money, who takes no part.
 */
export function finalText(
  finality: BalanceLine['finality'],
  finalAt: string | undefined,
  member = false,
): string | undefined {
  if (!finality || !finalAt) {
    return undefined
  }
  if (finality === 'MENTOR_ONLY') {
    return t('screen.split.state.mentorOnly')
  }
  if (finality === 'SOLE_MEMBER') {
    return t(member ? 'screen.split.state.soleMember' : 'screen.split.state.soleMemberCm')
  }
  const how =
    finality === 'CONFIRMED'
      ? t('screen.split.how.confirmed')
      : finality === 'DEADLINE'
        ? t('screen.split.how.deadline')
        : t('screen.split.how.decision')
  return t('screen.split.final', { date: formatDate(finalAt), how })
}

/** "Chờ phân chia", or "Đang chờ quản trị viên xem xét" while a Split Resolution holds it (UX-DR106). */
export function pendingText(status: BalanceLine['status']): string {
  return status === 'IN_RESOLUTION' ? t('screen.split.state.inResolution') : t('screen.payment.balance.pending')
}

/** The tone of a pending split's chip: in progress, or a problem while a Split Resolution holds it. */
export function pendingTone(status: BalanceLine['status']): StatusTone {
  return status === 'IN_RESOLUTION' ? 'problem' : 'progress'
}

const PAYMENT_TONE: Record<string, StatusTone> = {
  // A Payment Order's states (AD-14).
  OPEN: 'progress',
  PAID: 'done',
  UNAPPLIED: 'waiting',
  FAILED: 'problem',
  EXPIRED: 'neutral',
  VOIDED: 'neutral',
  // A refund's, as the history lists it (FR-43).
  REQUESTED: 'progress',
  CONFIRMED: 'done',
}

/** The one status-to-tone map of a Payment Order or a refund, so JOB-7 and "Lịch sử thanh toán" agree. */
export function paymentTone(status: string): StatusTone {
  return PAYMENT_TONE[status] ?? 'neutral'
}

/** A party's name as JOB-10 shows it: an erased person, or one nothing names any more. */
export function partyName(part: { name: string; erased: boolean }): string {
  return part.name || (part.erased ? t('screen.split.erased') : t('screen.split.noName'))
}

/**
 * A payment table's rows stack below 768 px (DESIGN.md, Data table): the header row is then for screen readers only,
 * and each cell names its column from `data-label`.
 */
export const CELL_LABEL =
  'max-md:before:mr-2 max-md:before:text-caption max-md:before:text-muted-foreground max-md:before:content-[attr(data-label)]'
