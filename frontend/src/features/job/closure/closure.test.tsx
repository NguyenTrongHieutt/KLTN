import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'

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
  updatedAt: '2026-10-18T03:00:00Z',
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

const steps = [
  { party: 'CUSTOMER', name: 'Lan Nguyễn', step: 'CONFIRM_CLOSURE', done: false },
  { party: 'MENTOR', name: 'Đỗ Mạnh Hùng', step: 'CONFIRM_CLOSURE', done: true },
]

const deletion = (overrides: object = {}) => ({
  jobId: 'j1',
  ended: false,
  parties: [
    { party: 'MENTOR', name: 'Đỗ Mạnh Hùng', confirmed: true },
    { party: 'TEAM', name: '', confirmed: false },
  ],
  ...overrides,
})

const closure = (overrides: object = {}) => ({
  selfMentored: false,
  jobId: 'j1',
  state: 'ACTIVE',
  version: 13,
  audience: 'CUSTOMER',
  canPropose: false,
  proposal: {
    id: 'cp1',
    kind: 'AUTOMATIC',
    status: 'OPEN',
    proposer: 'SYSTEM',
    autoConfirmAt: '2026-11-06T03:00:00Z',
    answerBy: '2026-11-06T03:00:00Z',
    customerConfirmed: false,
    mentorConfirmed: true,
    answerable: true,
  },
  steps,
  ...overrides,
})

const crewMe = {
  jobId: 'j1',
  title: 'Sửa lỗi đặt bàn',
  state: 'ACTIVE',
  productName: 'Sổ đặt bàn Quán Mây',
  mentorName: 'Đỗ Mạnh Hùng',
  former: false,
  canLeave: true,
  codeJob: true,
  partyMilestones: [],
  forfeitMilestones: [],
}

