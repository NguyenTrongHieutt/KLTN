import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { Toaster } from '@/components/Toaster'
import { useCancellation } from '@/features/job/cancellation/cancellationApi'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { DisputeSection, DisputeTrigger, FrozenBanner } from './DisputeSection'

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

function renderSection() {
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Toaster>
        {/* The Job header draws the button and the page the panel; here both stand side by side. */}
        <DisputeTrigger jobId="j1" />
        <DisputeSection jobId="j1" />
      </Toaster>
    </QueryClientProvider>,
  )
}

const customerJob = {
  id: 'j1',
  productId: 'pr1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'ACTIVE',
  title: 'Sửa sổ đặt bàn',
  jobTypes: ['BUG_FIX'],
  skills: [],
  screenshots: [],
  createdAt: '2026-10-12T03:00:00Z',
  updatedAt: '2026-10-18T03:00:00Z',
  version: 12,
  agreementShared: true,
  agreementConfirmed: true,
  canCancelSelection: false,
}

const progress = {
  boardId: 'j1',
  title: 'Sửa sổ đặt bàn',
  state: 'ACTIVE',
  productName: 'Sổ đặt bàn Quán Mây',
  mentorName: 'Đỗ Mạnh Hùng',
  audience: 'CUSTOMER',
  milestones: [],
  crew: [],
  assessment: false,
}

const open = {
  id: 'd1',
  openedBy: 'CUSTOMER',
  mine: true,
  reason: 'Giai đoạn chưa đạt',
  concern: 'HELD_MILESTONE',
  milestoneId: 'm1',
  openedAt: '2026-10-20T03:00:00Z',
  statementDueAt: '2026-10-25T03:00:00Z',
  statements: [],
  canState: false,
}

describe('JOB-1 statements (FR-52, Story 15.1)', () => {
  it('lets the other side send its statement once', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const mentorOpen = { ...open, mine: false, canState: true }
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'MENTOR', canOpen: false, open: mentorOpen }),
      'POST /api/v1/boards/j1/dispute/statement': async (request) => {
        sent.push(await request.json())
        return json({
          jobId: 'j1',
          audience: 'MENTOR',
          canOpen: false,
          open: {
            ...mentorOpen,
            canState: false,
            statements: [{ side: 'MENTOR', mine: true, text: 'Khách đổi yêu cầu giữa chừng.', submittedAt: '2026-10-21T03:00:00Z' }],
          },
        })
      },
    })
    renderSection()

    await user.type(await screen.findByLabelText(/Trình bày của bạn/), 'Khách đổi yêu cầu giữa chừng.')
    await user.click(screen.getByRole('button', { name: 'Gửi trình bày' }))

    expect(await screen.findByText('Khách đổi yêu cầu giữa chừng.', { selector: 'p' })).toBeInTheDocument()
    expect(sent).toEqual([{ text: 'Khách đổi yêu cầu giữa chừng.' }])
    expect(screen.queryByRole('button', { name: 'Gửi trình bày' })).toBeNull()
  })
})

/** A Self-mentored Job's Dispute as one of its three readers reads it (Story 25.7c). */
const selfView = (audience: 'CUSTOMER' | 'CREW', overrides: object = {}) => ({
  jobId: 'j1',
  audience,
  selfMentored: true,
  onSide: audience === 'CREW',
  canOpen: false,
  open: null,
  ...overrides,
})

const customerStatement = {
  side: 'CUSTOMER',
  mine: false,
  text: 'Giai đoạn chưa chạy được trên máy quán.',
  submittedAt: '2026-10-21T03:00:00Z',
}

const crewStatement = {
  side: 'CREW',
  mine: true,
  text: 'Chúng tôi đã sửa đúng theo thỏa thuận.',
  submittedAt: '2026-10-22T03:00:00Z',
}

