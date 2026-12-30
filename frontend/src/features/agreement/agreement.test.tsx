import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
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

const mentorJob = {
  id: 'j1',
  title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'AGREEMENT',
  version: 3,
  jobTypes: ['BUG_FIX'],
  selectedAt: '2026-10-18T03:00:00Z',
  codeJob: true,
  commitEmailNoticeAcknowledged: true,
}

const milestone = (overrides: object = {}) => ({
  id: 'm1',
  title: 'Sửa lỗi trùng giờ đặt bàn',
  priceVnd: 800000,
  dueOn: '2026-11-20',
  revisionRounds: 2,
  objects: ['CODE', 'FILE'],
  criteria: [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '' }],
  ...overrides,
})

const draft = (overrides: object = {}, content: object = {}) => ({
  revision: 1,
  state: 'AGREEMENT',
  reworkDays: 5,
  review: { comments: [], draftMatchesShared: false },
  quote: { priceVnd: 800000, timelineDays: 7 },
  versions: [],
  problems: [],
  wantedObjects: [],
  content: {
    scope: 'Sửa lỗi hai khách đặt trùng bàn.',
    priceVnd: 800000,
    codeJob: true,
    assessment: false,
    skills: [{ id: 's1', name: 'React' }],
    milestones: [milestone()],
    externalAccess: [],
    ...content,
  },
  ...overrides,
})

const emptyCrew = { crewVersion: 0, signedMember: false, members: [], waiting: 0 }

const mentorBackend = (agreement: object, extra: Record<string, (request: Request) => Response | Promise<Response>> = {}) =>
  fakeBackend(signedInUser, {
    ...inEveryJob('MENTOR'),
    'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
    'GET /api/v1/mentor/jobs/j1/agreement': () => json(agreement),
    'GET /api/v1/mentor/jobs/j1/crew': () => json(emptyCrew),
    'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
    'GET /api/v1/catalog': () => json({ categories: [] }),
    ...extra,
  })

afterEach(() => {
  vi.unstubAllGlobals()
})

const PROBLEMS = /Hãy kiểm tra lại \d+ mục trước khi gửi/

/** The editor's list of what is missing: its lead sentence and the items under it. */
const problemList = () => screen.getByText(PROBLEMS).parentElement!

