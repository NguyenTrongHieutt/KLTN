import { Link } from 'react-router'
import { TestTag } from '@/components/TestTag'
import { youAreText } from '@/features/job/jobRoleApi'
import { t } from '@/i18n/t'
import { formatDayMonth } from '@/lib/dates'
import { formatVnd } from '@/lib/money'
import { cn } from '@/lib/utils'
import type { BalanceLine } from './paymentApi'
import { CELL_LABEL, finalText, hasMentorLine, partyName, pendingText, pendingTone } from './partText'
import { Card } from '@/components/ui/card'
import { StatusBadge } from '@/components/ui/status-badge'

/**
 * The reader's own lines (FR-44, AD-15, AD-20, UX-DR106): MEN-7's and a Crew member's JOB-7. Each line is a Job and Milestone with the role held there: the reader's part with its
 * percentage, a zero part at 0 VND, or a split still pending, whose pooled amount shows as "Chờ phân chia" and counts in
 * no Balance, with the way to JOB-10. The Crew's parts show only on a line whose split names the reader its Mentor,
 * and only with `crew`. With `left`, for one Job's lines, each role reads as JOB-H's for a member who left ("· đã
 * rời"). The page computes no money: every figure is the server's.
 */
export function PartLines({
  lines,
  crew,
  job = true,
  left,
}: {
  lines: BalanceLine[]
  crew: boolean
  job?: boolean
  left?: boolean
}) {
  const crewColumn = crew && hasMentorLine(lines)
  return (
    <Card padding="none" className="relative overflow-x-auto">
      <table className="w-full text-left text-body-sm max-md:block md:min-w-[640px]">
        <thead className="text-caption text-muted-foreground max-md:sr-only">
          <tr className="border-b border-border">
            <th scope="col" className="px-4 py-2 font-semibold">
              {t(job ? 'screen.payment.balance.job' : 'screen.payment.balance.milestone')}
            </th>
            <th scope="col" className="px-4 py-2 font-semibold">
              {t('screen.payment.balance.date')}
            </th>
            <th scope="col" className="px-4 py-2 font-semibold">
              {t('screen.payment.amount')}
            </th>
            <th scope="col" className="px-4 py-2 font-semibold">
              {t('screen.payment.balance.yourPart')}
            </th>
            {crewColumn && (
              <th scope="col" className="px-4 py-2 font-semibold">
                {t('screen.payment.balance.crew')}
              </th>
            )}
            <th scope="col" className="px-4 py-2 font-semibold">
              {t('screen.payment.balance.terms')}
            </th>
          </tr>
        </thead>
        <tbody className="max-md:block">
          {lines.map((line, index) => (
            <tr key={`${line.milestoneId}-${index}`} className="border-b border-border align-top last:border-b-0 max-md:flex max-md:flex-col max-md:gap-1.5 max-md:p-4">
              <td className="px-4 py-2.5 max-md:p-0">
                {/* A cap with wrapping anywhere, so a long title never pushes the amounts out of view. */}
                <div className="max-w-80 min-w-48 wrap-anywhere">
                  {job && <p className="font-semibold">{line.jobTitle || t('screen.payment.balance.deletedJob')}</p>}
                  <p className={cn(job ? 'text-caption text-muted-foreground' : 'font-semibold')}>
                    {line.milestoneTitle
                      ? t('screen.payment.balance.milestoneLine', { n: line.number, title: line.milestoneTitle })
                      : t('screen.payment.balance.milestoneNumber', { n: line.number })}
                  </p>
                  {line.role && (
                    <p className="text-caption text-muted-foreground">{youAreText({ role: line.role, left })}</p>
                  )}
                </div>
              </td>
              <td data-label={t('screen.payment.balance.date')} className={cn('px-4 py-2.5 max-md:p-0', CELL_LABEL)}>
                {formatDayMonth(line.releasedAt)}
              </td>
              <td data-label={t('screen.payment.amount')} className={cn('px-4 py-2.5 tabular-nums max-md:p-0', CELL_LABEL)}>
                {formatVnd(line.baseAmountVnd)} <TestTag />
              </td>
              <td data-label={t('screen.payment.balance.yourPart')} className={cn('px-4 py-2.5 tabular-nums max-md:p-0', CELL_LABEL)}>
                {line.pending ? <Pending line={line} /> : <Part line={line} />}
              </td>
              {crewColumn && (
                <td data-label={t('screen.payment.balance.crew')} className={cn('px-4 py-2.5 max-md:p-0', CELL_LABEL)}>
                  {line.role === 'MENTOR' && line.crew.length > 0 ? (
                    line.crew.map((part, partIndex) => (
                      <p key={`${part.name}-${partIndex}`} className="tabular-nums">
                        <span className="wrap-anywhere">{partyName(part)}</span> {formatVnd(part.amountVnd)} <TestTag />
                        {part.percent != null && (
                          <span className="text-caption text-muted-foreground">
                            {' '}
                            · {t('screen.payment.balance.percent', { n: part.percent })}
                          </span>
                        )}
                      </p>
                    ))
                  ) : (
                    <NoValue />
                  )}
                </td>
              )}
              <td data-label={t('screen.payment.balance.terms')} className={cn('px-4 py-2.5 max-md:p-0', CELL_LABEL)}>
                <Terms line={line} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </Card>
  )
}

/** A cell with nothing to hold says so, so it does not read as data that failed to load. */
function NoValue() {
  return <span className="text-muted-foreground">—</span>
}

/** The split's version and how it became final. */
function Terms({ line }: { line: BalanceLine }) {
  const final =
    !line.pending && line.status === 'FINAL' ? finalText(line.finality, line.finalAt, line.role === 'CREW') : undefined
  if (line.splitVersionNo == null && !final) {
    return <NoValue />
  }
  return (
    <>
      {line.splitVersionNo != null && <p>{t('screen.payment.balance.version', { n: line.splitVersionNo })}</p>}
      {final && <p className="text-caption text-muted-foreground">{final}</p>}
    </>
  )
}

function Part({ line }: { line: BalanceLine }) {
  return (
    <>
      {formatVnd(line.yourPartVnd)} <TestTag />
      {line.yourPercent != null && (
        <p className="text-caption text-muted-foreground">
          {t('screen.payment.balance.percent', { n: line.yourPercent })}
        </p>
      )}
    </>
  )
}

/** EXPERIENCE.md's "{amount} THỬ NGHIỆM của Giai đoạn {n} đang chờ phân chia", with the way to JOB-10. */
function Pending({ line }: { line: BalanceLine }) {
  return (
    <div className="flex flex-col items-start gap-1">
      <StatusBadge tone={pendingTone(line.status)}>{pendingText(line.status)}</StatusBadge>
      <p className="text-caption text-muted-foreground">
        {formatVnd(line.baseAmountVnd)} <TestTag /> {t('screen.split.ofMilestonePending', { n: line.number })}
      </p>
      <Link
        to={`/cong-viec/${line.jobId}/phan-chia/${line.milestoneId}`}
        className="text-caption text-primary underline-offset-4 hover:underline"
      >
        {t('screen.payment.balance.openSplit')}
      </Link>
    </div>
  )
}
