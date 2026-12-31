import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { Toaster } from '@/components/Toaster'
import { sessionExpiry } from '@/features/identity/sessionExpiry'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { ChangeRequestSection } from './ChangeRequestSection'

vi.mock('@/lib/redirect', () => ({ redirectTo: vi.fn() }))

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
  sessionExpiry.dismiss()
})

const job = {
  id: 'j1',
  productId: 'p1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'ACTIVE',
  title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
  jobTypes: ['BUG_FIX'],
  skills: [],
  screenshots: [],
  createdAt: '2026-10-12T03:00:00Z',
  updatedAt: '2026-10-18T03:00:00Z',
  version: 7,
  mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' },
  canCancelSelection: false,
  agreementShared: true,
  agreementConfirmed: true,
}

const content = {
  scope: 'Sửa lỗi hai khách đặt trùng bàn.',
  priceVnd: 800000,
  codeJob: true,
  assessment: false,
  skills: [],
  milestones: [
    { id: 'm1', title: 'Sửa lỗi trùng giờ', priceVnd: 800000, dueOn: '2026-11-20', revisionRounds: 2, criteria: [] },
  ],
  externalAccess: [],
}

const agreement = {
  versionNo: 1,
  sharedAt: '2026-10-19T03:00:00Z',
  versions: [{ versionNo: 1, sharedAt: '2026-10-19T03:00:00Z' }],
  quote: { priceVnd: 800000, timelineDays: 7 },
  crew: ['minhtq'],
  crewConfirmed: true,
  latestVersionNo: 1,
  comments: [],
  changeRequested: false,
  approvedAt: '2026-10-19T05:00:00Z',
  content,
  confirmed: {
    versionNo: 1,
    draftVersionNo: 1,
    crew: ['minhtq'],
    liveAccessIds: [],
    freezeCommitted: true,
    approvedAt: '2026-10-19T05:00:00Z',
    confirmedAt: '2026-10-19T06:00:00Z',
    content,
  },
}

const milestones = [
  { id: 'm1', number: 1, title: 'Sửa lỗi trùng giờ', dueOn: '2026-11-20', state: 'FUNDED', changeable: true, priceVnd: 800000, held: true, objects: ['CODE'], criteria: [] },
  { id: 'm2', number: 2, title: 'Nhắc lịch', dueOn: '2026-11-30', state: 'ACCEPTED', changeable: false, priceVnd: 800000, held: false, objects: ['CODE'], criteria: [] },
]

const open = (overrides: object = {}) => ({
  id: 'cr1',
  proposer: 'CUSTOMER',
  mine: true,
  description: 'Khách cần thêm thời gian kiểm tra',
  impact: null,
  items: [{ milestoneId: 'm1', number: 1, title: 'Sửa lỗi trùng giờ', oldDueOn: '2026-11-20', newDueOn: '2027-01-20' }],
  status: 'OPEN',
  customerApprovedAt: null,
  mentorConfirmedAt: null,
  agreementVersionNo: null,
  createdAt: '2026-10-20T03:00:00Z',
  closedAt: null,
  changes: { milestones: [], addedMilestones: [], criteria: [] },
  ...overrides,
})

const view = (overrides: object = {}) => ({
  jobId: 'j1',
  audience: 'CUSTOMER',
  version: 7,
  canPropose: true,
  open: null,
  history: [],
  milestones,
  scope: 'Sửa lỗi đặt bàn',
  selfMentored: false,
  assessment: false,
  wantedObjects: [],
  codeAllowed: true,
  ...overrides,
})

const backend = (routes: Record<string, (request: Request) => Response | Promise<Response>>) =>
  fakeBackend(signedInUser, {
    ...inEveryJob('CUSTOMER'),
    'GET /api/v1/jobs/j1': () => json(job),
    'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
    'GET /api/v1/jobs/j1/agreement': () => json(agreement),
    'GET /api/v1/boards/j1/agreement-versions': () =>
      json({
        jobId: 'j1',
        versions: [
          { versionNo: 2, confirmedAt: '2026-10-25T03:00:00Z', scope: 'Sửa lỗi đặt bàn', milestones: [{ id: 'm1', title: 'Sửa lỗi trùng giờ', dueOn: '2027-01-20', criteria: [] }] },
          { versionNo: 1, confirmedAt: '2026-10-19T06:00:00Z', scope: 'Sửa lỗi đặt bàn', milestones: [{ id: 'm1', title: 'Sửa lỗi trùng giờ', dueOn: '2026-11-20', criteria: [] }] },
        ],
      }),
    ...routes,
  })

describe('JOB-6 full Change Requests (FR-36, Story 14.1)', () => {
  it('sends only what changes and shows each change before anyone agrees', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: Record<string, unknown>[] = []
    const planned = {
      id: 'm3',
      number: 3,
      title: 'Báo cáo',
      dueOn: '2026-12-20',
      state: 'PLANNED',
      changeable: true,
      priceVnd: 500000,
      held: false,
      objects: ['CODE'],
      criteria: [{ id: 'c3', statement: 'Có báo cáo tuần', checkSteps: '1. Mở báo cáo.' }],
    }
    const proposed = open({
      items: [],
      changes: {
        milestones: [{ milestoneId: 'm3', number: 3, oldTitle: 'Báo cáo', oldPriceVnd: 500000, priceVnd: 600000, remove: false }],
        addedMilestones: [],
        criteria: [{ kind: 'ADDED', criterionId: 'c9', milestoneNumber: 3, statement: 'Có biểu đồ', checkSteps: '1. Xem biểu đồ.' }],
      },
    })
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ milestones: [...milestones, planned] })),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(view({ canPropose: false, open: proposed, milestones: [...milestones, planned] }), 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    const more = within(section).getAllByText('Đổi tên, giá, tiêu chí hoặc bỏ giai đoạn')
    await user.click(more[more.length - 1])
    expect(within(section).getByText(/tăng giá cần thanh toán thêm/)).toBeInTheDocument()
    expect(within(section).queryByText(/phần chia/i)).toBeNull()
    const price = within(section).getByLabelText('Giá giai đoạn 3 (đồng)')
    await user.clear(price)
    await user.type(price, '600000')
    const add = within(section).getAllByRole('button', { name: 'Thêm tiêu chí' })
    await user.click(add[add.length - 1])
    await user.type(within(section).getByLabelText('Tiêu chí mới của giai đoạn 3'), 'Có biểu đồ')
    const steps = within(section).getAllByLabelText('Cách kiểm tra')
    await user.type(steps[steps.length - 1], '1. Xem biểu đồ.')
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Thêm biểu đồ vào báo cáo')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))

    await waitFor(() => expect(sent).toHaveLength(1))
    expect(sent[0]).toEqual({
      items: [],
      version: 7,
      milestones: [{ milestoneId: 'm3', priceVnd: 600000, remove: false }],
      addedCriteria: [{ milestoneId: 'm3', statement: 'Có biểu đồ', checkSteps: '1. Xem biểu đồ.' }],
      description: 'Thêm biểu đồ vào báo cáo',
    })
    // FR-45: each amount of the line carries the test-mode tag.
    expect(await within(section).findByText('Giai đoạn 3: giá từ 500.000 VND thành 600.000 VND')).toHaveTextContent(
      /500\.000\sVND THỬ NGHIỆM.*600\.000\sVND THỬ NGHIỆM/,
    )
    expect(within(section).getByText('Giai đoạn 3: thêm tiêu chí Có biểu đồ')).toBeInTheDocument()
  })

  it('tells the Mentor alone that shares are set per Milestone by its split (Story 22.4)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/boards/j1/change-requests': () => json(view({ audience: 'MENTOR' })),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
    })
    const router = createMemoryRouter([{ path: '/', element: <ChangeRequestSection jobId="j1" /> }])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    await user.click(await screen.findByRole('button', { name: 'Đề nghị thay đổi' }))
    expect(
      screen.getByText(
        'Phần chia của từng thành viên được đặt theo từng giai đoạn sau khi nghiệm thu, không nằm trong yêu cầu thay đổi.',
      ),
    ).toBeInTheDocument()
  })
})

