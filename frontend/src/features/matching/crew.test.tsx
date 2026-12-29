import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { notificationTitle } from '@/features/notification/texts'
import { fakeBackend, heldJobs, inEveryJob, json, profileView, signedInUser } from '@/test/fakeBackend'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const catalog = () =>
  json({
    categories: [
      {
        id: 'c1',
        name: 'Giao diện web',
        skills: [
          { id: 'react', name: 'React', hint: 'Dependency dựng giao diện web.' },
          { id: 'supabase', name: 'Supabase', hint: 'Database có sẵn.' },
        ],
      },
    ],
  })

const mentorJob = (overrides: object = {}) => ({
  id: 'j1',
  title: 'Sửa lỗi đặt bàn',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'AGREEMENT',
  version: 3,
  jobTypes: ['BUG_FIX'],
  selectedAt: '2026-10-18T03:00:00Z',
  codeJob: true,
  commitEmailNoticeAcknowledged: true,
  agreementConfirmed: false,
  ...overrides,
})

const recruitment = (overrides: object = {}) => ({
  crewVersion: 0,
  state: 'AGREEMENT',
  available: true,
  recruiting: false,
  openSlots: 0,
  maxSlots: 5,
  cap: 5,
  signedMember: false,
  skills: [],
  crew: [],
  ...overrides,
})

const verified = [
  { kind: 'GITHUB', verifiedAt: '2026-09-01T03:00:00Z', githubLogin: 'minh-dev' },
  { kind: 'STUDENT' },
  { kind: 'LINKEDIN' },
]

const card = (overrides: object = {}) => ({
  id: 'a1',
  status: 'PENDING',
  note: 'Mình đã làm kiểm thử phân quyền cho đồ án.',
  skills: [{ id: 'react', name: 'React' }],
  submittedAt: '2026-10-20T03:00:00Z',
  lapsesAt: '2026-11-03T03:00:00Z',
  applicant: { displayName: 'Trần Quang Minh', githubLogin: 'minh-dev', verified, memberSince: '2026-06-01T03:00:00Z' },
  proof: [
    {
      position: 1,
      kind: 'LINK',
      caption: 'Dự án môn học của tôi',
      url: 'https://docs.example.vn/du-an',
      domain: 'docs.example.vn',
    },
  ],
  fitMetrics: {
    sharedSkills: ['React'],
    skillsSought: 2,
    jobTypeMatches: [],
    jobsAsMentor: 0,
    jobsAsCrew: 0,
    selfMentoredJobsAsCrew: 0,
    activeJobsAsMentor: 0,
    verifications: ['GITHUB'],
  },
  ...overrides,
})

type Handlers = Record<string, (request: Request) => Response | Promise<Response>>

const jobNine = (overrides: Handlers = {}) => ({
  ...inEveryJob('MENTOR'),
  'GET /api/v1/mentor/jobs/j1': () => json(mentorJob()),
  'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment()),
  'GET /api/v1/mentor/jobs/j1/crew-applications': () => json([]),
  'GET /api/v1/catalog': catalog,
  'GET /api/v1/reputation/histories': () => json([]),
  ...overrides,
})

const post = (overrides: object = {}) => ({
  id: 'j1',
  phase: 'FINDING_CREW',
  need: 'CREW',
  title: 'Sửa lỗi đặt bàn',
  productName: 'Sổ đặt bàn Quán Mây',
  productDescription: 'Đặt bàn cho quán.',
  productTools: ['LOVABLE'],
  problem: 'Đơn đặt bàn bị trùng.',
  jobTypes: ['BUG_FIX'],
  skills: [],
  budget: 'FROM_2M_TO_5M',
  deadline: '2026-11-10',
  openedAt: '2026-10-15T03:00:00Z',
  screenshots: [],
  mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hung-mentor' },
  recruitment: { openSlots: 2, skills: ['React', 'Supabase'], note: 'Cần một bạn kiểm thử phân quyền' },
  ...overrides,
})

const crewApplication = (overrides: object = {}) => ({
  id: 'a1',
  jobId: 'j1',
  jobTitle: 'Sửa lỗi đặt bàn',
  status: 'PENDING',
  note: 'Mình đã làm kiểm thử phân quyền cho đồ án.',
  skills: [{ id: 'react', name: 'React' }],
  submittedAt: '2026-10-20T03:00:00Z',
  lapsesAt: '2026-11-03T03:00:00Z',
  proof: [],
  ...overrides,
})