describe('JOB-1 Disputes of a Self-mentored Job (AD-47, Story 25.7c)', () => {
  it('names the Crew, never a Mentor, to the Customer who reads a Dispute', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/boards/j1/dispute': () =>
        json(
          selfView('CUSTOMER', {
            open: {
              ...open,
              openedBy: 'CREW',
              mine: false,
              reason: 'Khách đổi yêu cầu giữa chừng',
              canState: true,
              statements: [{ ...crewStatement, mine: false }],
            },
          }),
        ),
    })
    renderSection()

    expect(await screen.findByText(/Nhóm thực hiện mở tranh chấp lúc/)).toBeInTheDocument()
    expect(screen.getByText('Khách đổi yêu cầu giữa chừng')).toBeInTheDocument()
    expect(screen.getByText(/Nhóm thực hiện trình bày lúc/)).toBeInTheDocument()
    expect(screen.getByLabelText(/Trình bày của bạn/)).toBeInTheDocument()
    expect(document.body.textContent).not.toMatch(/người hướng dẫn/i)
  })

  it('says in the open dialog that the other side is the Crew', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/boards/j1/dispute': () => json(selfView('CUSTOMER', { canOpen: true })),
    })
    renderSection()

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    expect(within(dialog).getByText(/Tranh chấp này là giữa bạn và nhóm thực hiện/)).toBeInTheDocument()
    expect(within(dialog).getByText(/Nhóm thực hiện có một khoảng thời gian/)).toBeInTheDocument()
    expect(dialog.textContent).not.toMatch(/người hướng dẫn/i)
  })

  it('lets a member open a Dispute while a Milestone holds money', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () => json(selfView('CREW', { canOpen: true })),
      'POST /api/v1/boards/j1/disputes': async (request) => {
        sent.push(await request.json())
        return json(
          selfView('CREW', { open: { ...open, openedBy: 'CREW', mine: true, canState: false, reason: 'Khách không nghiệm thu' } }),
          201,
        )
      },
    })
    renderSection()

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    expect(within(dialog).getByText(/giữa nhóm thực hiện và khách hàng/)).toBeInTheDocument()
    expect(within(dialog).getByText(/Tạm dừng: tiền đang giữ của giai đoạn đó/)).toBeInTheDocument()
    expect(within(dialog).getByText(/Khách hàng có một khoảng thời gian/)).toBeInTheDocument()
    await user.type(within(dialog).getByLabelText('Lý do'), 'Khách không nghiệm thu')
    await user.click(within(dialog).getByRole('button', { name: 'Mở tranh chấp' }))

    await waitFor(() => expect(sent).toEqual([{ reason: 'Khách không nghiệm thu' }]))
    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    expect(screen.getByText(/Nhóm thực hiện mở tranh chấp lúc/)).toBeInTheDocument()
  })

  it('says why a member who left cannot open one', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () => json(selfView('CREW', { canOpen: true })),
      'POST /api/v1/boards/j1/disputes': () => json({ status: 403, code: 'FORBIDDEN', reason: 'ACTIVE_MEMBER_ONLY' }, 403),
    })
    renderSection()

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    await user.type(within(dialog).getByLabelText('Lý do'), 'Khách không nghiệm thu')
    await user.click(within(dialog).getByRole('button', { name: 'Mở tranh chấp' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent(/chỉ thành viên đang trong nhóm và có phần ở giai đoạn đang giữ tiền mới mở được/)
  })

  it('shows a member on the Crew side both statements and sends the Crew side\'s one', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const asked = {
      ...open,
      openedBy: 'CUSTOMER',
      mine: false,
      reason: 'Giai đoạn chưa đạt',
      canState: true,
      statements: [customerStatement],
    }
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () => json(selfView('CREW', { open: asked })),
      'POST /api/v1/boards/j1/dispute/statement': async (request) => {
        sent.push(await request.json())
        return json(
          selfView('CREW', { open: { ...asked, mine: true, canState: false, statements: [customerStatement, crewStatement] } }),
        )
      },
    })
    renderSection()

    expect(await screen.findByText('Giai đoạn chưa đạt')).toBeInTheDocument()
    expect(screen.getByText(customerStatement.text)).toBeInTheDocument()
    expect(screen.getByText(/Nhóm thực hiện chỉ có một trình bày: thành viên nào gửi trước/)).toBeInTheDocument()
    await user.type(screen.getByLabelText(/Trình bày của nhóm thực hiện/), crewStatement.text)
    await user.click(screen.getByRole('button', { name: 'Gửi trình bày' }))

    expect(await screen.findByText(crewStatement.text, { selector: 'p' })).toBeInTheDocument()
    expect(sent).toEqual([{ text: crewStatement.text }])
    expect(screen.queryByRole('button', { name: 'Gửi trình bày' })).toBeNull()
  })

  it('shows a member the Crew side\'s statement, with no form, once another member wrote it', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () =>
        json(
          selfView('CREW', {
            open: {
              ...open,
              openedBy: 'CUSTOMER',
              mine: true,
              canState: false,
              statements: [customerStatement, crewStatement],
            },
          }),
        ),
    })
    renderSection()

    expect(await screen.findByText(crewStatement.text)).toBeInTheDocument()
    expect(screen.getByText(customerStatement.text)).toBeInTheDocument()
    expect(screen.getByText(/Một thành viên đã gửi trình bày cho cả nhóm thực hiện/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi trình bày' })).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
  })

  it('tells a member who joined after it opened only that a Dispute is open', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () =>
        json(
          selfView('CREW', {
            onSide: false,
            open: { ...open, openedBy: 'CUSTOMER', mine: false, reason: 'Giai đoạn chưa đạt', statements: [] },
          }),
        ),
    })
    renderSection()

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    expect(screen.getByText(/vì bạn vào nhóm sau khi tranh chấp được mở/)).toBeInTheDocument()
    expect(screen.queryByText('Giai đoạn chưa đạt')).toBeNull()
    expect(screen.queryByText(/mở tranh chấp lúc/)).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('shows a normal Job\'s Crew member the banner alone, as before', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/boards/j1/dispute': () =>
        json({
          jobId: 'j1',
          audience: 'CREW',
          selfMentored: false,
          onSide: false,
          canOpen: false,
          open: { ...open, mine: false, statements: [customerStatement] },
        }),
    })
    renderSection()

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng mở tranh chấp lúc/)).toBeInTheDocument()
    expect(screen.queryByText(customerStatement.text)).toBeNull()
    expect(screen.queryByText('Giai đoạn chưa đạt')).toBeNull()
    expect(screen.queryByText(/vì bạn vào nhóm sau/)).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('mounts the section for a member who left and is on the Crew side, and for nobody else', { timeout: 20_000 }, async () => {
    const former = {
      jobId: 'j1',
      title: progress.title,
      state: 'ACTIVE',
      productName: progress.productName,
      mentorName: progress.mentorName,
      former: true,
      canLeave: false,
      codeJob: true,
      partyMilestones: [],
      forfeitMilestones: [],
    }
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json(former),
      'GET /api/v1/boards/j1/dispute': () =>
        json(selfView('CREW', { open: { ...open, openedBy: 'CUSTOMER', mine: false, canState: true, statements: [] } })),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    expect(screen.getByLabelText(/Trình bày của nhóm thực hiện/)).toBeInTheDocument()
  })

  it('draws nothing for a member who left a normal Job', { timeout: 20_000 }, async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () =>
        json({
          jobId: 'j1',
          title: progress.title,
          state: 'ACTIVE',
          productName: progress.productName,
          mentorName: progress.mentorName,
          former: true,
          canLeave: false,
          codeJob: true,
          partyMilestones: [],
          forfeitMilestones: [],
        }),
      'GET /api/v1/boards/j1/dispute': () =>
        json({ jobId: 'j1', audience: 'CREW', selfMentored: false, onSide: false, canOpen: false, open: { ...open, mine: false } }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { name: progress.title })).toBeInTheDocument()
    // The read was made and answered, and the page still draws no section.
    await waitFor(() => expect(seen.some((request) => request.url.includes('/boards/j1/dispute'))).toBe(true))
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(screen.queryByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeNull()
  })
})

