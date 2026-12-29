import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { Application } from './applicationApi'
import { bidStateText } from './bidText'
import { crewApplicationStateText } from './crewText'
import type { Signals } from './recommendationApi'
import { SignalChips } from './SignalChips'

const closedBid = (endReason: Application['endReason']) => ({ status: 'CLOSED', endReason }) as Application

describe('a closed bid says why it ended', () => {
  it('reads the reason as the jobs list does, and keeps its own words for a bid the user withdrew', () => {
    expect(bidStateText(closedBid('NOT_SELECTED'))).toBe('Khách hàng đã chọn người khác')
    expect(bidStateText(closedBid('JOB_LAPSED'))).toBe('Tin đã hết hạn')
    expect(bidStateText({ status: 'WITHDRAWN', endReason: 'WITHDRAWN' } as Application)).toBe(
      'Bạn đã rút đơn chào giá này',
    )
  })
})

describe('a Crew Application to a Self-mentored Job names the Customer (FR-85)', () => {
  const pending = { status: 'PENDING', lapsesAt: '2026-11-03T03:00:00Z' } as const

  it('says who reads a pending application', () => {
    expect(crewApplicationStateText(pending)).toBe('Đã gửi · chờ người hướng dẫn xem · hết hạn ngày 03/11')
    expect(crewApplicationStateText(pending, true)).toBe('Đã gửi · chờ khách hàng xem · hết hạn ngày 03/11')
  })
})

describe('the shared Skills chip of a Recommendation (AD-17)', () => {
  it('names three Skills and counts the rest', () => {
    const signals = {
      sharedSkills: ['React', 'Supabase', 'Stripe', 'Docker', 'Figma'],
      jobTypeMatches: [],
      newcomer: false,
    } as Signals

    render(<SignalChips signals={signals} />)

    expect(screen.getByText('Hợp với React, Supabase, Stripe +2')).toBeInTheDocument()
  })
})
