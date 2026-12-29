import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { followUpProblem } from './followUpProblem'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

afterEach(() => {
  vi.unstubAllGlobals()
})

const customerJob = {
  id: 'j1',
  productId: 'pr1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'ACTIVE',
  title: 'Đánh giá sổ đặt bàn',
  jobTypes: ['ASSESSMENT'],
  skills: [],
  screenshots: [],
  createdAt: '2026-10-12T03:00:00Z',
  updatedAt: '2026-10-20T03:00:00Z',
  version: 12,
  agreementShared: true,
  agreementConfirmed: true,
  canCancelSelection: false,
}

const mentorJob = {
  id: 'j1',
  title: 'Đánh giá sổ đặt bàn',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'ACTIVE',
  version: 12,
  jobTypes: ['ASSESSMENT'],
  selectedAt: '2026-10-18T03:00:00Z',
  codeJob: false,
  commitEmailNoticeAcknowledged: true,
  agreementConfirmed: true,
}

/** The Customer's answer: `assessment` is false for them whatever the Job's type, so the section cannot hang on it. */
const progress = {
  boardId: 'j1',
  title: 'Đánh giá sổ đặt bàn',
  state: 'ACTIVE',
  productName: 'Sổ đặt bàn Quán Mây',
  mentorName: 'Đỗ Mạnh Hùng',
  audience: 'CUSTOMER',
  milestones: [],
  crew: [],
  assessment: false,
}

const followUp = {
  id: 'f1',
  recommendationText: 'Đề xuất số 2: nhắc lịch trước giờ hẹn',
  title: 'Thêm nhắc lịch',
  jobTypes: ['NEW_FEATURE'],
  skillIds: ['s1'],
  scope: 'Nhắc khách trước giờ hẹn.',
  criteria: ['Khách nhận nhắc trước 1 giờ'],
  effortDays: 5,
  status: 'DRAFTING',
  draftJobId: null,
}

const followUps = (overrides: object = {}) => ({
  jobId: 'j1',
  audience: 'MENTOR',
  available: true,
  submitted: false,
  followUps: [],
  skillIds: ['s1'],
  ...overrides,
})