describe('JOB-6 for the Mentor: draft the Agreement (FR-16)', () => {
  it('lists what is missing, then saves and shares once nothing is', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let saved: { milestones: { id: string; objects: string[]; criteria: { id: string; checkSteps: string }[] }[] } | undefined
    let sharedAt: unknown
    mentorBackend(draft(), {
      'PUT /api/v1/mentor/jobs/j1/agreement': async (request) => {
        saved = await request.json()
        return json(draft({ revision: 2 }, { milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '1. Mở. 2. Chọn.' }] })] }))
      },
      'POST /api/v1/mentor/jobs/j1/agreement/share': async (request) => {
        sharedAt = await request.json()
        return json(draft({ revision: 2, versions: [{ versionNo: 1, sharedAt: '2026-10-20T03:00:00Z' }] }))
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByRole('link', { name: 'Thỏa thuận' })).toHaveAttribute('aria-current', 'page')
    expect(await screen.findByText(/Báo giá trong đơn chào giá:/)).toHaveTextContent(/800\.000\sVND THỬ NGHIỆM.*· 7 ngày/)
    expect(screen.getByText(/Các thay đổi về database và cấu hình/)).toBeInTheDocument()
    expect(screen.getByText('Quyền đối với mã')).toBeInTheDocument()
    // FR-87, Story 25.1b: every reader of the Agreement sees the two due-date rules with the Job's rework days.
    expect(screen.getByText(/Hạn của một giai đoạn có thể dời muộn hơn trong hai trường hợp.*có ít nhất 5 ngày để sửa/)).toBeInTheDocument()
    // A draft nobody has touched or shared says what it needs, and raises no alarm.
    expect(within(problemList()).getByText('Tiêu chí 1 của Giai đoạn 1 chưa có nội dung hoặc cách kiểm tra.')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.getByRole('button', { name: 'Gửi cho khách hàng' })).toBeDisabled()

    await user.type(screen.getByRole('textbox', { name: 'Cách kiểm tra' }), '1. Mở. 2. Chọn.')
    expect(screen.queryByText(PROBLEMS)).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Gửi cho khách hàng' }))

    await waitFor(() => expect(sharedAt).toEqual({ revision: 2 }))
    expect(saved?.milestones[0].id).toBe('m1')
    expect(saved?.milestones[0].objects).toEqual(['CODE', 'FILE'])
    expect(saved?.milestones[0].criteria[0]).toMatchObject({ id: 'c1', checkSteps: '1. Mở. 2. Chọn.' })
    expect((await screen.findAllByText('Đã gửi bản nháp 1 cho khách hàng.')).length).toBeGreaterThan(0)
  })

  it('asks for a plain-language version of a technical-only criterion', { timeout: 15_000 }, async () => {
    mentorBackend(draft({}, { milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Thêm unique constraint cho bảng bookings', checkSteps: '1. Thử.' }] })] }))
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Tiêu chí này chỉ có thuật ngữ kỹ thuật/)).toBeInTheDocument()
  })

  it('adds a Milestone with new IDs and its first criterion', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    mentorBackend(draft())
    renderAt('/cong-viec/j1/thoa-thuan')

    await user.click(await screen.findByRole('button', { name: 'Thêm giai đoạn' }))

    expect(screen.getByRole('heading', { level: 3, name: 'Giai đoạn 2' })).toBeInTheDocument()
    expect(within(problemList()).getByText('Giai đoạn 2 chưa có đủ tên, giá và hạn.')).toBeInTheDocument()
  })

  it('keeps an Assessment Job\'s template and edits only the price and the due date', { timeout: 15_000 }, async () => {
    mentorBackend(
      draft({}, {
        assessment: true,
        codeJob: false,
        scope: '',
        milestones: [milestone({ title: 'Báo cáo đánh giá', objects: ['LINK'], criteria: [{ id: 'c1', statement: 'Báo cáo mô tả hiện trạng', checkSteps: '1. Mở trang.' }] })],
      }),
    )
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Công việc đánh giá có một giai đoạn/)).toBeInTheDocument()
    expect(screen.getByText('Báo cáo mô tả hiện trạng')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Thêm giai đoạn' })).toBeNull()
    expect(screen.getByRole('textbox', { name: 'Giá' })).toBeEnabled()
  })

  // R90: each Milestone names what it hands over, at least one, and the draft always carries it.
  it('asks what each Milestone hands over, lists the one without, and saves the choice', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let saved: { milestones: { objects: string[] }[] } | undefined
    const steps = [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '1. Mở. 2. Chọn.' }]
    mentorBackend(draft({}, { milestones: [milestone({ objects: [], criteria: steps })] }), {
      'PUT /api/v1/mentor/jobs/j1/agreement': async (request) => {
        saved = await request.json()
        return json(draft({ revision: 2 }, { milestones: [milestone({ objects: ['CODE', 'LINK'], criteria: steps })] }))
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const group = await screen.findByRole('group', { name: 'Giai đoạn này bàn giao' })
    expect(within(group).getAllByRole('checkbox').map((box) => (box as HTMLInputElement).checked)).toEqual([false, false, false])
    expect(within(group).getByRole('checkbox', { name: 'Mã nguồn' })).toBeEnabled()
    // The problem is told at the Milestone, tied to the group, and in the list that blocks sharing.
    expect(group).toHaveAccessibleDescription('Chọn ít nhất một thứ giai đoạn này bàn giao.')
    expect(within(problemList()).getByText('Giai đoạn 1 chưa chọn thứ bàn giao.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Gửi cho khách hàng' })).toBeDisabled()

    // Chosen in any order, they are sent as CODE, FILE, LINK.
    await user.click(within(group).getByRole('checkbox', { name: 'Liên kết' }))
    await user.click(within(group).getByRole('checkbox', { name: 'Mã nguồn' }))
    expect(screen.queryByText(PROBLEMS)).toBeNull()
    expect(group).not.toHaveAccessibleDescription('Chọn ít nhất một thứ giai đoạn này bàn giao.')
    expect(screen.getByRole('button', { name: 'Gửi cho khách hàng' })).toBeEnabled()
    await user.click(screen.getByRole('button', { name: 'Lưu bản nháp' }))

    await waitFor(() => expect(saved?.milestones[0].objects).toEqual(['CODE', 'LINK']))
  })

  it('shows an Assessment Job its report as a link, with a file optional and no code', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: { milestones: { objects: string[] }[] } | undefined
    mentorBackend(draft({}, { assessment: true, codeJob: false, scope: '', milestones: [milestone({ objects: ['LINK'], criteria: [{ id: 'c1', statement: 'Báo cáo mô tả hiện trạng', checkSteps: '1. Mở trang.' }] })] }), {
      'PUT /api/v1/mentor/jobs/j1/agreement': async (request) => {
        saved = await request.json()
        return json(draft({ revision: 2 }))
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const group = await screen.findByRole('group', { name: 'Giai đoạn này bàn giao' })
    expect(within(group).queryByRole('checkbox', { name: 'Mã nguồn' })).toBeNull()
    expect(within(group).getByRole('checkbox', { name: 'Liên kết' })).toBeChecked()
    expect(within(group).getByRole('checkbox', { name: 'Liên kết' })).toBeDisabled()
    expect(within(group).getByRole('checkbox', { name: 'Tệp' })).toBeEnabled()
    expect(group).toHaveAccessibleDescription(/Công việc đánh giá luôn bàn giao một liên kết/)
    await user.click(within(group).getByRole('checkbox', { name: 'Tệp' }))
    await user.click(screen.getByRole('button', { name: 'Lưu bản nháp' }))

    await waitFor(() => expect(saved?.milestones[0].objects).toEqual(['FILE', 'LINK']))
  })
})