describe('JOB-1 closure section (FR-37, FR-67, UX-DR55)', () => {
  it('lets the Customer confirm the System’s proposal and lists every party’s steps', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/closure': () => json(closure()),
      'GET /api/v1/boards/j1/data-deletion': () => json(deletion()),
      'POST /api/v1/boards/j1/closure/confirm': async (request) => {
        sent.push(await request.json())
        return json(closure({ state: 'CLOSED', proposal: { ...closure().proposal, status: 'CONFIRMED', answerable: false } }))
      },
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(within(section).getByText(/Hệ thống sẽ tự xác nhận kết thúc ngày 06\/11/)).toBeInTheDocument()
    expect(within(section).getByText('Khách hàng Lan Nguyễn: xác nhận kết thúc')).toBeInTheDocument()
    expect(
      within(section).getByText('Nhóm thực hiện của người hướng dẫn: xác nhận đã xóa dữ liệu của khách hàng'),
    ).toBeInTheDocument()
    expect(within(section).getByText('Người hướng dẫn Đỗ Mạnh Hùng: xác nhận đã xóa dữ liệu của khách hàng')).toBeInTheDocument()
    expect(within(section).getAllByText('Chưa xong')).toHaveLength(2)
    await user.click(within(section).getByRole('button', { name: 'Xác nhận kết thúc' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xác nhận kết thúc công việc?' })
    expect(within(dialog).getByText(/không hoàn tác được/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận kết thúc' }))
    await waitFor(() => expect(sent).toEqual([{ version: 13 }]))
    expect(await screen.findByRole('heading', { level: 2, name: 'Công việc đã hoàn thành' })).toBeInTheDocument()
  })

  it('lets the Mentor decline the Customer’s proposal', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'MENTOR' }),
      'GET /api/v1/boards/j1/closure': () =>
        json(
          closure({
            audience: 'MENTOR',
            proposal: {
              ...closure().proposal,
              kind: 'PROPOSED',
              proposer: 'CUSTOMER',
              autoConfirmAt: null,
              answerBy: '2026-10-25T03:00:00Z',
              customerConfirmed: true,
              mentorConfirmed: false,
            },
          }),
        ),
      // Story 23.10a: the Mentor's read of the closing choice, which the section renders in the cards' place.
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          id: 'a1',
          status: 'REQUESTED',
          repository: 'quan-may/so-dat-ban',
          productId: 'pr1',
          audience: 'MENTOR',
          choice: { deadlineAt: '2026-11-13T03:00:00Z', near: false, finalMerge: true, selfDownload: true },
        }),
      'POST /api/v1/boards/j1/closure/decline': async (request) => {
        sent.push(await request.json())
        return json(closure({ audience: 'MENTOR', canPropose: true, proposal: null, steps: [] }))
      },
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText('Khách hàng đề nghị kết thúc công việc. Hãy trả lời trước 25/10.')).toBeInTheDocument()
    const section = screen.getByRole('region', { name: 'Kết thúc công việc' })
    expect(await within(section).findByText('Khách hàng đang chọn cách nhận mã (hạn 13/11)')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Từ chối' }))
    await waitFor(() => expect(sent).toEqual([{ version: 13 }]))
    expect(await screen.findByRole('button', { name: 'Đề nghị kết thúc công việc' })).toBeInTheDocument()
  })

  it('shows a Crew member their own step and lets them tick the data-deletion Checklist', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json(crewMe),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'CREW' }),
      'GET /api/v1/boards/j1/closure': () =>
        json(
          closure({
            audience: 'CREW',
            proposal: { ...closure().proposal, answerable: false },
            steps,
          }),
        ),
      'GET /api/v1/boards/j1/data-deletion': () =>
        json(
          deletion({
            ended: true,
            parties: [{ party: 'CREW', name: 'Trần Thảo Vy', confirmed: false }],
            mine: [
              { item: 'NON_CODE_DATA', confirmedAt: '2026-10-20T03:00:00Z' },
              { item: 'PREVIEWS', confirmedAt: null },
            ],
          }),
        ),
      'POST /api/v1/boards/j1/data-deletion/PREVIEWS': () =>
        json(
          deletion({
            ended: true,
            parties: [{ party: 'CREW', name: 'Trần Thảo Vy', confirmed: true }],
            mine: [
              { item: 'NON_CODE_DATA', confirmedAt: '2026-10-20T03:00:00Z' },
              { item: 'PREVIEWS', confirmedAt: '2026-10-20T04:00:00Z' },
            ],
          }),
        ),
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(await within(section).findByText('Trần Thảo Vy: xác nhận đã xóa dữ liệu của khách hàng')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Xác nhận kết thúc' })).toBeNull()
    // R18 (Story 23.7): the item names the local clones and copies of the Customer's private code.
    const done = within(section).getByRole('checkbox', {
      name: /Đã xóa mọi bản clone và bản sao mã riêng tư của khách hàng trên máy của tôi/,
    })
    expect(done).toBeChecked()
    expect(done).toBeDisabled()
    await user.click(within(section).getByRole('checkbox', { name: 'Đã xóa các preview tôi đã triển khai' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xác nhận đã xóa?' })
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận' }))
    await waitFor(() =>
      expect(within(section).getByRole('checkbox', { name: /Đã xóa các preview/ })).toBeChecked(),
    )
  })

  it('shows an active Crew member the read-only line of the closing choice (Story 26.8)', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json({ ...crewMe, state: 'CLOSING', canLeave: false }),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'CREW', state: 'CLOSING' }),
      'GET /api/v1/boards/j1/closure': () =>
        json(
          closure({
            state: 'CLOSING',
            audience: 'CREW',
            proposal: { ...closure().proposal, status: 'CONFIRMED', answerable: false },
          }),
        ),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          id: 'a1',
          status: 'REQUESTED',
          repository: 'quan-may/so-dat-ban',
          productId: 'pr1',
          audience: 'CREW',
          linkedAtClosing: false,
          choice: { deadlineAt: '2026-11-13T03:00:00Z', near: false, finalMerge: true, selfDownload: true },
        }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText('Khách hàng đang chọn cách nhận mã (hạn 13/11)')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Chép mã vào dự án của tôi' })).toBeNull()
  })

  it('keeps the post-Job duties for a Crew member the closed Job released (AD-41)', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW', 'FORMER'),
      'GET /api/v1/jobs/j1/crew/me': () => json({ ...crewMe, state: 'CLOSED', former: true, canLeave: false }),
      'GET /api/v1/boards/j1/closure': () =>
        json(
          closure({
            state: 'CLOSED',
            audience: 'CREW',
            proposal: { ...closure().proposal, status: 'CONFIRMED', answerable: false },
          }),
        ),
      'GET /api/v1/boards/j1/data-deletion': () =>
        json(
          deletion({
            ended: true,
            parties: [{ party: 'CREW', name: 'Trần Thảo Vy', confirmed: false }],
            mine: [
              { item: 'NON_CODE_DATA', confirmedAt: null },
              { item: 'PREVIEWS', confirmedAt: null },
            ],
          }),
        ),
      'GET /api/v1/boards/j1/ratings': () =>
        json({
          jobId: 'j1',
          audience: 'CREW',
          openedAt: '2026-10-20T03:00:00Z',
          endsAt: '2026-11-03T03:00:00Z',
          open: true,
          toRate: [],
          ratings: [],
          hiddenUntil: '2026-11-03T03:00:00Z',
          feedbackDue: true,
          feedbackGiven: false,
        }),
    })
    renderAt('/cong-viec/j1')

    expect(
      await screen.findByText('Bạn không còn tham gia công việc này. Bạn chỉ xem được nội dung trong thời gian đã tham gia.'),
    ).toBeInTheDocument()
    const section = (await screen.findByRole('heading', { level: 2, name: 'Công việc đã hoàn thành' })).closest('section')!
    expect(await within(section).findByRole('checkbox', { name: /Đã xóa mọi bản clone và bản sao mã riêng tư/ })).toBeEnabled()
    expect(await screen.findByRole('group', { name: 'Đánh giá kín người hướng dẫn' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Các giai đoạn' })).not.toBeInTheDocument()
  })

  it('says why a proposal is refused while a Milestone is held', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/closure': () => json(closure({ canPropose: true, proposal: null, steps: [] })),
      'POST /api/v1/boards/j1/closure': () =>
        json({ status: 422, code: 'GUARD_FAILED', reason: 'MILESTONE_HELD' }, 422),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Đề nghị kết thúc công việc' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đề nghị kết thúc công việc?' })
    await user.click(within(dialog).getByRole('button', { name: 'Đề nghị kết thúc công việc' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Còn giai đoạn đang làm nên chưa kết thúc được.')
  })
})

