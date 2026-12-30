import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, json, signedInUser, signedInWithGoogle, inEveryJob } from '@/test/fakeBackend'
import { PAYLOADS } from '@/test/payloads'

function renderAt(path: string, state?: unknown) {
  const router = createMemoryRouter(routes, { initialEntries: [state === undefined ? path : { pathname: path, state }] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const product = () => ({
  id: 'p1',
  name: 'Sổ đặt bàn Quán Mây',
  description: 'Đặt bàn cho quán.',
  tools: ['LOVABLE'],
  repositoryFullName: 'lan/so-dat-ban',
  repositoryUrl: 'https://github.com/lan/so-dat-ban',
  repositoryOwnerType: 'User',
  createdAt: '2026-10-16T03:00:00Z',
  jobs: 0,
})

const catalog = () =>
  json({
    categories: [
      {
        id: 'c1',
        name: 'Giao diện web',
        skills: [
          { id: 'react', name: 'React', hint: 'Dependency dựng giao diện web.' },
          { id: 'supabase', name: 'Supabase', hint: 'Dịch vụ lưu dữ liệu và đăng nhập.' },
          { id: 'vnpay', name: 'VNPay', hint: 'Cổng thanh toán online.' },
        ],
      },
    ],
  })

const draft = {
  id: 'j1',
  productId: 'p1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'DRAFT',
  title: 'Thêm thanh toán online khi đặt bàn',
  problem: 'Khách đặt rồi không đến.',
  jobTypes: ['NEW_FEATURE'],
  skills: [{ id: 'react', name: 'React', active: true }],
  budget: 'FROM_2M_TO_5M',
  deadline: '2026-11-15',
  wantedObjects: [],
  screenshots: [],
  createdAt: '2026-10-16T03:00:00Z',
  updatedAt: '2026-10-16T03:00:00Z',
}

afterEach(() => {
  vi.unstubAllGlobals()
})

/** One Job of "Công việc" (`/my-jobs`) where the user holds `role`. */
function held(jobId: string, title: string, role: 'CUSTOMER' | 'MENTOR' | 'CUSTOMER_MENTOR' | 'CREW', extra: Record<string, unknown> = {}) {
  return { jobId, title, productName: 'Sổ đặt bàn Quán Mây', state: 'ACTIVE', role, updatedAt: '2026-10-20T03:00:00Z', ...extra }
}

describe('CUS-7, the Jobs of every role (UX-DR66, UX-DR86)', () => {
  it('shows the Empty state leading to "Tìm việc" to a user with no Job', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser)
    renderAt('/cong-viec')

    expect(await screen.findByText('Bạn chưa có công việc nào.')).toBeInTheDocument()
    expect(within(screen.getByRole('main')).getByRole('link', { name: 'Tìm việc' })).toHaveAttribute('href', '/tim-viec')
    expect(screen.queryByRole('group', { name: 'Vai trò của bạn trong công việc' })).not.toBeInTheDocument()
  })

  it('groups the Jobs and links a Draft to its form', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('j1', draft.title, 'CUSTOMER', { state: 'DRAFT' })]),
      'GET /api/v1/jobs': () =>
        json([{ id: 'j1', productId: 'p1', productName: 'Sổ đặt bàn Quán Mây', state: 'DRAFT', title: draft.title, jobTypes: ['NEW_FEATURE'], updatedAt: '2026-10-16T03:00:00Z' }]),
    })
    renderAt('/cong-viec')

    const drafts = await screen.findByRole('region', { name: /Bản nháp/ })
    expect(within(drafts).getByRole('link', { name: /Thêm thanh toán online khi đặt bàn/ })).toHaveAttribute('href', '/cong-viec/j1/sua')
    expect(within(drafts).getByText('Sổ đặt bàn Quán Mây · Tính năng mới')).toBeInTheDocument()
    expect(within(drafts).getByText('Sửa lần cuối 16/10')).toBeInTheDocument()
    // Only the groups that hold a Job show (2026-11-23).
    for (const heading of ['Cần bạn quyết định', 'Đang thực hiện', 'Đang tìm người hướng dẫn', 'Đã kết thúc']) {
      expect(screen.queryByRole('heading', { level: 2, name: new RegExp(heading) })).not.toBeInTheDocument()
    }
    // One segment left: no Toggle Group.
    expect(screen.queryByRole('group', { name: 'Vai trò của bạn trong công việc' })).not.toBeInTheDocument()
  })

  it("shows on each tile where the Job stands among the seven stages, as Trang chủ's card does (2026-11-24)", async () => {
    const job = (id: string, state: string, title: string) => ({
      id,
      productId: 'p1',
      productName: 'Sổ đặt bàn Quán Mây',
      state,
      title,
      jobTypes: ['BUG_FIX'],
      updatedAt: '2026-10-20T03:00:00Z',
    })
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () =>
        json([held('a', 'Việc đang chạy', 'CUSTOMER'), held('c', 'Việc đã hủy', 'CUSTOMER', { state: 'CANCELLED' })]),
      'GET /api/v1/jobs': () => json([job('a', 'ACTIVE', 'Việc đang chạy'), job('c', 'CANCELLED', 'Việc đã hủy')]),
    })
    renderAt('/cong-viec')

    const running = await screen.findByRole('link', { name: /Việc đang chạy/ })
    expect(within(running).getByText('Bước 5/7: Làm và theo dõi')).toBeInTheDocument()
    // A cancelled Job stands at no stage: its tile keeps the state badge alone.
    const cancelled = screen.getByRole('link', { name: /Việc đã hủy/ })
    expect(within(cancelled).queryByText(/Bước \d\/7/)).toBeNull()
  })

  it('shows two segments to the Customer of one Job and the Mentor of another, with their to-do counts', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () =>
        json([held('a', 'Việc A của tôi', 'CUSTOMER'), held('b', 'Việc B tôi hướng dẫn', 'MENTOR')]),
      'GET /api/v1/jobs': () =>
        json([{ id: 'a', productId: 'p1', productName: 'Sổ đặt bàn Quán Mây', state: 'ACTIVE', title: 'Việc A của tôi', jobTypes: [], updatedAt: '2026-10-20T03:00:00Z' }]),
      'GET /api/v1/todos': () =>
        json({
          items: [
            { id: 't1', key: 'job.draft_agreement', tier: 2, params: { job: 'Việc B tôi hướng dẫn' }, link: '/cong-viec/b/thoa-thuan', deadlineNear: false, jobId: 'b', role: 'MENTOR', openedAt: '2026-10-25T00:00:00Z' },
            { id: 't2', key: 'job.draft_agreement', tier: 3, params: { job: 'Việc B tôi hướng dẫn' }, link: '/cong-viec/b/thoa-thuan', deadlineNear: false, jobId: 'b', role: 'MENTOR', openedAt: '2026-10-25T00:00:00Z' },
          ],
          total: 2,
        }),
    })
    const router = renderAt('/cong-viec')

    const segments = await screen.findByRole('group', { name: 'Vai trò của bạn trong công việc' })
    expect(within(segments).getAllByRole('button').map((button) => button.textContent)).toEqual([
      'Việc tôi đăng',
      'Việc tôi hướng dẫn2 việc cần làm2',
    ])
    // The most urgent to-do is the Mentor's, so "Việc tôi hướng dẫn" opens.
    expect(within(segments).getByRole('button', { name: /Việc tôi hướng dẫn/ })).toHaveAttribute('aria-pressed', 'true')
    expect(await screen.findByRole('link', { name: /Việc B tôi hướng dẫn/ })).toHaveAttribute('href', '/cong-viec/b')
    expect(screen.queryByRole('link', { name: /Việc A của tôi/ })).not.toBeInTheDocument()

    await user.click(within(segments).getByRole('button', { name: 'Việc tôi đăng' }))
    expect(await screen.findByRole('link', { name: /Việc A của tôi/ })).toHaveAttribute('href', '/cong-viec/a')
    expect(router.state.location.search).toBe('?vai-tro=dang')
  })

  it('lists a Self-mentored Job with the Jobs the user posted (AD-47, Story 25.2a)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('s', 'Việc tôi tự hướng dẫn', 'CUSTOMER_MENTOR')]),
      'GET /api/v1/jobs': () =>
        json([{ id: 's', productId: 'p1', productName: 'Sổ đặt bàn Quán Mây', state: 'AGREEMENT', title: 'Việc tôi tự hướng dẫn', jobTypes: [], updatedAt: '2026-10-20T03:00:00Z' }]),
    })
    renderAt('/cong-viec')

    // The user's only Job: it is theirs under "Việc tôi đăng", so the page is not empty and names no mentored Job.
    expect(await screen.findByRole('link', { name: /Việc tôi tự hướng dẫn/ })).toHaveAttribute('href', '/cong-viec/s')
    // Its tile says who guides it (DESIGN.md, Job header row).
    expect(await screen.findByText('Tự hướng dẫn')).toBeInTheDocument()
    expect(screen.queryByText('Bạn chưa có công việc nào.')).toBeNull()
    expect(screen.queryByRole('button', { name: /Việc tôi hướng dẫn/ })).toBeNull()
  })

  it("says a tile's state in the words of the caller's role in that Job (UX-DR87)", { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () =>
        json([
          held('c', 'Việc C tôi tham gia', 'CREW', { crewKind: 'ACTIVE', state: 'AGREEMENT' }),
          held('b', 'Việc B tôi hướng dẫn', 'MENTOR', { state: 'AGREEMENT' }),
        ]),
    })
    renderAt('/cong-viec?vai-tro=tham-gia')

    const joined = await screen.findByRole('link', { name: /Việc C tôi tham gia/ })
    expect(within(joined).getByText('Đang thống nhất thỏa thuận')).toBeInTheDocument()
    expect(within(joined).queryByText(/Đang soạn thỏa thuận/)).toBeNull()

    await user.click(screen.getByRole('button', { name: 'Việc tôi hướng dẫn' }))
    const mentored = await screen.findByRole('link', { name: /Việc B tôi hướng dẫn/ })
    expect(within(mentored).getByText('Đang soạn thỏa thuận')).toBeInTheDocument()
  })

  it('opens the segment the URL keeps', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('a', 'Việc A của tôi', 'CUSTOMER'), held('c', 'Việc C tôi tham gia', 'CREW', { crewKind: 'ACTIVE' })]),
    })
    renderAt('/cong-viec?vai-tro=tham-gia')

    const segments = await screen.findByRole('group', { name: 'Vai trò của bạn trong công việc' })
    expect(within(segments).getByRole('button', { name: 'Việc tôi tham gia' })).toHaveAttribute('aria-pressed', 'true')
  })

  it('counts and lists pending bids in "Việc tôi hướng dẫn" before any Job is mentored', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/applications': () =>
        json([{ id: 'ap1', jobId: 'j9', jobTitle: 'Sửa lỗi giỏ hàng', status: 'SUBMITTED', priceVnd: 1500000, timelineDays: 7, submittedAt: '2026-10-20T03:00:00Z' }]),
    })
    renderAt('/cong-viec')

    expect(await screen.findByRole('link', { name: /Sửa lỗi giỏ hàng/ })).toHaveAttribute('href', '/tim-viec/j9')
    expect(screen.queryByRole('group', { name: 'Vai trò của bạn trong công việc' })).not.toBeInTheDocument()
  })

  it.each([
    ['a closed bid shows the segment with the bid and no count', 'CLOSED', null],
    ['a bid on hold counts in the segment as waiting, not as a to-do', 'ON_HOLD', '1 đơn đang chờ'],
  ])('%s', async (_, status, count) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('a', 'Việc A của tôi', 'CUSTOMER')]),
      'GET /api/v1/mentor/applications': () =>
        json([{ id: 'ap1', jobId: 'j9', jobTitle: 'Sửa lỗi giỏ hàng', status, priceVnd: 1500000, timelineDays: 7, submittedAt: '2026-10-20T03:00:00Z' }]),
    })
    renderAt('/cong-viec?vai-tro=huong-dan')

    const segments = await screen.findByRole('group', { name: 'Vai trò của bạn trong công việc' })
    const mentoring = within(segments).getByRole('button', { name: /Việc tôi hướng dẫn/ })
    expect(mentoring).toHaveAttribute('aria-pressed', 'true')
    if (count === null) {
      expect(mentoring).toHaveAccessibleName('Việc tôi hướng dẫn')
    } else {
      expect(mentoring).toHaveAccessibleName(`Việc tôi hướng dẫn${count}`)
    }
    expect(await screen.findByRole('link', { name: /Sửa lỗi giỏ hàng/ })).toHaveAttribute('href', '/tim-viec/j9')
  })

  it('leaves a chosen bid whose Job is already listed out of the waiting count', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('a', 'Việc A của tôi', 'CUSTOMER'), held('j9', 'Sửa lỗi giỏ hàng', 'MENTOR')]),
      'GET /api/v1/mentor/applications': () =>
        json([{ id: 'ap1', jobId: 'j9', jobTitle: 'Sửa lỗi giỏ hàng', status: 'SELECTED', priceVnd: 1500000, timelineDays: 7, submittedAt: '2026-10-20T03:00:00Z' }]),
    })
    renderAt('/cong-viec?vai-tro=huong-dan')

    const segments = await screen.findByRole('group', { name: 'Vai trò của bạn trong công việc' })
    expect(within(segments).getByRole('button', { name: /Việc tôi hướng dẫn/ })).toHaveAccessibleName('Việc tôi hướng dẫn')
    expect(screen.queryByRole('heading', { name: /Đơn đang chờ/ })).toBeNull()
  })

  it('shows only the Crew list, with no Toggle Group, and marks a Job the user left', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('c', 'Việc C đã rời', 'CREW', { crewKind: 'FORMER', left: true, state: 'ACTIVE' })]),
    })
    renderAt('/cong-viec')

    const past = await screen.findByRole('region', { name: 'Công việc đã qua' })
    expect(within(past).getByRole('link', { name: /Việc C đã rời · đã rời/ })).toHaveAttribute('href', '/cong-viec/c')
    expect(screen.queryByRole('group', { name: 'Vai trò của bạn trong công việc' })).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Đăng công việc/ })).toBeNull()
  })

  it('lists a member of a Job that ended among the past Jobs, without "· đã rời"', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('d', 'Việc D đã xong', 'CREW', { crewKind: 'FORMER', left: false, state: 'CLOSED' })]),
    })
    renderAt('/cong-viec')

    const past = await screen.findByRole('region', { name: 'Công việc đã qua' })
    const row = within(past).getByRole('link', { name: /Việc D đã xong/ })
    expect(row).toHaveAttribute('href', '/cong-viec/d')
    expect(row).not.toHaveTextContent('đã rời')
  })
})

