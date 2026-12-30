import { beforeEach, describe, expect, it } from 'vitest'
import { formatCalendarDayMonth, formatDayMonth, formatDayMonthTime, formatDeadlineDay, pinToday } from './dates'

// A short date drops the year only in the current one, so these read against a set day (the shared setup pins
// another day of 2026 before each test, and pins it again after these).
beforeEach(() => {
  pinToday('2026-12-29T05:00:00Z')
})

describe('formatDeadlineDay', () => {
  it('reads a deadline at the end of a day in Vietnam as that day, not the next one', () => {
    // A Milestone due on 08/12: the server sends the instant 00:00 of 09/12 in Vietnam.
    expect(formatDeadlineDay('2026-12-08T17:00:00Z')).toBe('08/12')
    expect(formatDayMonth('2026-12-08T17:00:00Z')).toBe('09/12')
  })

  it.each([
    ['2026-12-08T16:59:00Z', '08/12'],
    ['2026-12-08T17:00:01Z', '09/12'],
    ['2026-12-08T17:01:00Z', '09/12'],
    ['2026-10-20T10:00:00Z', '20/10'],
  ])('leaves any other deadline on its own day: %s', (instant, day) => {
    expect(formatDeadlineDay(instant)).toBe(day)
  })
})

describe('a short date of another year than the current one', () => {
  it('carries its year, and a date of this year does not', () => {
    expect(formatCalendarDayMonth('2026-12-29')).toBe('29/12')
    expect(formatCalendarDayMonth('2027-01-20')).toBe('20/01/2027')
    expect(formatDayMonth('2025-11-20T03:00:00Z')).toBe('20/11/2025')
    expect(formatDayMonthTime('2026-12-25T10:38:00Z')).toBe('17:38 25/12')
    expect(formatDayMonthTime('2027-01-09T03:00:00Z')).toBe('10:00 09/01/2027')
    expect(formatDeadlineDay('2027-01-04T03:00:00Z')).toBe('04/01/2027')
  })

  it('reads the year from the clock when no day is pinned', () => {
    pinToday()
    const year = new Intl.DateTimeFormat('en', { timeZone: 'Asia/Ho_Chi_Minh', year: 'numeric' }).format(new Date())
    expect(formatCalendarDayMonth(`${year}-03-05`)).toBe('05/03')
    expect(formatCalendarDayMonth(`${Number(year) + 1}-03-05`)).toBe(`05/03/${Number(year) + 1}`)
  })

  it('takes the year in Vietnam, not in UTC', () => {
    // 00:30 of 01/01/2027 in Vietnam.
    expect(formatDayMonth('2026-12-31T17:30:00Z')).toBe('01/01/2027')
    // The end of 31/12/2026: still this year.
    expect(formatDeadlineDay('2026-12-31T17:00:00Z')).toBe('31/12')
  })
})
