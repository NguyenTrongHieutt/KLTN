import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { RegionState, STILL_LOADING_MS } from '@/components/RegionState'
import { failuresInARow, MAX_BACKOFF_MS, pollEvery } from '@/config/polling'
import { sessionExpiry } from '@/features/identity/sessionExpiry'
import { fakeBackend, json, signedInUser } from '@/test/fakeBackend'

// Notification types join vi.json with the stories that send them; these stand in for them here, beside the real
// repo.* types (Story 23.5c's repo.workflow_check_failed among them).
vi.mock('@/i18n/vi.json', async (importOriginal) => {
  const original = await importOriginal<{ default: { notification: { repo: unknown } } & Record<string, unknown> }>()
  return {
    default: {
      ...original.default,
      notification: {
        repo: original.default.notification.repo,
        test: {
          update: { title: 'Có tin mới cho {name}', body: 'Mở để xem chi tiết.' },
          info: { title: 'Thông tin mới' },
        },
      },
    },
  }
})

function renderAt(path: string, client = createQueryClient()) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const todo = (key: string, extra: Record<string, unknown> = {}) => ({
  id: crypto.randomUUID(),
  key,
  tier: 3,
  params: {},
  link: '/ho-so',
  deadlineNear: false,
  openedAt: '2026-10-19T00:00:00Z',
  ...extra,
})

const notification = (type: string, extra: Record<string, unknown> = {}) => ({
  id: crypto.randomUUID(),
  type,
  icon: 'bell',
  params: {},
  link: '/viec-can-lam',
  createdAt: '2026-10-19T07:05:00Z',
  read: false,
  ...extra,
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
  sessionExpiry.dismiss()
})