describe('JOB-6 Change Requests of what a Milestone hands over (R90)', () => {
  const planned = {
    id: 'm3',
    number: 3,
    title: 'Báo cáo',
    dueOn: '2026-12-20',
    state: 'PLANNED',
    changeable: true,
    priceVnd: 500000,
    held: false,
    objects: ['CODE'],
    criteria: [],
  }
  const openForm = async (user: ReturnType<typeof userEvent.setup>) => {
    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    return section
  }

  it('changes a Planned Milestone only, and shows the old and the new objects', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    const sent: Record<string, unknown>[] = []
    const proposed = open({
      items: [],
      changes: {
        milestones: [{ milestoneId: 'm3', number: 3, oldTitle: 'Báo cáo', oldObjects: ['CODE'], objects: ['CODE', 'FILE'], remove: false }],
        addedMilestones: [],
        criteria: [],
      },
    })
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ milestones: [...milestones, planned] })),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(view({ canPropose: false, open: proposed, milestones: [...milestones, planned] }), 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    // A Held Milestone and a final one cannot change what they hand over.
    expect(within(section).getByText('Bàn giao: Mã nguồn · Thứ bàn giao chỉ đổi được khi bạn chưa thanh toán cho giai đoạn này.')).toBeInTheDocument()
    const more = within(section).getAllByText('Đổi tên, giá, tiêu chí hoặc bỏ giai đoạn')
    await user.click(more[more.length - 1])
    expect(within(section).queryByRole('group', { name: 'Giai đoạn 1 bàn giao' })).toBeNull()
    const group = within(section).getByRole('group', { name: 'Giai đoạn 3 bàn giao' })
    expect(within(group).getByRole('checkbox', { name: 'Mã nguồn' })).toBeChecked()

    // Nothing left to hand over cannot be sent.
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Báo cáo kèm tệp')
    await user.click(within(group).getByRole('checkbox', { name: 'Mã nguồn' }))
    expect(group).toHaveAccessibleDescription('Chọn ít nhất một thứ giai đoạn này bàn giao.')
    expect(within(section).getByRole('button', { name: 'Gửi đề nghị' })).toBeDisabled()

    await user.click(within(group).getByRole('checkbox', { name: 'Mã nguồn' }))
    await user.click(within(group).getByRole('checkbox', { name: 'Tệp' }))
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))

    await waitFor(() => expect(sent).toHaveLength(1))
    expect(sent[0]).toEqual({
      items: [],
      version: 7,
      milestones: [{ milestoneId: 'm3', objects: ['CODE', 'FILE'], remove: false }],
      description: 'Báo cáo kèm tệp',
    })
    expect(await within(section).findByText('Giai đoạn 3: bàn giao từ Mã nguồn thành Mã nguồn, Tệp')).toBeInTheDocument()
  })

  it('sends no objects for a Planned Milestone whose choice is as it was', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    const sent: Record<string, unknown>[] = []
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ milestones: [...milestones, planned] })),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(view({ canPropose: false, open: open() }), 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    const more = within(section).getAllByText('Đổi tên, giá, tiêu chí hoặc bỏ giai đoạn')
    await user.click(more[more.length - 1])
    const group = within(section).getByRole('group', { name: 'Giai đoạn 3 bàn giao' })
    await user.click(within(group).getByRole('checkbox', { name: 'Tệp' }))
    await user.click(within(group).getByRole('checkbox', { name: 'Tệp' }))
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Khách cần thêm thời gian')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))

    await waitFor(() => expect(sent).toHaveLength(1))
    expect(sent[0]).toEqual({ items: [{ milestoneId: 'm1', newDueOn: '2027-01-20' }], version: 7, description: 'Khách cần thêm thời gian' })
  })

  it('starts a Milestone added to an Assessment with its report link (R90)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view({ assessment: true, wantedObjects: ['CODE'] })) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))
    const group = within(section).getByRole('group', { name: 'Giai đoạn mới 3 bàn giao' })
    expect(within(group).getByRole('checkbox', { name: 'Liên kết' })).toBeChecked()
    expect(within(group).getByRole('checkbox', { name: 'Liên kết' })).toBeDisabled()
    expect(within(group).queryByRole('checkbox', { name: 'Mã nguồn' })).toBeNull()
  })

  // R88: a Job that started with no repositories never gets its first code; any other names it, linked or not (26.7).
  it('offers no code to a Milestone added to a Job that started with no repositories', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view({ codeAllowed: false, wantedObjects: ['CODE', 'FILE'] })) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))
    const group = within(section).getByRole('group', { name: 'Giai đoạn mới 3 bàn giao' })
    expect(within(group).getByRole('checkbox', { name: 'Tệp' })).toBeChecked()
    const code = within(group).getByRole('checkbox', { name: 'Mã nguồn' })
    expect(code).not.toBeChecked()
    expect(code).toBeDisabled()
    expect(code).toHaveAccessibleDescription('Công việc này đã bắt đầu mà không có repo nên giai đoạn không bàn giao được mã nguồn.')
  })

  it('starts an added Milestone with code in a Job that has repositories and no hint', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view()) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))
    const group = within(section).getByRole('group', { name: 'Giai đoạn mới 3 bàn giao' })
    expect(within(group).getByRole('checkbox', { name: 'Mã nguồn' })).toBeChecked()
    expect(within(group).getByRole('checkbox', { name: 'Mã nguồn' })).toBeEnabled()
  })

  it('lets an added Milestone choose what it hands over, starting from the posting hint', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    const sent: Record<string, unknown>[] = []
    const added = {
      id: 'm9',
      title: 'Kiểm thử',
      priceVnd: 300000,
      dueOn: '2026-12-25',
      revisionRounds: 2,
      objects: ['CODE', 'LINK'],
      criteria: [{ id: 'c9', statement: 'Có báo cáo kiểm thử', checkSteps: '1. Mở.' }],
    }
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ wantedObjects: ['LINK'] })),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(
          view({ canPropose: false, open: open({ items: [], changes: { milestones: [], criteria: [], addedMilestones: [added] } }) }),
          201,
        )
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await openForm(user)
    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))
    const group = within(section).getByRole('group', { name: 'Giai đoạn mới 3 bàn giao' })
    expect(within(group).getByRole('checkbox', { name: 'Liên kết' })).toBeChecked()
    expect(within(group).getByRole('checkbox', { name: 'Mã nguồn' })).not.toBeChecked()
    await user.click(within(group).getByRole('checkbox', { name: 'Mã nguồn' }))
    await user.type(within(section).getByLabelText('Tên giai đoạn'), 'Kiểm thử')
    await user.type(within(section).getByLabelText('Giá (đồng)'), '300000')
    fireEvent.change(within(section).getByLabelText('Hạn'), { target: { value: '2026-12-25' } })
    await user.type(within(section).getByLabelText('Tiêu chí mới của giai đoạn 3'), 'Có báo cáo kiểm thử')
    await user.type(within(section).getByLabelText('Cách kiểm tra'), '1. Mở.')
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Thêm giai đoạn kiểm thử')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))

    await waitFor(() => expect(sent).toHaveLength(1))
    expect(sent[0]).toEqual({
      items: [],
      version: 7,
      addedMilestones: [
        {
          title: 'Kiểm thử',
          priceVnd: 300000,
          dueOn: '2026-12-25',
          revisionRounds: 2,
          objects: ['CODE', 'LINK'],
          criteria: [{ statement: 'Có báo cáo kiểm thử', checkSteps: '1. Mở.' }],
        },
      ],
      description: 'Thêm giai đoạn kiểm thử',
    })
    expect(
      await within(section).findByText('Thêm giai đoạn Kiểm thử · 300.000 VND · hạn 25/12/2026 · 1 tiêu chí · bàn giao Mã nguồn, Liên kết'),
    ).toHaveTextContent(/300\.000\sVND THỬ NGHIỆM/)
  })

  it('lists what each Milestone of an earlier version handed over', { timeout: 20_000 }, async () => {
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false })),
      'GET /api/v1/boards/j1/agreement-versions': () =>
        json({
          jobId: 'j1',
          versions: [
            { versionNo: 2, confirmedAt: '2026-10-25T03:00:00Z', scope: 'Sửa lỗi đặt bàn', milestones: [{ id: 'm1', title: 'Sửa lỗi trùng giờ', dueOn: '2027-01-20', objects: ['CODE', 'FILE'], criteria: [] }] },
            { versionNo: 1, confirmedAt: '2026-10-19T06:00:00Z', scope: 'Sửa lỗi đặt bàn', milestones: [{ id: 'm1', title: 'Sửa lỗi trùng giờ', dueOn: '2026-11-20', objects: ['CODE'], criteria: [] }] },
          ],
        }),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Giai đoạn 1: Sửa lỗi trùng giờ: 20\/01\/2027 · Bàn giao: Mã nguồn, Tệp/)).toBeInTheDocument()
    expect(screen.getByText(/Giai đoạn 1: Sửa lỗi trùng giờ: 20\/11\/2026 · Bàn giao: Mã nguồn$/)).toBeInTheDocument()
  })
})