describe('JOB-1 follow-up Jobs (FR-11, UX-DR16)', () => {
  it('lets the Mentor draft a follow-up naming its recommendation and send it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'MENTOR', assessment: true }),
      'GET /api/v1/boards/j1/follow-ups': () => json(followUps()),
      'POST /api/v1/boards/j1/follow-ups': async (request) => {
        sent.push(await request.json())
        return json(followUps({ followUps: [followUp] }), 201)
      },
      'POST /api/v1/boards/j1/follow-ups/submit': () =>
        json(followUps({ submitted: true, followUps: [{ ...followUp, status: 'SUBMITTED' }] })),
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Công việc tiếp theo' })).closest('section')!
    expect(within(section).getByText(/những đề xuất bạn đã nêu/)).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Gửi khách hàng' })).toBeDisabled()
    await user.click(within(section).getByRole('button', { name: 'Thêm công việc tiếp theo' }))
    await user.type(within(section).getByLabelText('Tiêu đề'), 'Thêm nhắc lịch')
    await user.click(within(section).getByLabelText('Tính năng mới'))
    await user.type(within(section).getByLabelText('Phạm vi'), 'Nhắc khách trước giờ hẹn.')
    await user.type(within(section).getByLabelText(/Tiêu chí nghiệm thu đề xuất/), 'Khách nhận nhắc trước 1 giờ')
    await user.type(within(section).getByLabelText('Ước lượng công sức (ngày)'), '5')
    // The draft names the recommendation it follows, so "Lưu" waits for it even with everything else filled.
    expect(within(section).getByRole('button', { name: 'Lưu' })).toBeDisabled()
    await user.type(
      within(section).getByLabelText(/Đề xuất bạn đang làm tiếp/),
      'Đề xuất số 2: nhắc lịch trước giờ hẹn',
    )
    expect(within(section).getByRole('button', { name: 'Lưu' })).toBeEnabled()
    await user.click(within(section).getByRole('button', { name: 'Lưu' }))
    await waitFor(() =>
      expect(sent).toEqual([
        {
          recommendationText: 'Đề xuất số 2: nhắc lịch trước giờ hẹn',
          title: 'Thêm nhắc lịch',
          jobTypes: ['NEW_FEATURE'],
          skillIds: ['s1'],
          scope: 'Nhắc khách trước giờ hẹn.',
          criteria: ['Khách nhận nhắc trước 1 giờ'],
          effortDays: 5,
        },
      ]),
    )
    expect(await within(section).findByText('Tính năng mới · Khoảng 5 ngày')).toBeInTheDocument()
    expect(within(section).getByText('Đề xuất số 2: nhắc lịch trước giờ hẹn')).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Gửi khách hàng' }))
    expect(await within(section).findByText(/Đã gửi khách hàng/)).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Thêm công việc tiếp theo' })).toBeNull()
  })

  it('says under its field which limit holds "Lưu" off', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'MENTOR', assessment: true }),
      'GET /api/v1/boards/j1/follow-ups': () => json(followUps({ followUps: [followUp] })),
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Công việc tiếp theo' })).closest('section')!
    await user.click(within(section).getByRole('button', { name: 'Sửa' }))
    const save = within(section).getByRole('button', { name: 'Lưu' })
    expect(save).toBeEnabled()

    const criteria = within(section).getByLabelText(/Tiêu chí nghiệm thu đề xuất/)
    await user.clear(criteria)
    await user.click(criteria)
    await user.paste('a'.repeat(301))
    expect(within(section).getByText('Mỗi tiêu chí chỉ được tối đa 300 ký tự.')).toBeInTheDocument()
    expect(criteria).toHaveAttribute('aria-invalid', 'true')
    expect(save).toBeDisabled()

    await user.clear(criteria)
    await user.paste(Array.from({ length: 11 }, (_, index) => `Tiêu chí ${index + 1}`).join('\n'))
    expect(within(section).getByText('Chỉ được tối đa 10 tiêu chí.')).toBeInTheDocument()
    expect(save).toBeDisabled()

    await user.clear(criteria)
    await user.paste('Khách nhận nhắc trước 1 giờ')
    const effort = within(section).getByLabelText('Ước lượng công sức (ngày)')
    await user.clear(effort)
    await user.type(effort, '400')
    expect(within(section).getByText('Hãy nhập số ngày nguyên từ 1 đến 365.')).toBeInTheDocument()
    expect(save).toBeDisabled()
  })

  it('lets the Customer open a follow-up as a Draft Job Post', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/follow-ups': () =>
        json(
          followUps({
            audience: 'CUSTOMER',
            submitted: true,
            followUps: [
              { ...followUp, status: 'SUBMITTED' },
              { ...followUp, id: 'f2', recommendationText: 'Đề xuất số 1', title: 'Sửa lỗi trùng bàn', status: 'SUBMITTED' },
            ],
          }),
        ),
      'POST /api/v1/follow-ups/f1/open': () => json({ draftJobId: 'd1' }),
      'POST /api/v1/follow-ups/f2/discard': () =>
        json(
          followUps({
            audience: 'CUSTOMER',
            submitted: true,
            followUps: [
              { ...followUp, status: 'SUBMITTED' },
              { ...followUp, id: 'f2', recommendationText: 'Đề xuất số 1', title: 'Sửa lỗi trùng bàn', status: 'DISCARDED' },
            ],
          }),
        ),
    })
    const router = renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Công việc tiếp theo' })).closest('section')!
    const skipped = within(section).getByText('Sửa lỗi trùng bàn').closest('li')!
    await user.click(within(skipped).getByRole('button', { name: 'Bỏ qua' }))
    expect(await within(section).findByText('Đã bỏ qua')).toBeInTheDocument()
    const opened = within(section).getByText('Thêm nhắc lịch').closest('li')!
    await user.click(within(opened).getByRole('button', { name: 'Mở để đăng tin' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/cong-viec/d1'))
  })

  describe('in a Self-mentored Job (AD-47)', () => {
    const selfRoutes = (view: () => object) => ({
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/follow-ups': () => json(view()),
    })

    it('lets the Customer draft the follow-ups and turn them into their own Drafts', { timeout: 20_000 }, async () => {
      const user = userEvent.setup()
      let submitted = false
      fakeBackend(signedInUser, {
        ...selfRoutes(() =>
          followUps({
            audience: 'CUSTOMER',
            selfMentored: true,
            submitted,
            followUps: [{ ...followUp, status: submitted ? 'OPENED' : 'DRAFTING', draftJobId: submitted ? 'd1' : null }],
          }),
        ),
        'POST /api/v1/boards/j1/follow-ups/submit': () => {
          submitted = true
          return json(
            followUps({
              audience: 'CUSTOMER',
              selfMentored: true,
              submitted: true,
              followUps: [{ ...followUp, status: 'OPENED', draftJobId: 'd1' }],
            }),
          )
        },
      })
      renderAt('/cong-viec/j1')

      const section = (await screen.findByRole('heading', { level: 2, name: 'Công việc tiếp theo' })).closest('section')!
      expect(within(section).getByText(/thành một bản nháp tin đăng của bạn/)).toBeInTheDocument()
      const item = within(section).getByText('Thêm nhắc lịch').closest('li')!
      expect(within(item).getByRole('button', { name: 'Sửa' })).toBeInTheDocument()
      expect(within(item).getByRole('button', { name: 'Xóa' })).toBeInTheDocument()
      expect(within(section).queryByRole('button', { name: 'Mở để đăng tin' })).toBeNull()
      expect(within(section).queryByRole('button', { name: 'Bỏ qua' })).toBeNull()
      expect(within(section).queryByRole('button', { name: 'Gửi khách hàng' })).toBeNull()
      await user.click(within(section).getByRole('button', { name: 'Tạo bản nháp tin đăng' }))
      const dialog = await screen.findByRole('dialog', { name: 'Tạo bản nháp tin đăng?' })
      expect(within(dialog).getByText(/trở thành một bản nháp tin đăng của bạn/)).toBeInTheDocument()
      await user.click(within(dialog).getByRole('button', { name: 'Tạo bản nháp tin đăng' }))
      const link = await within(section).findByRole('link', { name: 'Xem bản nháp' })
      expect(link).toHaveAttribute('href', '/cong-viec/d1')
      expect(within(section).getByText('Đã mở thành bản nháp tin đăng')).toBeInTheDocument()
      expect(within(section).queryByRole('button', { name: 'Sửa' })).toBeNull()
      expect(within(section).queryByRole('button', { name: 'Tạo bản nháp tin đăng' })).toBeNull()
    })

    it('offers nothing before the Assessment Job has accepted work', { timeout: 20_000 }, async () => {
      fakeBackend(
        signedInUser,
        selfRoutes(() => followUps({ audience: 'CUSTOMER', selfMentored: true, available: false })),
      )
      renderAt('/cong-viec/j1')

      await screen.findByRole('heading', { level: 1 })
      expect(screen.queryByRole('heading', { level: 2, name: 'Công việc tiếp theo' })).toBeNull()
    })
  })
})