describe('the next-action strip and the to-do list (FR-28, UX-DR14)', () => {
  it('shows the most urgent to-do with its deadline, its button, and the others', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/todos': () =>
        json({
          items: [
            todo('identity.link_github', {
              tier: 1,
              deadlineAt: '2026-10-20T10:00:00Z',
              deadlineNear: true,
              link: '/ho-so/xac-minh',
            }),
            todo('product.install_source_app', { params: { repo: 'lan-nguyen/so-dat-ban' } }),
          ],
          total: 2,
        }),
    })
    renderAt('/thong-bao')

    const strip = await screen.findByRole('region', { name: 'Việc cần làm tiếp theo' })
    expect(strip).toHaveTextContent('Liên kết tài khoản GitHub')
    expect(strip).toHaveTextContent('Hạn 20/10')
    expect(within(strip).getByRole('link', { name: 'Làm ngay' })).toHaveAttribute('href', '/ho-so/xac-minh')
    expect(within(strip).getByRole('link', { name: 'và 1 việc khác' })).toHaveAttribute('href', '/viec-can-lam')

    // Trang chủ lists them all, and no strip repeats the first.
    cleanup()
    renderAt('/viec-can-lam')
    const list = await screen.findByRole('list', { name: 'Việc cần làm của bạn' })
    expect(screen.queryByRole('region', { name: 'Việc cần làm tiếp theo' })).not.toBeInTheDocument()
    expect(within(list).getAllByRole('link').map((link) => link.textContent)).toEqual([
      expect.stringContaining('Liên kết tài khoản GitHub'),
      expect.stringContaining('Cài ứng dụng của nền tảng trên GitHub cho lan-nguyen/so-dat-ban'),
    ])
    const tab = within(screen.getByRole('navigation', { name: 'Điều hướng nhanh' })).getByRole('link', {
      name: /Trang chủ/,
    })
    expect(tab).toHaveTextContent('2')
  })

  it('offers to post a Job (a new Draft) when nothing runs, and counts its Jobs from the Job list', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products': () =>
        json([{ id: 'p1', name: 'Shop Gốm', description: '', tools: [], repositoryFullName: 'lan/shop', repositoryUrl: '', repositoryOwnerType: 'User', createdAt: '2026-10-16T03:00:00Z', jobs: 0, sourceStatus: 'READY', defaultBranch: 'main' }]),
      'GET /api/v1/jobs': () =>
        json([{ id: 'j1', title: 'Sửa giỏ hàng', productId: 'p1', productName: 'Shop Gốm', state: 'CLOSED', jobTypes: ['BUG_FIX'], updatedAt: '2026-11-18T03:00:00Z' }]),
    })
    renderAt('/viec-can-lam')

    expect(await screen.findByRole('link', { name: 'Đăng công việc' })).toHaveAttribute('href', '/cong-viec/moi')
    expect(within(screen.getByRole('main')).getByRole('link', { name: 'Tìm việc' })).toHaveAttribute('href', '/tim-viec')
    const products = screen.getByRole('list', { name: 'Sản phẩm của bạn' })
    expect(await within(products).findByText('1 công việc đã kết thúc')).toBeInTheDocument()
  })

  it('offers "Đăng công việc" once, in the empty to-do region, to a user with no Product and no Job', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products': () => json([]) })
    renderAt('/viec-can-lam')

    const todos = (await screen.findByText('Bạn không có việc nào cần làm.')).closest('section')!
    expect(await within(todos).findByRole('link', { name: 'Đăng công việc' })).toHaveAttribute('href', '/cong-viec/moi')
    expect(within(screen.getByRole('main')).getAllByRole('link', { name: 'Đăng công việc' })).toHaveLength(1)
    expect(within(screen.getByRole('main')).getByRole('link', { name: 'Tìm việc' })).toHaveAttribute('href', '/tim-viec')
  })

  it('offers "Đăng công việc" in no region until the to-dos, the Jobs and the Products have all answered', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products': () => new Promise<Response>(() => {}) })
    renderAt('/viec-can-lam')

    expect(await screen.findByText('Bạn không có việc nào cần làm.')).toBeInTheDocument()
    expect(await within(screen.getByRole('main')).findByRole('link', { name: 'Tìm việc' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Đăng công việc' })).toBeNull()
  })

  it('hides the strip and shows the Empty state when nothing is open', async () => {
    fakeBackend(signedInUser)
    renderAt('/viec-can-lam')

    expect(await screen.findByText('Bạn không có việc nào cần làm.')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Việc cần làm tiếp theo' })).not.toBeInTheDocument()
  })

  it('lists the Product to-dos of Story 23.5c with their repository, the end date as a deadline, and CUS-4 as the link', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/todos': () =>
        json({
          items: [
            todo('product.add_workflow', {
              tier: 2,
              params: { repo: 'lan-nguyen/shop-gom' },
              link: '/san-pham/p1',
              deadlineAt: '2026-01-25T16:59:00Z',
              deadlineNear: true,
            }),
            todo('product.install_source_app', { tier: 2, params: { repo: 'lan-nguyen/quan-may' }, link: '/san-pham/p2' }),
          ],
          total: 2,
        }),
    })
    renderAt('/thong-bao')

    const strip = await screen.findByRole('region', { name: 'Việc cần làm tiếp theo' })
    expect(strip).toHaveTextContent('Thêm file workflow của nền tảng vào lan-nguyen/shop-gom')
    expect(strip).toHaveTextContent('Hạn 25/01')
    expect(within(strip).getByRole('link', { name: 'Làm ngay' })).toHaveAttribute('href', '/san-pham/p1')
    cleanup()
    renderAt('/viec-can-lam')
    const list = await screen.findByRole('list', { name: 'Việc cần làm của bạn' })
    expect(within(list).getByRole('link', { name: /Cài ứng dụng của nền tảng trên GitHub cho lan-nguyen\/quan-may/ })).toHaveAttribute(
      'href',
      '/san-pham/p2',
    )
    expect(within(list).getAllByText('Tài khoản')).not.toHaveLength(0)
  })

  it('gives a Mentor the strip and the bell, since no Mentor waits for an approval (Story 19.7)', async () => {
    // From 768 px: under it the tab bar's "Thông báo" is the one door, and the bell is not shown a second time.
    vi.stubGlobal(
      'matchMedia',
      (query: string) =>
        ({
          matches: query === '(min-width: 768px)',
          media: query,
          addEventListener: () => {},
          removeEventListener: () => {},
        }) as unknown as MediaQueryList,
    )
    fakeBackend(signedInUser, {
      'GET /api/v1/todos': () => json({ items: [todo('identity.link_github', { tier: 1 })], total: 1 }),
    })
    renderAt('/thong-bao')

    expect(await screen.findByRole('region', { name: 'Việc cần làm tiếp theo' })).toBeInTheDocument()
    // From 768 px the bell opens the latest notifications: one button named "Thông báo".
    expect(screen.getByRole('button', { name: 'Thông báo' })).toBeInTheDocument()
  })
})