describe('JOB-6 top-ups (FR-36, Story 14.2)', () => {
  it('asks the Customer to pay the difference before a raised Held price takes effect', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const waiting = open({
      status: 'AWAITING_TOP_UP',
      impact: 'Thêm 200.000 VND',
      customerApprovedAt: '2026-10-21T03:00:00Z',
      mentorConfirmedAt: '2026-10-21T04:00:00Z',
      topUpVnd: 200000,
      items: [],
      changes: {
        milestones: [{ milestoneId: 'm1', number: 1, oldTitle: 'Sửa lỗi trùng giờ', oldPriceVnd: 800000, priceVnd: 1000000, remove: false }],
        addedMilestones: [],
        criteria: [],
      },
    })
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: waiting })),
      'POST /api/v1/jobs/j1/top-up-orders': async (request) => {
        sent.push(await request.json())
        return json({ id: 'o2', payUrl: 'https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=TU', expiresAt: '2026-10-21T04:15:00Z' }, 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(await within(section).findByText('Bạn cần thanh toán thêm 200.000 VND THỬ NGHIỆM trước khi thay đổi có hiệu lực')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Duyệt hạn mới' })).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Thanh toán thêm' }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith('https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=TU'))
    expect(sent).toEqual([{ version: 7 }])
  })

  /** A request both sides agreed to, waiting for the top-up of 200,000. */
  const awaiting = (overrides: object = {}) =>
    open({
      status: 'AWAITING_TOP_UP',
      impact: 'Thêm 200.000 VND',
      customerApprovedAt: '2026-10-21T03:00:00Z',
      mentorConfirmedAt: '2026-10-21T04:00:00Z',
      topUpVnd: 200000,
      items: [],
      changes: {
        milestones: [{ milestoneId: 'm1', number: 1, oldTitle: 'Sửa lỗi trùng giờ', oldPriceVnd: 800000, priceVnd: 1000000, remove: false }],
        addedMilestones: [],
        criteria: [],
      },
      ...overrides,
    })

  /** The versions as the page re-reads them after a command: late, as over a network, once `late` says so. */
  const versionsRead = (late: () => boolean) => async () => {
    if (late()) {
      await new Promise((done) => setTimeout(done, 50))
    }
    return json({ jobId: 'j1', versions: [] })
  }

  it('lets the proposer withdraw the waiting request once they confirm, and says it was withdrawn', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = 0
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      // The withdrawn request leaves the section while the re-reads are still out.
      'GET /api/v1/boards/j1/agreement-versions': versionsRead(() => withdrawn > 0),
      'POST /api/v1/change-requests/cr1/withdraw': () => {
        withdrawn += 1
        return json(view({ history: [awaiting({ status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] }))
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(await within(section).findByRole('button', { name: 'Thanh toán thêm' })).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    expect(within(dialog).getByText(/^Nếu bạn rút, thay đổi không có hiệu lực và thỏa thuận giữ nguyên\./)).toBeInTheDocument()
    expect(within(dialog).getByText(/sẽ được hoàn lại/)).toBeInTheDocument()
    expect(withdrawn).toBe(0)
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    await waitFor(() => expect(withdrawn).toBe(1))
    expect(await screen.findByText('Đã rút đề nghị.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
    expect(await within(section).findByText('Đã rút')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Thanh toán thêm' })).toBeNull()
    // The dialog and the button that opened it are gone: the keyboard goes on from what the section now offers.
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })

  it('goes back to the withdraw button when the dialog is closed without withdrawing', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Quay lại' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Rút đề nghị' })).toHaveFocus())
  })

  it('keeps the dialog while the withdrawal is out, since it cannot be taken back', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let answer: (response: Response) => void = () => {}
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      'POST /api/v1/change-requests/cr1/withdraw': () => new Promise<Response>((resolve) => (answer = resolve)),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    const back = within(dialog).getByRole('button', { name: 'Quay lại' })
    await waitFor(() => expect(back).toHaveAttribute('aria-disabled', 'true'))
    await user.click(back)
    await user.keyboard('{Escape}')
    expect(screen.getByRole('dialog', { name: 'Rút đề nghị này?' })).toBeInTheDocument()

    answer(json(view({ history: [awaiting({ status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })))
    expect(await screen.findByText('Đã rút đề nghị.')).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  })

  it('tells a refused withdrawal and reads the request again, which the payment may have applied', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let refused = false
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          refused
            ? view({ history: [awaiting({ status: 'APPLIED', agreementVersionNo: 2, closedAt: '2026-10-21T05:00:00Z' })] })
            : view({ canPropose: false, open: awaiting() }),
        ),
      'POST /api/v1/change-requests/cr1/withdraw': () => {
        refused = true
        return json({ status: 409, code: 'CONFLICT', reason: 'CHANGE_REQUEST_NOT_AWAITING' }, 409)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    // An error toast is on the page twice: what is shown, and what is announced.
    expect((await screen.findAllByText(/Đề nghị này đã qua bước đó\./)).length).toBeGreaterThan(0)
    expect(await within(section).findByText('Đã có hiệu lực (phiên bản 2)')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Rút đề nghị' })).toBeNull()
    expect(within(section).queryByRole('button', { name: 'Thanh toán thêm' })).toBeNull()
    expect(screen.queryByText('Đã rút đề nghị.')).toBeNull()
    // The block and its button are gone: the keyboard goes on from what the section now offers.
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })

  it('shows a failed withdrawal in the block while the request still waits', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      'POST /api/v1/change-requests/cr1/withdraw': () => json({ status: 500 }, 500),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    // The request still stands, so the page says what failed where the person pressed, not in a toast alone.
    expect(await within(section).findByText(/Đã có lỗi\. Hãy thử lại sau ít phút\./)).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(within(section).getByRole('button', { name: 'Rút đề nghị' })).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Thanh toán thêm' })).toBeInTheDocument()
  })

  it('leaves a lost session to its own dialog, with nothing over it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      'POST /api/v1/change-requests/cr1/withdraw': () => json({ status: 401 }, 401),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    // From here on the section's button must not get the focus back, not even for a moment.
    const refocused = vi.fn()
    within(section).getByRole('button', { name: 'Rút đề nghị', hidden: true }).addEventListener('focus', refocused)
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    expect(await screen.findByRole('dialog', { name: 'Phiên đăng nhập đã hết' })).toBeInTheDocument()
    // The withdrawal's dialog is drawn above every other: left open, it would cover the one that says what happened.
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Rút đề nghị này?', hidden: true })).toBeNull())
    await waitFor(() => expect(screen.getByRole('heading', { name: 'Phiên đăng nhập đã hết' })).toHaveFocus())
    expect(refocused).not.toHaveBeenCalled()
    expect(screen.queryByText('Phiên đăng nhập đã hết.')).toBeNull()
  })

  it('says the request was withdrawn when the withdrawal was done although its answer was lost', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = false
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          withdrawn
            ? view({ history: [awaiting({ status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })
            : view({ canPropose: false, open: awaiting() }),
        ),
      // The server withdrew the request, and a gateway lost its answer.
      'POST /api/v1/change-requests/cr1/withdraw': () => {
        withdrawn = true
        return json({ status: 502 }, 502)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))

    expect(await screen.findByText('Đã rút đề nghị.')).toBeInTheDocument()
    expect(await within(section).findByText('Đã rút')).toBeInTheDocument()
    // Nothing is left to try again, so nothing says to.
    expect(screen.queryByText(/Đã có lỗi\. Hãy thử lại sau ít phút\./)).toBeNull()
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })

  it('tells a refused top-up again in a toast when the request has gone', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let refused = false
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          refused
            ? view({ history: [awaiting({ proposer: 'MENTOR', mine: false, status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })
            : view({ canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: false }) }),
        ),
      'POST /api/v1/jobs/j1/top-up-orders': () => {
        refused = true
        return json({ status: 422, code: 'GUARD_FAILED', reason: 'NO_TOP_UP' }, 422)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))

    // The block that said why is gone with the request, so the reason is told again where it stays.
    expect(await within(section).findByText('Đã rút')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Thanh toán thêm' })).toBeNull()
    expect((await screen.findAllByText(/Không có yêu cầu thay đổi nào đang chờ thanh toán thêm\./)).length).toBeGreaterThan(0)
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })

  it('tells a refused top-up although another read took the request off the screen first', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let gone = false
    const order: { answer?: () => void } = {}
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          gone
            ? view({ history: [awaiting({ proposer: 'MENTOR', mine: false, status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })
            : view({ canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: false }) }),
        ),
      // The order's answer is late, as over a slow network.
      'POST /api/v1/jobs/j1/top-up-orders': async () => {
        await new Promise<void>((done) => {
          order.answer = done
        })
        return json({ status: 422, code: 'GUARD_FAILED', reason: 'NO_TOP_UP' }, 422)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))
    await waitFor(() => expect(order.answer).toBeDefined())
    // The Mentor withdrew the request meanwhile, and the page reads it again as the person comes back to the tab.
    gone = true
    fireEvent(window, new Event('visibilitychange'))
    expect(await within(section).findByText('Đã rút')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Thanh toán thêm' })).toBeNull()
    order.answer?.()

    expect((await screen.findAllByText(/Không có yêu cầu thay đổi nào đang chờ thanh toán thêm\./)).length).toBeGreaterThan(0)
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })

  it('sends nobody to VNPay once they have left the page', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const order: { answer?: () => void } = {}
    const payUrl = 'https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=TU9'
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
      'GET /api/v1/boards/j1/change-requests': () =>
        json(view({ canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: false }) })),
      'POST /api/v1/jobs/j1/top-up-orders': async () => {
        await new Promise<void>((done) => {
          order.answer = done
        })
        return json({ id: 'o9', payUrl, expiresAt: '2026-10-21T04:15:00Z' }, 201)
      },
    })
    const router = createMemoryRouter([
      { path: '/', element: <ChangeRequestSection jobId="j1" /> },
      { path: '/khac', element: <p>Trang khác</p> },
    ])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))
    await waitFor(() => expect(order.answer).toBeDefined())
    await act(() => router.navigate('/khac'))
    expect(await screen.findByText('Trang khác')).toBeInTheDocument()
    order.answer?.()

    // Long enough for the answer to be read.
    await new Promise((done) => setTimeout(done, 100))
    expect(redirectTo).not.toHaveBeenCalledWith(payUrl)
  })

  it('tells a failed withdrawal to someone who has left the page', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const held: { answer?: () => void } = {}
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      'POST /api/v1/change-requests/cr1/withdraw': async () => {
        await new Promise<void>((done) => {
          held.answer = done
        })
        return json({ status: 500 }, 500)
      },
    })
    const router = createMemoryRouter([
      { path: '/', element: <ChangeRequestSection jobId="j1" /> },
      { path: '/khac', element: <p>Trang khác</p> },
    ])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút đề nghị' }))
    await waitFor(() => expect(held.answer).toBeDefined())
    await act(() => router.navigate('/khac'))
    expect(await screen.findByText('Trang khác')).toBeInTheDocument()
    held.answer?.()

    // The request still waits, and nothing on this page shows it: without a word the person would take it as withdrawn.
    expect((await screen.findAllByText(/Đã có lỗi\. Hãy thử lại sau ít phút\./)).length).toBeGreaterThan(0)
  })

  it('leaves a session lost by a top-up order to its own dialog once the request is off the screen', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let gone = false
    const order: { answer?: () => void } = {}
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          gone
            ? view({ history: [awaiting({ proposer: 'MENTOR', mine: false, status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })
            : view({ canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: false }) }),
        ),
      'POST /api/v1/jobs/j1/top-up-orders': async () => {
        await new Promise<void>((done) => {
          order.answer = done
        })
        return json({ status: 401 }, 401)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))
    await waitFor(() => expect(order.answer).toBeDefined())
    gone = true
    fireEvent(window, new Event('visibilitychange'))
    expect(await within(section).findByText('Đã rút')).toBeInTheDocument()
    order.answer?.()

    expect(await screen.findByRole('dialog', { name: 'Phiên đăng nhập đã hết' })).toBeInTheDocument()
    // Long enough for a second telling, in a toast, to have come.
    await new Promise((done) => setTimeout(done, 100))
    expect(screen.queryByText('Phiên đăng nhập đã hết.')).toBeNull()
  })

  it('says that VNPay is not connected here, as the payment page does', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: awaiting() })),
      'POST /api/v1/jobs/j1/top-up-orders': () =>
        json({ status: 422, code: 'GUARD_FAILED', reason: 'PAYMENT_NOT_CONFIGURED' }, 422),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))

    expect(await within(section).findByText('Môi trường này chưa kết nối VNPay thử nghiệm.')).toBeInTheDocument()
    expect(within(section).queryByText('Bạn không thể làm việc này.')).toBeNull()
  })

  it('reads the Job again after a refused top-up, so the next press sends the version in force', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    backend({
      // The Job moved on since the page was read: its version, and here the impact's wording to wait on.
      'GET /api/v1/boards/j1/change-requests': () =>
        json(
          sent.length > 0
            ? view({ canPropose: false, version: 8, open: awaiting({ impact: 'Thêm 200.000 VND, đã bàn giao' }) })
            : view({ canPropose: false, open: awaiting() }),
        ),
      'POST /api/v1/jobs/j1/top-up-orders': async (request) => {
        sent.push(await request.json())
        return sent.length === 1
          ? json({ status: 409, code: 'STALE' }, 409)
          : json({ id: 'o3', payUrl: 'https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=TU3', expiresAt: '2026-10-21T04:15:00Z' }, 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Thanh toán thêm' }))
    expect(await within(section).findByText('Công việc vừa thay đổi. Hãy xem lại rồi thử lại.')).toBeInTheDocument()
    expect(await within(section).findByText('Ảnh hưởng: Thêm 200.000 VND, đã bàn giao')).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Thanh toán thêm' }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith('https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TxnRef=TU3'))
    expect(sent).toEqual([{ version: 7 }, { version: 8 }])
  })

  it('keeps the withdrawal from the side that did not propose', { timeout: 20_000 }, async () => {
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(view({ canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: false }) })),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(await within(section).findByRole('button', { name: 'Thanh toán thêm' })).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Rút đề nghị' })).toBeNull()
  })

  it('shows the Mentor who proposed it the wait and the withdrawal, and no payment', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
      'GET /api/v1/boards/j1/change-requests': () =>
        json(view({ audience: 'MENTOR', canPropose: false, open: awaiting({ proposer: 'MENTOR', mine: true }) })),
    })
    const router = createMemoryRouter([{ path: '/', element: <ChangeRequestSection jobId="j1" /> }])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(
      await within(section).findByText('Thay đổi có hiệu lực khi khách hàng thanh toán thêm 200.000 VND THỬ NGHIỆM.'),
    ).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Thanh toán thêm' })).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Rút đề nghị' }))
    expect(await screen.findByRole('dialog', { name: 'Rút đề nghị này?' })).toBeInTheDocument()
  })
})