describe('JOB-6 and JOB-4 for the Customer of a Self-mentored Job (AD-47, Story 25.2a)', () => {
  it('opens the editor, as the one who drafts, and says who they are', { timeout: 20_000 }, async () => {
    mentorBackend(draft(), inEveryJob('CUSTOMER_MENTOR'))
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText('Bạn là: Khách hàng · tự hướng dẫn')).toBeInTheDocument()
    expect(await screen.findByRole('button', { name: 'Lưu bản nháp' })).toBeInTheDocument()
  })

  // Story 25.3 (UX-DR124): one step, with N-6 for a Code Job; unsaved edits are saved first, and the systems the draft
  // marks as production are the live ones.
  it('confirms alone in one step, with no share and no review', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let saved: { revision?: number } | undefined
    let confirmedWith: unknown
    const content = {
      milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '1. Mở.' }] })],
      externalAccess: [{ id: 'a1', system: 'Supabase', purpose: 'Đọc bảng đặt bàn', environment: 'PRODUCTION', accessLevel: 'READ' }],
    }
    const alone = (overrides: object = {}) => draft({ selfMentored: true, quote: undefined, ...overrides }, content)
    const confirmed = {
      versionNo: 1,
      draftVersionNo: 1,
      crew: [],
      liveAccessIds: ['a1'],
      freezeCommitted: true,
      approvedAt: '2026-11-26T03:00:00Z',
      confirmedAt: '2026-11-26T03:00:00Z',
      content: draft({}, content).content,
    }
    // The page reads the Agreement again after each command, as the server then holds it.
    const current = () => alone(confirmedWith ? { revision: 2, confirmed } : saved ? { revision: 2 } : {})
    mentorBackend(alone(), {
      ...inEveryJob('CUSTOMER_MENTOR'),
      'GET /api/v1/mentor/jobs/j1/agreement': () => json(current()),
      'PUT /api/v1/mentor/jobs/j1/agreement': async (request) => {
        saved = await request.json()
        return json(current())
      },
      'POST /api/v1/mentor/jobs/j1/agreement/confirm': async (request) => {
        confirmedWith = await request.json()
        return json(current())
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Bạn soạn và xác nhận thỏa thuận một mình, không có bước gửi hay duyệt/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi cho khách hàng' })).toBeNull()
    expect(screen.queryByText(/Báo giá trong đơn chào giá/)).toBeNull()
    expect(screen.queryByText(/Khách hàng duyệt trước, sau đó bạn xác nhận/)).toBeNull()
    // N-6 comes first: the button says why it waits, and stays where it is.
    const confirm = screen.getByRole('button', { name: 'Xác nhận thỏa thuận' })
    expect(confirm).toBeDisabled()
    expect(confirm).toHaveAccessibleDescription('Đánh dấu cam kết phía trên để xác nhận.')
    await user.click(screen.getByRole('checkbox', { name: /Từ lúc công việc bắt đầu đến khi tôi nhận mã/ }))
    expect(confirm).toBeEnabled()

    await user.type(screen.getByRole('textbox', { name: 'Cách kiểm tra' }), ' 2. Chọn.')
    await user.click(screen.getByRole('button', { name: 'Xác nhận thỏa thuận' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xác nhận thỏa thuận?' })
    expect(within(dialog).getByText(/Thỏa thuận có hiệu lực ngay.*Nhóm thực hiện được vào 1 production bạn đã chọn\./)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận thỏa thuận' }))

    await waitFor(() =>
      expect(confirmedWith).toEqual({ version: 3, crewVersion: 0, revision: 2, freezeCommitment: true, liveAccessIds: ['a1'] }),
    )
    expect(saved?.revision).toBe(1)
    expect(await screen.findByText('Bạn đã xác nhận thỏa thuận này.')).toBeInTheDocument()
    expect(screen.queryByText(/Khách hàng đã duyệt · Người hướng dẫn đã xác nhận/)).toBeNull()
    expect(screen.queryByRole('button', { name: 'Lưu bản nháp' })).toBeNull()
  })

  // R90: whoever drafts reads the posting's hint on the draft itself, and the Agreement names the repository link (R82).
  // Story 26.7: code needs no link; the link only decides what a new Milestone delivers without being asked.
  describe('a Milestone added in the editor (R90)', () => {
    const own = (wantedObjects: string[], repositoryFullName?: string) =>
      mentorBackend(
        draft({ wantedObjects }, repositoryFullName === undefined ? {} : { repository: { fullName: repositoryFullName } }),
        inEveryJob('MENTOR'),
      )
    const groups = () => screen.getAllByRole('group', { name: 'Giai đoạn này bàn giao' })
    const checked = (group: HTMLElement) =>
      within(group)
        .getAllByRole('checkbox')
        .filter((box) => (box as HTMLInputElement).checked)
        .map((box) => box.parentElement?.textContent)
    const NEW_REPOSITORY =
      'Công việc này chưa liên kết repo GitHub: khi công việc bắt đầu, nền tảng tạo repo mới cho nhóm thực hiện. Mã nguồn đang có thì khách hàng gửi cho nhóm trong phần trò chuyện.'

    it('starts with what the posting asked for', { timeout: 20_000 }, async () => {
      const user = userEvent.setup()
      own(['FILE', 'LINK'], 'quanmay/so-dat-ban')
      renderAt('/cong-viec/j1/thoa-thuan')

      await screen.findByRole('group', { name: 'Giai đoạn này bàn giao' })
      await user.click(screen.getByRole('button', { name: 'Thêm giai đoạn' }))

      expect(checked(groups()[1])).toEqual(['Tệp', 'Liên kết'])
      expect(within(groups()[1]).getByRole('checkbox', { name: 'Mã nguồn' })).toBeEnabled()
      expect(screen.queryByText(NEW_REPOSITORY)).toBeNull()
    })

    it('takes code from the hint with no linked repository, and says how the Job then starts (Story 26.7)', { timeout: 20_000 }, async () => {
      const user = userEvent.setup()
      own(['CODE', 'LINK'])
      renderAt('/cong-viec/j1/thoa-thuan')

      // The first Milestone names code: the note is under its group, and nothing keeps the draft from being sent.
      expect((await screen.findAllByText(NEW_REPOSITORY)).length).toBe(1)
      expect(groups()[0]).toHaveAccessibleDescription(NEW_REPOSITORY)
      expect(screen.queryByText(/chọn mã nguồn nhưng công việc chưa liên kết repo GitHub/)).toBeNull()
      await user.click(screen.getByRole('button', { name: 'Thêm giai đoạn' }))

      const second = groups()[1]
      expect(checked(second)).toEqual(['Mã nguồn', 'Liên kết'])
      expect(within(second).getByRole('checkbox', { name: 'Mã nguồn' })).toBeEnabled()
      expect(screen.getAllByText(NEW_REPOSITORY).length).toBe(2)
      // Without code the Milestone needs no repository, so the note goes.
      await user.click(within(second).getByRole('checkbox', { name: 'Mã nguồn' }))
      expect(screen.getAllByText(NEW_REPOSITORY).length).toBe(1)
    })

    it('leaves nothing chosen when the posting asked for nothing and there is no repository', { timeout: 20_000 }, async () => {
      const user = userEvent.setup()
      own([])
      renderAt('/cong-viec/j1/thoa-thuan')

      await screen.findByRole('group', { name: 'Giai đoạn này bàn giao' })
      await user.click(screen.getByRole('button', { name: 'Thêm giai đoạn' }))

      expect(checked(groups()[1])).toEqual([])
      expect(within(groups()[1]).getByRole('checkbox', { name: 'Mã nguồn' })).toBeEnabled()
      expect(groups()[1]).toHaveAccessibleDescription('Chọn ít nhất một thứ giai đoạn này bàn giao.')
      expect(within(problemList()).getByText('Giai đoạn 2 chưa chọn thứ bàn giao.')).toBeInTheDocument()
    })

    it('starts with code when the posting asked for nothing and a repository is linked', { timeout: 20_000 }, async () => {
      const user = userEvent.setup()
      own([], 'quanmay/so-dat-ban')
      renderAt('/cong-viec/j1/thoa-thuan')

      await screen.findByRole('group', { name: 'Giai đoạn này bàn giao' })
      await user.click(screen.getByRole('button', { name: 'Thêm giai đoạn' }))

      expect(checked(groups()[1])).toEqual(['Mã nguồn'])
    })
  })

  it('waits for a complete draft before the one step', { timeout: 20_000 }, async () => {
    mentorBackend(draft({ selfMentored: true, quote: undefined }, { codeJob: false }), inEveryJob('CUSTOMER_MENTOR'))
    renderAt('/cong-viec/j1/thoa-thuan')

    const confirm = await screen.findByRole('button', { name: 'Xác nhận thỏa thuận' })
    expect(confirm).toBeDisabled()
    expect(confirm).toHaveAccessibleDescription('Bản nháp còn thiếu mục, xem danh sách phía trên.')
    // Not a Code Job: there is no N-6 to tick.
    expect(screen.queryByRole('checkbox', { name: /Từ lúc công việc bắt đầu/ })).toBeNull()
  })

  // The mode is the draft's own word: a Crew that cannot be read never brings back a normal Job's "Gửi cho khách hàng",
  // and the one step waits for the versions it names.
  it('keeps the one-step controls while the Crew cannot be read', { timeout: 20_000 }, async () => {
    const complete = {
      codeJob: false,
      milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '1. Mở.' }] })],
    }
    mentorBackend(draft({ selfMentored: true, quote: undefined }, complete), {
      ...inEveryJob('CUSTOMER_MENTOR'),
      'GET /api/v1/mentor/jobs/j1/crew': () => json({ status: 500, code: 'INTERNAL' }, 500),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Bạn soạn và xác nhận thỏa thuận một mình, không có bước gửi hay duyệt/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi cho khách hàng' })).toBeNull()
    expect(screen.queryByText('Chưa gửi cho khách hàng.')).toBeNull()
    const confirm = screen.getByRole('button', { name: 'Xác nhận thỏa thuận' })
    expect(confirm).toBeDisabled()
    expect(confirm).toHaveAccessibleDescription('Chưa đọc được công việc và nhóm thực hiện nên chưa xác nhận được.')
  })

  it('has no Job Chat: the screen is not found', { timeout: 15_000 }, async () => {
    // The Customer's and the Mentor's chat screens would both load here: only the explicit "none" is not found.
    const chatScreens = {
      'GET /api/v1/jobs/j1': () => json({ id: 'j1', title: 'Sửa lỗi đặt bàn', state: 'AGREEMENT', jobTypes: [], skills: [], screenshots: [] }),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
    }
    fakeBackend(signedInUser, { ...inEveryJob('CUSTOMER'), ...chatScreens })
    const asCustomer = renderAt('/cong-viec/j1/tro-chuyen')
    expect(await screen.findByText('Bạn là: Khách hàng')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Không tìm thấy nội dung này.' })).toBeNull()
    asCustomer.dispose()
    cleanup()

    fakeBackend(signedInUser, { ...inEveryJob('CUSTOMER_MENTOR'), ...chatScreens })
    renderAt('/cong-viec/j1/tro-chuyen')

    expect(await screen.findByRole('heading', { name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
  })
})

describe('JOB-6 for the Customer: read the shared draft (FR-16)', () => {
  const job = {
    id: 'j1',
    productId: 'p1',
    productName: 'Sổ đặt bàn Quán Mây',
    state: 'AGREEMENT',
    title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
    jobTypes: ['BUG_FIX'],
    skills: [],
    screenshots: [],
    createdAt: '2026-10-12T03:00:00Z',
    updatedAt: '2026-10-18T03:00:00Z',
    version: 3,
    mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' },
    canCancelSelection: false,
    agreementShared: true,
  }
  const version = (versionNo: number) => ({
    versionNo,
    reworkDays: 7,
    sharedAt: '2026-10-20T09:20:00Z',
    versions: [
      { versionNo: 1, sharedAt: '2026-10-19T03:00:00Z' },
      { versionNo: 2, sharedAt: '2026-10-20T09:20:00Z' },
    ],
    quote: { priceVnd: 800000, timelineDays: 7 },
    crew: ['minhtq'],
    latestVersionNo: 2,
    comments: [],
    changeRequested: false,
    content: {
      scope: 'Sửa lỗi hai khách đặt trùng bàn.',
      priceVnd: 800000,
      codeJob: true,
      assessment: false,
      skills: [{ id: 's1', name: 'React' }],
      milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Khách chọn giờ đã qua thì không đặt được', checkSteps: '1. Mở. 2. Chọn. 3. Thấy nút mờ.' }] })],
      externalAccess: [{ id: 'a1', system: 'Supabase', purpose: 'Đọc bảng đặt bàn', environment: 'NON_PRODUCTION', accessLevel: 'READ' }],
    },
  })

  describe('"Nhóm thực hiện" by the Job state and who signed (FR-75, R7, Story 21.5)', () => {
    const confirmed = {
      versionNo: 1,
      draftVersionNo: 2,
      crew: ['vy-le'],
      liveAccessIds: [],
      freezeCommitted: true,
      approvedAt: '2026-10-20T11:00:00Z',
      confirmedAt: '2026-10-20T12:00:00Z',
      confirmedBy: 'Đỗ Mạnh Hùng',
    }
    const LOOKING = 'Chưa có thành viên nào ký · người hướng dẫn đang tìm nhóm thực hiện.'
    const CARRIES_ON = 'Không còn thành viên nào trong nhóm · người hướng dẫn vẫn tiếp tục thực hiện.'
    const show = async (state: string, crew: string[], confirmedVersion?: object) => {
      fakeBackend(signedInUser, {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json({ ...job, state }),
        'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
        'GET /api/v1/jobs/j1/agreement': () => json({ ...version(2), crew, confirmed: confirmedVersion }),
        'GET /api/v1/jobs/j1/external-access': () => json({ viewer: 'CUSTOMER', open: false, items: [] }),
        'GET /api/v1/jobs/j1/change-requests': () => json({ canPropose: false, history: [], milestones: [] }),
      })
      renderAt('/cong-viec/j1/thoa-thuan')
      await screen.findByRole('heading', { level: 3, name: /Giai đoạn 1/ })
    }

    it('says the Mentor is still looking in Agreement', { timeout: 15_000 }, async () => {
      await show('AGREEMENT', [])
      expect(screen.getByRole('heading', { level: 2, name: 'Nhóm thực hiện' })).toBeInTheDocument()
      expect(screen.getByText(LOOKING)).toBeInTheDocument()
      expect(screen.queryByText(CARRIES_ON)).toBeNull()
    })

    it.each(['STARTING', 'ACTIVE', 'CLOSING'])('says the Mentor carries on, on a %s Job with no member left', { timeout: 15_000 }, async (state) => {
      await show(state, [], confirmed)
      expect(screen.getByText(CARRIES_ON)).toBeInTheDocument()
      expect(screen.queryByText(LOOKING)).toBeNull()
      expect(screen.queryByText('vy-le')).toBeNull()
    })

    it.each(['CLOSED', 'CANCELLED'])('names who the confirmed version named, once the Job is %s', { timeout: 15_000 }, async (state) => {
      await show(state, [], confirmed)
      expect(screen.getByText('vy-le')).toBeInTheDocument()
      expect(screen.queryByText(LOOKING)).toBeNull()
      expect(screen.queryByText(CARRIES_ON)).toBeNull()
    })

    it.each(['CLOSED', 'CANCELLED'])('shows no line once the Job is %s and the confirmed version named nobody', { timeout: 15_000 }, async (state) => {
      await show(state, [], { ...confirmed, crew: [] })
      expect(screen.queryByRole('heading', { name: 'Nhóm thực hiện' })).toBeNull()
      expect(screen.queryByText(LOOKING)).toBeNull()
      expect(screen.queryByText(CARRIES_ON)).toBeNull()
    })
  })

  it('shows the shared version with the quote, the criteria, and the versions', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/jobs/j1/agreement': (request) =>
        json(version(new URL(request.url).searchParams.get('version') === '1' ? 1 : 2)),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Người hướng dẫn gửi bản nháp 2 lúc/)).toBeInTheDocument()
    // The role in the Job decides the words of JOB-H (UX-DR87).
    expect(screen.getByText('Đang thống nhất thỏa thuận')).toBeInTheDocument()
    expect(await screen.findByText('Bạn là: Khách hàng')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 3, name: 'Giai đoạn 1 · Sửa lỗi trùng giờ đặt bàn' })).toBeInTheDocument()
    expect(screen.getByText('Bàn giao: Mã nguồn · Tệp')).toBeInTheDocument()
    expect(screen.getByText('· 3 bước kiểm tra')).toBeInTheDocument()
    expect(screen.getByText('khớp báo giá')).toBeInTheDocument()
    expect(screen.getByText(/Hạn của một giai đoạn có thể dời muộn hơn trong hai trường hợp.*có ít nhất 7 ngày để sửa/)).toBeInTheDocument()
    expect(screen.getByText('Staging')).toBeInTheDocument()
    expect(screen.getByText('minhtq')).toBeInTheDocument()
    // Story 21.5: the Customer sees the usernames of the members who signed, with no Crew confirmation to wait for.
    expect(screen.queryByText('Chờ nhóm thực hiện xác nhận')).toBeNull()
    expect(screen.queryByText(/%/)).toBeNull()
    expect(screen.queryByRole('button', { name: 'Gửi cho khách hàng' })).toBeNull()

    await user.selectOptions(screen.getByRole('combobox', { name: 'Phiên bản' }), '1')

    await waitFor(() => expect(seen.some((request) => request.url.includes('version=1'))).toBe(true))
    expect(await screen.findByText(/Người hướng dẫn gửi bản nháp 1 lúc/)).toBeInTheDocument()
  })

  it('names the Mentor in "Thông tin công việc" beside the Agreement before the Job starts', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/jobs/j1/agreement': () => json(version(2)),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const aside = await screen.findByRole('complementary', { name: 'Thông tin công việc' })
    expect(aside).toHaveTextContent('Người hướng dẫn: Đỗ Mạnh Hùng')
  })

  it('goes back to the overview before anything is shared', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...job, agreementShared: false }),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/jobs/j1/applications': () => json([]),
    })
    const router = renderAt('/cong-viec/j1/thoa-thuan')

    await waitFor(() => expect(router.state.location.pathname).toBe('/cong-viec/j1'))
  })
})

