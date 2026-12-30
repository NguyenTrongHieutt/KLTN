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

const mentorJob = (overrides: object = {}) => ({
  id: 'j1',
  title: 'Sửa lỗi mất đơn hàng',
  productName: 'Shop Gốm Bát Tràng',
  state: 'SELECTING',
  version: 2,
  jobTypes: ['BUG_FIX'],
  selectedAt: '2026-10-18T03:00:00Z',
  ndaDueAt: '2026-10-21T03:00:00Z',
  codeJob: true,
  commitEmailNoticeAcknowledged: false,
  ...overrides,
})

const selectingJob = (overrides: object = {}) => ({
  id: 'j1',
  productId: 'p1',
  productName: 'Shop Gốm Bát Tràng',
  state: 'SELECTING',
  title: 'Sửa lỗi mất đơn hàng',
  jobTypes: ['BUG_FIX'],
  skills: [],
  screenshots: [],
  createdAt: '2026-10-15T03:00:00Z',
  updatedAt: '2026-10-18T03:00:00Z',
  version: 2,
  mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' },
  selectedAt: '2026-10-18T03:00:00Z',
  ndaDueAt: '2026-10-21T03:00:00Z',
  canCancelSelection: false,
  ...overrides,
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('JOB-1 for the selected Mentor, the NDA panel (FR-15, FR-18)', () => {
  it('shows N-14, the NDA version, and N-23, and signs once "Tôi đã hiểu" is ticked', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let sent: unknown
    let signed = false
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(signed ? mentorJob({ state: 'AGREEMENT', ndaDueAt: undefined }) : mentorJob()),
      'POST /api/v1/mentor/jobs/j1/nda': async (request) => {
        sent = await request.json()
        signed = true
        return new Response(null, { status: 204 })
      },
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 2, name: 'Cam kết bảo mật (NDA) · phiên bản 2.0' })).toBeInTheDocument()
    expect(screen.getByText('Chờ bạn ký cam kết bảo mật')).toBeInTheDocument()
    expect(screen.getByText(/bảo vệ mã nguồn của khách hàng trong các repo riêng tư/)).toBeInTheDocument()
    expect(screen.getByRole('region', { name: 'Toàn văn cam kết bảo mật' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Dùng email ẩn của GitHub/ })).toHaveAttribute('target', '_blank')
    const sign = screen.getByRole('button', { name: 'Ký cam kết' })
    expect(sign).toBeDisabled()
    await user.click(screen.getByRole('checkbox', { name: 'Tôi đã hiểu' }))
    await user.click(sign)

    await waitFor(() => expect(sent).toEqual({ ndaVersion: '2.0', commitEmailNoticeAcknowledged: true }))
    expect(await screen.findByRole('heading', { level: 2, name: 'Bạn đã ký cam kết bảo mật' })).toBeInTheDocument()
  })

  it('says GitHub must be linked before signing and links to ACC-2 (FR-80)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ commitEmailNoticeAcknowledged: true })),
      'POST /api/v1/mentor/jobs/j1/nda': () => json({ status: 403, code: 'FORBIDDEN', reason: 'GITHUB_NOT_LINKED' }, 403),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Ký cam kết' }))

    expect(await screen.findAllByText('Bạn không thể làm việc này. Hãy liên kết GitHub trước.')).not.toHaveLength(0)
    // Base UI hides a toast from the accessibility tree until the toasts region is reached (F6).
    expect(screen.getAllByRole('link', { name: 'Liên kết GitHub', hidden: true })[0]).toHaveAttribute('href', '/ho-so/xac-minh')
  })

  it('skips N-23 once acknowledged, and declines after a confirmation', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let declined: unknown
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ commitEmailNoticeAcknowledged: true })),
      'GET /api/v1/mentor/jobs': () => json([]),
      'GET /api/v1/mentor/applications': () => json([]),
      'POST /api/v1/mentor/jobs/j1/decline': async (request) => {
        declined = await request.json()
        return new Response(null, { status: 204 })
      },
    })
    const router = renderAt('/cong-viec/j1')

    expect(await screen.findByRole('button', { name: 'Ký cam kết' })).toBeEnabled()
    expect(screen.queryByRole('checkbox', { name: 'Tôi đã hiểu' })).toBeNull()
    await user.click(screen.getByRole('button', { name: 'Từ chối' }))
    const dialog = await screen.findByRole('dialog', { name: 'Từ chối công việc này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Từ chối' }))

    await waitFor(() => expect(declined).toEqual({ version: 2 }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/cong-viec'))
  })

  it('lists the Mentor\'s Jobs in "Việc tôi hướng dẫn" on CUS-7', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/my-jobs': () =>
        json([
          {
            jobId: 'j1',
            title: 'Sửa lỗi mất đơn hàng',
            productName: 'Shop Gốm Bát Tràng',
            state: 'SELECTING',
            role: 'MENTOR',
            updatedAt: '2026-10-18T03:00:00Z',
          },
        ]),
    })
    renderAt('/cong-viec')

    expect(await screen.findByRole('link', { name: /Sửa lỗi mất đơn hàng/ })).toHaveAttribute('href', '/cong-viec/j1')
    expect(screen.getByText('Chờ bạn ký cam kết bảo mật')).toBeInTheDocument()
  })

  /**
   * UX-DR114: the Mentor reads the step tracker while the Job is Starting, as the Customer and the Crew do -- it is
   * where `repo.job_start_blocked`'s link lands them, and an Assessment Job can wait there for days (Story 23.11a).
   * Before Starting there is nothing to prepare, so no tracker.
   */
  it('shows the Mentor the step tracker while Starting, and not before', { timeout: 20_000 }, async () => {
    let state = 'AGREEMENT'
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state, ndaDueAt: undefined })),
      'GET /api/v1/jobs/j1/setup': () =>
        json({
          jobId: 'j1',
          jobState: state,
          viewer: 'MENTOR',
          assessment: true,
          productId: 'p1',
          status: 'CONFIRMING',
          steps: [
            { key: 'CHECK', state: 'DONE' },
            { key: 'CONFIRM', state: 'CURRENT' },
            { key: 'REPOSITORIES', state: 'PENDING' },
            { key: 'COPY', state: 'PENDING' },
          ],
          canRetry: false,
          people: [],
        }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 2, name: 'Bạn đã ký cam kết bảo mật' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Chuẩn bị repo' })).toBeNull()

    state = 'STARTING'
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { name: 'Chuẩn bị repo' })).toBeInTheDocument()
    expect(screen.getByText('Chờ khách hàng xác nhận')).toBeInTheDocument()
  })
})