const menThree = (overrides: Handlers = {}) => ({
  'GET /api/v1/mentor/job-posts/j1': () => json(post()),
  'GET /api/v1/mentor/job-posts/j1/customer-rating': () => json({ count: 0 }),
  'GET /api/v1/mentor/job-posts/j1/crew-application-files': () => json([]),
  'GET /api/v1/catalog': catalog,
  ...overrides,
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('JOB-9, the Mentor recruits the Crew (UX-DR102, Story 21.4)', () => {
  it('turns recruitment on with two slots, the Skills sought and a note, under N-20 and R7', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () =>
          json(sent ? recruitment({ recruiting: true, openSlots: 2, crewVersion: 1 }) : recruitment()),
        'PUT /api/v1/mentor/jobs/j1/recruitment': async (request) => {
          sent = (await request.json()) as Record<string, unknown>
          return json(recruitment({ recruiting: true, openSlots: 2, crewVersion: 1 }))
        },
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    // The Job's title heads this tab as it does the others; the tab says "Tuyển thành viên".
    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa lỗi đặt bàn' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tuyển thành viên', current: 'page' })).toBeInTheDocument()
    expect(screen.getByText(/Công việc chỉ bắt đầu khi có ít nhất một thành viên đã ký/)).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng không thấy đơn xin vào nhóm, hồ sơ hay phần chia tiền/)).toBeInTheDocument()
    expect(screen.getByText('Đang không nhận đơn xin vào nhóm.')).toBeInTheDocument()
    await user.click(screen.getByRole('switch', { name: 'Nhận đơn xin vào nhóm' }))
    const slots = screen.getByLabelText('Cần thêm (người)')
    await user.clear(slots)
    await user.type(slots, '2')
    await user.type(screen.getByLabelText('Lời nhắn cho người xin vào nhóm'), 'Cần một bạn kiểm thử phân quyền')
    await user.click(screen.getByRole('button', { name: 'Lưu' }))

    await waitFor(() => expect(sent).toBeDefined())
    expect(sent).toMatchObject({ on: true, openSlots: 2, note: 'Cần một bạn kiểm thử phân quyền', crewVersion: 0 })
    expect(await screen.findByText('Đang nhận đơn · cần thêm 2 người')).toBeInTheDocument()
  })

  it('refuses more slots than the free places under the cap', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ maxSlots: 1, signedMember: true })),
        'PUT /api/v1/mentor/jobs/j1/recruitment': () =>
          json({ status: 400, code: 'VALIDATION', reason: 'SLOTS_INVALID', max: 1 }, 400),
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    await user.click(await screen.findByRole('switch', { name: 'Nhận đơn xin vào nhóm' }))
    const slots = screen.getByLabelText('Cần thêm (người)')
    await user.clear(slots)
    await user.type(slots, '2')
    await user.click(screen.getByRole('button', { name: 'Lưu' }))

    expect(await screen.findByText('Số người cần thêm phải từ 1 đến 1.')).toBeInTheDocument()
    expect(screen.queryByText(/Công việc chỉ bắt đầu khi có ít nhất một thành viên đã ký/)).toBeNull()
  })

  it('shows the Customer and everyone else the not-found screen', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/mentor/jobs/j1': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
    })
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    expect(await screen.findByRole('heading', { name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
    expect(screen.queryByRole('switch')).toBeNull()
  })

  it('asks before turning recruitment off, since the open applications lapse', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 2, crewVersion: 4 })),
        'PUT /api/v1/mentor/jobs/j1/recruitment': async (request) => {
          sent = (await request.json()) as Record<string, unknown>
          return json(recruitment({ crewVersion: 5 }))
        },
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    await user.click(await screen.findByRole('switch', { name: 'Nhận đơn xin vào nhóm' }))
    await user.click(screen.getByRole('button', { name: 'Lưu' }))
    const dialog = await screen.findByRole('dialog', { name: 'Ngừng nhận đơn xin vào nhóm?' })
    expect(within(dialog).getByText(/Các đơn đang chờ sẽ hết hạn/)).toBeInTheDocument()
    expect(sent).toBeUndefined()
    await user.click(within(dialog).getByRole('button', { name: 'Ngừng nhận đơn' }))

    await waitFor(() => expect(sent).toMatchObject({ on: false, crewVersion: 4 }))
  })

  it('lists the Applicant cards in order and declines one without a reason', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let declined = false
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () =>
          json(
            recruitment({
              recruiting: true,
              openSlots: 1,
              crew: [
                { rowId: 'r1', name: 'Phạm Thu Hà', status: 'ACTIVE', joinedAt: '2026-10-19T03:00:00Z' },
                { rowId: 'r2', name: 'Lê Văn Tài', status: 'RELEASED', joinedAt: '2026-10-10T03:00:00Z', leftAt: '2026-10-15T03:00:00Z' },
              ],
            }),
          ),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () =>
          json(declined ? [card({ status: 'DECLINED', endReason: 'DECLINED', proof: [], fitMetrics: undefined })] : [card()]),
        'POST /api/v1/mentor/jobs/j1/crew-applications/a1/decline': () => {
          declined = true
          return new Response(null, { status: 204 })
        },
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    const item = await screen.findByRole('listitem', { name: 'Trần Quang Minh' })
    expect(within(item).getByText('Mình đã làm kiểm thử phân quyền cho đồ án.')).toBeInTheDocument()
    // The card counts the proof; its items, each with its caption, are read in the Sheet.
    expect(within(item).getByText('1 bằng chứng · docs.example.vn')).toBeInTheDocument()
    expect(within(item).queryByText('Dự án môn học của tôi')).toBeNull()
    await user.click(within(item).getByRole('button', { name: 'Xem hồ sơ' }))
    const sheet = await screen.findByRole('dialog', { name: 'Trần Quang Minh' })
    expect(within(sheet).getByText('Dự án môn học của tôi')).toBeInTheDocument()
    expect(within(sheet).getByText('Mình đã làm kiểm thử phân quyền cho đồ án.')).toBeInTheDocument()
    await user.click(within(sheet).getByRole('button', { name: 'Đóng' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(within(item).getByRole('button', { name: 'Chọn' })).toBeInTheDocument()
    // The Crew line: the state as its badge, the join and leave dates under the name (DESIGN.md, Crew line).
    const crew = screen.getByRole('heading', { level: 2, name: 'Nhóm thực hiện' }).closest('section')!
    expect(within(crew).getByText('Đang tham gia')).toBeInTheDocument()
    expect(within(crew).getByText('Tham gia từ 19/10')).toBeInTheDocument()
    expect(within(crew).getByText('Đã rời')).toBeInTheDocument()
    expect(within(crew).getByText('Rời ngày 15/10')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Bỏ|Xóa/ })).toBeNull()

    await user.click(within(item).getByRole('button', { name: 'Không chọn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Không chọn Trần Quang Minh?' })
    expect(within(dialog).getByText(/chỉ được báo là chưa được chọn, không kèm lý do/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Không chọn' }))

    expect(await screen.findByRole('heading', { name: 'Đơn đã đóng' })).toBeInTheDocument()
    expect(declined).toBe(true)
  })
})

describe('MEN-3 and FND-2, applying to a Crew (UX-DR98, UX-DR103, Story 21.4)', () => {
  it('keeps the Crew form mounted when the applicant has no Job role', { timeout: 15_000 }, async () => {
    let roleReads = 0
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/jobs/j1/role': async () => {
          roleReads++
          await new Promise((resolve) => setTimeout(resolve, 30))
          return json({ status: 404, code: 'NOT_FOUND' }, 404)
        },
      }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    const note = await screen.findByLabelText('Lời nhắn cho người hướng dẫn')
    await new Promise((resolve) => setTimeout(resolve, 200))
    expect(roleReads).toBe(1)
    expect(note).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Gửi đơn' })).toBeInTheDocument()
  })

  it('applies from FND-2 with a note, the profile Skills, a link and N-5', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/profile': () =>
          json(profileView({ displayName: 'Minh', skills: [{ id: 'react', name: 'React', active: true }] })),
        'POST /api/v1/mentor/job-posts/j1/crew-applications': async (request) => {
          sent = (await request.json()) as Record<string, unknown>
          return json(crewApplication(), 201)
        },
      }),
    })
    const router = renderAt('/tim-viec/j1')

    const area = await screen.findByRole('region', { name: 'Xin vào nhóm' })
    const link = await within(area).findByRole('link', { name: 'Xin vào nhóm' })
    expect(link).toHaveAttribute('href', '/tim-viec/j1/xin-vao-nhom')
    await router.navigate('/tim-viec/j1/xin-vao-nhom')

    expect(await screen.findByText('Người hướng dẫn cần: React, Supabase')).toBeInTheDocument()
    expect(screen.getByText(/chỉ người hướng dẫn của công việc này xem được/)).toBeInTheDocument()
    expect(screen.queryByLabelText(/Giá/)).toBeNull()
    expect(screen.getByRole('button', { name: 'Bỏ React' })).toBeInTheDocument()
    await user.type(screen.getByLabelText('Lời nhắn cho người hướng dẫn'), 'Mình đã làm kiểm thử phân quyền.')
    await user.type(screen.getByLabelText('Liên kết'), 'https://docs.example.vn/du-an')
    await user.type(screen.getByLabelText('Mô tả liên kết'), 'Dự án môn học')
    await user.click(screen.getByRole('button', { name: 'Thêm liên kết' }))
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))
    expect(await screen.findByText('Hãy đánh dấu ô xác nhận trước khi gửi đơn.')).toBeInTheDocument()
    expect(sent).toBeUndefined()
    // A second send with the same field wrong brings the focus back to the summary.
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))
    const again = screen.getByRole('link', { name: 'Ô xác nhận: Hãy đánh dấu ô xác nhận trước khi gửi đơn.' })
    expect(again.closest('[role="alert"]')).toHaveFocus()
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))

    await waitFor(() => expect(sent).toBeDefined())
    expect(sent).toMatchObject({
      note: 'Mình đã làm kiểm thử phân quyền.',
      skillIds: ['react'],
      publicCodeAcknowledged: true,
      proof: [{ kind: 'LINK', url: 'https://docs.example.vn/du-an', caption: 'Dự án môn học' }],
    })
    await waitFor(() => expect(router.state.location.pathname).toBe('/tim-viec/j1'))
  })

  it('gives the Customer and the Mentor their role in place of the form', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, { ...menThree(), ...inEveryJob('CUSTOMER') })
    renderAt('/tim-viec/j1/xin-vao-nhom')
    expect(await screen.findByText('Đây là công việc bạn đăng.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi đơn' })).toBeNull()
  })

  it('tells a member who left the Job that they cannot rejoin', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree(),
      ...inEveryJob('CREW', 'FORMER'),
      ...heldJobs({ jobId: 'j1', title: 'Sửa lỗi đặt bàn', role: 'CREW', crewKind: 'FORMER', state: 'ACTIVE' }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Bạn đã rời công việc này nên không xin vào lại được.')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Xin vào nhóm' })).toBeNull()
  })

  it('tells a member of another running Crew where they are, on MEN-3 and FND-2', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree(),
      ...heldJobs({ jobId: 'j7', title: 'Sửa lỗi thanh toán', role: 'CREW', crewKind: 'ACTIVE' }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    expect(
      await screen.findByText(
        'Bạn đang tham gia Sửa lỗi thanh toán. Với vai trò thành viên nhóm, mỗi lúc bạn chỉ tham gia một công việc đang chạy.',
      ),
    ).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi đơn' })).toBeNull()
  })

  it('says a closed or full recruitment and the daily limit inline', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    const answers = [
      () => json({ status: 422, code: 'GUARD_FAILED', reason: 'RECRUITMENT_CLOSED' }, 422),
      () => json({ status: 422, code: 'GUARD_FAILED', reason: 'CREW_FULL', n: 1 }, 422),
      () =>
        new Response(JSON.stringify({ status: 429, code: 'RATE_LIMITED' }), {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '3600' },
        }),
    ]
    let calls = 0
    fakeBackend(signedInUser, {
      ...menThree({ 'POST /api/v1/mentor/job-posts/j1/crew-applications': () => answers[calls++]() }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    await user.type(await screen.findByLabelText('Lời nhắn cho người hướng dẫn'), 'Mình muốn tham gia.')
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))
    expect(await screen.findByText('Người hướng dẫn đang không nhận đơn xin vào nhóm.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))
    expect(await screen.findByText('Nhóm thực hiện đã đủ 1 người.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))
    expect(await screen.findByText(/Hôm nay bạn đã gửi đủ 10 đơn xin vào nhóm/)).toBeInTheDocument()
  })

  it('shows the sent application with its lapse date and withdraws it after a confirmation', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = false
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/mentor/crew-applications': () =>
          json([withdrawn ? crewApplication({ status: 'WITHDRAWN', endReason: 'WITHDRAWN' }) : crewApplication()]),
        'POST /api/v1/mentor/crew-applications/a1/withdraw': () => {
          withdrawn = true
          return json(crewApplication({ status: 'WITHDRAWN', endReason: 'WITHDRAWN' }))
        },
      }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Đã gửi · chờ người hướng dẫn xem · hết hạn ngày 03/11')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Xem' })).toHaveAttribute('href', '/tim-viec/j1/xin-vao-nhom')
    await user.click(screen.getByRole('button', { name: 'Rút' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút đơn xin vào nhóm này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút' }))

    expect(await screen.findByText('Bạn đã rút đơn này')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Gửi đơn mới' })).toBeInTheDocument()
  })

  it('tells the applicant why an application lapsed once the Job is no longer listed', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts/j1': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/crew-applications': () =>
        json([crewApplication({ status: 'LAPSED', endReason: 'RECRUITMENT_CLOSED', endedAt: '2026-10-25T03:00:00Z' })]),
    })
    renderAt('/tim-viec/j1')

    expect(
      await screen.findByText('Đơn đã hết hạn: người hướng dẫn đã ngừng nhận đơn xin vào nhóm'),
    ).toBeInTheDocument()
  })

  it('shows "not picked" with the way to apply again while the Job still recruits', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/mentor/crew-applications': () => json([crewApplication({ status: 'DECLINED', endReason: 'DECLINED' })]),
      }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Chưa được chọn')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Gửi đơn mới' })).toHaveAttribute('href', '/tim-viec/j1/xin-vao-nhom')
  })
})

