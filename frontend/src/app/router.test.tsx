import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { anonymous, fakeBackend } from '@/test/fakeBackend'
import { routes } from './routes'

vi.mock('@/features/shared/useEnvironment', () => ({
  useEnvironment: () => ({ data: { name: 'dev' }, isPending: false, isError: false }),
}))

beforeEach(() => {
  fakeBackend(anonymous)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={new QueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

describe('public routes (UX-DR65, UX-DR70, UX-DR26)', () => {
  it('PUB-1 explains vibefix, the 7 Stages, both notices, and the roles in three cards above one Google sign-in', async () => {
    renderAt('/')

    expect(await screen.findByRole('heading', { level: 1, name: 'Phát triển phần mềm theo yêu cầu của bạn' })).toBeInTheDocument()
    expect(document.title).toBe('Giới thiệu · MentoredDev')
    const stages = screen.getByRole('list', { name: 'Bảy bước của một công việc' })
    expect(stages.querySelectorAll('li')).toHaveLength(7)
    // Job first (EXPERIENCE.md, D2): the first stage posts a Job, not a product.
    expect(stages.querySelector('li')).toHaveTextContent('Đăng công việc')
    expect(stages).toHaveTextContent('Bàn giao và nghiệm thu')
    expect(screen.getByText('Tiền trên nền tảng hiện là tiền thử nghiệm')).toBeInTheDocument()
    // Story 23.5: the copies are private, and PUB-1 no longer says "public".
    expect(screen.getByRole('heading', { name: /Khi công việc dùng repo GitHub, bản sao mã nằm trong repo riêng tư/ })).toBeInTheDocument()
    expect(screen.queryByText(/công khai/)).toBeNull()
    const roles = screen.getByRole('region', { name: 'Bạn đến với nền tảng để làm gì?' })
    expect(within(roles).getAllByRole('heading', { level: 3 }).map((heading) => heading.textContent)).toEqual([
      'Bạn có sản phẩm cần hoàn thiện',
      'Bạn muốn làm người hướng dẫn',
      'Bạn muốn làm thành viên nhóm thực hiện',
    ])
    expect(within(roles).getByText('Đăng công việc và nhận hỗ trợ từ một người hướng dẫn.')).toBeInTheDocument()
    expect(within(roles).getAllByRole('link')).toHaveLength(1)
    expect(within(roles).getByRole('link', { name: 'Đăng nhập bằng Google' })).toHaveAttribute(
      'href',
      '/oauth2/authorization/google',
    )
  })

  it('PUB-1 offers the sign-in and the way to the seven steps on its first screen', async () => {
    renderAt('/')

    await screen.findByRole('heading', { level: 1 })
    const signIns = screen.getAllByRole('link', { name: 'Đăng nhập bằng Google' })
    expect(signIns).toHaveLength(2)
    expect(signIns[0]).toHaveAttribute('href', '/oauth2/authorization/google')
    expect(screen.getByRole('link', { name: 'Xem bảy bước' })).toHaveAttribute('href', '#cac-buoc')
  })

  it('PUB-2 does not repeat "Đăng nhập" in the header', async () => {
    renderAt('/dang-nhap')

    expect(await screen.findByRole('heading', { level: 1, name: 'Đăng nhập vào nền tảng' })).toBeInTheDocument()
    expect(within(screen.getByRole('banner')).queryByRole('link', { name: 'Đăng nhập' })).toBeNull()
  })

  it('shows terms as plain text, with no hint buttons (UX changes of 2026-11-23)', async () => {
    renderAt('/')

    await screen.findByRole('heading', { level: 1 })
    for (const term of ['GitHub', 'người hướng dẫn', 'giai đoạn', 'nghiệm thu']) {
      expect(screen.queryByRole('button', { name: term })).toBeNull()
    }
  })

  it('has a skip link, landmarks, and the privacy link in the footer', async () => {
    renderAt('/')

    await screen.findByRole('heading', { level: 1 })
    const skip = screen.getByRole('link', { name: 'Bỏ qua đến nội dung chính' })
    expect(skip).toHaveAttribute('href', '#noi-dung-chinh')
    expect(screen.getByRole('main')).toHaveAttribute('id', 'noi-dung-chinh')
    expect(screen.getByRole('banner')).toBeInTheDocument()
    expect(screen.getByRole('contentinfo')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Quyền riêng tư' })).toHaveAttribute('href', '/quyen-rieng-tu')
  })

  it('moves focus to the new page heading after a route change, not on the first load', async () => {
    const user = userEvent.setup()
    renderAt('/')
    await screen.findByRole('heading', { level: 1 })
    expect(document.activeElement).toBe(document.body)

    await user.click(screen.getByRole('link', { name: 'Quyền riêng tư' }))

    const heading = await screen.findByRole('heading', { level: 1, name: 'Quyền riêng tư' })
    await waitFor(() => expect(document.activeElement).toBe(heading))
    expect(document.title).toBe('Quyền riêng tư · MentoredDev')
  })

  it.each([
    ['keeps the scroll where a link to a place on the new page led', '#noi-dung-chinh', true],
    ['lets the focus scroll when the hash names nothing on the page', '#khong-co-o-day', false],
  ])('%s', { timeout: 20_000 }, async (_, hash, preventScroll) => {
    const user = userEvent.setup()
    renderAt('/')
    await screen.findByRole('heading', { level: 1 })
    // The memory router leaves the window's address alone: the hash the hook reads is set by hand.
    window.history.replaceState(null, '', hash)
    const focus = vi.spyOn(HTMLElement.prototype, 'focus')

    await user.click(screen.getByRole('link', { name: 'Quyền riêng tư' }))

    const heading = await screen.findByRole('heading', { level: 1, name: 'Quyền riêng tư' })
    await waitFor(() => expect(document.activeElement).toBe(heading))
    expect(focus.mock.calls[focus.mock.contexts.indexOf(heading)]).toEqual([{ preventScroll }])
    focus.mockRestore()
    window.history.replaceState(null, '', '/')
  })

  it('PUB-7 shows the current notice with its version number', async () => {
    renderAt('/quyen-rieng-tu')

    expect(await screen.findByText('Thông báo quyền riêng tư · phiên bản 3.1')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: 'Nền tảng thu thập gì' })).toBeInTheDocument()
  })

  it('/ai redirects to the privacy notice and replaces the history entry', async () => {
    const router = renderAt('/ai')

    expect(await screen.findByRole('heading', { level: 1, name: 'Quyền riêng tư' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/quyen-rieng-tu')
    expect(router.state.historyAction).toBe('REPLACE')
  })

  it('an unknown route is the one not-found screen', async () => {
    renderAt('/khong-co')

    expect(await screen.findByRole('heading', { level: 1, name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
    expect(screen.getByText('Có thể nó đã bị xóa hoặc bạn không có quyền xem.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Về trang chính' })).toHaveAttribute('href', '/')
    expect(document.title).toBe('Không tìm thấy · MentoredDev')
  })

  it('/nhom, the retired Team screen, is the not-found screen', async () => {
    renderAt('/nhom')

    expect(await screen.findByRole('heading', { level: 1, name: 'Không tìm thấy nội dung này.' })).toBeInTheDocument()
    expect(document.title).toBe('Không tìm thấy · MentoredDev')
  })

  it('injects no style element at run time on any route', { timeout: 15_000 }, async () => {
    for (const path of ['/', '/dang-nhap', '/quyen-rieng-tu', '/khong-co']) {
      renderAt(path)
      await screen.findAllByRole('heading', { level: 1 })
      for (const button of screen.queryAllByRole('button')) {
        await userEvent.click(button)
      }
    }

    expect(document.querySelectorAll('style')).toHaveLength(0)
    expect(document.adoptedStyleSheets ?? []).toHaveLength(0)
  })
})