describe('JOB-6 read-only for the Crew (FR-75, FR-81, UX-DR125, Story 25.1b)', () => {
  const content = {
    scope: 'Sửa lỗi hai khách đặt trùng bàn.',
    priceVnd: 800000,
    codeJob: true,
    assessment: false,
    skills: [{ id: 's1', name: 'React' }],
    milestones: [milestone({ criteria: [{ id: 'c1', statement: 'Hai khách không đặt trùng bàn', checkSteps: '1. Mở. 2. Đặt.' }] })],
    externalAccess: [{ id: 'a1', system: 'Supabase', purpose: 'Đọc bảng đặt bàn', environment: 'NON_PRODUCTION', accessLevel: 'READ' }],
  }
  const sharedDraft = { confirmed: false, versionNo: 2, at: '2026-10-20T03:00:00Z' }
  const read = (overrides: object = {}) => ({
    jobTitle: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
    versions: [sharedDraft],
    shown: sharedDraft,
    content,
    liveAccessIds: [],
    reworkDays: 5,
    changedSinceRead: false,
    ...overrides,
  })
  const READ = 'POST /api/v1/crew/jobs/j1/agreement/read'
  const noted = () => new Response(null, { status: 204 })

  it('shows an active member the shared draft with nothing to act on', { timeout: 20_000 }, async () => {
    const opened: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () =>
        json({ jobId: 'j1', title: 'Sửa lỗi đặt bàn và thêm nhắc lịch', productName: 'Sổ đặt bàn Quán Mây', state: 'ACTIVE', former: false }),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read()),
      [READ]: async (request) => {
        opened.push(await request.json())
        return noted()
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa lỗi đặt bàn và thêm nhắc lịch' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tổng quan' })).toHaveAttribute('href', '/cong-viec/j1')
    expect(screen.getByRole('link', { name: 'Thỏa thuận' })).toHaveAttribute('aria-current', 'page')
    expect(screen.getByText('Bạn chỉ đọc được thỏa thuận này')).toBeInTheDocument()
    expect(await screen.findByText('Bạn là: Thành viên nhóm')).toBeInTheDocument()
    expect(screen.getByText(/^Bản nháp 2, người hướng dẫn gửi cho khách hàng lúc .* Nội dung còn có thể thay đổi/)).toBeInTheDocument()
    expect(screen.getByText('Sửa lỗi hai khách đặt trùng bàn.')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 3, name: 'Giai đoạn 1 · Sửa lỗi trùng giờ đặt bàn' })).toBeInTheDocument()
    expect(screen.getByText('Bàn giao: Mã nguồn · Tệp')).toBeInTheDocument()
    expect(screen.getByText('Staging')).toBeInTheDocument()
    expect(screen.getByText(/có ít nhất 5 ngày để sửa/)).toBeInTheDocument()
    // One version to read: no selector, and nothing of the Customer's review or the quote.
    expect(screen.queryByRole('combobox', { name: 'Phiên bản' })).toBeNull()
    expect(screen.queryByRole('button', { name: /Góp ý/ })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Duyệt thỏa thuận' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Yêu cầu sửa' })).toBeNull()
    expect(screen.queryByText(/báo giá/)).toBeNull()
    // The page says which version it shows, so the reader is told of a newer one later.
    await waitFor(() => expect(opened).toEqual([{ confirmed: false, versionNo: 2 }]))
    expect(screen.queryByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeNull()
  })

  it('tells a reader of an earlier version that the Agreement changed, and notes the newer one as read', { timeout: 15_000 }, async () => {
    const opened: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read({ changedSinceRead: true })),
      [READ]: async (request) => {
        opened.push(await request.json())
        return noted()
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeInTheDocument()
    await waitFor(() => expect(opened).toEqual([{ confirmed: false, versionNo: 2 }]))
    // The line stays for this visit: noting the read reloads nothing.
    expect(screen.getByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeInTheDocument()
  })

  // Story 25.3 (UX-DR125): in a Self-mentored Job nobody shares a draft; the reader opens the Customer's own.
  it("names the Customer's current draft in a Self-mentored Job", { timeout: 15_000 }, async () => {
    const opened: unknown[] = []
    const liveDraft = { confirmed: false, versionNo: 4, at: '2026-11-26T03:00:00Z' }
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read({ selfMentored: true, versions: [liveDraft], shown: liveDraft })),
      [READ]: async (request) => {
        opened.push(await request.json())
        return noted()
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/Bản nháp hiện tại của khách hàng, lưu lúc .*Khách hàng còn có thể sửa cho đến khi xác nhận\./)).toBeInTheDocument()
    expect(screen.queryByText(/người hướng dẫn gửi cho khách hàng/)).toBeNull()
    await waitFor(() => expect(opened).toEqual([{ confirmed: false, versionNo: 4 }]))
  })

  it('says nothing is shared yet to a picked applicant, who goes back to the commitment', { timeout: 15_000 }, async () => {
    const asked = fakeBackend(signedInUser, {
      ...inEveryJob('CREW', 'ASSIGNED'),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read({ versions: [], shown: null, content: null })),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText('Chưa có bản thỏa thuận nào được chia sẻ.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Về cam kết tham gia' })).toHaveAttribute('href', '/tim-viec/j1')
    expect(screen.getByText('Bạn đọc thỏa thuận này trước khi ký cam kết; bạn chỉ đọc được.')).toBeInTheDocument()
    // A pick not yet signed is not called a member.
    expect(screen.queryByText('Bạn là: Thành viên nhóm')).toBeNull()
    expect(screen.queryByText(/Hạn của một giai đoạn/)).toBeNull()
    // Nothing was shown, so nothing is noted as read.
    expect(asked.some((request) => request.method === 'POST')).toBe(false)
  })

  it('lets a member open every confirmed version, with the live systems marked', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const first = { confirmed: true, versionNo: 1, at: '2026-10-21T03:00:00Z' }
    const second = { confirmed: true, versionNo: 2, at: '2026-11-02T03:00:00Z' }
    const opened: unknown[] = []
    let reads = 0
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      [READ]: async (request) => {
        opened.push(await request.json())
        return noted()
      },
      'GET /api/v1/crew/jobs/j1/agreement': (request) => {
        const query = new URL(request.url).searchParams
        reads += 1
        // Version 2 is newer than what the reader opened before; once it is noted as read, nothing has changed.
        return query.get('version') === '1'
          ? json(read({ versions: [first, second], shown: first, liveAccessIds: ['a1'] }))
          : json(
              read({
                versions: [first, second],
                shown: second,
                content: { ...content, scope: 'Phạm vi sau yêu cầu thay đổi.' },
                changedSinceRead: reads === 1,
              }),
            )
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText('Thỏa thuận · phiên bản 2')).toBeInTheDocument()
    expect(screen.getByText('Phạm vi sau yêu cầu thay đổi.')).toBeInTheDocument()
    expect(screen.getByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeInTheDocument()
    expect(screen.getByText('Staging')).toBeInTheDocument()

    await user.selectOptions(screen.getByRole('combobox', { name: 'Phiên bản' }), '1')

    expect(await screen.findByText('Thỏa thuận · phiên bản 1')).toBeInTheDocument()
    expect(seen.some((request) => request.url.includes('version=1') && request.url.includes('confirmed=true'))).toBe(true)
    expect(screen.getByText('Sửa lỗi hai khách đặt trùng bàn.')).toBeInTheDocument()
    expect(screen.getByText('Production')).toBeInTheDocument()
    await waitFor(() =>
      expect(opened).toEqual([
        { confirmed: true, versionNo: 2 },
        { confirmed: true, versionNo: 1 },
      ]),
    )
    // UX-DR125: the line stays for the visit, while the reader compares with the version they knew, and when they
    // come back to the newer one, which now answers that nothing changed.
    expect(screen.getByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeInTheDocument()
    await user.selectOptions(screen.getByRole('combobox', { name: 'Phiên bản' }), '2')
    expect(await screen.findByText('Thỏa thuận · phiên bản 2')).toBeInTheDocument()
    expect(screen.getByText('Bản nháp thỏa thuận đã thay đổi từ lần bạn đọc trước.')).toBeInTheDocument()
    // A version shown again is noted again; the server keeps the newest one the reader opened.
    await waitFor(() => expect(opened).toHaveLength(3))
    expect(opened[2]).toEqual({ confirmed: true, versionNo: 2 })
  })

  // Story 25.7b: the Change Request section follows the confirmed Agreement for an active member, and only where the API
  // lets a member read it (a Self-mentored Job); a normal Job answers not-found and nothing shows, not even an error.
  const confirmedOne = { confirmed: true, versionNo: 1, at: '2026-10-21T03:00:00Z' }
  const CHANGES = 'GET /api/v1/boards/j1/change-requests'

  it('shows an active member nothing of Change Requests in a normal Job', { timeout: 20_000 }, async () => {
    const asked = fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () =>
        json({ jobId: 'j1', title: 'Sửa lỗi đặt bàn và thêm nhắc lịch', productName: 'Sổ đặt bàn Quán Mây', state: 'ACTIVE', former: false }),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read({ versions: [confirmedOne], shown: confirmedOne })),
      [READ]: async () => noted(),
      [CHANGES]: () => json({ status: 404, code: 'NOT_FOUND' }, 404),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText('Thỏa thuận · phiên bản 1')).toBeInTheDocument()
    await waitFor(() => expect(asked.some((request) => request.url.endsWith('/boards/j1/change-requests'))).toBe(true))
    expect(screen.queryByRole('heading', { name: 'Đề nghị thay đổi' })).toBeNull()
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull()
  })

  it('shows an active member the Change Request section of a Self-mentored Job below the Agreement', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read({ versions: [confirmedOne], shown: confirmedOne })),
      [READ]: async () => noted(),
      [CHANGES]: () =>
        json({
          jobId: 'j1',
          audience: 'CREW',
          selfMentored: true,
          version: 7,
          canPropose: false,
          history: [],
          milestones: [],
          open: {
            id: 'cr1',
            proposer: 'CUSTOMER',
            mine: false,
            description: 'Khách cần thêm thời gian kiểm tra',
            items: [],
            status: 'OPEN',
            createdAt: '2026-10-20T03:00:00Z',
            changes: { milestones: [], addedMilestones: [], criteria: [] },
            answerBy: '2026-12-05T03:00:00Z',
            asked: 2,
            agreed: 0,
            mayAnswer: true,
          },
        }),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const section = (await screen.findByRole('heading', { level: 2, name: 'Đề nghị thay đổi' })).closest('section')!
    expect(within(section).getByText('Chờ thành viên đồng ý: 0/2')).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Đồng ý' })).toBeInTheDocument()
    expect(within(section).getByRole('button', { name: 'Từ chối' })).toBeInTheDocument()
  })

  it('does not ask for Change Requests before the Agreement is confirmed', { timeout: 20_000 }, async () => {
    const asked = fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/crew/jobs/j1/agreement': () => json(read()),
      [READ]: async () => noted(),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByText(/^Bản nháp 2, người hướng dẫn gửi cho khách hàng/)).toBeInTheDocument()
    expect(asked.some((request) => request.url.includes('change-requests'))).toBe(false)
  })

  it('shows a member who left the not-found screen', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, { ...inEveryJob('CREW', 'FORMER') })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByRole('heading', { name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
  })
})