describe('FND-2 proof files and the read-only application (UX-DR103, Story 21.4)', () => {
  it('uploads a file, captions it, lists a kept upload, removes one with "Bỏ", and sends the file', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    let removed = false
    const kept = { fileId: 'f0', fileName: 'cu.pdf', sizeBytes: 1024, addedAt: '2026-10-19T03:00:00Z', fileUrl: '/api/v1/files/f0' }
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/mentor/job-posts/j1/crew-application-files': () => json(removed ? [] : [kept]),
        'POST /api/v1/mentor/job-posts/j1/crew-application-files': () =>
          json(
            { fileId: 'f1', fileName: 'bao-cao.pdf', sizeBytes: 2048, addedAt: '2026-10-20T03:00:00Z', fileUrl: '/api/v1/files/f1' },
            201,
          ),
        'DELETE /api/v1/mentor/job-posts/j1/crew-application-files/f0': () => {
          removed = true
          return new Response(null, { status: 204 })
        },
        'POST /api/v1/mentor/job-posts/j1/crew-applications': async (request) => {
          sent = (await request.json()) as Record<string, unknown>
          return json(crewApplication(), 201)
        },
      }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    expect(await screen.findByText(/^cu\.pdf · /)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Bỏ cu.pdf' }))
    await waitFor(() => expect(screen.queryByText(/cu\.pdf/)).toBeNull())
    const input = document.querySelector('input[type="file"]') as HTMLInputElement
    await user.upload(input, new File(['%PDF-1.4'], 'bao-cao.pdf', { type: 'application/pdf' }))
    await user.type(await screen.findByLabelText('Mô tả cho bao-cao.pdf'), 'Báo cáo kiểm thử')
    await user.type(screen.getByLabelText('Lời nhắn cho người hướng dẫn'), 'Mình muốn tham gia.')
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    await user.click(screen.getByRole('button', { name: 'Gửi đơn' }))

    await waitFor(() => expect(sent).toBeDefined())
    expect(removed).toBe(true)
    expect(sent).toMatchObject({ proof: [{ kind: 'FILE', fileId: 'f1', caption: 'Báo cáo kiểm thử' }] })
  })

  it('words an upload refusal as the application does', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...menThree({
        'POST /api/v1/mentor/job-posts/j1/crew-application-files': () =>
          json({ status: 422, code: 'GUARD_FAILED', reason: 'CREW_FULL', n: 1 }, 422),
      }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    await screen.findByLabelText('Lời nhắn cho người hướng dẫn')
    const input = document.querySelector('input[type="file"]') as HTMLInputElement
    await user.upload(input, new File(['%PDF-1.4'], 'bao-cao.pdf', { type: 'application/pdf' }))

    expect(await screen.findByText('Nhóm thực hiện đã đủ 1 người.')).toBeInTheDocument()
  })

  it('shows a pending application read-only with its state and "Rút"', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree({ 'GET /api/v1/mentor/crew-applications': () => json([crewApplication()]) }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    expect(await screen.findByRole('heading', { name: 'Đơn xin vào nhóm của bạn' })).toBeInTheDocument()
    expect(screen.getByText('Đã gửi · chờ người hướng dẫn xem · hết hạn ngày 03/11')).toBeInTheDocument()
    expect(screen.getByText('Mình đã làm kiểm thử phân quyền cho đồ án.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Rút' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi đơn' })).toBeNull()
  })

  it('offers "Rút" on MEN-3 for a pending application whose Job left the listing', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts/j1': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/crew-applications': () => json([crewApplication()]),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Đã gửi · chờ người hướng dẫn xem · hết hạn ngày 03/11')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Rút' })).toBeInTheDocument()
  })
})