describe('JOB-1 Disputes (FR-52, UX-DR22, UX-DR56)', () => {
  it('lets the Customer open a Dispute through the dialog that says what freezes', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: true, open: null }),
      'POST /api/v1/boards/j1/disputes': async (request) => {
        sent.push(await request.json())
        return json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: false, open }, 201)
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    expect(within(dialog).getByText(/Tạm dừng: tiền đang giữ/)).toBeInTheDocument()
    expect(within(dialog).getByText(/Vẫn tiếp tục: trò chuyện/)).toBeInTheDocument()
    await user.type(within(dialog).getByLabelText('Lý do'), 'Giai đoạn chưa đạt')
    await user.click(within(dialog).getByRole('button', { name: 'Mở tranh chấp' }))
    await waitFor(() => expect(sent).toEqual([{ reason: 'Giai đoạn chưa đạt' }]))
    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
  })

  it('shows the Frozen banner to a Crew member, who is never offered the action', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () =>
        json({
          jobId: 'j1',
          title: progress.title,
          state: progress.state,
          productName: progress.productName,
          mentorName: progress.mentorName,
          former: false,
          canLeave: false,
          codeJob: true,
          partyMilestones: [],
          forfeitMilestones: [],
        }),
      'GET /api/v1/boards/j1/progress': () => json({ ...progress, audience: 'CREW' }),
      'GET /api/v1/boards/j1/dispute': () =>
        json({ jobId: 'j1', audience: 'CREW', canOpen: false, open: { ...open, mine: false } }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng mở tranh chấp lúc/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Mở tranh chấp' })).toBeNull()
  })

  it('says on a Job tab other than Tổng quan that the Job is frozen, with the way to the Dispute', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: false, open }),
    })
    render(
      <QueryClientProvider client={createQueryClient()}>
        <MemoryRouter>
          <Toaster>
            <DisputeTrigger jobId="j1" />
            <FrozenBanner jobId="j1" />
          </Toaster>
        </MemoryRouter>
      </QueryClientProvider>,
    )

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toHaveAttribute('role', 'status')
    expect(screen.getByRole('link', { name: 'Xem tranh chấp' })).toHaveAttribute('href', '/cong-viec/j1#tranh-chap')
    expect(screen.queryByRole('button', { name: 'Mở tranh chấp' })).toBeNull()
  })

  it.each([
    ['says on "Phân chia tiền" what a Dispute does not pause of a split', '/cong-viec/j1/phan-chia', 'Tranh chấp không tạm dừng việc phân chia tiền: thời hạn soạn và thời hạn xác nhận không dừng vì tranh chấp, và khi phân chia đã chốt, tiền vẫn được chuyển theo phần chia.'],
    [
      'says on "Tuyển thành viên" that the signing and application deadlines go on',
      '/cong-viec/j1/tuyen-thanh-vien',
      'Tranh chấp không tạm dừng thời hạn ký cam kết và thời hạn của đơn xin vào nhóm.',
    ],
    ['adds nothing on another tab', '/cong-viec/j1/thanh-toan', null],
  ])('%s', { timeout: 20_000 }, async (_, path, sentence) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: false, open }),
    })
    render(
      <QueryClientProvider client={createQueryClient()}>
        <MemoryRouter initialEntries={[path]}>
          <FrozenBanner jobId="j1" />
        </MemoryRouter>
      </QueryClientProvider>,
    )

    expect(await screen.findByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeInTheDocument()
    // One sentence at most, and the one of this tab: each names the Dispute as what does not pause it.
    expect(screen.queryAllByText(/^Tranh chấp không tạm dừng/)).toHaveLength(sentence ? 1 : 0)
    if (sentence) {
      expect(screen.getByText(sentence)).toBeInTheDocument()
    }
  })

  it('says the Dispute is open without waiting for what it reads again', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let reads = 0
    fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: true, open: null }),
      'POST /api/v1/boards/j1/disputes': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: false, open }, 201),
      // The page's own read answers; the one the open Dispute asks for never does.
      'GET /api/v1/boards/j1/cancellation': () => (reads++ === 0 ? json({}) : new Promise<Response>(() => {})),
    })
    function CancellationProbe() {
      useCancellation('j1')
      return null
    }
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <DisputeTrigger jobId="j1" />
          <CancellationProbe />
        </Toaster>
      </QueryClientProvider>,
    )

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    await waitFor(() => expect(reads).toBe(1))
    await user.type(within(dialog).getByLabelText('Lý do'), 'Giai đoạn chưa đạt')
    await user.click(within(dialog).getByRole('button', { name: 'Mở tranh chấp' }))

    expect(await screen.findByText('Đã mở tranh chấp. Tiền và thời hạn đang tạm dừng.')).toBeInTheDocument()
    expect(reads).toBe(2)
  })

  it('reads the Job’s cancellation again once a Dispute is opened', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: true, open: null }),
      'POST /api/v1/boards/j1/disputes': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: false, open }, 201),
      'GET /api/v1/boards/j1/cancellation': () => json({}),
    })
    const reads = () => seen.filter((request) => request.url.endsWith('/boards/j1/cancellation')).length
    /** A tab's card on the page that holds the cancellation, so an invalidation reads it again. */
    function CancellationProbe() {
      useCancellation('j1')
      return null
    }
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <DisputeTrigger jobId="j1" />
          <CancellationProbe />
        </Toaster>
      </QueryClientProvider>,
    )

    await user.click(await screen.findByRole('button', { name: 'Mở tranh chấp' }))
    const dialog = await screen.findByRole('dialog', { name: 'Mở tranh chấp?' })
    await waitFor(() => expect(reads()).toBe(1))
    await user.type(within(dialog).getByLabelText('Lý do'), 'Giai đoạn chưa đạt')
    await user.click(within(dialog).getByRole('button', { name: 'Mở tranh chấp' }))

    await waitFor(() => expect(reads()).toBe(2))
  })

  it('draws no Frozen line while no Dispute is open', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () => json({ jobId: 'j1', audience: 'CUSTOMER', canOpen: true, open: null }),
    })
    render(
      <QueryClientProvider client={createQueryClient()}>
        <MemoryRouter>
          <Toaster>
            <DisputeTrigger jobId="j1" />
            <FrozenBanner jobId="j1" />
          </Toaster>
        </MemoryRouter>
      </QueryClientProvider>,
    )

    expect(await screen.findByRole('button', { name: 'Mở tranh chấp' })).toBeInTheDocument()
    expect(screen.queryByText('Đang tranh chấp — tiền và mọi thời hạn tạm dừng')).toBeNull()
  })

  it('keeps an earlier decision, and offers the button again, when the Job goes on and may be disputed again', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/boards/j1/dispute': () =>
        json({
          jobId: 'j1',
          audience: 'CUSTOMER',
          canOpen: true,
          open: null,
          decided: {
            id: 'd0',
            decidedAt: '2026-10-18T03:00:00Z',
            nextState: 'CONTINUE',
            releaseVnd: 2_000_000,
            refundVnd: 500_000,
            reasoning: 'Phần đã bàn giao đúng một phần.',
          },
        }),
    })
    renderSection()

    // The sentence alone is the live region, not the box that holds the reasoning and its "Xem thêm".
    expect(await screen.findByText(/Tranh chấp đã được phân xử lúc/)).toHaveAttribute('role', 'status')
    expect(screen.getByText(/Giải ngân:/)).toHaveTextContent('2.000.000 VND')
    expect(screen.getByText(/Hoàn lại:/)).toHaveTextContent('500.000 VND')
    expect(screen.getByText('Lý do: Phần đã bàn giao đúng một phần.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Mở tranh chấp' })).toBeInTheDocument()
    expect(document.querySelectorAll('#tranh-chap')).toHaveLength(1)
  })

  it('says the System opened it when a lock left the Job unable to go on (FR-59)', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(customerJob),
      'GET /api/v1/boards/j1/progress': () => json(progress),
      'GET /api/v1/boards/j1/dispute': () =>
        json({
          jobId: 'j1',
          audience: 'CUSTOMER',
          canOpen: false,
          open: { ...open, openedBy: 'SYSTEM', mine: false, reason: 'Một bên tham gia bị khóa tài khoản' },
        }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText(/Nền tảng mở tranh chấp lúc .* vì một bên tham gia bị khóa tài khoản/)).toBeInTheDocument()
  })
})