describe('CUS-6, drafting a Job and its Product (FR-9, changed 2026-12-02)', () => {
  it('asks "Sản phẩm của bạn" first, then the guided questions, and saves a new Draft with its Product and no Skill pre-selected', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': async (request) => {
        saved = await request.json()
        return json({ id: 'j1' }, 201)
      },
      'GET /api/v1/jobs/j1': () => json(draft),
    })
    renderAt('/cong-viec/moi')

    expect(await screen.findByRole('heading', { level: 1, name: 'Đăng công việc' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: 'Sản phẩm của bạn' })).toBeInTheDocument()
    for (const label of ['Tên sản phẩm', 'Mô tả ngắn', 'Đường dẫn bản chạy thử (không bắt buộc)']) {
      expect(screen.getByLabelText(label)).toBeInTheDocument()
    }
    expect(screen.getByRole('group', { name: 'Công cụ bạn đã dùng' })).toBeInTheDocument()
    for (const label of ['Điều gì đang chưa đúng?', 'Bạn muốn nó hoạt động thế nào?', 'Ai dùng ứng dụng này?']) {
      expect(screen.getByLabelText(label)).toBeInTheDocument()
    }
    expect(screen.getByText('Ví dụ: "Khách đặt bánh nhưng đơn không hiện trong danh sách."')).toBeInTheDocument()
    expect(screen.getByText('0/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    expect(screen.getByText(/Mọi người dùng nền tảng đã liên kết GitHub đều đọc được tin này/)).toBeInTheDocument()
    expect(screen.getByText('Lưu nháp để thêm ảnh chụp màn hình.')).toBeInTheDocument()
    // No repository and no Product to suggest Skills from: the form reads nothing of either.
    expect(seen.some((request) => new URL(request.url, 'http://localhost').pathname.includes('skill-suggestions'))).toBe(false)
    // The optional link is offered, and opens once "Lưu nháp" gives the Draft its ID (Story 26.5): no GitHub step before.
    expect(screen.getByRole('heading', { level: 2, name: 'Liên kết kho GitHub (không bắt buộc)' })).toBeInTheDocument()
    expect(screen.getByText(/Hãy bấm “Lưu nháp” trước, rồi liên kết kho GitHub ngay tại đây\./)).toBeInTheDocument()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()

    await user.type(screen.getByLabelText('Tên sản phẩm'), 'Sổ đặt bàn Quán Mây')
    await user.type(screen.getByLabelText('Mô tả ngắn'), 'Đặt bàn cho quán.')
    await user.click(screen.getByRole('checkbox', { name: 'Lovable' }))
    await user.click(screen.getByRole('checkbox', { name: 'Cursor' }))
    await user.type(screen.getByLabelText('Đường dẫn bản chạy thử (không bắt buộc)'), 'https://so-dat-ban.lovable.app')
    await user.type(screen.getByLabelText('Tên công việc'), 'Thêm thanh toán online khi đặt bàn')
    await user.type(screen.getByLabelText('Điều gì đang chưa đúng?'), 'Khách đặt rồi không đến.')
    await user.click(screen.getByRole('checkbox', { name: /Tính năng mới/ }))
    await user.selectOptions(screen.getByLabelText('Ngân sách dự kiến'), '2.000.000–5.000.000 VND')
    const wanted = screen.getByRole('group', { name: 'Bạn muốn nhận gì? (không bắt buộc)' })
    expect(within(wanted).getByText(/gợi ý cho thỏa thuận về sau, không ràng buộc ai/)).toBeInTheDocument()
    await user.click(within(wanted).getByRole('checkbox', { name: 'Liên kết' }))
    await user.click(within(wanted).getByRole('checkbox', { name: 'Mã nguồn' }))
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() =>
      expect(saved).toMatchObject({
        product: {
          name: 'Sổ đặt bàn Quán Mây',
          description: 'Đặt bàn cho quán.',
          tools: ['LOVABLE', 'CURSOR'],
          demoUrl: 'https://so-dat-ban.lovable.app',
        },
        title: 'Thêm thanh toán online khi đặt bàn',
        problem: 'Khách đặt rồi không đến.',
        jobTypes: ['NEW_FEATURE'],
        skillIds: [],
        budget: 'FROM_2M_TO_5M',
        wantedObjects: ['CODE', 'LINK'],
      }),
    )
    expect(saved).not.toHaveProperty('productId')
    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa công việc' })).toBeInTheDocument()
  })

  it('shows one fixed line for an Assessment in place of "Bạn muốn nhận gì?", and sends a link', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': async (request) => {
        saved = await request.json()
        return json({ id: 'j1' }, 201)
      },
      'GET /api/v1/jobs/j1': () => json(draft),
    })
    renderAt('/cong-viec/moi')

    await user.click(await screen.findByRole('checkbox', { name: 'Mã nguồn' }))
    await user.click(screen.getByRole('checkbox', { name: /Chưa rõ — đánh giá trước/ }))

    expect(screen.queryByRole('group', { name: /Bạn muốn nhận gì\?/ })).toBeNull()
    expect(screen.queryByRole('checkbox', { name: 'Mã nguồn' })).toBeNull()
    expect(screen.getByText(/trả về một đường dẫn tới báo cáo, có thể kèm theo tệp/)).toBeInTheDocument()

    await user.type(screen.getByLabelText('Tên sản phẩm'), 'Sổ đặt bàn Quán Mây')
    await user.type(screen.getByLabelText('Mô tả ngắn'), 'Đặt bàn cho quán.')
    await user.click(screen.getByRole('checkbox', { name: 'Lovable' }))
    await user.type(screen.getByLabelText('Tên công việc'), 'Đánh giá ứng dụng đặt bàn')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() => expect(saved).toMatchObject({ jobTypes: ['ASSESSMENT'], wantedObjects: ['LINK'] }))
  })

  it('needs a title and the Product step before saving, with each error at its field and focus on the first', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi')

    await user.click(await screen.findByRole('button', { name: 'Lưu nháp' }))

    expect(await screen.findByText('Hãy đặt tên cho công việc.')).toBeInTheDocument()
    expect(screen.getByLabelText('Tên công việc')).toHaveAttribute('aria-invalid', 'true')
    expect(screen.getByLabelText('Tên sản phẩm')).toHaveAttribute('aria-invalid', 'true')
    expect(screen.getByLabelText('Mô tả ngắn')).toHaveAttribute('aria-invalid', 'true')
    expect(screen.getAllByText('Hãy điền mục này.')).toHaveLength(2)
    expect(screen.getByText('Hãy chọn ít nhất một công cụ.', { selector: 'p[role="alert"]' })).toBeInTheDocument()
    expect(screen.getByLabelText('Tên sản phẩm')).toHaveFocus()
    expect(seen.some((request) => request.method === 'POST')).toBe(false)

    // A demo address must be https.
    await user.type(screen.getByLabelText('Đường dẫn bản chạy thử (không bắt buộc)'), 'http://demo.example')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))
    expect(await screen.findByText('Đường dẫn phải bắt đầu bằng https:// và không có dấu cách.')).toBeInTheDocument()
    expect(seen.some((request) => request.method === 'POST')).toBe(false)
  })

  it('says plainly that the daily limit of Drafts is reached (429 PRODUCT_LIMIT)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': () => json({ status: 429, code: 'RATE_LIMITED', reason: 'PRODUCT_LIMIT' }, 429),
    })
    renderAt('/cong-viec/moi')

    await user.type(await screen.findByLabelText('Tên sản phẩm'), 'Sổ đặt bàn Quán Mây')
    await user.type(screen.getByLabelText('Mô tả ngắn'), 'Đặt bàn cho quán.')
    await user.click(screen.getByRole('checkbox', { name: 'Lovable' }))
    await user.type(screen.getByLabelText('Tên công việc'), 'Thêm thanh toán online')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    expect(
      await screen.findAllByText('Mỗi ngày bạn tạo được tối đa 5 bản nháp công việc và hôm nay bạn đã tạo đủ. Hãy thử lại vào ngày mai.'),
    ).not.toHaveLength(0)
  })

  it('pre-fills the Product step of a saved Draft from its Product, and suggests Skills right after its first save', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, skills: [] }),
      'GET /api/v1/products/p1': () => json({ ...product(), tools: ['LOVABLE', 'CURSOR'], demoUrl: 'https://so-dat-ban.lovable.app' }),
      'GET /api/v1/products/p1/skill-suggestions': () =>
        json([
          { id: 'react', name: 'React', hint: 'Dependency dựng giao diện web.' },
          { id: 'supabase', name: 'Supabase', hint: 'Dịch vụ lưu dữ liệu và đăng nhập.' },
        ]),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': async (request) => {
        saved = await request.json()
        return json(draft)
      },
    })
    // The new form's first save opens the edit form with this marker.
    renderAt('/cong-viec/j1/sua', { suggestSkills: true })

    expect(await screen.findByLabelText('Tên sản phẩm')).toHaveValue('Sổ đặt bàn Quán Mây')
    expect(screen.getByLabelText('Mô tả ngắn')).toHaveValue('Đặt bàn cho quán.')
    expect(screen.getByLabelText('Đường dẫn bản chạy thử (không bắt buộc)')).toHaveValue('https://so-dat-ban.lovable.app')
    expect(screen.getByRole('checkbox', { name: 'Lovable' })).toBeChecked()
    expect(screen.getByRole('checkbox', { name: 'Cursor' })).toBeChecked()
    expect(screen.getByRole('checkbox', { name: 'Bolt' })).not.toBeChecked()
    expect(screen.queryByText(/Đã chép thông tin từ sản phẩm/)).toBeNull()
    // The suggested Skills are chosen, and saved only when the Customer saves.
    expect(screen.getByText('2/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    expect(saved).toBeUndefined()

    await user.clear(screen.getByLabelText('Tên sản phẩm'))
    await user.type(screen.getByLabelText('Tên sản phẩm'), 'Sổ đặt bàn mới')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() =>
      expect(saved).toMatchObject({
        product: { name: 'Sổ đặt bàn mới', tools: ['LOVABLE', 'CURSOR'], demoUrl: 'https://so-dat-ban.lovable.app' },
        skillIds: ['react', 'supabase'],
      }),
    )
  })

  it('does not suggest Skills again when a Draft with none is opened later', { timeout: 15_000 }, async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, skills: [] }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1/sua')

    expect(await screen.findByText('0/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    expect(seen.some((request) => new URL(request.url, 'http://localhost').pathname.includes('skill-suggestions'))).toBe(false)
  })

  it('does not suggest Skills for a Draft that already has some', { timeout: 15_000 }, async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1/sua')

    expect(await screen.findByText('1/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    expect(seen.some((request) => new URL(request.url, 'http://localhost').pathname.includes('skill-suggestions'))).toBe(false)
  })

  it('starts as a copy of a Product with ?tu-san-pham, and still sends a new Product', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json({ ...product(), tools: ['LOVABLE', 'CURSOR'], demoUrl: 'https://so-dat-ban.lovable.app' }),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': async (request) => {
        saved = await request.json()
        return json({ id: 'j2' }, 201)
      },
      'GET /api/v1/jobs/j2': () => json({ ...draft, id: 'j2' }),
    })
    renderAt('/cong-viec/moi?tu-san-pham=p1')

    expect(await screen.findByLabelText('Tên sản phẩm')).toHaveValue('Sổ đặt bàn Quán Mây')
    expect(screen.getByLabelText('Mô tả ngắn')).toHaveValue('Đặt bàn cho quán.')
    expect(screen.getByLabelText('Đường dẫn bản chạy thử (không bắt buộc)')).toHaveValue('https://so-dat-ban.lovable.app')
    expect(screen.getByRole('checkbox', { name: 'Lovable' })).toBeChecked()
    expect(screen.getByRole('checkbox', { name: 'Cursor' })).toBeChecked()
    expect(screen.getByText(/Đã chép thông tin từ sản phẩm Sổ đặt bàn Quán Mây/)).toBeInTheDocument()
    // The Job's own questions start empty, with no Skill chosen.
    expect(screen.getByLabelText('Tên công việc')).toHaveValue('')
    expect(screen.getByText('0/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()

    await user.type(screen.getByLabelText('Tên công việc'), 'Thêm thanh toán online tiếp nối')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() =>
      expect(saved).toMatchObject({
        product: { name: 'Sổ đặt bàn Quán Mây', description: 'Đặt bàn cho quán.', tools: ['LOVABLE', 'CURSOR'] },
        title: 'Thêm thanh toán online tiếp nối',
      }),
    )
    expect(saved).not.toHaveProperty('productId')
    expect(saved).not.toHaveProperty('tu-san-pham')
  })

  it('starts with an empty Product step when the Product to copy cannot be read', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p9': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tu-san-pham=p9')

    expect(await screen.findByLabelText('Tên sản phẩm')).toHaveValue('')
    expect(screen.queryByText(/Đã chép thông tin từ sản phẩm/)).toBeNull()
  })

  it('continues a Closed Job with ?tiep-noi: the Product copied, a note naming the Job, and continuesFromJobId on the first save (Story 26.9)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, state: 'CLOSED', title: 'Sửa lỗi đặt bàn trùng giờ', continuedBy: [] }),
      'GET /api/v1/products/p1': () => json({ ...product(), tools: ['LOVABLE', 'CURSOR'] }),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': async (request) => {
        saved = await request.json()
        return json({ id: 'j2' }, 201)
      },
      'GET /api/v1/jobs/j2': () => json({ ...draft, id: 'j2', continuedBy: [] }),
    })
    renderAt('/cong-viec/moi?tiep-noi=j1')

    expect(await screen.findByLabelText('Tên sản phẩm')).toHaveValue('Sổ đặt bàn Quán Mây')
    expect(screen.getByLabelText('Mô tả ngắn')).toHaveValue('Đặt bàn cho quán.')
    expect(screen.getByRole('checkbox', { name: 'Cursor' })).toBeChecked()
    expect(screen.getByText(/Công việc này tiếp nối công việc “Sửa lỗi đặt bàn trùng giờ” của sản phẩm Sổ đặt bàn Quán Mây/)).toBeInTheDocument()
    // One note only: the Product step's "copied" note would say the same thing again.
    expect(screen.getAllByRole('note').filter((note) => /sao chép|chép thông tin|tiếp nối công việc/.test(note.textContent ?? ''))).toHaveLength(1)
    expect(screen.queryByText(/Đã chép thông tin từ sản phẩm/)).toBeNull()
    expect(screen.getByLabelText('Tên công việc')).toHaveValue('')

    await user.type(screen.getByLabelText('Tên công việc'), 'Thêm thanh toán online')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() =>
      expect(saved).toMatchObject({
        continuesFromJobId: 'j1',
        product: { name: 'Sổ đặt bàn Quán Mây', tools: ['LOVABLE', 'CURSOR'] },
        title: 'Thêm thanh toán online',
      }),
    )
    expect(saved).not.toHaveProperty('tiep-noi')
  })

  it('shows the error of the earlier Job instead of a blank form when ?tiep-noi names a Job that cannot be read (Story 26.9)', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j9': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tiep-noi=j9')

    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(screen.queryByLabelText('Tên sản phẩm')).toBeNull()
  })

  it('shows no form for a Job that is not Closed: it says why, and links back to the Product of that Job (Story 26.9)', { timeout: 20_000 }, async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, state: 'ACTIVE', continuedBy: [] }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tiep-noi=j1')

    expect(await screen.findByText(/chưa kết thúc, nên chưa có công việc tiếp nối cho nó/)).toBeInTheDocument()
    expect(screen.getByText(/Công việc “Thêm thanh toán online khi đặt bàn” chưa kết thúc/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Về trang sản phẩm Sổ đặt bàn Quán Mây' })).toHaveAttribute('href', '/san-pham/p1')
    expect(screen.queryByLabelText('Tên sản phẩm')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Lưu nháp' })).toBeNull()
    expect(seen.some((request) => request.method === 'POST')).toBe(false)
  })

  it('still shows the 409 JOB_NOT_CLOSED when the earlier Job ended up not Closed after it was read (Story 26.9)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, state: 'CLOSED', continuedBy: [] }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs': () => json({ status: 409, code: 'CONFLICT', reason: 'JOB_NOT_CLOSED' }, 409),
    })
    renderAt('/cong-viec/moi?tiep-noi=j1')

    await user.type(await screen.findByLabelText('Tên công việc'), 'Tiếp nối')
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))

    expect(await screen.findAllByText(/Chỉ đăng được công việc tiếp nối khi công việc trước đã kết thúc\./)).not.toHaveLength(0)
  })

  it('names the earlier Job in a note on a saved follow-up Draft too, with no second "copied" note', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () =>
        json({
          ...draft,
          continuedBy: [],
          continuesFrom: { jobId: 'j0', title: 'Việc trước', state: 'CLOSED', productId: 'p0', productName: 'Cũ' },
        }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1/sua')

    expect(await screen.findByText(/Công việc này tiếp nối công việc “Việc trước” của sản phẩm Cũ/)).toBeInTheDocument()
    expect(screen.queryByText(/Đã chép thông tin từ sản phẩm/)).toBeNull()
  })

  it('shows no follow-up note on a saved Draft that continues nothing', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, continuedBy: [] }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1/sua')

    await screen.findByLabelText('Tên công việc')
    expect(screen.queryByText(/Công việc này tiếp nối công việc/)).toBeNull()
  })

  it('sends no continuesFromJobId when a saved Draft is saved again (Story 26.9)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () =>
        json({
          ...draft,
          continuedBy: [],
          continuesFrom: { jobId: 'j0', title: 'Việc trước', state: 'CLOSED', productId: 'p0', productName: 'Cũ' },
        }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': async (request) => {
        saved = await request.json()
        return json(draft)
      },
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Lưu nháp' }))

    await waitFor(() => expect(saved).toBeDefined())
    expect(saved).not.toHaveProperty('continuesFromJobId')
  })

  it('pre-fills a Job that merges a finished Job’s code (FR-38, Story 23.10c), with the Product copied', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tu-san-pham=p1&ghep-ma=j9')

    expect(await screen.findByLabelText('Tên công việc')).toHaveValue('Ghép mã đã hoàn thiện vào dự án')
    expect(screen.getByLabelText('Điều gì đang chưa đúng?')).toHaveValue(
      'Một công việc trước đã hoàn thiện mã nhưng không chép tự động được vào repo nguồn. Mã đã hoàn thiện nằm trong repo trung gian của công việc đó trên GitHub, tôi tự tải về được.',
    )
    expect(screen.getByRole('checkbox', { name: /Chỉnh sửa/ })).toBeChecked()
    expect(screen.getByLabelText('Tên sản phẩm')).toHaveValue('Sổ đặt bàn Quán Mây')
  })

  it('pre-fills the post beside a ready branch with the branch the code lies in (Story 26.8 Tier 2)', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tu-san-pham=p1&ghep-ma=j9&nhanh=vibefix%2Ffinal-j9')

    expect(await screen.findByLabelText('Tên công việc')).toHaveValue('Ghép mã đã hoàn thiện vào dự án')
    expect(screen.getByLabelText('Điều gì đang chưa đúng?')).toHaveValue(
      'Một công việc trước đã hoàn thiện mã, và mã đã được chép vào nhánh vibefix/final-j9 trong repo GitHub của tôi. Nhánh này có lịch sử riêng, nên GitHub không mở được pull request từ nó vào nhánh chính.',
    )
    expect(screen.queryByDisplayValue(/không chép tự động được vào repo nguồn/)).toBeNull()
  })

  it('takes no other text from the address into the post', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi?tu-san-pham=p1&ghep-ma=j9&nhanh=main%20%C4%91%C3%A3%20b%E1%BB%8B%20x%C3%B3a')

    expect(await screen.findByLabelText('Điều gì đang chưa đúng?')).toHaveValue(
      'Một công việc trước đã hoàn thiện mã nhưng không chép tự động được vào repo nguồn. Mã đã hoàn thiện nằm trong repo trung gian của công việc đó trên GitHub, tôi tự tải về được.',
    )
  })

  it('offers every Job Type, as no scan gates a Code Job (Story 23.1)', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/moi')

    expect(await screen.findByRole('checkbox', { name: /Tính năng mới/ })).toBeEnabled()
    expect(screen.getByRole('checkbox', { name: /Sửa lỗi/ })).toBeEnabled()
    expect(screen.getByRole('checkbox', { name: /^Đánh giá/ })).toBeEnabled()
    expect(screen.queryByText(/vấn đề cần xử lý/)).toBeNull()
  })

  it('opens the new form from the retired registration address', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, { ...inEveryJob('CUSTOMER'), 'GET /api/v1/catalog': catalog })
    const router = renderAt('/san-pham/moi')

    expect(await screen.findByRole('heading', { level: 1, name: 'Đăng công việc' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/cong-viec/moi')
    expect(router.state.location.search).toBe('')
  })

  it('opens the new form from the retired "post a Job on this Product" address, copying the Product and keeping its query', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    const router = renderAt('/san-pham/p1/cong-viec-moi?ghep-ma=j9')

    expect(await screen.findByLabelText('Tên sản phẩm')).toHaveValue('Sổ đặt bàn Quán Mây')
    expect(router.state.location.pathname).toBe('/cong-viec/moi')
    expect(router.state.location.search).toBe('?tu-san-pham=p1&ghep-ma=j9')
    expect(screen.getByLabelText('Tên công việc')).toHaveValue('Ghép mã đã hoàn thiện vào dự án')
  })

  it('uploads screenshots to a saved Draft and repeats the personal-data reminder', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let uploaded = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () =>
        json(uploaded ? { ...draft, screenshots: [{ fileId: 'f1', fileName: 'trang-dat-ban.png', sizeBytes: 430_000, addedAt: draft.updatedAt, url: '/api/v1/files/f1' }] } : draft),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs/j1/screenshots': () => {
        uploaded = true
        return json({ fileId: 'f1', fileName: 'trang-dat-ban.png', sizeBytes: 430_000, addedAt: draft.updatedAt, url: '/api/v1/files/f1' }, 201)
      },
    })
    renderAt('/cong-viec/j1/sua')

    expect(await screen.findByText('Hãy che tên, số điện thoại và thông tin cá nhân của khách hàng bạn trước khi tải ảnh lên.')).toBeInTheDocument()
    expect(screen.getByLabelText('Tên công việc')).toHaveValue(draft.title)
    await user.upload(screen.getByLabelText('Ảnh chụp màn hình (không bắt buộc)'), new File(['png'], 'trang-dat-ban.png', { type: 'image/png' }))

    expect(await screen.findByRole('link', { name: /trang-dat-ban.png · 420 KB/ })).toHaveAttribute('href', '/api/v1/files/f1')
    expect(screen.getByRole('button', { name: 'Xóa trang-dat-ban.png' })).toBeInTheDocument()
  })

  it('says why a screenshot could not be removed', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    const shot = { fileId: 'f1', fileName: 'trang-dat-ban.png', sizeBytes: 430_000, addedAt: draft.updatedAt, url: '/api/v1/files/f1' }
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, screenshots: [shot] }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'DELETE /api/v1/jobs/j1/screenshots/f1': () => json({ status: 403, code: 'FORBIDDEN', reason: 'GITHUB_NOT_LINKED' }, 403),
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Xóa trang-dat-ban.png' }))

    expect(await screen.findAllByText('Bạn không thể làm việc này. Hãy liên kết GitHub trước.')).not.toHaveLength(0)
    expect(seen.some((request) => request.method === 'DELETE')).toBe(true)
  })

  it('keeps planted payloads in every Job text field as text (SG-30)', { timeout: 15_000 }, async () => {
    const payload = PAYLOADS[0]
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () => json([held('j1', payload, 'CUSTOMER', { state: 'DRAFT', productName: payload })]),
      'GET /api/v1/jobs': () =>
        json([{ id: 'j1', productId: 'p1', productName: payload, state: 'DRAFT', title: payload, jobTypes: [], updatedAt: draft.updatedAt }]),
      'GET /api/v1/jobs/j1': () =>
        json({ ...draft, title: payload, problem: payload, expected: payload, appUsers: payload, doneCheck: payload }),
      'GET /api/v1/products/p1': () => json({ ...product(), name: payload }),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec')

    // The title, and the Product's name on its own line under it.
    expect(await screen.findAllByText(payload)).toHaveLength(2)
    expect(document.querySelector('img[src="x"]')).toBeNull()
  })
})