describe('the Mentor tab "Tuyển thành viên" (UX-DR102, Story 21.4)', () => {
  it('shows for an Active Job and not for one in Closing', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, jobNine({ 'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state: 'ACTIVE' })) }))
    renderAt('/cong-viec/j1/tuyen-thanh-vien')
    expect(await screen.findByRole('link', { name: 'Tuyển thành viên' })).toHaveAttribute(
      'href',
      '/cong-viec/j1/tuyen-thanh-vien',
    )
  })

  it('has no tab once the Job is Closing', { timeout: 20_000 }, async () => {
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state: 'CLOSING' })),
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ state: 'CLOSING', available: false })),
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')
    expect(await screen.findByText('Công việc đã qua giai đoạn nhận thành viên nên không tuyển thêm được.')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Tuyển thành viên' })).toBeNull()
  })
})

describe('CUS-7 "Việc tôi tham gia" counts the pending Crew Applications (UX-DR86, Story 21.4)', () => {
  it('lists the application with its state and counts it in its segment', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/crew-applications': () => json([crewApplication()]),
      'GET /api/v1/team-issues': () => json([]),
    })
    renderAt('/cong-viec')

    expect(await screen.findByRole('heading', { name: /Đơn xin vào nhóm/ })).toBeInTheDocument()
    expect(screen.getByText('Đã gửi · chờ người hướng dẫn xem · hết hạn ngày 03/11')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Sửa lỗi đặt bàn/ })).toHaveAttribute('href', '/tim-viec/j1')
  })

  it('does not list an application a second time once its Job is under "Đang tham gia"', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...heldJobs({ jobId: 'j1', title: 'Sửa lỗi đặt bàn', role: 'CREW', crewKind: 'ACTIVE' }),
      'GET /api/v1/mentor/crew-applications': () =>
        json([crewApplication(), crewApplication({ id: 'c2', jobId: 'j2', jobTitle: 'Thêm đăng nhập Zalo' })]),
      'GET /api/v1/team-issues': () => json([]),
    })
    renderAt('/cong-viec')

    const applications = (await screen.findByRole('heading', { name: /Đơn xin vào nhóm/ })).closest('section')!
    expect(within(applications).getByRole('link', { name: /Thêm đăng nhập Zalo/ })).toBeInTheDocument()
    expect(within(applications).queryByRole('link', { name: /Sửa lỗi đặt bàn/ })).toBeNull()
    const joined = screen.getByRole('heading', { name: 'Đang tham gia' }).closest('section')!
    expect(within(joined).getByRole('link', { name: /Sửa lỗi đặt bàn/ })).toHaveAttribute('href', '/cong-viec/j1')
  })

  it('counts a pending application beside the Jobs the user mentors', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...heldJobs({ jobId: 'j5', title: 'Việc hướng dẫn', role: 'MENTOR' }),
      'GET /api/v1/mentor/crew-applications': () => json([crewApplication()]),
      'GET /api/v1/team-issues': () => json([]),
    })
    renderAt('/cong-viec')

    const segment = await screen.findByRole('button', { name: /Việc tôi tham gia/ })
    expect(within(segment).getByText('1 đơn đang chờ')).toBeInTheDocument()
    expect(within(segment).queryByText(/việc cần làm/)).not.toBeInTheDocument()
  })
})

const SIGN_DUE = '2026-11-01T03:00:00Z'

const commitment = (overrides: object = {}, panel: object = {}) => ({
  applicationId: 'a1',
  jobId: 'j1',
  jobTitle: 'Sửa lỗi đặt bàn',
  mentorName: 'Đỗ Mạnh Hùng',
  status: 'PICKED',
  pickedAt: '2026-10-29T03:00:00Z',
  signDueAt: SIGN_DUE,
  panel: {
    scope: 'Sửa lỗi hai khách đặt trùng bàn cùng giờ.',
    milestones: [{ title: 'Sửa lỗi trùng bàn', dueOn: '2026-11-10', priceVnd: 2_000_000 }],
    codeJob: true,
    commitEmailNoticeAcknowledged: false,
    githubLogin: 'minh-dev',
    ndaVersion: '2.0',
    commitmentVersion: '1.0',
    splitRules: { mentorShareCapPercent: 30, draftDays: 7, confirmationDays: 3, editLimit: 3 },
    ...panel,
  },
  ...overrides,
})