/** The Customer of a Self-mentored Job (role `CUSTOMER_MENTOR`) reading its overview. */
function asCustomerMentor(handlers: Parameters<typeof fakeBackend>[1]) {
  return fakeBackend(signedInUser, {
    ...inEveryJob('CUSTOMER_MENTOR'),
    'GET /api/v1/jobs/j1': () => json({ ...customerJob, selfMentored: true }),
    'GET /api/v1/boards/j1/progress': () => json(progress),
    ...handlers,
  })
}

describe('JOB-1 closure of a Self-mentored Job (Story 25.7, B-06)', () => {
  it('lets the Customer close at once on their word, after a dialog that says so', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    asCustomerMentor({
      'GET /api/v1/boards/j1/closure': () => json(closure({ selfMentored: true, canPropose: true, proposal: null, steps: [] })),
      'POST /api/v1/boards/j1/closure': async (request) => {
        sent.push(await request.json())
        return json(
          closure({
            selfMentored: true,
            state: 'CLOSED',
            canPropose: false,
            proposal: { ...closure().proposal, kind: 'PROPOSED', proposer: 'CUSTOMER', status: 'CONFIRMED', answerable: false },
            steps: [],
          }),
          201,
        )
      },
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(within(section).queryByRole('button', { name: 'Đề nghị kết thúc công việc' })).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Kết thúc công việc' }))
    const dialog = await screen.findByRole('dialog', { name: 'Kết thúc công việc ngay?' })
    expect(within(dialog).getByText(/kết thúc ngay, chỉ cần lời của bạn/)).toBeInTheDocument()
    expect(within(dialog).getByText(/các thành viên nhóm sẽ được báo/)).toBeInTheDocument()
    expect(within(dialog).getByText(/không hoàn tác được/)).toBeInTheDocument()
    expect(within(dialog).queryByText(/bên còn lại|bên kia/)).toBeNull()
    await user.click(within(dialog).getByRole('button', { name: 'Kết thúc công việc' }))
    await waitFor(() => expect(sent).toEqual([{ version: 13 }]))
    expect(await screen.findByRole('heading', { level: 2, name: 'Công việc đã hoàn thành' })).toBeInTheDocument()
  })

  it('asks only the Customer about the System’s proposal, and one confirmation closes it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    asCustomerMentor({
      'GET /api/v1/boards/j1/closure': () =>
        json(closure({ selfMentored: true, proposal: { ...closure().proposal, mentorConfirmed: false } })),
      'POST /api/v1/boards/j1/closure/confirm': async (request) => {
        sent.push(await request.json())
        return json(closure({ selfMentored: true, state: 'CLOSED', proposal: { ...closure().proposal, status: 'CONFIRMED', answerable: false } }))
      },
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(within(section).getByText(/Hệ thống sẽ tự xác nhận kết thúc ngày 06\/11/)).toBeInTheDocument()
    expect(within(section).getByText(/Hệ thống chỉ hỏi bạn/)).toBeInTheDocument()
    // The Customer is the Mentor too: one step, never a second side.
    expect(within(section).getByText('Khách hàng Lan Nguyễn: xác nhận kết thúc')).toBeInTheDocument()
    expect(within(section).queryByText(/Người hướng dẫn Đỗ Mạnh Hùng: xác nhận kết thúc/)).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Xác nhận kết thúc' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xác nhận kết thúc công việc?' })
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận kết thúc' }))
    await waitFor(() => expect(sent).toEqual([{ version: 13 }]))
    expect(await screen.findByRole('heading', { level: 2, name: 'Công việc đã hoàn thành' })).toBeInTheDocument()
  })

  it('lets the Customer decline the System’s proposal, which only withdraws it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    asCustomerMentor({
      'GET /api/v1/boards/j1/closure': () => json(closure({ selfMentored: true })),
      'POST /api/v1/boards/j1/closure/decline': async (request) => {
        sent.push(await request.json())
        return json(closure({ selfMentored: true, canPropose: true, proposal: null, steps: [] }))
      },
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(within(section).getByText(/chỉ rút đề nghị này\. Công việc vẫn đang chạy/)).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Từ chối' }))
    await waitFor(() => expect(sent).toEqual([{ version: 13 }]))
    expect(await within(section).findByRole('button', { name: 'Kết thúc công việc' })).toBeInTheDocument()
    expect(within(section).queryByText(/chỉ rút đề nghị này/)).toBeNull()
  })

  it('leaves a normal Job’s closure screen as it was', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/closure': () => json(closure({ canPropose: true })),
    })
    renderAt('/cong-viec/j1')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Kết thúc công việc' })).closest('section')!
    expect(within(section).getByText('Khách hàng Lan Nguyễn: xác nhận kết thúc')).toBeInTheDocument()
    expect(within(section).getByText('Người hướng dẫn Đỗ Mạnh Hùng: xác nhận kết thúc')).toBeInTheDocument()
    expect(within(section).queryByText(/Hệ thống chỉ hỏi bạn|chỉ rút đề nghị này/)).toBeNull()
    expect(within(section).queryByRole('button', { name: 'Kết thúc công việc' })).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Đề nghị kết thúc công việc' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đề nghị kết thúc công việc?' })
    expect(within(dialog).getByText(/Khi công việc kết thúc, các giai đoạn chưa bắt đầu sẽ bị hủy/)).toBeInTheDocument()
    expect(within(dialog).queryByText(/chỉ cần lời của bạn/)).toBeNull()
  })

  it('says so with Retry when the closure cannot be read', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/closure': () => json({ status: 500, code: 'INTERNAL_ERROR' }, 500),
    })
    renderAt('/cong-viec/j1')

    expect(within(await screen.findByRole('alert')).getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { level: 2, name: 'Kết thúc công việc' })).toBeNull()
  })
})