describe('notifications (FR-48, UX-DR11, UX-DR16)', () => {
  it('ALL-1 lists them with title, body, time and unread dot, and opening one marks it read', async () => {
    const user = userEvent.setup()
    let unread = 1
    const first = notification('test.update', { params: { name: 'Lan' }, link: '/ho-so' })
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/notifications': () =>
        json({ items: [first, notification('test.info', { read: true, icon: 'info' })], page: 0, size: 20, total: 2 }),
      'GET /api/v1/notifications/unread-count': () => json({ count: unread }),
      [`POST /api/v1/notifications/${first.id}/read`]: () => {
        unread = 0
        return new Response(null, { status: 204 })
      },
    })
    const router = renderAt('/thong-bao')

    const item = await screen.findByRole('link', { name: /Có tin mới cho Lan/ })
    expect(item).toHaveTextContent('Mở để xem chi tiết.')
    expect(item).toHaveTextContent('14:05 19/10')
    expect(item).toHaveTextContent('Chưa đọc')
    expect(screen.getByRole('link', { name: /Thông tin mới/ })).not.toHaveTextContent('Chưa đọc')
    expect(await screen.findByRole('link', { name: 'Thông báo, 1 chưa đọc' })).toHaveAttribute('href', '/thong-bao')

    await user.click(item)

    await waitFor(() => expect(router.state.location.pathname).toBe('/ho-so'))
    expect(seen.some((request) => request.method === 'POST' && request.url.endsWith(`/${first.id}/read`))).toBe(true)
    // The successful command refreshed the unread count.
    await waitFor(() => expect(screen.queryByRole('link', { name: 'Thông báo, 1 chưa đọc' })).not.toBeInTheDocument())
  })

  it('names what the Source check found in repo.workflow_check_failed (Story 23.5c)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/notifications': () =>
        json({
          items: [
            notification('repo.workflow_check_failed', {
              icon: 'alert',
              params: { repo: 'lan-nguyen/shop-gom', problem: 'bản file workflow bạn đang dùng hết hạn ngày 25/01/2026' },
              link: '/san-pham/p1',
            }),
          ],
          page: 0,
          size: 20,
          total: 1,
        }),
    })
    renderAt('/thong-bao')

    const item = await screen.findByRole('link', {
      name: /Cần thêm lại file workflow của nền tảng cho lan-nguyen\/shop-gom: bản file workflow bạn đang dùng hết hạn ngày 25\/01\/2026/,
    })
    expect(item).toHaveTextContent('Mở trang sản phẩm để sửa, rồi bấm “Kiểm tra lại”.')
  })

  it('offers "Đánh dấu đã đọc tất cả" only while something is unread', async () => {
    const user = userEvent.setup()
    let unread = 3
    fakeBackend(signedInUser, {
      'GET /api/v1/notifications': () => json({ items: [notification('test.info')], page: 0, size: 20, total: 1 }),
      'GET /api/v1/notifications/unread-count': () => json({ count: unread }),
      'POST /api/v1/notifications/read-all': () => {
        unread = 0
        return new Response(null, { status: 204 })
      },
    })
    renderAt('/thong-bao')

    expect(await screen.findByRole('link', { name: /Thông tin mới/ })).toBeInTheDocument()
    const markAll = await screen.findByRole('button', { name: 'Đánh dấu đã đọc tất cả' })
    await waitFor(() => expect(markAll).toBeEnabled())
    await user.click(markAll)

    await waitFor(() => expect(markAll).toBeDisabled())
  })

  it('offers no "Đánh dấu đã đọc tất cả" over an empty list with nothing unread', async () => {
    fakeBackend(signedInUser)
    renderAt('/thong-bao')

    expect(await screen.findByText('Chưa có thông báo nào.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Đánh dấu đã đọc tất cả' })).not.toBeInTheDocument()
  })

  it('the bell says its list failed to load, never that there is nothing', async () => {
    const user = userEvent.setup()
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query === '(min-width: 768px)',
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    }))
    fakeBackend(signedInUser, {
      'GET /api/v1/notifications': () => json({ status: 500 }, 500),
      'GET /api/v1/notifications/unread-count': () => json({ count: 5 }),
    })
    // No retries, so the failure shows at once.
    const client = createQueryClient()
    client.setDefaultOptions({ queries: { retry: false } })
    renderAt('/viec-can-lam', client)

    await user.click(await screen.findByRole('button', { name: 'Thông báo, 5 chưa đọc' }))

    const popover = await screen.findByRole('dialog', { name: 'Thông báo mới' })
    expect(await within(popover).findByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(within(popover).queryByText('Chưa có thông báo nào.')).not.toBeInTheDocument()
  })

  it('the bell opens a popover of the latest on desktop', async () => {
    const user = userEvent.setup()
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query === '(min-width: 768px)',
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    }))
    fakeBackend(signedInUser, {
      'GET /api/v1/notifications': () => json({ items: [notification('test.info')], page: 0, size: 10, total: 1 }),
      'GET /api/v1/notifications/unread-count': () => json({ count: 1 }),
    })
    renderAt('/viec-can-lam')

    await user.click(await screen.findByRole('button', { name: 'Thông báo, 1 chưa đọc' }))

    expect(await screen.findByText('Thông báo mới')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Thông tin mới/ })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Xem tất cả thông báo' })).toHaveAttribute('href', '/thong-bao')
    expect(document.querySelectorAll('style')).toHaveLength(0)
  })
})