describe('JOB-9 picks, withdraws a pick, and compares applicants (UX-DR101, UX-DR102, Story 21.5)', () => {
  it('picks an applicant after the confirmation with the signing deadline, then offers "Rút lựa chọn"', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let picked = false
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 1 })),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () =>
          json([picked ? card({ status: 'PICKED', signDueAt: SIGN_DUE }) : card()]),
        'POST /api/v1/mentor/jobs/j1/crew-applications/a1/pick': () => {
          picked = true
          return json(card({ status: 'PICKED', signDueAt: SIGN_DUE }))
        },
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    const item = await screen.findByRole('listitem', { name: 'Trần Quang Minh' })
    await user.click(within(item).getByRole('button', { name: 'Chọn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Chọn Trần Quang Minh vào nhóm thực hiện?' })
    expect(
      within(dialog).getByText('Trần Quang Minh có 3 ngày để ký cam kết. Trước khi họ ký, bạn có thể rút lựa chọn.'),
    ).toBeInTheDocument()
    expect(within(dialog).getByText(/^Hạn ký: /)).toBeInTheDocument()
    expect(picked).toBe(false)
    await user.click(within(dialog).getByRole('button', { name: 'Chọn' }))

    expect(await screen.findByText('Đã chọn Trần Quang Minh. Hạn ký cam kết: 10:00 01/11.')).toBeInTheDocument()
    const pickedItem = await screen.findByRole('listitem', { name: 'Trần Quang Minh' })
    expect(await within(pickedItem).findByText('Đã chọn · chờ ký trước 01/11')).toBeInTheDocument()
    expect(within(pickedItem).getByRole('button', { name: 'Rút lựa chọn' })).toBeInTheDocument()
    expect(within(pickedItem).queryByRole('button', { name: 'Chọn' })).toBeNull()
    expect(within(pickedItem).queryByRole('button', { name: 'Không chọn' })).toBeNull()
  })

  it('says only that an unavailable applicant cannot join, never why', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 1 })),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () => json([card()]),
        'POST /api/v1/mentor/jobs/j1/crew-applications/a1/pick': () =>
          json({ status: 409, code: 'GUARD_FAILED', reason: 'APPLICANT_UNAVAILABLE' }, 409),
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    const item = await screen.findByRole('listitem', { name: 'Trần Quang Minh' })
    await user.click(within(item).getByRole('button', { name: 'Chọn' }))
    await user.click(
      within(await screen.findByRole('dialog', { name: 'Chọn Trần Quang Minh vào nhóm thực hiện?' })).getByRole('button', {
        name: 'Chọn',
      }),
    )

    expect(
      (await screen.findAllByText('Trần Quang Minh hiện không thể vào nhóm của công việc này. Hãy chọn người khác.')).length,
    ).toBeGreaterThan(0)
    expect(screen.queryByText(/nhóm thực hiện khác|đang tham gia/)).toBeNull()
  })

  it('withdraws a pick after a confirmation, and the card closes as withdrawn', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = false
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 0 })),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () =>
          json([
            withdrawn
              ? card({ status: 'WITHDRAWN', endReason: 'PICK_WITHDRAWN', proof: [], fitMetrics: undefined })
              : card({ status: 'PICKED', signDueAt: SIGN_DUE }),
          ]),
        'POST /api/v1/mentor/jobs/j1/crew-applications/a1/withdraw-pick': () => {
          withdrawn = true
          return new Response(null, { status: 204 })
        },
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    const item = await screen.findByRole('listitem', { name: 'Trần Quang Minh' })
    await user.click(within(item).getByRole('button', { name: 'Rút lựa chọn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút lựa chọn Trần Quang Minh?' })
    expect(within(dialog).getByText(/được báo là bạn đã rút lựa chọn/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Rút lựa chọn' }))

    expect(await screen.findByText('Đã rút lựa chọn Trần Quang Minh.')).toBeInTheDocument()
    expect(await screen.findByRole('heading', { name: 'Đơn đã đóng' })).toBeInTheDocument()
    expect(withdrawn).toBe(true)
  })

  it('compares applicants side by side, picks from the comparison, and drops one from it', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const second = card({
      id: 'a2',
      note: 'Em làm được Supabase.',
      applicant: { displayName: 'Phạm Thu Hà', githubLogin: 'ha-pham', verified, memberSince: '2026-05-01T03:00:00Z' },
    })
    const third = card({
      id: 'a3',
      status: 'PICKED',
      signDueAt: SIGN_DUE,
      note: 'Em đang chờ ký cam kết.',
      applicant: { displayName: 'Lê Văn Tài', githubLogin: 'tai-le', verified, memberSince: '2026-05-01T03:00:00Z' },
    })
    let picks = 0
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 2 })),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () =>
          json([picks > 0 ? card({ status: 'PICKED', signDueAt: SIGN_DUE }) : card(), second, third]),
        'POST /api/v1/mentor/jobs/j1/crew-applications/a1/pick': () => {
          picks++
          return json(card({ status: 'PICKED', signDueAt: SIGN_DUE }))
        },
      }),
    )
    const router = renderAt('/cong-viec/j1/tuyen-thanh-vien')

    await user.click(within(await screen.findByRole('listitem', { name: 'Trần Quang Minh' })).getByRole('checkbox', { name: 'So sánh' }))
    expect(screen.getByText('Chọn thêm ít nhất một người để so sánh.')).toBeInTheDocument()
    await user.click(within(screen.getByRole('listitem', { name: 'Phạm Thu Hà' })).getByRole('checkbox', { name: 'So sánh' }))
    expect(screen.getByText('Đã chọn 2/3 người để so sánh')).toBeInTheDocument()
    const open = screen.getByRole('link', { name: 'So sánh' })
    expect(open).toHaveAttribute('href', '/cong-viec/j1/tuyen-thanh-vien/so-sanh?ids=a1,a2')
    await user.click(open)

    expect(await screen.findByRole('heading', { level: 1, name: 'So sánh 2 người xin vào nhóm' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/cong-viec/j1/tuyen-thanh-vien/so-sanh')
    expect(screen.getByText('Em làm được Supabase.')).toBeInTheDocument()
    expect(screen.getByText('Mình đã làm kiểm thử phân quyền cho đồ án.')).toBeInTheDocument()
    expect(screen.getAllByRole('button', { name: 'Chọn' })).toHaveLength(2)

    await user.click(screen.getAllByRole('button', { name: 'Chọn' })[0])
    const dialog = await screen.findByRole('dialog', { name: 'Chọn Trần Quang Minh vào nhóm thực hiện?' })
    expect(picks).toBe(0)
    await user.click(within(dialog).getByRole('button', { name: 'Chọn' }))

    await waitFor(() => expect(picks).toBe(1))
    expect(await screen.findByText('Đã chọn · chờ ký trước 01/11')).toBeInTheDocument()
    await waitFor(() => expect(screen.getAllByRole('button', { name: 'Chọn' })).toHaveLength(1))

    await user.click(screen.getAllByRole('button', { name: 'Bỏ khỏi so sánh' })[1])
    await waitFor(() => expect(router.state.location.pathname).toBe('/cong-viec/j1/tuyen-thanh-vien'))
    expect(await screen.findByRole('listitem', { name: 'Phạm Thu Hà' })).toBeInTheDocument()
  })

  it('shows a picked applicant in the comparison with the chip and no "Chọn"', { timeout: 20_000 }, async () => {
    const picked = card({
      id: 'a3',
      status: 'PICKED',
      signDueAt: SIGN_DUE,
      applicant: { displayName: 'Lê Văn Tài', githubLogin: 'tai-le', verified, memberSince: '2026-05-01T03:00:00Z' },
    })
    fakeBackend(
      signedInUser,
      jobNine({
        'GET /api/v1/mentor/jobs/j1/recruitment': () => json(recruitment({ recruiting: true, openSlots: 1 })),
        'GET /api/v1/mentor/jobs/j1/crew-applications': () => json([card(), picked]),
      }),
    )
    renderAt('/cong-viec/j1/tuyen-thanh-vien/so-sanh?ids=a1,a3')

    expect(await screen.findByRole('heading', { level: 1, name: 'So sánh 2 người xin vào nhóm' })).toBeInTheDocument()
    expect(screen.getByText('Đã chọn · chờ ký trước 01/11')).toBeInTheDocument()
    expect(screen.getAllByRole('button', { name: 'Chọn' })).toHaveLength(1)
  })

  it('shows the Customer the not-found screen on the comparison too', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/mentor/jobs/j1': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/jobs/j1/recruitment': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/jobs/j1/crew-applications': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
    })
    renderAt('/cong-viec/j1/tuyen-thanh-vien/so-sanh?ids=a1,a2')

    expect(await screen.findByRole('heading', { name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
    expect(screen.queryByText('Trần Quang Minh')).toBeNull()
  })
})