describe('JOB-1 for the Customer while Selecting (FR-15)', () => {
  it('shows the held Applications and cancels the selection once the period passed', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let sent: unknown
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(selectingJob({ canCancelSelection: true })),
      'GET /api/v1/jobs/j1/applications': () =>
        json([
          {
            id: 'a2',
            status: 'ON_HOLD',
            priceVnd: 2_800_000,
            timelineDays: 10,
            approach: 'x',
            submittedAt: '2026-10-16T03:00:00Z',
            mentor: { displayName: 'Phạm Thu Hà', yearsOfExperience: 6 },
            invited: false,
            proof: [],
          },
        ]),
      'POST /api/v1/jobs/j1/selection/cancel': async (request) => {
        sent = await request.json()
        return json(selectingJob({ state: 'OPEN' }))
      },
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 2, name: 'Đang chờ Đỗ Mạnh Hùng ký cam kết bảo mật' })).toBeInTheDocument()
    expect(await screen.findByText('Phạm Thu Hà')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Hủy lựa chọn' }))
    const dialog = await screen.findByRole('dialog', { name: 'Hủy lựa chọn này?' })
    await user.click(within(dialog).getByRole('button', { name: 'Hủy lựa chọn' }))

    await waitFor(() => expect(sent).toEqual({ version: 2 }))
  })

  it('keeps "Hủy lựa chọn" away while the Mentor still has time', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(selectingJob()),
      'GET /api/v1/jobs/j1/applications': () => json([]),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 2, name: 'Đang chờ Đỗ Mạnh Hùng ký cam kết bảo mật' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Hủy lựa chọn' })).toBeNull()
  })
})

