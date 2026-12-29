import { TermHint } from '@/components/TermHint'
import { DescriptionList } from '@/components/ui/description-list'
import type { Histories } from '@/features/reputation/historyApi'
import { HistoryRegion } from '@/features/reputation/RoleHistories'
import { t } from '@/i18n/t'
import type { FitMetrics as Metrics } from './applicationApi'
import { fitRows, profileFacts } from './fitRows'

/**
 * The Fit metrics (AD-17, X12, UX-DR101) on a Bid card and in CUS-12: each metric on its own line with its formula as a
 * Term hint, "Chưa có dữ liệu" when empty, and the Rating as Mentor and the month joined beside them, which wait for
 * the histories in short. No combined score, rank, or "best" mark, and nothing orders the cards by them.
 */
export function FitMetricsList({
  metrics,
  histories,
  username,
  memberSince,
}: {
  metrics: Metrics | undefined
  histories: Histories
  /** The bidder's GitHub username, whose history the Rating comes from; absent for one who unlinked it. */
  username: string | undefined
  memberSince: string | undefined
}) {
  // A failed read of the histories: the Rating's line says it was not read, since "Chưa có lượt chấm sao" would be a
  // claim nothing was read for. On a card the error and "Thử lại" stand under "Lịch sử" (UX-DR26); CUS-12's Sheet has
  // no such part. One failed page fails the whole read, so a person whose history did arrive is shown it.
  const history = username ? histories.byUsername.get(username) : undefined
  const unread = username !== undefined && histories.isError && history === undefined
  const read = profileFacts(history, memberSince)
  const facts = (
    <ul className="flex flex-col gap-0.5 text-caption text-muted-foreground">
      {/* The Rating's line is the first fact. */}
      {(unread ? [t('screen.matching.fit.ratingUnread'), ...read.slice(1)] : read).map((fact) => (
        <li key={fact}>{fact}</li>
      ))}
    </ul>
  )
  return (
    <div className="flex flex-col gap-2">
      <DescriptionList
        className="text-body-sm"
        items={fitRows(metrics).map((row) => ({ term: <TermHint term={row.term} />, value: row.value }))}
      />
      {username && !unread && history === undefined ? <HistoryRegion histories={histories}>{facts}</HistoryRegion> : facts}
      <p className="text-caption text-muted-foreground">{t('screen.matching.fit.note')}</p>
    </div>
  )
}
