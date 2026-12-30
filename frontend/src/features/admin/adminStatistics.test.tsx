import { render, screen, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import type { Session } from '@/features/identity/api'
import { administratorAccount, fakeBackend, json } from '@/test/fakeBackend'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const minutes = (n: number) => new Date(Date.now() + n * 60_000).toISOString()

const administrator: Session = {
  status: 'SIGNED_IN',
  privacyNoticeVersion: '2.0',
  selfMentoredJobs: false,
  account: administratorAccount,
  administrator: {
    email: 'phuong@vibefix.vn',
    displayName: 'Hà Phương',
    idleExpiresAt: minutes(30),
    absoluteExpiresAt: minutes(480),
  },
}

afterEach(() => {
  vi.unstubAllGlobals()
})

const overview = {
  failedOperations: { count: 0 },
  stalledEvents: { count: 0 },
  activeAdministrators: 2,
  disputes: { count: 0 },
  lowFeedback: { count: 0 },
  lowCustomerFeedback: { count: 0 },
  failedExecutions: { count: 0 },
}

describe('ADM-9 statistics (FR-62)', () => {
  it('shows each group with its labels and keeps the private-feedback figure back', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({
          groups: [
            {
              group: 'usersByVerification',
              counts: [
                { key: 'GITHUB', value: 9, unit: 'COUNT' },
                { key: 'LINKEDIN', value: 0, unit: 'COUNT' },
                { key: 'STUDENT', value: 4, unit: 'COUNT' },
              ],
            },
            {
              group: 'usersByJobRole',
              counts: [
                { key: 'CREW', value: 6, unit: 'COUNT' },
                { key: 'CUSTOMER', value: 12, unit: 'COUNT' },
                { key: 'MENTOR', value: 3, unit: 'COUNT' },
              ],
            },
            {
              group: 'acceptances',
              counts: [
                { key: 'AUTOMATIC', value: 2, unit: 'COUNT' },
                { key: 'MANUAL', value: 5, unit: 'COUNT' },
              ],
            },
            { group: 'privateFeedback', counts: [] },
            { group: 'privateFeedbackOnCustomers', counts: [] },
          ],
        }),
    })
    renderAt('/quan-tri/thong-ke')

    // Story 20.3 (UX-DR110): users by Verification and by the roles they hold per Job, with no row per role on the account.
    const verified = await screen.findByRole('region', { name: 'Người dùng theo xác minh' })
    expect(within(verified).getByText('Đã liên kết GitHub')).toBeInTheDocument()
    expect(within(verified).getByText('9')).toBeInTheDocument()
    expect(within(verified).getByText('Đã xác minh LinkedIn')).toBeInTheDocument()
    expect(within(verified).getByText('Sinh viên đã xác minh')).toBeInTheDocument()
    const roles = screen.getByRole('region', { name: 'Người dùng theo vai trò trong công việc' })
    expect(within(roles).getByText('Khách hàng')).toBeInTheDocument()
    expect(within(roles).getByText('12')).toBeInTheDocument()
    expect(within(roles).getByText('Người hướng dẫn')).toBeInTheDocument()
    expect(within(roles).getByText('Thành viên nhóm')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Người dùng theo vai trò' })).not.toBeInTheDocument()
    const acceptances = screen.getByRole('region', { name: 'Nghiệm thu' })
    expect(within(acceptances).getByText('Tự động')).toBeInTheDocument()
    expect(screen.getByText(/Chưa đủ 5 đánh giá kín từ 3 người hướng dẫn/)).toBeInTheDocument()
    // The feedback about Customers who led their own Jobs is a group of its own, held back the same way.
    const customers = screen.getByRole('region', { name: 'Đánh giá kín về khách hàng tự hướng dẫn' })
    expect(within(customers).getByText(/Chưa đủ 5 đánh giá kín về 3 khách hàng tự hướng dẫn/)).toBeInTheDocument()
  })

  it('shows the figure about Customers who led their own Jobs once it is allowed', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({
          groups: [
            {
              group: 'privateFeedbackOnCustomers',
              counts: [
                { key: 'COUNT', value: 6, unit: 'COUNT' },
                { key: 'AVERAGE_TENTHS', value: 34, unit: 'AVERAGE_TENTHS' },
              ],
            },
          ],
        }),
    })
    renderAt('/quan-tri/thong-ke')

    const customers = await screen.findByRole('region', { name: 'Đánh giá kín về khách hàng tự hướng dẫn' })
    expect(within(customers).getByText('Số đánh giá')).toBeInTheDocument()
    expect(within(customers).getByText('Trung bình (sao)')).toBeInTheDocument()
    expect(within(customers).getByText('3,4')).toBeInTheDocument()
  })
})