describe('JOB-1 while the Agreement is open: what comes next', () => {
  const card = (title: string) => within(screen.getByRole('heading', { level: 2, name: title }).closest('section') as HTMLElement)

  it('sends the Mentor to the draft and the recruitment, then to the recruitment alone once confirmed', { timeout: 20_000 }, async () => {
    let confirmed = false
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () =>
        json(mentorJob({ state: 'AGREEMENT', ndaDueAt: undefined, agreementConfirmed: confirmed })),
    })
    renderAt('/cong-viec/j1')

    await screen.findByRole('heading', { level: 2, name: 'Bạn đã ký cam kết bảo mật' })
    const signed = card('Bạn đã ký cam kết bảo mật')
    // The buttons come once the Agreement's read answered: here NOT_FOUND, as there is no draft yet.
    const draft = await signed.findByRole('link', { name: 'Soạn thỏa thuận' })
    expect(draft).toHaveAttribute('href', '/cong-viec/j1/thoa-thuan')
    expect(draft).toHaveClass('bg-primary')
    expect(signed.getByRole('link', { name: 'Tuyển thành viên' })).toHaveAttribute('href', '/cong-viec/j1/tuyen-thanh-vien')

    confirmed = true
    renderAt('/cong-viec/j1')
    await screen.findByRole('heading', { level: 2, name: 'Thỏa thuận đã có hiệu lực' })
    const after = card('Thỏa thuận đã có hiệu lực')
    expect(after.getByText(/ít nhất một thành viên nhóm đã ký cam kết và khách hàng thanh toán Giai đoạn 1/)).toBeInTheDocument()
    expect(after.getByRole('link', { name: 'Tuyển thành viên' })).toHaveAttribute('href', '/cong-viec/j1/tuyen-thanh-vien')
    expect(after.queryByRole('link', { name: 'Soạn thỏa thuận' })).toBeNull()
  })

  it('tells the Mentor a sent draft waits for the Customer, and puts the recruitment first', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state: 'AGREEMENT', ndaDueAt: undefined })),
      'GET /api/v1/mentor/jobs/j1/agreement': () =>
        json({ review: { latestVersionNo: 1, draftMatchesShared: true, comments: [] } }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText(/Đã gửi bản nháp 1 cho khách hàng, đang chờ họ góp ý hoặc duyệt/)).toBeInTheDocument()
    const signed = card('Bạn đã ký cam kết bảo mật')
    expect(signed.getByRole('link', { name: 'Xem thỏa thuận' })).toHaveAttribute('href', '/cong-viec/j1/thoa-thuan')
    expect(signed.getByRole('link', { name: 'Xem thỏa thuận' })).not.toHaveClass('bg-primary')
    expect(signed.getByRole('link', { name: 'Tuyển thành viên' })).toHaveAttribute('href', '/cong-viec/j1/tuyen-thanh-vien')
    expect(signed.getByRole('link', { name: 'Tuyển thành viên' })).toHaveClass('bg-primary')
    expect(signed.queryByRole('link', { name: 'Soạn thỏa thuận' })).toBeNull()
  })

  it.each([
    [{ approvedAt: '2026-10-19T03:00:00Z' }, /Khách hàng đã duyệt bản nháp 1/, 'Xác nhận thỏa thuận'],
    [
      { changeRequest: { versionNo: 1, note: 'Đổi hạn giai đoạn 2.', createdAt: '2026-10-19T03:00:00Z' } },
      /soạn thỏa thuận gửi khách hàng/,
      'Soạn thỏa thuận',
    ],
  ])('puts the Agreement first for the Mentor when the draft is theirs to act on (%j)', { timeout: 20_000 }, async (extra, body, name) => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state: 'AGREEMENT', ndaDueAt: undefined })),
      'GET /api/v1/mentor/jobs/j1/agreement': () =>
        json({ review: { latestVersionNo: 1, draftMatchesShared: true, comments: [], ...extra } }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByText(body)).toBeInTheDocument()
    const signed = card('Bạn đã ký cam kết bảo mật')
    expect(signed.getByRole('link', { name })).toHaveClass('bg-primary')
    expect(signed.getByRole('link', { name: 'Tuyển thành viên' })).not.toHaveClass('bg-primary')
  })

  it('says nothing about the draft to the Mentor when the Agreement cannot be read', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob({ state: 'AGREEMENT', ndaDueAt: undefined })),
      'GET /api/v1/mentor/jobs/j1/agreement': () => json({ status: 500, code: 'INTERNAL' }, 500),
    })
    renderAt('/cong-viec/j1')

    await screen.findByRole('heading', { level: 2, name: 'Bạn đã ký cam kết bảo mật' })
    const signed = card('Bạn đã ký cam kết bảo mật')
    expect(await signed.findByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(signed.queryByText(/soạn thỏa thuận gửi khách hàng/)).toBeNull()
    expect(signed.queryByRole('link')).toBeNull()
  })

  it.each([
    [{}, 'Người hướng dẫn đang soạn thỏa thuận', ['/cong-viec/j1/tro-chuyen']],
    [{ agreementShared: true }, 'Thỏa thuận đang chờ hai bên thống nhất', ['/cong-viec/j1/thoa-thuan', '/cong-viec/j1/tro-chuyen']],
    [
      { agreementShared: true, agreementConfirmed: true },
      'Thỏa thuận đã có hiệu lực',
      ['/cong-viec/j1/thanh-toan', '/cong-viec/j1/thoa-thuan'],
    ],
  ])('tells the Customer where the Agreement stands (%j)', { timeout: 20_000 }, async (flags, title, links) => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(selectingJob({ state: 'AGREEMENT', ndaDueAt: undefined, ...flags })),
    })
    renderAt('/cong-viec/j1')

    await screen.findByRole('heading', { level: 2, name: title })
    expect(card(title).getAllByRole('link').map((link) => link.getAttribute('href'))).toEqual(links)
    expect(screen.queryByText('Trang này của công việc sẽ có khi công việc đến bước tiếp theo.')).toBeNull()
  })
})