describe('MEN-3 after a pick ended, on a fresh load with no role in the Job (UX-DR103, Story 21.5)', () => {
  const ended: [string, string, string][] = [
    ['LAPSED', 'PICK_ENDED', 'Công việc đã chuyển sang giai đoạn kết thúc nên không nhận thêm thành viên.'],
    ['WITHDRAWN', 'PICK_WITHDRAWN', 'Người hướng dẫn đã rút lựa chọn.'],
    ['LAPSED', 'COMMITMENT_LAPSED', 'Đã quá hạn ký cam kết.'],
  ]

  it.each(ended)('%s %s, the Job Post gone: says why, with "Tìm việc khác"', { timeout: 15_000 }, async (status, endReason, text) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/role': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/job-posts/j1': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/mentor/crew-applications': () => json([crewApplication({ status, endReason })]),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tìm việc khác' })).toHaveAttribute('href', '/tim-viec')
    expect(screen.queryByRole('button', { name: 'Ký và tham gia' })).toBeNull()
  })

  it.each(ended)('%s %s, the Job Post still listed: says why, with "Gửi đơn mới"', { timeout: 15_000 }, async (status, endReason, text) => {
    fakeBackend(signedInUser, {
      ...menThree({
        'GET /api/v1/jobs/j1/role': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
        'GET /api/v1/mentor/crew-applications': () => json([crewApplication({ status, endReason })]),
      }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Gửi đơn mới' })).toHaveAttribute('href', '/tim-viec/j1/xin-vao-nhom')
    expect(screen.queryByRole('button', { name: 'Ký và tham gia' })).toBeNull()
  })
})

describe('MEN-3 Commitment panel for a picked person (FR-81, UX-DR103, Story 21.5)', () => {
  it('shows N-19, the projection and the split rules, and signs only with N-5 and N-23', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...menThree(),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () =>
        json(sent ? commitment({ status: 'JOINED', endReason: 'SIGNED', panel: undefined }) : commitment()),
      'POST /api/v1/crew/jobs/j1/commitment': async (request) => {
        sent = (await request.json()) as Record<string, unknown>
        return json(commitment({ status: 'JOINED', endReason: 'SIGNED', panel: undefined }))
      },
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByRole('heading', { level: 2, name: 'Cam kết tham gia nhóm thực hiện' })).toBeInTheDocument()
    expect(screen.getByText('Ký trước 10:00 01/11')).toBeInTheDocument()
    const n19 = screen.getByText(/^Người hướng dẫn Đỗ Mạnh Hùng đã chọn bạn vào nhóm thực hiện Sửa lỗi đặt bàn/)
    expect(n19).toHaveTextContent('(@minh-dev)')
    expect(screen.getByText('Sửa lỗi hai khách đặt trùng bàn cùng giờ.')).toBeInTheDocument()
    expect(screen.getByText('Giai đoạn 1 · Sửa lỗi trùng bàn')).toBeInTheDocument()
    // FR-81, UX-DR125, Story 25.1b: the one other thing of the Job a pick opens before signing.
    expect(screen.getByRole('link', { name: 'Đọc thỏa thuận' })).toHaveAttribute('href', '/cong-viec/j1/thoa-thuan')
    expect(screen.getByText(/Phần của người hướng dẫn tối đa 30%/)).toBeInTheDocument()
    expect(screen.getByText(/Mỗi bản phân chia có 3 ngày/)).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 3, name: 'Cam kết tham gia · phiên bản 1.0' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 3, name: 'Cam kết bảo mật (NDA) · phiên bản 2.0' })).toBeInTheDocument()

    const sign = screen.getByRole('button', { name: 'Ký và tham gia' })
    expect(sign).toBeDisabled()
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    expect(sign).toBeDisabled()
    await user.click(screen.getByRole('checkbox', { name: 'Tôi đã hiểu' }))
    expect(sign).toBeEnabled()
    await user.click(sign)

    await waitFor(() =>
      expect(sent).toEqual({
        ndaVersion: '2.0',
        commitmentVersion: '1.0',
        publicCodeAcknowledged: true,
        commitEmailNoticeAcknowledged: true,
      }),
    )
    expect(await screen.findByText('Bạn đã tham gia nhóm thực hiện Sửa lỗi đặt bàn.', { selector: 'p' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Mở công việc' })).toHaveAttribute('href', '/cong-viec/j1')
  })

  it('asks N-23 only once: a notice already acknowledged needs N-5 alone', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...menThree(),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(commitment({}, { commitEmailNoticeAcknowledged: true })),
    })
    renderAt('/tim-viec/j1')

    const sign = await screen.findByRole('button', { name: 'Ký và tham gia' })
    expect(screen.queryByRole('checkbox', { name: 'Tôi đã hiểu' })).toBeNull()
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    expect(sign).toBeEnabled()
  })

  it('declines the pick after a confirmation, and the Mentor is told', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let declined = false
    const ended = () => commitment({ status: 'DECLINED', endReason: 'COMMITMENT_DECLINED', panel: undefined })
    fakeBackend(signedInUser, {
      ...menThree(),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(declined ? ended() : commitment()),
      'POST /api/v1/crew/jobs/j1/commitment/decline': () => {
        declined = true
        return json(ended())
      },
    })
    renderAt('/tim-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Từ chối' }))
    const dialog = await screen.findByRole('dialog', { name: 'Từ chối tham gia công việc này?' })
    expect(within(dialog).getByText(/Người hướng dẫn được báo để chọn người khác/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Từ chối' }))

    expect(await screen.findByText('Bạn đã từ chối tham gia. Người hướng dẫn được báo.')).toBeInTheDocument()
    expect(await screen.findByText('Bạn đã từ chối tham gia công việc này.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tìm việc khác' })).toHaveAttribute('href', '/tim-viec')
    expect(declined).toBe(true)
  })

  it.each([
    ['WITHDRAWN', 'PICK_WITHDRAWN', 'Người hướng dẫn đã rút lựa chọn.'],
    ['LAPSED', 'COMMITMENT_LAPSED', 'Đã quá hạn ký cam kết.'],
    ['WITHDRAWN', 'PICK_ENDED', 'Công việc đã chuyển sang giai đoạn kết thúc nên không nhận thêm thành viên.'],
  ])('says why a pick ended (%s, %s) with the way to find another Job', { timeout: 15_000 }, async (status, endReason, text) => {
    fakeBackend(signedInUser, {
      ...menThree(),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(commitment({ status, endReason, panel: undefined })),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tìm việc khác' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Ký và tham gia' })).toBeNull()
  })
})