describe('followUpProblem', () => {
  it('says how many Drafts to keep, or from when with none left today, and leaves other refusals to the mapping', () => {
    const now = new Date('2026-12-10T03:00:00Z')
    const limited = new ApiError(
      429,
      { code: 'RATE_LIMITED', reason: 'FOLLOW_UP_LIMIT', remaining: 1, count: 3, perDay: 5 },
      7200,
    )
    expect(followUpProblem(limited, now)).toBe(
      'Mỗi công việc tiếp theo thành một bản nháp, và mỗi ngày bạn tạo được tối đa 5 bản nháp. Hôm nay bạn còn tạo được 1 bản nháp nhưng đang gửi 3 công việc. Hãy xóa bớt còn 1 rồi gửi.',
    )
    // With none left today, deleting cannot help: only the time does.
    const spent = new ApiError(
      429,
      { code: 'RATE_LIMITED', reason: 'FOLLOW_UP_LIMIT', remaining: 0, count: 2, perDay: 5 },
      7200,
    )
    expect(followUpProblem(spent, now)).toBe(
      `Hôm nay bạn đã tạo đủ 5 bản nháp công việc, nên chưa gửi được các công việc tiếp theo. Hãy gửi từ ${formatDayMonthTime('2026-12-10T05:00:00.000Z')}.`,
    )
    const none = new ApiError(400, { code: 'VALIDATION', reason: 'NO_FOLLOW_UPS' })
    expect(followUpProblem(none, now)).not.toContain('bản nháp')
  })
})