const complete = {
  ...draft,
  expected: 'Khách trả tiền cọc khi đặt bàn.',
  appUsers: 'Khách đặt bàn trên điện thoại.',
  version: 0,
  openedAt: null,
  lapsesAt: null,
}

const openJob = {
  ...complete,
  state: 'OPEN',
  version: 1,
  openedAt: '2026-10-16T03:00:00Z',
  lapsesAt: '2026-10-30T03:00:00Z',
}

const call = (request: Request) => `${request.method} ${new URL(request.url, 'http://localhost').pathname}`

describe('CUS-6 edits a Draft only', () => {
  it("sends an old address of a published Job's form to the Job's page", { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...draft, state: 'OPEN', openedAt: '2026-10-20T03:00:00Z' }),
    })
    const router = renderAt('/cong-viec/j1/sua')

    await waitFor(() => expect(router.state.location.pathname).toBe('/cong-viec/j1'))
    expect(screen.queryByRole('button', { name: 'Đăng tin' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Lưu nháp' })).toBeNull()
  })
})

describe('Publishing a Job Post and JOB-1 (FR-9, J1, J2)', () => {
  it('saves the Draft, shows N-3, publishes it, and lands on JOB-1', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let published = false
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/jobs/j1': () => json(published ? openJob : complete),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': () => json(complete),
      'POST /api/v1/jobs/j1/publish': () => {
        published = true
        return json(openJob)
      },
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Đăng tin' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đăng tin công việc?' })
    expect(
      within(dialog).getByText(/Mọi người dùng nền tảng đã liên kết GitHub đều đọc được tin này, kể cả những người có thể chào giá/),
    ).toBeInTheDocument()
    expect(seen.some((request) => request.method === 'POST')).toBe(false)
    await user.click(within(dialog).getByRole('button', { name: 'Đăng tin' }))

    expect(await screen.findByRole('heading', { level: 1, name: complete.title })).toBeInTheDocument()
    expect(screen.getByText('Đang tìm người hướng dẫn')).toBeInTheDocument()
    const calls = seen.map(call)
    expect(calls.indexOf('PUT /api/v1/jobs/j1')).toBeGreaterThanOrEqual(0)
    expect(calls.indexOf('POST /api/v1/jobs/j1/publish')).toBeGreaterThan(calls.indexOf('PUT /api/v1/jobs/j1'))
  })

  it('asks who mentors, shows N-34, and publishes a Self-mentored Job into Agreement (FR-85, Story 25.2a)', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let published = false
    let saved: unknown
    let publishedWith: unknown
    const selfMentored = { ...complete, state: 'AGREEMENT', version: 1, selfMentored: true, selectedAt: '2026-10-16T03:00:00Z' }
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        // Publishing makes the Customer the Job's Mentor too.
        'GET /api/v1/jobs/*/role': () => json({ role: published ? 'CUSTOMER_MENTOR' : 'CUSTOMER' }),
        'GET /api/v1/jobs/j1': () => json(published ? selfMentored : { ...complete, selfMentored: false }),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
        'PUT /api/v1/jobs/j1': async (request) => {
          saved = await request.json()
          return json({ ...complete, selfMentored: true })
        },
        'POST /api/v1/jobs/j1/publish': async (request) => {
          publishedWith = await request.json()
          published = true
          return json(selfMentored)
        },
      },
    )
    renderAt('/cong-viec/j1/sua')

    const mode = await screen.findByRole('group', { name: 'Ai hướng dẫn công việc này?' })
    expect(within(mode).getByRole('radio', { name: /^Tìm người hướng dẫn/ })).toBeChecked()
    expect(screen.queryByText('Bạn sẽ tự hướng dẫn công việc này')).toBeNull()
    await user.click(within(mode).getByRole('radio', { name: /^Tôi tự hướng dẫn/ }))
    expect(screen.getByText('Bạn sẽ tự hướng dẫn công việc này')).toBeInTheDocument()
    // The introduction speaks of the Crew, not of bids, once the Customer guides the Job.
    expect(screen.getByText(/sẽ đọc tin này để xin vào nhóm thực hiện/)).toBeInTheDocument()
    expect(screen.queryByText(/để chào giá/)).toBeNull()
    // Nor does the Product step name a Mentor this Job does not have.
    expect(screen.getByText(/Người xin vào nhóm đọc phần này trong tin công việc/)).toBeInTheDocument()
    expect(screen.getByText(/Người xin vào nhóm mở đường dẫn này/)).toBeInTheDocument()
    expect(screen.queryByText(/Người hướng dẫn đọc phần này|Người hướng dẫn mở đường dẫn này/)).toBeNull()
    expect(screen.getByText(/Bạn không có quyền vào kho làm việc/)).toBeInTheDocument()

    // N-34 has its own checkbox: without it nothing is asked of the server.
    await user.click(screen.getByRole('button', { name: 'Đăng tin' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Hãy đánh dấu vào ô xác nhận ở trên')
    expect(screen.queryByRole('dialog')).toBeNull()
    const understood = () => screen.getByRole('checkbox', { name: 'Tôi hiểu và muốn tự hướng dẫn công việc này.' })
    expect(understood()).toHaveFocus()
    expect(understood()).toHaveAttribute('aria-invalid', 'true')
    await user.click(understood())
    // Choosing again asks again: the acknowledgement does not carry over.
    await user.click(within(mode).getByRole('radio', { name: /^Tìm người hướng dẫn/ }))
    await user.click(within(mode).getByRole('radio', { name: /^Tôi tự hướng dẫn/ }))
    expect(understood()).not.toBeChecked()
    await user.click(understood())
    await user.click(screen.getByRole('button', { name: 'Đăng tin' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đăng tin công việc?' })
    // N-3's variant: there is no Job Chat and no selected Mentor.
    expect(within(dialog).getByText(/hãy trao đổi trong Trao đổi nhóm sau khi thành viên nhóm đã ký cam kết bảo mật/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Đăng tin' }))

    await waitFor(() => expect(publishedWith).toEqual({ selfMentoredNoticeVersion: '1.0' }))
    expect(saved).toMatchObject({ selfMentored: true })
    // JOB-1 in Agreement, as the one who mentors: the Agreement, the recruitment and the Crew Chat, and no Job Chat.
    expect(await screen.findByText('Bạn là: Khách hàng · tự hướng dẫn')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Bạn đang hướng dẫn công việc này' })).toBeInTheDocument()
    expect(screen.getAllByRole('link', { name: 'Trao đổi nhóm' }).length).toBeGreaterThan(1)
    expect(screen.getAllByRole('link', { name: 'Thỏa thuận' }).length).toBeGreaterThan(1)
    expect(screen.getAllByRole('link', { name: 'Tuyển thành viên' }).length).toBeGreaterThan(1)
    expect(screen.queryByRole('link', { name: 'Trò chuyện' })).toBeNull()
  })

  it('does not ask who mentors while the platform has the mode off, and publishes as before', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: unknown
    let body: string | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      // A Draft that took the mode while it was on: the choice is not shown, and the save clears it.
      'GET /api/v1/jobs/j1': () => json({ ...complete, selfMentored: true }),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': async (request) => {
        saved = await request.json()
        return json(complete)
      },
      'POST /api/v1/jobs/j1/publish': async (request) => {
        body = await request.text()
        return json(openJob)
      },
    })
    renderAt('/cong-viec/j1/sua')

    // The form says what saving or publishing this Draft now does.
    expect(await screen.findByText(/Hiện chưa thể đăng công việc tự hướng dẫn\. Nếu bạn lưu hoặc đăng bản nháp này/)).toBeInTheDocument()
    await user.click(await screen.findByRole('button', { name: 'Đăng tin' }))
    expect(screen.queryByRole('group', { name: 'Ai hướng dẫn công việc này?' })).toBeNull()
    expect(screen.queryByText('Bạn sẽ tự hướng dẫn công việc này')).toBeNull()
    const dialog = await screen.findByRole('dialog', { name: 'Đăng tin công việc?' })
    await user.click(within(dialog).getByRole('button', { name: 'Đăng tin' }))

    await waitFor(() => expect(body).toBe(''))
    expect(saved).toMatchObject({ selfMentored: false })
  })

  it('publishes a normal Job as before while the mode is offered: no notice, no body', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let saved: unknown
    let body: string | undefined
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1/applications': () => json([]),
        'GET /api/v1/jobs/j1': () => json({ ...complete, selfMentored: false }),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
        'PUT /api/v1/jobs/j1': async (request) => {
          saved = await request.json()
          return json(complete)
        },
        'POST /api/v1/jobs/j1/publish': async (request) => {
          body = await request.text()
          return json(openJob)
        },
      },
    )
    renderAt('/cong-viec/j1/sua')

    await screen.findByRole('group', { name: 'Ai hướng dẫn công việc này?' })
    expect(screen.queryByText(/Hiện chưa thể đăng công việc tự hướng dẫn/)).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Đăng tin' }))
    const dialog = await screen.findByRole('dialog', { name: 'Đăng tin công việc?' })
    expect(within(dialog).queryByText(/Trao đổi nhóm/)).toBeNull()
    await user.click(within(dialog).getByRole('button', { name: 'Đăng tin' }))

    await waitFor(() => expect(body).toBe(''))
    expect(saved).toMatchObject({ selfMentored: false })
  })

  it('names the unanswered questions before N-3', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Đăng tin' }))

    expect(
      await screen.findByText('Để đăng tin, hãy trả lời: Bạn muốn nó hoạt động thế nào, Ai dùng ứng dụng này.'),
    ).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(seen.some((request) => request.method !== 'GET')).toBe(false)

    // Each question says so at its own field, the first one has the focus, and an answered one leaves the list.
    const expected = screen.getByLabelText('Bạn muốn nó hoạt động thế nào?')
    expect(expected).toHaveAttribute('aria-invalid', 'true')
    expect(expected).toHaveFocus()
    expect(screen.getAllByText('Hãy điền mục này.')).toHaveLength(2)
    await user.type(expected, 'Khách trả tiền cọc.')
    expect(expected).not.toHaveAttribute('aria-invalid')
    expect(screen.getByText('Để đăng tin, hãy trả lời: Ai dùng ứng dụng này.')).toBeInTheDocument()
  })

  it('publishes a normal Job with a Google-only account, asking nothing of GitHub (2026-12-02)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let published = false
    const seen = fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/jobs/j1': () => json(published ? openJob : complete),
      // A Draft's Product has no repository (AD-49).
      'GET /api/v1/products/p1': () =>
        json({ ...product(), repositoryFullName: null, repositoryUrl: null, repositoryOwnerType: null, sourceStatus: null }),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': () => json(complete),
      'POST /api/v1/jobs/j1/publish': () => {
        published = true
        return json(openJob)
      },
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Đăng tin' }))
    expect(screen.queryByRole('heading', { name: /Liên kết GitHub để/ })).toBeNull()
    const dialog = await screen.findByRole('dialog', { name: 'Đăng tin công việc?' })
    // N-36 (R87): the Draft's Product has no repository, so what the Customer gives the team is theirs to clean.
    expect(within(dialog).getByText(/Bạn có trách nhiệm gỡ secret, mật khẩu và dữ liệu cá nhân/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Đăng tin' }))

    expect(await screen.findByRole('heading', { level: 1, name: complete.title })).toBeInTheDocument()
    expect(published).toBe(true)
    expect(seen.some((request) => new URL(request.url, 'http://localhost').pathname.includes('identity/github'))).toBe(false)
  })

  it('shows the GitHub gate when a Google-only account chooses to mentor itself, and publishes nothing (FR-80, FR-85)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(
      { ...signedInWithGoogle, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(complete),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
      },
    )
    renderAt('/cong-viec/j1/sua')

    const mode = await screen.findByRole('group', { name: 'Ai hướng dẫn công việc này?' })
    await user.click(within(mode).getByRole('radio', { name: /^Tôi tự hướng dẫn/ }))
    expect(await screen.findByRole('heading', { name: 'Liên kết GitHub để tự hướng dẫn công việc này' })).toBeInTheDocument()
    expect(screen.queryByRole('checkbox', { name: /Tôi hiểu và muốn tự hướng dẫn công việc này/ })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Đăng tin' }))

    expect(screen.queryByRole('dialog')).toBeNull()
    expect(seen.some((request) => request.method !== 'GET')).toBe(false)
  })

  it('says GitHub must be linked first for a Self-mentored Job and links to ACC-2 (FR-80, FR-85)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(complete),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
        'PUT /api/v1/jobs/j1': () => json(complete),
        'POST /api/v1/jobs/j1/publish': () => json({ status: 403, code: 'FORBIDDEN', reason: 'GITHUB_NOT_LINKED' }, 403),
      },
    )
    renderAt('/cong-viec/j1/sua')

    const mode = await screen.findByRole('group', { name: 'Ai hướng dẫn công việc này?' })
    await user.click(within(mode).getByRole('radio', { name: /^Tôi tự hướng dẫn/ }))
    await user.click(screen.getByRole('checkbox', { name: /Tôi hiểu và muốn tự hướng dẫn công việc này/ }))
    await user.click(screen.getByRole('button', { name: 'Đăng tin' }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Đăng tin' }))

    expect(await screen.findAllByText('Bạn không thể làm việc này. Hãy liên kết GitHub trước.')).not.toHaveLength(0)
    // Base UI hides a toast from the accessibility tree until the toasts region is reached (F6).
    expect(screen.getAllByRole('link', { name: 'Liên kết GitHub', hidden: true })[0]).toHaveAttribute('href', '/ho-so/xac-minh')
  })

  it('shows the Open Job on JOB-1 with what happens next, and withdraws it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let withdrawn = false
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/jobs/j1': () => json(withdrawn ? { ...complete, version: 2 } : openJob),
      // A Product with no repository at all: the Job was posted without a link.
      'GET /api/v1/products/p1': () =>
        json({ ...product(), repositoryFullName: undefined, repositoryUrl: undefined, repositoryOwnerType: undefined }),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/jobs/j1/withdraw': () => {
        withdrawn = true
        return json({ ...complete, version: 2 })
      },
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: openJob.title })).toBeInTheDocument()
    expect(screen.getByText('Đang tìm người hướng dẫn')).toBeInTheDocument()
    expect(screen.getByText('Sổ đặt bàn Quán Mây · Tính năng mới')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Tổng quan' })).toHaveAttribute('aria-current', 'page')
    // The count shows once the bids read answers: until then the card holds its place with no number claimed.
    expect(await screen.findByRole('heading', { level: 2, name: 'Chưa có đơn chào giá' })).toBeInTheDocument()
    expect(screen.getByText('Tin hết hạn 30/10')).toBeInTheDocument()
    expect(screen.getByText('Người hướng dẫn chào giá')).toBeInTheDocument()
    expect(screen.getByText('Bạn chọn người hướng dẫn')).toBeInTheDocument()
    expect(screen.getByText('Họ ký cam kết bảo mật và chọn nhóm thực hiện')).toBeInTheDocument()
    expect(screen.getByText('Nếu bạn chưa chọn ai trước 30/10, tin tự hết hạn và trở về bản nháp.')).toBeInTheDocument()
    const post = screen.getByRole('region', { name: 'Tin công việc' })
    expect(within(post).getByText(openJob.expected)).toBeInTheDocument()
    expect(within(post).getByText('React')).toBeInTheDocument()
    expect(within(post).getByText(/Ngân sách: 2.000.000–5.000.000 VND/)).toBeInTheDocument()
    expect(within(post).getByText(/đăng 16\/10/)).toBeInTheDocument()
    // Nothing on the page says the code is public, and a Job with no linked repository shows no reminder. The link
    // panel offers the link once the Product has loaded, so what is absent below is not just still loading.
    const linkPanel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    expect(within(linkPanel).getByRole('button', { name: 'Liên kết kho GitHub' })).toBeInTheDocument()
    expect(screen.queryByText(/công khai/)).not.toBeInTheDocument()
    expect(screen.queryByText(/bạn sẽ tự xác nhận repo nguồn đã sạch/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Sổ đặt bàn Quán Mây' })).toHaveAttribute('href', '/san-pham/p1')

    await user.click(screen.getByRole('button', { name: 'Rút tin' }))
    const dialog = await screen.findByRole('dialog', { name: 'Rút tin này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Rút tin' }))

    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa công việc' })).toBeInTheDocument()
    // Base UI may hold a second copy of a toast for screen readers.
    expect(await screen.findAllByText('Đã rút tin. Tin đã trở về bản nháp.')).not.toHaveLength(0)
    expect(seen.map(call)).toContain('POST /api/v1/jobs/j1/withdraw')
  })

  it('reminds the Customer of an Open Job with a linked repository of the confirmation before the start', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/jobs/j1': () => json(openJob),
      'GET /api/v1/products/p1': () => json({ ...product(), defaultBranch: 'main', sourceStatus: 'READY' }),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: openJob.title })).toBeInTheDocument()
    expect(
      await screen.findByText(
        'Nền tảng không quét mã. Trước khi công việc bắt đầu, bạn sẽ tự xác nhận repo nguồn đã sạch secret và dữ liệu cá nhân.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('Họ đọc tin rồi gửi giá, thời gian và cách làm.')).toBeInTheDocument()
    expect(screen.queryByText(/công khai/)).not.toBeInTheDocument()
  })

  it('switches an Open Job nobody bids on to self-mentored after N-34 (FR-85, UX-DR121)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let switched = false
    const sent: unknown[] = []
    const seen = fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        'GET /api/v1/jobs/j1/role': () => json({ role: switched ? 'CUSTOMER_MENTOR' : 'CUSTOMER' }),
        'GET /api/v1/jobs/j1': () =>
          json(switched ? { ...openJob, state: 'AGREEMENT', version: 2, selfMentored: true } : openJob),
        'GET /api/v1/jobs/j1/applications': () => json([]),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
        'POST /api/v1/jobs/j1/self-mentored': async (request) => {
          sent.push(await request.json())
          switched = true
          return json({ version: 2 })
        },
      },
    )
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Chuyển sang tự hướng dẫn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Bạn sẽ tự hướng dẫn công việc này' })
    expect(within(dialog).getByText(/Bạn không có quyền vào kho làm việc/)).toBeInTheDocument()
    expect(
      within(dialog).getByText('Các lời mời chào giá đang mở sẽ hết hiệu lực và bạn không chuyển lại thành công việc thường được.'),
    ).toBeInTheDocument()

    // Without the checkbox nothing is sent, and the dialog says what is missing.
    await user.click(within(dialog).getByRole('button', { name: 'Tự hướng dẫn công việc này' }))
    expect(within(dialog).getByRole('alert')).toHaveTextContent('Hãy đánh dấu vào ô xác nhận ở trên để chuyển sang tự hướng dẫn.')
    expect(seen.map(call)).not.toContain('POST /api/v1/jobs/j1/self-mentored')

    await user.click(within(dialog).getByRole('checkbox', { name: 'Tôi hiểu và muốn tự hướng dẫn công việc này.' }))
    await user.click(within(dialog).getByRole('button', { name: 'Tự hướng dẫn công việc này' }))

    expect(await screen.findByText('Bạn là: Khách hàng · tự hướng dẫn')).toBeInTheDocument()
    expect(sent).toEqual([{ version: 1, selfMentoredNoticeVersion: '1.0' }])
    expect(screen.queryByRole('button', { name: 'Chuyển sang tự hướng dẫn' })).not.toBeInTheDocument()
  })

  it('disables the switch with its reason while a bid is open (FR-85)', { timeout: 20_000 }, async () => {
    const bid = { id: 'a1', status: 'SUBMITTED' }
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(openJob),
        'GET /api/v1/jobs/j1/applications': () => json([bid]),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
      },
    )
    renderAt('/cong-viec/j1')

    const blocked = await screen.findByRole('button', { name: 'Chuyển sang tự hướng dẫn' })
    // Disabled, yet in the tab order: a keyboard user reaches it and hears why.
    await waitFor(() => expect(blocked).toHaveAttribute('aria-disabled', 'true'))
    expect(blocked).toHaveAccessibleDescription('Đã có chào giá nên không chuyển sang tự hướng dẫn được.')
    expect(screen.getByText('Đã có chào giá nên không chuyển sang tự hướng dẫn được.')).toBeVisible()
    await userEvent.setup().click(blocked)
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  it('says why when a bid arrived before the switch was confirmed, and reads the bids again (FR-85)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let bids: unknown[] = []
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(openJob),
        'GET /api/v1/jobs/j1/applications': () => json(bids),
        'GET /api/v1/products/p1': () => json(product()),
        'GET /api/v1/catalog': catalog,
        'POST /api/v1/jobs/j1/self-mentored': () => {
          bids = [{ id: 'a1', status: 'SUBMITTED' }]
          return json({ status: 422, code: 'GUARD_FAILED', reason: 'OPEN_APPLICATIONS', count: 1 }, 422)
        },
      },
    )
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Chuyển sang tự hướng dẫn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Bạn sẽ tự hướng dẫn công việc này' })
    await user.click(within(dialog).getByRole('checkbox', { name: 'Tôi hiểu và muốn tự hướng dẫn công việc này.' }))
    await user.click(within(dialog).getByRole('button', { name: 'Tự hướng dẫn công việc này' }))

    // The refusal's own sentence, once in the toast and then beside the button, which the reloaded bids disable.
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    await waitFor(() =>
      expect(screen.getByRole('button', { name: 'Chuyển sang tự hướng dẫn' })).toHaveAttribute('aria-disabled', 'true'),
    )
    expect(screen.getAllByText('Đã có chào giá nên không chuyển sang tự hướng dẫn được.').length).toBeGreaterThanOrEqual(2)
    expect(screen.queryByText(/Chưa thể/)).not.toBeInTheDocument()
  })

  it('offers the switch in the header of the bids page too (CUS-8, UX-DR121)', { timeout: 20_000 }, async () => {
    fakeBackend(
      { ...signedInUser, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(openJob),
        'GET /api/v1/jobs/j1/applications': () => json([]),
      },
    )
    renderAt('/cong-viec/j1/ung-tuyen')

    expect(await screen.findByRole('button', { name: 'Chuyển sang tự hướng dẫn' })).toBeEnabled()
  })

  it('offers no switch while the mode is off (FR-85)', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(openJob),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('button', { name: 'Rút tin' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Chuyển sang tự hướng dẫn' })).not.toBeInTheDocument()
  })

  it('claims no count of bids when their read fails', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(openJob),
      'GET /api/v1/jobs/j1/applications': () => json({ status: 500, code: 'INTERNAL' }, 500),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1')

    const section = await screen.findByRole('region', { name: 'Đơn chào giá' })
    expect(await within(section).findByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Chưa có đơn chào giá' })).toBeNull()
    expect(screen.getByRole('link', { name: 'Đơn chào giá' })).toBeInTheDocument()
    expect(screen.getByText('Bạn chọn người hướng dẫn')).toBeInTheDocument()
  })

  it("shows the Customer's JOB-1 by the role in the Job, never by the account (Stories 20.3, 20.6)", { timeout: 15_000 }, async () => {
    fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/applications': () => json([]),
      'GET /api/v1/jobs/j1': () => json(openJob),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: openJob.title })).toBeInTheDocument()
    expect(screen.getByText('Đang tìm người hướng dẫn')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Rút tin' })).toBeInTheDocument()
    expect(screen.getByText('Bạn là: Khách hàng')).toBeInTheDocument()
    expect(screen.queryByText('Không tìm thấy nội dung này.')).not.toBeInTheDocument()
  })

  it('shows the not-found screen on a Job where the user holds no role', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1': () => json(openJob) })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText('Không tìm thấy nội dung này.')).toBeInTheDocument()
  })

  it('opens a Draft in CUS-6', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(complete),
      'GET /api/v1/products/p1': () => json(product()),
      'GET /api/v1/catalog': catalog,
    })
    const router = renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa công việc' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/cong-viec/j1/sua')
  })

  it('keeps planted payloads on JOB-1 as text (SG-30)', { timeout: 15_000 }, async () => {
    const payload = PAYLOADS[0]
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () =>
        json({ ...openJob, title: payload, productName: payload, problem: payload, expected: payload, appUsers: payload, doneCheck: payload }),
      'GET /api/v1/products/p1': () => json({ ...product(), name: payload }),
    })
    renderAt('/cong-viec/j1')

    expect((await screen.findAllByText(payload)).length).toBeGreaterThan(0)
    expect(document.querySelector('img[src="x"]')).toBeNull()
  })
})