describe('the commitment of a Self-mentored Job (FR-85, UX-DR124, R68, Story 25.3)', () => {
  // The server's number for N-35 is deliberately not the bundle's: the page shows and signs the version of the text it
  // holds ("1.0"), so a bundle with an older text is refused and never signs what it did not show (R68).
  const N35 = '9.9'
  const ownPost = { 'GET /api/v1/mentor/job-posts/j1': () => json(post({ selfMentored: true })) }
  const own = (overrides: object = {}, panel: object = {}) =>
    commitment(
      { selfMentored: true, ...overrides },
      { selfMentoredNoticeVersion: N35, commitEmailNoticeAcknowledged: true, ...panel },
    )

  it('names the Customer, shows N-35 with its version, and signs with that version', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let sent: Record<string, unknown> | undefined
    const joined = () => own({ status: 'JOINED', endReason: 'SIGNED', panel: undefined })
    fakeBackend(signedInUser, {
      ...menThree(ownPost),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(sent ? joined() : own()),
      'POST /api/v1/crew/jobs/j1/commitment': async (request) => {
        sent = (await request.json()) as Record<string, unknown>
        return json(joined())
      },
    })
    renderAt('/tim-viec/j1')

    // N-19's variant: the Customer picked, and takes no part of the money. The Mentor's wording and the sentences on
    // what the Customer learns are gone, because here the Customer reads the application and the profile.
    const n19 = await screen.findByText(/^Khách hàng Đỗ Mạnh Hùng đã chọn bạn vào nhóm thực hiện Sửa lỗi đặt bàn/)
    expect(n19).toHaveTextContent('khách hàng không nhận phần nào')
    expect(n19).not.toHaveTextContent('@minh-dev')
    expect(screen.queryByText(/^Người hướng dẫn Đỗ Mạnh Hùng đã chọn bạn/)).toBeNull()
    expect(
      screen.getByRole('heading', { level: 3, name: 'Làm việc với khách hàng tự hướng dẫn · phiên bản 1.1' }),
    ).toBeInTheDocument()
    const n35 = screen.getByText(/^Bạn làm việc dưới sự hướng dẫn của khách hàng Đỗ Mạnh Hùng/)
    expect(n35).toHaveTextContent('Khách hàng không vào được kho làm việc của nhóm')
    expect(n35).toHaveTextContent('Nếu bạn rời công việc, hoặc tài khoản của bạn bị khóa, trước khi một giai đoạn được nghiệm thu, bạn không được chia tiền của giai đoạn đó.')
    // The projection is the Customer's saved draft, with the same way to read the whole of it.
    expect(screen.getByText('Sửa lỗi hai khách đặt trùng bàn cùng giờ.')).toBeInTheDocument()
    expect(screen.getByText('Giai đoạn 1 · Sửa lỗi trùng bàn')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Đọc thỏa thuận' })).toHaveAttribute('href', '/cong-viec/j1/thoa-thuan')
    // The split rules in the Customer's words: no cap, because the Customer takes nothing.
    expect(screen.getByText(/Khách hàng không nhận phần nào trong tiền của giai đoạn/)).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng soạn phân chia trong 7 ngày/)).toBeInTheDocument()
    expect(screen.getByText(/Mỗi bản phân chia có 3 ngày/)).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng sửa phân chia tối đa 3 lần/)).toBeInTheDocument()
    expect(screen.queryByText(/Phần của người hướng dẫn tối đa/)).toBeNull()
    // The commitment text points at N-35 and drops the two disclosure sentences.
    const text = screen.getByRole('region', { name: 'Toàn văn cam kết tham gia' })
    expect(text).toHaveTextContent('"Làm việc với khách hàng tự hướng dẫn" ở đầu bảng này (phiên bản 1.1)')
    expect(text).not.toHaveTextContent('không biết tên, hồ sơ hay cách liên hệ')

    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    await user.click(screen.getByRole('button', { name: 'Ký và tham gia' }))

    await waitFor(() =>
      expect(sent).toEqual({
        ndaVersion: '2.0',
        commitmentVersion: '1.0',
        publicCodeAcknowledged: true,
        commitEmailNoticeAcknowledged: true,
        selfMentoredNoticeVersion: '1.1',
      }),
    )
    expect(await screen.findByText('Bạn đã tham gia nhóm thực hiện Sửa lỗi đặt bàn.', { selector: 'p' })).toBeInTheDocument()
  })

  it('says the Customer has saved no draft yet, where a normal Job says the Mentor has shared none', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree(ownPost),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(own({}, { scope: undefined, milestones: [] })),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Khách hàng chưa lưu bản nháp thỏa thuận nào, nên chưa có phạm vi để đọc.')).toBeInTheDocument()
    expect(screen.getByText('Các giai đoạn và giá hiện ở đây khi khách hàng lưu bản nháp thỏa thuận.')).toBeInTheDocument()
    expect(screen.getByText(/khách hàng đề xuất phần trăm cho từng thành viên/)).toBeInTheDocument()
    expect(screen.queryByText(/Người hướng dẫn chưa gửi bản thỏa thuận nào/)).toBeNull()
  })

  it('asks to reload when N-35 changed since the panel was read', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...menThree(ownPost),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(own()),
      'POST /api/v1/crew/jobs/j1/commitment': () =>
        json({ status: 400, code: 'VALIDATION', reason: 'SELF_MENTORED_NOTICE_OUTDATED' }, 400),
    })
    renderAt('/tim-viec/j1')

    await user.click(await screen.findByRole('checkbox', { name: /Tôi hiểu mã tôi và nhóm làm/ }))
    await user.click(screen.getByRole('button', { name: 'Ký và tham gia' }))

    expect(
      await screen.findByText(
        'Phần cam kết làm việc với khách hàng tự hướng dẫn vừa thay đổi. Hãy tải lại trang và đọc lại trước khi ký.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Ký và tham gia' })).toBeInTheDocument()
  })

  it('declines to the Customer, who is told', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let declined = false
    const ended = () => own({ status: 'DECLINED', endReason: 'COMMITMENT_DECLINED', panel: undefined })
    fakeBackend(signedInUser, {
      ...menThree(ownPost),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () => json(declined ? ended() : own()),
      'POST /api/v1/crew/jobs/j1/commitment/decline': () => {
        declined = true
        return json(ended())
      },
    })
    renderAt('/tim-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Từ chối' }))
    const dialog = await screen.findByRole('dialog', { name: 'Từ chối tham gia công việc này?' })
    expect(within(dialog).getByText(/Khách hàng được báo để chọn người khác/)).toBeInTheDocument()
    expect(within(dialog).queryByText(/Người hướng dẫn được báo/)).toBeNull()
    await user.click(within(dialog).getByRole('button', { name: 'Từ chối' }))

    expect(await screen.findByText('Bạn đã từ chối tham gia. Khách hàng được báo.')).toBeInTheDocument()
    expect(declined).toBe(true)
  })

  it('says the Customer withdrew the pick', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree(ownPost),
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/commitment': () =>
        json(own({ status: 'WITHDRAWN', endReason: 'PICK_WITHDRAWN', panel: undefined })),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Khách hàng đã rút lựa chọn.')).toBeInTheDocument()
    expect(screen.queryByText('Người hướng dẫn đã rút lựa chọn.')).toBeNull()
    expect(screen.getByRole('link', { name: 'Tìm việc khác' })).toBeInTheDocument()
  })

  it('shows the Customer who mentors N-20 in their own words on JOB-9', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, { ...jobNine(), ...inEveryJob('CUSTOMER_MENTOR') })
    renderAt('/cong-viec/j1/tuyen-thanh-vien')

    expect(await screen.findByRole('switch', { name: 'Nhận đơn xin vào nhóm' })).toBeInTheDocument()
    const n20 = await screen.findByText(/^Người xin vào nhóm thấy tên và hồ sơ công khai của bạn/)
    expect(n20).toHaveTextContent('Bạn soạn phần chia tiền nhưng không nhận phần nào.')
    expect(screen.queryByText(/Khách hàng không thấy đơn xin vào nhóm, hồ sơ hay phần chia tiền/)).toBeNull()
  })

  it('tells an applicant on FND-2 that the Customer reads the application', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...menThree({
        ...ownPost,
        'GET /api/v1/jobs/j1/role': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      }),
    })
    renderAt('/tim-viec/j1/xin-vao-nhom')

    const n27 = await screen.findByText(/chỉ khách hàng tự hướng dẫn công việc này xem được/)
    expect(n27).toHaveTextContent('Khách hàng đọc đơn của bạn và thấy hồ sơ công khai của bạn.')
    expect(screen.queryByText(/chỉ người hướng dẫn của công việc này xem được/)).toBeNull()
    // The form names the Customer wherever a normal Job's names the Mentor (UX-DR124).
    expect(screen.getByText(/cho khách hàng, người tự hướng dẫn công việc này/)).toBeInTheDocument()
    expect(screen.getByText('Khách hàng cần: React, Supabase')).toBeInTheDocument()
    expect(screen.getByLabelText('Lời nhắn cho khách hàng')).toBeInTheDocument()
    expect(screen.queryByLabelText('Lời nhắn cho người hướng dẫn')).toBeNull()
  })
})