describe('offline and loading states (UX-DR26, UX-DR18)', () => {
  it('a failing poll shows the offline line and disables commands', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/todos': () => json({ status: 503 }, 503),
      'GET /api/v1/notifications/unread-count': () => json({ count: 2 }),
    })
    renderAt('/thong-bao')

    expect(await screen.findByText('Mất kết nối · đang thử lại')).toBeInTheDocument()
    expect(await screen.findByRole('button', { name: 'Đánh dấu đã đọc tất cả' })).toBeDisabled()
  })

  it('a poll answered 401 opens the session-expired dialog, not the offline line', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/todos': () => json({ status: 401 }, 401),
    })
    renderAt('/viec-can-lam')

    expect(await screen.findByRole('dialog', { name: 'Phiên đăng nhập đã hết' })).toBeInTheDocument()
    expect(screen.queryByText('Mất kết nối · đang thử lại')).not.toBeInTheDocument()
  })

  it('a region still loading after 10 s says so and offers Retry; a failed one shows its own error', () => {
    vi.useFakeTimers()
    const refetch = vi.fn()
    const { rerender } = render(
      <RegionState query={{ isPending: true, isError: false, error: null, refetch }} skeleton={<p>bộ khung</p>}>
        <p>nội dung</p>
      </RegionState>,
    )
    expect(screen.getByText('bộ khung')).toBeInTheDocument()
    expect(screen.queryByText('Vẫn đang tải…')).not.toBeInTheDocument()

    act(() => vi.advanceTimersByTime(STILL_LOADING_MS))
    expect(screen.getByText('Vẫn đang tải…')).toBeInTheDocument()
    act(() => screen.getByRole('button', { name: 'Thử lại' }).click())
    expect(refetch).toHaveBeenCalledOnce()

    rerender(
      <RegionState query={{ isPending: false, isError: true, error: new Error('x'), refetch }} skeleton={<p>bộ khung</p>}>
        <p>nội dung</p>
      </RegionState>,
    )
    expect(screen.getByRole('alert')).toHaveTextContent('Đã có lỗi. Hãy thử lại sau ít phút.')
  })

  it('polls back off, doubling after each failure in a row, to at most 5 minutes', () => {
    const query = { state: { dataUpdateCount: 1, errorUpdateCount: 0, status: 'success' } }
    const every = pollEvery(60_000)
    expect(every(query)).toBe(60_000)
    query.state = { dataUpdateCount: 1, errorUpdateCount: 1, status: 'error' }
    expect(every(query)).toBe(120_000)
    query.state = { dataUpdateCount: 1, errorUpdateCount: 2, status: 'error' }
    expect(every(query)).toBe(240_000)
    query.state = { dataUpdateCount: 1, errorUpdateCount: 5, status: 'error' }
    expect(every(query)).toBe(MAX_BACKOFF_MS)
    query.state = { dataUpdateCount: 2, errorUpdateCount: 5, status: 'success' }
    expect(failuresInARow(query)).toBe(0)
    expect(every(query)).toBe(60_000)
    query.state = { dataUpdateCount: 2, errorUpdateCount: 6, status: 'error' }
    expect(failuresInARow(query)).toBe(1)
  })
})
