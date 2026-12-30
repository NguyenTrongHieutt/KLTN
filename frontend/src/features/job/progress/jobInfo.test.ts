import { describe, expect, it } from 'vitest'
import { hasJobInfo } from './jobInfo'
import type { JobProgress } from './progressApi'

const progress = (state: string, mentorName: string) => ({ state, mentorName }) as JobProgress

describe('whether "Thông tin công việc" has anything to say', () => {
  it.each([
    ['a running Job has a deadline ahead', 'ACTIVE', '', true, true],
    ['an ended Job names its Mentor', 'CLOSED', 'Đỗ Mạnh Hùng', false, true],
    ['an ended Self-mentored Job names its Customer, who has a name', 'CLOSED', 'Trần Thu Lan', true, true],
    ['an ended Self-mentored Job with no name to show has nothing', 'CLOSED', '', true, false],
    ['a Cancelled one likewise', 'CANCELLED', '', true, false],
  ])('%s', (_, state, mentorName, selfMentored, expected) => {
    expect(hasJobInfo(progress(state, mentorName), selfMentored)).toBe(expected)
  })
})
