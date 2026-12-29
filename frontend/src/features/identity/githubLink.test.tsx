import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, gitHubLink, json, signedInUser, signedInWithGoogle } from '@/test/fakeBackend'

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
  vi.mocked(redirectTo).mockReset()
  window.sessionStorage.clear()
})

const AUTHORIZATION = 'https://github.com/login/oauth/authorize?client_id=dev&state=abc'

const linkedLan = { ...signedInWithGoogle, githubLogin: 'lan-dev' }

describe('ACC-2, the GitHub row (FR-80, UX-DR91)', () => {
  it('shows N-24 before leaving for GitHub, and the start names its version', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let started: Record<string, unknown> | undefined
    fakeBackend(signedInWithGoogle, {
      'POST /api/v1/identity/github/link': async (request) => {
        started = await request.json()
        return json({ authorizationUrl: AUTHORIZATION })
      },
    })
    renderAt('/ho-so/xac-minh')

    expect(await screen.findByRole('heading', { level: 1, name: 'Hồ sơ và xác minh' })).toBeInTheDocument()
    expect(document.title).toBe('Xác minh · MentoredDev')
    const row = await screen.findByRole('region', { name: 'GitHub' })
    expect(within(row).getByText('Cần cho một số việc')).toBeInTheDocument()
    expect(within(row).getByText('Chưa liên kết')).toBeInTheDocument()
    expect(within(row).getByText('Bắt buộc để chào giá, xin vào nhóm, hoặc liên kết repo GitHub với công việc của bạn.')).toBeInTheDocument()
    await user.click(within(row).getByRole('button', { name: /Liên kết GitHub/ }))

    const notice = await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })
    expect(within(notice).getByText(/Nền tảng sẽ nhận từ GitHub tên tài khoản và mã số tài khoản của bạn/)).toBeInTheDocument()
    // R31: from now on the link keeps identity only, and an earlier link is removed on GitHub; the notice says so.
    expect(within(notice).getByText(/Từ nay, nền tảng không giữ quyền GitHub nào của bạn/)).toBeInTheDocument()
    expect(within(notice).getByText(/rồi thu hồi quyền đó ngay/)).toBeInTheDocument()
    expect(within(notice).getByText(/Nếu bạn đã liên kết GitHub với nền tảng trước đây/)).toHaveTextContent(
      'Settings › Applications',
    )
    expect(within(notice).getByText('Lưu ý khi liên kết GitHub · phiên bản 1.1')).toBeInTheDocument()
    expect(started).toBeUndefined()
    await user.click(within(notice).getByRole('button', { name: /Liên kết GitHub ↗/ }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith(AUTHORIZATION))
    expect(started).toEqual({ noticeVersion: '1.1' })
  })

  it('shows a refused start in the notice and stays on vibefix', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInWithGoogle, {
      'POST /api/v1/identity/github/link': () =>
        json({ status: 422, code: 'GUARD_FAILED', reason: 'GITHUB_NOT_SET_UP' }, 422),
    })
    renderAt('/ho-so/xac-minh')

    await user.click(await screen.findByRole('button', { name: /Liên kết GitHub/ }))
    const notice = await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })
    await user.click(within(notice).getByRole('button', { name: /Liên kết GitHub ↗/ }))

    expect(await within(notice).findByRole('alert')).toHaveTextContent('Môi trường này chưa thiết lập việc liên kết GitHub.')
    expect(redirectTo).not.toHaveBeenCalled()
  })

  it('shows the linked account with the month, and unlinks after the confirmation', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let unlinked = false
    fakeBackend(linkedLan, {
      'GET /api/v1/identity/github': () =>
        json(unlinked ? gitHubLink(signedInWithGoogle) : gitHubLink(linkedLan)),
      'DELETE /api/v1/identity/github': () => {
        unlinked = true
        return new Response(null, { status: 204 })
      },
    })
    renderAt('/ho-so/xac-minh')

    expect(await screen.findByText('Xác minh qua GitHub · 10/2026')).toBeInTheDocument()
    expect(screen.getByText('@lan-dev')).toBeInTheDocument()
    expect(screen.getByText('Đã liên kết')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Bỏ liên kết' }))
    const confirm = await screen.findByRole('dialog', { name: 'Bỏ liên kết GitHub?' })
    expect(within(confirm).getByText(/Dấu mã hóa dùng để chống gian lận vẫn được giữ/)).toBeInTheDocument()
    expect(within(confirm).getByText(/lần bỏ liên kết này không phải thu hồi gì/)).toHaveTextContent(
      'Nếu bạn đã liên kết trước đây, bạn có thể gỡ ứng dụng của nền tảng trong GitHub, ở mục Settings › Applications.',
    )
    expect(unlinked).toBe(false)
    await user.click(within(confirm).getByRole('button', { name: 'Bỏ liên kết' }))

    await waitFor(() => expect(unlinked).toBe(true))
    expect(await screen.findAllByText('Đã bỏ liên kết GitHub.')).not.toHaveLength(0)
    expect(await screen.findByText('Chưa liên kết')).toBeInTheDocument()
  })

  it('disables "Bỏ liên kết" while something keeps the link, naming each (R14)', async () => {
    fakeBackend(linkedLan, {
      'GET /api/v1/identity/github': () =>
        json(
          gitHubLink(linkedLan, {
            blockers: [
              { module: 'product', reason: 'LIVE_PRODUCT', subjectId: 'p1', name: 'Sổ đặt bàn Quán Mây' },
              { module: 'job', reason: 'JOB_ROLE', subjectId: 'j1', name: 'Sửa lỗi đặt bàn' },
              { module: 'job', reason: 'MILESTONE_PENDING', subjectId: 'j3', name: 'Trang đặt món' },
              { module: 'job', reason: 'SPLIT_PENDING', subjectId: 'j4', name: 'Báo cáo đặt bàn' },
              { module: 'job', reason: 'SPLIT_PENDING', subjectId: 'j5', name: '' },
              { module: 'matching', reason: 'OPEN_BID', subjectId: 'j2', name: '' },
            ],
          }),
        ),
    })
    renderAt('/ho-so/xac-minh')

    const unlink = await screen.findByRole('button', { name: 'Bỏ liên kết' })
    expect(unlink).toBeDisabled()
    expect(unlink).toHaveAccessibleDescription(/Bạn chưa bỏ liên kết GitHub được trong lúc có sản phẩm đã liên kết repo hoặc đơn đang chờ duyệt/)
    expect(screen.getByText('Sản phẩm · Sổ đặt bàn Quán Mây')).toBeInTheDocument()
    expect(screen.getByText('Công việc · Sửa lỗi đặt bàn')).toBeInTheDocument()
    expect(screen.getByText('Giai đoạn bạn đã tham gia chưa thanh toán xong · Trang đặt món')).toBeInTheDocument()
    expect(screen.getByText('Tiền của một giai đoạn bạn tham gia chưa chia xong · Báo cáo đặt bàn')).toBeInTheDocument()
    expect(screen.getByText('Tiền của một giai đoạn bạn tham gia chưa chia xong')).toBeInTheDocument()
    expect(screen.getByText('Một đơn chào giá đang mở')).toBeInTheDocument()
  })

  it('names the Customer\'s read switch among what keeps the link, with and without the Job\'s name (Story 26.6, R84)', async () => {
    fakeBackend(linkedLan, {
      'GET /api/v1/identity/github': () =>
        json(
          gitHubLink(linkedLan, {
            blockers: [
              { module: 'repo', reason: 'INTERMEDIARY_READ', subjectId: 'j1', name: 'Sửa lỗi đặt bàn' },
              { module: 'repo', reason: 'INTERMEDIARY_READ', subjectId: 'j2', name: '' },
            ],
          }),
        ),
    })
    renderAt('/ho-so/xac-minh')

    expect(await screen.findByRole('button', { name: 'Bỏ liên kết' })).toBeDisabled()
    expect(screen.getByText('“Xem mã trên GitHub” đang bật · Sửa lỗi đặt bàn')).toBeInTheDocument()
    expect(screen.getByText('“Xem mã trên GitHub” đang bật ở một công việc')).toBeInTheDocument()
  })

  it('never asks a linked account to link again, since no token is kept (R31)', async () => {
    fakeBackend(linkedLan, {
      'GET /api/v1/identity/github': () =>
        json(gitHubLink(linkedLan, { blockers: [{ module: 'product', reason: 'LIVE_PRODUCT', subjectId: 'p1', name: 'Sổ' }] })),
    })
    renderAt('/ho-so/xac-minh')

    const row = await screen.findByRole('region', { name: 'GitHub' })
    expect(await within(row).findByText('Đã liên kết')).toBeInTheDocument()
    expect(within(row).queryByText('Cần liên kết lại')).not.toBeInTheDocument()
    expect(within(row).queryByRole('button', { name: /Liên kết/ })).not.toBeInTheDocument()
  })

  it('reads GitHub\'s return once, so a reload shows no banner', async () => {
    fakeBackend(linkedLan)
    const router = renderAt('/ho-so/xac-minh?ket-qua=da-lien-ket')

    expect(await screen.findByText('Đã liên kết GitHub.')).toBeInTheDocument()
    await waitFor(() => expect(router.state.location.search).toBe(''))
    expect(screen.getByText('Đã liên kết GitHub.')).toBeInTheDocument()
  })

  it.each([
    ['ket-qua=da-lien-ket', 'status', 'Đã liên kết GitHub.'],
    ['loi=da-lien-ket-tai-khoan-khac', 'alert', 'Tài khoản GitHub này đã liên kết với một tài khoản khác trên nền tảng.'],
    ['loi=sai-tai-khoan', 'alert', 'Đây không phải tài khoản GitHub bạn đã liên kết.'],
    ['loi=that-bai', 'alert', 'Chưa liên kết được GitHub. Hãy thử lại.'],
    ['loi=khac', 'alert', 'Chưa liên kết được GitHub. Hãy thử lại.'],
  ])('says what GitHub\'s return led to (%s)', async (query, role, text) => {
    fakeBackend(linkedLan)
    renderAt(`/ho-so/xac-minh?${query}`)

    const banner = await screen.findByText(text, { exact: false })
    expect(banner.closest(`[role="${role}"]`)).not.toBeNull()
  })

  it('shows the not-found screen at the retired sign-in-again address (Story 23.5d)', async () => {
    fakeBackend(signedInUser)
    renderAt('/dang-nhap-lai')

    expect(await screen.findByRole('heading', { level: 1, name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
  })
})