describe('CUS-7 "Việc tôi tham gia" shows a pick waiting for its signature (UX-DR86, Story 21.5)', () => {
  it('reads "Bạn được chọn · ký cam kết trước {date}" with the way to MEN-3', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/crew-applications': () => json([crewApplication({ status: 'PICKED', signDueAt: SIGN_DUE })]),
      'GET /api/v1/team-issues': () => json([]),
    })
    renderAt('/cong-viec')

    expect(await screen.findByText('Bạn được chọn · ký cam kết trước 10:00 01/11')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Sửa lỗi đặt bàn/ })).toHaveAttribute('href', '/tim-viec/j1')
  })
})

describe('the lapsed notice says why (R6, Story 21.4)', () => {
  it('words each cause the server names', () => {
    const title = (cause: string) =>
      notificationTitle({ type: 'matching.crew_application_lapsed', params: { job: 'Sửa lỗi đặt bàn', cause } })

    expect(title('EXPIRED')).toBe('Đơn xin vào nhóm Sửa lỗi đặt bàn đã hết hạn: người hướng dẫn chưa chọn trong thời hạn')
    expect(title('RECRUITMENT_CLOSED')).toBe(
      'Đơn xin vào nhóm Sửa lỗi đặt bàn đã hết hạn: người hướng dẫn đã ngừng nhận đơn xin vào nhóm',
    )
    expect(title('JOB_CLOSING')).toBe('Đơn xin vào nhóm Sửa lỗi đặt bàn đã hết hạn: công việc đã chuyển sang giai đoạn kết thúc')
    expect(title('JOB_CANCELLED')).toBe('Đơn xin vào nhóm Sửa lỗi đặt bàn đã hết hạn: công việc đã bị hủy')
  })
})