describe('JOB-6 due-date Change Requests (FR-36, UX-DR57)', () => {
  it('lets the Customer propose a new due date for a Milestone that is not final', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view()),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(view({ canPropose: false, open: open() }), 201)
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(await within(section).findByText(/^Phiên bản 2 · /)).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Đề nghị thay đổi' }))
    expect(within(section).getByText('Không đổi được')).toBeInTheDocument()
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Khách cần thêm thời gian kiểm tra')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))
    await waitFor(() =>
      expect(sent).toEqual([
        {
          items: [{ milestoneId: 'm1', newDueOn: '2027-01-20' }],
          version: 7,
          description: 'Khách cần thêm thời gian kiểm tra',
        },
      ]),
    )
    expect(await within(section).findByText('Giai đoạn 1: 20/11/2026 → 20/01/2027')).toBeInTheDocument()
    expect(within(section).getByText('Đang chờ người hướng dẫn nêu ảnh hưởng về thời gian.')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Duyệt hạn mới' })).toBeNull()
  })

  it('lets the Customer approve once the impact is there, through the Confirmation dialog', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    backend({
      'GET /api/v1/boards/j1/change-requests': () =>
        json(view({ canPropose: false, open: open({ impact: 'Thêm hai tuần' }) })),
      'POST /api/v1/change-requests/cr1/approve': async (request) => {
        sent.push(await request.json())
        return json(
          view({ canPropose: false, open: open({ impact: 'Thêm hai tuần', customerApprovedAt: '2026-10-21T03:00:00Z' }) }),
        )
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(within(section).getByText('Ảnh hưởng: Thêm hai tuần')).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Duyệt hạn mới' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đổi hạn các giai đoạn?' })
    expect(within(dialog).getByText(/Không hoàn tác được/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Duyệt hạn mới' }))
    await waitFor(() => expect(sent).toEqual([{ version: 7 }]))
    expect(
      await within(section).findByText('Khách hàng đã duyệt. Đang chờ người hướng dẫn xác nhận.'),
    ).toBeInTheDocument()
    expect(await screen.findByText('Đã duyệt đề nghị.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
  })

  it('says the Mentor sent the impact, not a request', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const asked = (impact: string | null) => view({ audience: 'MENTOR', canPropose: false, open: open({ mine: false, impact }) })
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
      'GET /api/v1/boards/j1/change-requests': () => json(asked(sent.length > 0 ? 'Thêm hai tuần' : null)),
      'POST /api/v1/change-requests/cr1/impact': async (request) => {
        sent.push(await request.json())
        return json(asked('Thêm hai tuần'))
      },
    })
    const router = createMemoryRouter([{ path: '/', element: <ChangeRequestSection jobId="j1" /> }])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.type(await within(section).findByLabelText('Ảnh hưởng về thời gian'), 'Thêm hai tuần')
    await user.click(within(section).getByRole('button', { name: 'Gửi ảnh hưởng' }))

    await waitFor(() => expect(sent).toEqual([{ impact: 'Thêm hai tuần' }]))
    expect(await screen.findByText('Đã gửi ảnh hưởng.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
    expect(await within(section).findByText('Ảnh hưởng: Thêm hai tuần')).toBeInTheDocument()
  })

  it('says the Mentor confirmed, although the applied request left the screen first', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const approved = open({ mine: false, impact: 'Thêm hai tuần', customerApprovedAt: '2026-10-21T03:00:00Z' })
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      // The applied request leaves the section while the re-reads are still out, as over a network.
      'GET /api/v1/boards/j1/agreement-versions': async () => {
        if (sent.length > 0) {
          await new Promise((done) => setTimeout(done, 50))
        }
        return json({ jobId: 'j1', versions: [] })
      },
      'GET /api/v1/boards/j1/change-requests': () => json(view({ audience: 'MENTOR', canPropose: false, open: approved })),
      'POST /api/v1/change-requests/cr1/confirm': async (request) => {
        sent.push(await request.json())
        return json(
          view({
            audience: 'MENTOR',
            history: [{ ...approved, status: 'APPLIED', agreementVersionNo: 2, closedAt: '2026-10-21T05:00:00Z' }],
          }),
        )
      },
    })
    const router = createMemoryRouter([{ path: '/', element: <ChangeRequestSection jobId="j1" /> }])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Xác nhận hạn mới' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đổi hạn các giai đoạn?' })
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận hạn mới' }))

    await waitFor(() => expect(sent).toEqual([{ version: 7 }]))
    expect(await screen.findByText('Đã xác nhận đề nghị.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
    expect(await within(section).findByText('Đã có hiệu lực (phiên bản 2)')).toBeInTheDocument()
  })

  it('says a proposal was sent although its form left the screen first, and offers the button again after a withdrawal', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let proposed = false
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view()),
      // The sent proposal takes its form off the screen while the re-reads are still out, as over a network.
      'GET /api/v1/boards/j1/agreement-versions': async () => {
        if (proposed) {
          await new Promise((done) => setTimeout(done, 50))
        }
        return json({ jobId: 'j1', versions: [] })
      },
      'POST /api/v1/boards/j1/change-requests': () => {
        proposed = true
        return json(view({ canPropose: false, open: open() }), 201)
      },
      'POST /api/v1/change-requests/cr1/withdraw': () =>
        json(view({ history: [open({ status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] })),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Khách cần thêm thời gian kiểm tra')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))
    expect(await screen.findByText('Đã gửi đề nghị.')).toBeInTheDocument()

    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))
    expect(await screen.findByText('Đã rút đề nghị.')).toBeInTheDocument()
    // The form closed when the proposal was sent: the section offers its button again, and no empty form.
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
    expect(within(section).queryByLabelText(/Bạn muốn thay đổi gì/)).toBeNull()
  })

  it('says an open request was withdrawn, not sent', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = 0
    backend({
      'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: open() })),
      // The withdrawn request leaves the section while the re-reads are still out, as over a network.
      'GET /api/v1/boards/j1/agreement-versions': async () => {
        if (withdrawn > 0) {
          await new Promise((done) => setTimeout(done, 50))
        }
        return json({ jobId: 'j1', versions: [] })
      },
      'POST /api/v1/change-requests/cr1/withdraw': () => {
        withdrawn += 1
        return json(view({ history: [open({ status: 'WITHDRAWN', closedAt: '2026-10-21T05:00:00Z' })] }))
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    await user.click(await within(section).findByRole('button', { name: 'Rút đề nghị' }))

    await waitFor(() => expect(withdrawn).toBe(1))
    expect(await screen.findByText('Đã rút đề nghị.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
    // The button that was pressed is gone with the request: the keyboard goes on from what the section now offers.
    await waitFor(() => expect(within(section).getByRole('button', { name: 'Đề nghị thay đổi' })).toHaveFocus())
  })
})

describe('JOB-6 Change Requests of a Self-mentored Job (FR-36, R14, R56, R57, Story 25.7b)', () => {
  const answerBy = '2026-12-05T03:00:00Z'
  const waiting = (overrides: object = {}) =>
    open({ impact: null, status: 'OPEN', answerBy, asked: 3, agreed: 1, mayAnswer: false, ...overrides })
  const selfView = (overrides: object = {}) => view({ selfMentored: true, ...overrides })
  const memberView = (overrides: object = {}) =>
    selfView({ audience: 'CREW', canPropose: false, open: waiting({ mine: false, mayAnswer: true }), ...overrides })

  function renderSection(
    role: 'CUSTOMER_MENTOR' | 'CREW',
    answers: Record<string, (request: Request) => Response | Promise<Response>>,
  ) {
    fakeBackend(signedInUser, {
      ...inEveryJob(role),
      'GET /api/v1/boards/j1/agreement-versions': () => json({ jobId: 'j1', versions: [] }),
      ...answers,
    })
    const router = createMemoryRouter([{ path: '/', element: <ChangeRequestSection jobId="j1" /> }])
    render(
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <RouterProvider router={router} />
        </Toaster>
      </QueryClientProvider>,
    )
  }
  const sectionOf = async () =>
    (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!

  it('tells the combined role the mode rule and shows no impact, approval or confirmation', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    renderSection('CUSTOMER_MENTOR', {
      'GET /api/v1/boards/j1/change-requests': () => json(selfView({ canPropose: true, open: waiting() })),
    })

    const section = await sectionOf()
    expect(within(section).getByText(/Đề nghị chỉ dời hạn muộn hơn có hiệu lực ngay, miễn là .* Mọi thay đổi khác/)).toBeInTheDocument()
    expect(within(section).getByText('Chờ thành viên đồng ý: 1/3')).toBeInTheDocument()
    expect(within(section).getByText('Hạn trả lời: 05/12')).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Rút đề nghị' })).toBeInTheDocument()
    for (const name of ['Duyệt hạn mới', 'Xác nhận hạn mới', 'Gửi ảnh hưởng']) {
      expect(within(section).queryByRole('button', { name })).toBeNull()
    }
    expect(within(section).queryByText(/Đang chờ người hướng dẫn nêu ảnh hưởng/)).toBeNull()
    expect(within(section).queryByText(/Đang chờ khách hàng duyệt/)).toBeNull()
    expect(within(section).queryByLabelText('Ảnh hưởng về thời gian')).toBeNull()
    // The proposal form asks for the Customer's own words only, with no impact field.
    await user.click(within(section).getByRole('button', { name: 'Đề nghị thay đổi' }))
    expect(within(section).getByLabelText(/Bạn muốn thay đổi gì/)).toBeInTheDocument()
    expect(within(section).queryByLabelText('Ảnh hưởng về thời gian')).toBeNull()
  })

  it('says nobody is left to ask, and that the request lapses unless it is withdrawn', { timeout: 20_000 }, async () => {
    renderSection('CUSTOMER_MENTOR', {
      'GET /api/v1/boards/j1/change-requests': () =>
        json(selfView({ canPropose: false, open: waiting({ asked: 0, agreed: 0 }) })),
    })

    const section = await sectionOf()
    expect(
      await within(section).findByText(/Không còn thành viên nào được hỏi\. Đề nghị sẽ hết hiệu lực khi đến hạn trả lời/),
    ).toBeInTheDocument()
    expect(within(section).getByText('Hạn trả lời: 05/12')).toBeInTheDocument()
    expect(within(section).queryByText(/Chờ thành viên đồng ý/)).toBeNull()
    expect(within(section).getByRole('button', { name: 'Rút đề nghị' })).toBeInTheDocument()
  })

  it('says a later due date took effect at once, with nothing left open', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const applied = open({ status: 'APPLIED', agreementVersionNo: 2, closedAt: '2026-10-20T03:00:01Z' })
    renderSection('CUSTOMER_MENTOR', {
      'GET /api/v1/boards/j1/change-requests': () => json(selfView({ canPropose: true })),
      'POST /api/v1/boards/j1/change-requests': async (request) => {
        sent.push(await request.json())
        return json(selfView({ canPropose: true, open: null, history: [applied] }), 201)
      },
    })

    const section = await sectionOf()
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Khách cần thêm thời gian kiểm tra')
    await user.click(within(section).getByRole('button', { name: 'Gửi đề nghị' }))

    await waitFor(() => expect(sent).toHaveLength(1))
    expect(await screen.findByText('Đã có hiệu lực: các hạn mới được áp dụng ngay.')).toBeInTheDocument()
    expect(screen.queryByText('Đã gửi đề nghị.')).toBeNull()
    expect(await within(section).findByText('Đã có hiệu lực (phiên bản 2)')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Rút đề nghị' })).toBeNull()
    expect(within(section).queryByLabelText(/Bạn muốn thay đổi gì/)).toBeNull()
  })

  it('lets a member read the request and agree, with no way to propose or withdraw', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    renderSection('CREW', {
      'GET /api/v1/boards/j1/change-requests': () => json(memberView()),
      'POST /api/v1/change-requests/cr1/answer': async (request) => {
        sent.push(await request.json())
        return json(memberView({ open: waiting({ mine: false, mayAnswer: false, myAnswer: 'AGREED', agreed: 2 }) }))
      },
    })

    const section = await sectionOf()
    expect(await within(section).findByText(/Công việc này do khách hàng tự hướng dẫn/)).toBeInTheDocument()
    expect(within(section).getByText('Khách cần thêm thời gian kiểm tra')).toBeInTheDocument()
    expect(within(section).getByText('Giai đoạn 1: 20/11/2026 → 20/01/2027')).toBeInTheDocument()
    expect(within(section).getByText('Chờ thành viên đồng ý: 1/3')).toBeInTheDocument()
    expect(within(section).getByText('Hạn trả lời: 05/12')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Đề nghị thay đổi' })).toBeNull()
    expect(within(section).queryByRole('button', { name: 'Rút đề nghị' })).toBeNull()
    await user.click(within(section).getByRole('button', { name: 'Đồng ý' }))

    await waitFor(() => expect(sent).toEqual([{ agree: true }]))
    expect(await within(section).findByText('Bạn đã đồng ý với thay đổi này.')).toBeInTheDocument()
    expect(within(section).getByText('Chờ thành viên đồng ý: 2/3')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Đồng ý' })).toBeNull()
    expect(within(section).queryByRole('button', { name: 'Từ chối' })).toBeNull()
  })

  it('asks a member to confirm a refusal, which ends the request for everybody', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    renderSection('CREW', {
      'GET /api/v1/boards/j1/change-requests': () => json(memberView()),
      'POST /api/v1/change-requests/cr1/answer': async (request) => {
        sent.push(await request.json())
        return json(
          memberView({ open: null, history: [open({ status: 'LAPSED', mine: false, closedAt: '2026-10-21T03:00:00Z' })] }),
        )
      },
    })

    const section = await sectionOf()
    await user.click(await within(section).findByRole('button', { name: 'Từ chối' }))
    const dialog = await screen.findByRole('dialog', { name: 'Từ chối thay đổi này?' })
    expect(within(dialog).getByText(/Chỉ cần một thành viên từ chối là đề nghị kết thúc với mọi người/)).toBeInTheDocument()
    expect(within(dialog).getByText(/không đổi được câu trả lời/)).toBeInTheDocument()
    expect(sent).toEqual([])
    await user.click(within(dialog).getByRole('button', { name: 'Từ chối' }))

    await waitFor(() => expect(sent).toEqual([{ agree: false }]))
    expect(await screen.findByText('Đã ghi nhận: bạn từ chối.')).toBeInTheDocument()
    expect(await within(section).findByText('Không còn hiệu lực')).toBeInTheDocument()
    expect(within(section).queryByRole('button', { name: 'Từ chối' })).toBeNull()
  })

  it('shows a member who answered their own answer, and no buttons', { timeout: 20_000 }, async () => {
    renderSection('CREW', {
      'GET /api/v1/boards/j1/change-requests': () =>
        json(memberView({ open: waiting({ mine: false, mayAnswer: false, myAnswer: 'REFUSED' }) })),
    })

    const section = await sectionOf()
    expect(await within(section).findByText('Bạn đã không đồng ý với thay đổi này.')).toBeInTheDocument()
    expect(within(section).queryByRole('button')).toBeNull()
  })

  it('tells a member who joined later that they were not asked', { timeout: 20_000 }, async () => {
    renderSection('CREW', {
      'GET /api/v1/boards/j1/change-requests': () => json(memberView({ open: waiting({ mine: false, mayAnswer: false }) })),
    })

    const section = await sectionOf()
    expect(
      await within(section).findByText('Bạn không được hỏi vì vào nhóm sau khi khách hàng gửi đề nghị.'),
    ).toBeInTheDocument()
    expect(within(section).queryByRole('button')).toBeNull()
  })

  it('shows the reason when an answer is refused', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    renderSection('CREW', {
      'GET /api/v1/boards/j1/change-requests': () => json(memberView()),
      'POST /api/v1/change-requests/cr1/answer': () =>
        json({ status: 409, code: 'CONFLICT', reason: 'PROPOSAL_ANSWERED' }, 409),
    })

    const section = await sectionOf()
    await user.click(await within(section).findByRole('button', { name: 'Đồng ý' }))
    expect(await within(section).findByRole('alert')).toHaveTextContent('Bạn đã trả lời đề nghị này rồi.')
  })

  it('leaves a normal Job as before: no mode lead, the impact and approval steps stay', { timeout: 20_000 }, async () => {
    renderSection('CUSTOMER_MENTOR', {
      'GET /api/v1/boards/j1/change-requests': () =>
        json(view({ selfMentored: false, canPropose: false, open: open({ impact: 'Thêm hai tuần' }) })),
    })

    const section = await sectionOf()
    expect(within(section).getByText(/Đề nghị hạn mới, hoặc đổi phạm vi, giá và các giai đoạn\. Thỏa thuận chỉ đổi khi cả hai bên đồng ý/)).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Duyệt hạn mới' })).toBeInTheDocument()
    expect(within(section).queryByText(/Chờ thành viên đồng ý/)).toBeNull()
  })
})

describe('JOB-6 Change Requests, what the section says', () => {
  const sectionOf = async () =>
    (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!

  it('keeps an unfinished new Milestone from being sent, and says which', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view()) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await sectionOf()
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Thêm kiểm thử')
    const send = within(section).getByRole('button', { name: 'Gửi đề nghị' })
    expect(send).toBeEnabled()

    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))

    expect(send).toBeDisabled()
    expect(send).toHaveAccessibleDescription('Chưa gửi được: Giai đoạn mới 3 chưa đủ tên, giá, hạn, lượt yêu cầu sửa và tiêu chí.')
  })

  it('keeps a request with an emptied scope, price or revision rounds from being sent, and says which', { timeout: 45_000 }, async () => {
    const user = userEvent.setup()
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view()) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await sectionOf()
    await user.click(await within(section).findByRole('button', { name: 'Đề nghị thay đổi' }))
    fireEvent.change(within(section).getByLabelText('Hạn mới 1'), { target: { value: '2027-01-20' } })
    await user.type(within(section).getByLabelText(/Bạn muốn thay đổi gì/), 'Thêm kiểm thử')
    const send = within(section).getByRole('button', { name: 'Gửi đề nghị' })
    expect(send).toBeEnabled()

    // An emptied field is not "no change": each is named, and filling it again frees the button.
    const scope = within(section).getByLabelText('Phạm vi công việc') as HTMLTextAreaElement
    const scopeWas = scope.value
    fireEvent.change(scope, { target: { value: '' } })
    expect(send).toBeDisabled()
    expect(send).toHaveAccessibleDescription('Chưa gửi được: chưa có phạm vi công việc.')
    fireEvent.change(scope, { target: { value: scopeWas } })
    expect(send).toBeEnabled()

    await user.click(within(section).getAllByText('Đổi tên, giá, tiêu chí hoặc bỏ giai đoạn')[0])
    // The label of a Held Milestone's price also holds its note, so it is matched by its start.
    const price = within(section).getByLabelText(/^Giá giai đoạn 1 \(đồng\)/) as HTMLInputElement
    const priceWas = price.value
    fireEvent.change(price, { target: { value: '' } })
    expect(send).toBeDisabled()
    expect(send).toHaveAccessibleDescription('Chưa gửi được: Giai đoạn 1 chưa có giá.')
    fireEvent.change(price, { target: { value: priceWas } })
    expect(send).toBeEnabled()

    await user.click(within(section).getByRole('button', { name: 'Thêm giai đoạn' }))
    await user.type(within(section).getByLabelText('Tên giai đoạn'), 'Kiểm thử')
    await user.type(within(section).getByLabelText('Giá (đồng)'), '300000')
    fireEvent.change(within(section).getByLabelText('Hạn'), { target: { value: '2027-02-25' } })
    await user.type(within(section).getByLabelText('Tiêu chí mới của giai đoạn 3'), 'Có báo cáo kiểm thử')
    await user.type(within(section).getAllByLabelText('Cách kiểm tra').at(-1)!, '1. Mở.')
    expect(send).toBeEnabled()
    fireEvent.change(within(section).getByLabelText('Lượt yêu cầu sửa'), { target: { value: '' } })
    expect(send).toBeDisabled()
    expect(send).toHaveAccessibleDescription('Chưa gửi được: Giai đoạn mới 3 chưa đủ tên, giá, hạn, lượt yêu cầu sửa và tiêu chí.')
  })

  it('speaks of a change, not of new due dates, when a request changes a price', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    const price = { milestoneId: 'm1', number: 1, oldTitle: 'Sửa lỗi trùng giờ', oldPriceVnd: 800000, priceVnd: 900000, remove: false }
    const request = open({ items: [], impact: 'Thêm một ngày', changes: { milestones: [price], addedMilestones: [], criteria: [] } })
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false, open: request })) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await sectionOf()
    expect(within(section).getByText('Khách hàng đề nghị thay đổi')).toBeInTheDocument()
    await user.click(within(section).getByRole('button', { name: 'Duyệt thay đổi' }))

    const dialog = await screen.findByRole('dialog', { name: 'Áp dụng thay đổi này?' })
    expect(within(dialog).getByRole('button', { name: 'Quay lại' })).toBeInTheDocument()
  })

  it('says there is no request where none can be made', { timeout: 20_000 }, async () => {
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json(view({ canPropose: false })) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = await sectionOf()
    expect(within(section).getByText('Chưa có đề nghị nào.')).toBeInTheDocument()
    expect(within(section).queryByText(/chỉ đổi khi cả hai bên đồng ý/)).toBeNull()
  })

  it('says when the requests could not be read', { timeout: 20_000 }, async () => {
    backend({ 'GET /api/v1/boards/j1/change-requests': () => json({ status: 500, code: 'INTERNAL' }, 500) })
    renderAt('/cong-viec/j1/thoa-thuan')

    const alert = await screen.findByRole('alert')
    expect(within(alert).getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })
})
