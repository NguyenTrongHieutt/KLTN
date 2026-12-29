/**
 * Dates as Vietnamese readers expect them, in Vietnam's time zone (Conventions, Time): the server
 * sends instants, and the client only formats them; it never computes a deadline. The pattern is
 * built from parts, because ICU's `vi-VN` separators differ between runtimes. A short date (`dd/MM`) is of the
 * current year; one of another year carries it, `dd/MM/yyyy` (EXPERIENCE.md, Voice and Tone).
 */
const parts = new Intl.DateTimeFormat('vi-VN', {
  timeZone: 'Asia/Ho_Chi_Minh',
  day: '2-digit',
  month: '2-digit',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})

function fields(instant: string): Record<string, string> {
  const values: Record<string, string> = {}
  for (const part of parts.formatToParts(new Date(instant))) {
    values[part.type] = part.value
  }
  return values
}

const dated = new Intl.DateTimeFormat('vi-VN', {
  timeZone: 'Asia/Ho_Chi_Minh',
  day: '2-digit',
  month: '2-digit',
  year: 'numeric',
})

/** The moment a short date is read against. */
let today = (): Date => new Date()

/**
 * For the tests only (`test/setup.ts`): reads short dates against `at`, or against the clock again when it is left
 * out. Their fixtures hold fixed dates, which would gain a year in the first January after they were written.
 */
export function pinToday(at?: string): void {
  today = at === undefined ? () => new Date() : () => new Date(at)
}

/** What a short date of `year` adds after its month: nothing for the current year in Vietnam, else "/2027". */
function otherYear(year: string): string {
  return year === fields(today().toISOString()).year ? '' : `/${year}`
}

/** "09:41". */
export function formatTime(instant: string): string {
  const { hour, minute } = fields(instant)
  return `${hour}:${minute}`
}

/** "01/10/2026": the day of an instant, in Vietnam. */
export function formatDate(instant: string): string {
  const values: Record<string, string> = {}
  for (const part of dated.formatToParts(new Date(instant))) {
    values[part.type] = part.value
  }
  return `${values.day}/${values.month}/${values.year}`
}

/** "07/2026": the month and year of an instant, in Vietnam. */
export function formatMonthYear(instant: string): string {
  const values: Record<string, string> = {}
  for (const part of dated.formatToParts(new Date(instant))) {
    values[part.type] = part.value
  }
  return `${values.month}/${values.year}`
}

/** "30/09/2027": a calendar date the server sends as `YYYY-MM-DD`, with no time zone to apply. */
export function formatCalendarDate(date: string): string {
  const [year, month, day] = date.split('-')
  return `${day}/${month}/${year}`
}

/** "20/11", or "20/11/2027": the day of a calendar date the server sends as `YYYY-MM-DD`. */
export function formatCalendarDayMonth(date: string): string {
  const [year, month, day] = date.split('-')
  return `${day}/${month}${otherYear(year)}`
}

/** "23/10", or "23/10/2027". */
export function formatDayMonth(instant: string): string {
  const { day, month, year } = fields(instant)
  return `${day}/${month}${otherYear(year)}`
}

/**
 * "08/12" for a deadline: the last day on which the action is still in time. A deadline at the end of a day is the
 * instant 00:00 of the next day in Vietnam, and read as that next day it would promise one day too many: a Milestone
 * due on 08/12 read "Hạn 09/12" (seen 2026-11-24).
 */
export function formatDeadlineDay(instant: string): string {
  const at = new Date(instant)
  const { hour, minute } = fields(instant)
  const endOfDay = hour === '00' && minute === '00' && at.getTime() % 60_000 === 0
  return formatDayMonth(endOfDay ? new Date(at.getTime() - 1).toISOString() : instant)
}

/** "14:05 23/10", as vi-VN writes a time and a date; "14:05 23/10/2027" in another year. */
export function formatDayMonthTime(instant: string): string {
  const { hour, minute } = fields(instant)
  return `${hour}:${minute} ${formatDayMonth(instant)}`
}