describe('ADM-9 rows (FR-62)', () => {
  it('orders Job states as a Job lives and shows no locked account as 0', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({
          groups: [
            {
              group: 'jobsByState',
              // The order the server sends: a group's keys by name.
              counts: [
                { key: 'ACTIVE', value: 1, unit: 'COUNT' },
                { key: 'CLOSED', value: 2, unit: 'COUNT' },
                { key: 'DRAFT', value: 3, unit: 'COUNT' },
                { key: 'OPEN', value: 4, unit: 'COUNT' },
              ],
            },
            { group: 'lockedAccounts', counts: [] },
          ],
        }),
    })
    renderAt('/quan-tri/thong-ke')

    const states = await screen.findByRole('region', { name: 'Công việc theo trạng thái' })
    expect(Array.from(states.querySelectorAll('dt'), (term) => term.textContent)).toEqual([
      'Nháp',
      'Đang tuyển',
      'Đang làm',
      'Đã kết thúc',
    ])
    const locked = screen.getByRole('region', { name: 'Tài khoản bị khóa' })
    expect(within(locked).getByText('Đang khóa').nextElementSibling).toHaveTextContent('0')
  })
})

describe('ADM-9 Self-mentored Jobs and handover returns (FR-62, Story 25.8)', () => {
  it('labels the mode group, the Self-mentoring Customers, the returns, and days with one decimal and no bar', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({
          groups: [
            {
              group: 'jobsByMode',
              counts: [
                { key: 'NORMAL', value: 8, unit: 'COUNT' },
                { key: 'SELF_MENTORED', value: 3, unit: 'COUNT' },
              ],
            },
            {
              group: 'usersByJobRole',
              counts: [
                { key: 'CUSTOMER', value: 12, unit: 'COUNT' },
                { key: 'SELF_MENTOR', value: 2, unit: 'COUNT' },
              ],
            },
            {
              group: 'milestones',
              counts: [
                // The order the server sends: a group's keys by name.
                { key: 'AVERAGE_DAYS_LATE', value: 32, unit: 'DAYS_TENTHS' },
                { key: 'LATE', value: 5, unit: 'COUNT' },
                { key: 'OVERDUE', value: 1, unit: 'COUNT' },
                { key: 'RETURNED', value: 4, unit: 'COUNT' },
                { key: 'RETURNS', value: 6, unit: 'COUNT' },
              ],
            },
          ],
        }),
    })
    renderAt('/quan-tri/thong-ke')

    const modes = await screen.findByRole('region', { name: 'Công việc đã đăng theo hình thức hướng dẫn' })
    expect(within(modes).getByText('Tìm người hướng dẫn')).toBeInTheDocument()
    expect(within(modes).getByText('Khách hàng tự hướng dẫn')).toBeInTheDocument()
    expect(within(modes).getByText('8')).toBeInTheDocument()
    expect(within(modes).getByText('3')).toBeInTheDocument()
    const roles = screen.getByRole('region', { name: 'Người dùng theo vai trò trong công việc' })
    expect(within(roles).getByText('Khách hàng tự hướng dẫn')).toBeInTheDocument()
    expect(within(roles).getByText('2')).toBeInTheDocument()
    const milestones = screen.getByRole('region', { name: 'Giai đoạn' })
    expect(within(milestones).getByText('Giai đoạn có bàn giao bị trả lại')).toBeInTheDocument()
    expect(within(milestones).getByText('Số lượt trả lại bàn giao')).toBeInTheDocument()
    expect(within(milestones).getByText('Giai đoạn đã nghiệm thu có lần bàn giao đầu trễ hạn')).toBeInTheDocument()
    expect(within(milestones).getByText('Số ngày trễ trung bình của lần bàn giao đầu trễ hạn (giai đoạn đã nghiệm thu)')).toBeInTheDocument()
    expect(within(milestones).getByText('3,2 ngày')).toBeInTheDocument()
    // Days have no natural maximum, so only the four counts get a bar.
    const rows = within(milestones).getByText('Số ngày trễ trung bình của lần bàn giao đầu trễ hạn (giai đoạn đã nghiệm thu)').closest('div')!.parentElement!
    expect(rows.querySelector('[aria-hidden="true"]')).toBeNull()
    expect(milestones.querySelectorAll('[aria-hidden="true"]')).toHaveLength(4)
  })

  it('reads days as a figure alone, however large', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({ groups: [{ group: 'milestones', counts: [{ key: 'AVERAGE_DAYS_LATE', value: 1255, unit: 'DAYS_TENTHS' }] }] }),
    })
    renderAt('/quan-tri/thong-ke')

    const milestones = await screen.findByRole('region', { name: 'Giai đoạn' })
    expect(within(milestones).getByText('125,5 ngày')).toBeInTheDocument()
    expect(milestones.querySelector('[aria-hidden="true"]')).toBeNull()
  })
})