describe('JOB-6 in a Cancelled Job, for the one who drafted the Agreement (UX-DR17)', () => {
  const confirmed = {
    versionNo: 1,
    draftVersionNo: 1,
    crew: ['minhtq'],
    liveAccessIds: [],
    freezeCommitted: true,
    approvedAt: '2026-11-26T03:00:00Z',
    confirmedAt: '2026-11-26T03:00:00Z',
    content: draft().content,
  }

  for (const role of ['MENTOR', 'CUSTOMER_MENTOR'] as const) {
    it(`shows the ${role} the confirmed Agreement to read, with who it named and nothing to edit or confirm`, { timeout: 20_000 }, async () => {
      mentorBackend(draft({ confirmed, selfMentored: role === 'CUSTOMER_MENTOR' }), {
        ...inEveryJob(role),
        'GET /api/v1/mentor/jobs/j1': () => json({ ...mentorJob, state: 'CANCELLED', agreementConfirmed: true }),
      })
      renderAt('/cong-viec/j1/thoa-thuan')

      expect((await screen.findAllByText(/Thỏa thuận · phiên bản 1/)).length).toBeGreaterThan(0)
      expect(screen.getByRole('link', { name: 'Thỏa thuận', current: 'page' })).toBeInTheDocument()
      expect(screen.queryByRole('button', { name: 'Gửi cho khách hàng' })).toBeNull()
      expect(screen.queryByRole('button', { name: 'Xác nhận thỏa thuận' })).toBeNull()
      // Every Crew row is released at the cancellation: the page names the members of the confirmed version.
      expect(await screen.findByText('@minhtq')).toBeInTheDocument()
      expect(screen.queryByText(/[Cc]hưa có thành viên/)).toBeNull()
    })
  }

  it('leads the Mentor back to the overview when the Agreement was never confirmed', { timeout: 20_000 }, async () => {
    mentorBackend(draft(), {
      'GET /api/v1/mentor/jobs/j1': () => json({ ...mentorJob, state: 'CANCELLED', agreementConfirmed: false }),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    expect(await screen.findByRole('link', { name: 'Tổng quan', current: 'page' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Gửi cho khách hàng' })).toBeNull()
    expect(screen.queryByRole('link', { name: 'Thỏa thuận' })).toBeNull()
  })
})
