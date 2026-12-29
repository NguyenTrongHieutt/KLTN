import { formatDate, formatTime } from '@/lib/dates'

/** "14:05 23/10/2026": when something happened, on a record that is kept for years, so the year is said. */
export function formatRecordTime(instant: string): string {
  return `${formatTime(instant)} ${formatDate(instant)}`
}