describe('ADM-9 rates and averages (FR-62, Story 17.2)', () => {
  it('reads rates as percentages and averages out of 5, and names nobody', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/statistics': () =>
        json({
          groups: [
            {
              group: 'rates',
              counts: [
                { key: 'COMPLETION', value: 750, unit: 'PERCENT_TENTHS' },
                { key: 'ON_TIME', value: 500, unit: 'PERCENT_TENTHS' },
              ],
            },
            {
              group: 'acceptedMilestones',
              counts: [
                { key: 'FIRST_PASS', value: 2, unit: 'COUNT' },
                { key: 'FIRST_PASS_SHARE', value: 667, unit: 'PERCENT_TENTHS' },
                { key: 'AFTER_REVISION', value: 1, unit: 'COUNT' },
              ],
            },
            {
              group: 'ratings',
              counts: [
                { key: 'CUSTOMER_TO_MENTOR_AVERAGE', value: 45, unit: 'AVERAGE_TENTHS' },
                { key: 'CUSTOMER_TO_MENTOR_COUNT', value: 2, unit: 'COUNT' },
              ],
            },
            { group: 'teamIssuesByOutcome', counts: [{ key: 'ESCALATED', value: 1, unit: 'COUNT' }] },
          ],
        }),
    })
    renderAt('/quan-tri/thong-ke')

    const rates = await screen.findByRole('region', { name: 'Tỷ lệ công việc' })
    expect(within(rates).getByText('Hoàn thành (trên số công việc đã kết thúc sau thỏa thuận)')).toBeInTheDocument()
    expect(within(rates).getByText('75,0 %')).toBeInTheDocument()
    expect(within(rates).getByText('50,0 %')).toBeInTheDocument()
    const accepted = screen.getByRole('region', { name: 'Giai đoạn được nghiệm thu' })
    expect(within(accepted).getByText('66,7 %')).toBeInTheDocument()
    expect(within(accepted).getByText('Nghiệm thu sau khi yêu cầu sửa')).toBeInTheDocument()
    const ratings = screen.getByRole('region', { name: 'Đánh giá công khai' })
    expect(within(ratings).getByText('Khách hàng chấm người hướng dẫn: trung bình (sao)')).toBeInTheDocument()
    expect(within(ratings).getByText('4,5')).toBeInTheDocument()
    const issues = screen.getByRole('region', { name: 'Khiếu nại nội bộ theo kết quả' })
    expect(within(issues).getByText('Đã chuyển quản trị viên')).toBeInTheDocument()
  })
})
