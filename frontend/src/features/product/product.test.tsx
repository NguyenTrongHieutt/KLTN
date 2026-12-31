import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, json, signedInUser, signedInWithGoogle } from '@/test/fakeBackend'
import { pinToday } from '@/lib/dates'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const product = {
  id: 'p1',
  name: 'Shop Gốm Bát Tràng',
  description: 'Cửa hàng online bán gốm.',
  demoUrl: 'https://shop-gom.lovable.app',
  tools: ['LOVABLE'],
  repositoryFullName: 'lan-nguyen/shop-gom',
  repositoryUrl: 'https://github.com/lan-nguyen/shop-gom',
  repositoryOwnerType: 'User',
  forkParent: 'lovable-templates/shop-starter',
  createdAt: '2026-10-16T03:00:00Z',
  jobs: 0,
  sourceStatus: 'READY',
  sourceCheckedAt: '2026-10-16T03:00:00Z',
  defaultBranch: 'main',
}

/** One of the Customer's Jobs (`GET /api/v1/jobs`), on Product p1 unless said otherwise. */
const jobOf = (id: string, state: string, productId = 'p1', title = `Việc ${id}`) => ({
  id,
  title,
  productId,
  productName: productId === 'p1' ? 'Shop Gốm Bát Tràng' : 'Khác',
  state,
  jobTypes: ['BUG_FIX'],
  updatedAt: '2026-11-18T03:00:00Z',
})

const sourceApp = {
  accountLogin: 'lan-nguyen',
  accountType: 'User',
  settingsUrl: 'https://github.com/settings/installations/21',
  otherProducts: 0,
}

const refusal = (status: number, body: object) =>
  new Response(JSON.stringify({ status, ...body }), { status, headers: { 'Content-Type': 'application/problem+json' } })

beforeEach(() => {
  window.sessionStorage.clear()
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('CUS-2, the Products (FR-7)', () => {
  // The first test of the file also pays for loading the lazy routes.
  it('shows the empty state with the way to post a Job, which creates the Product (2026-12-02)', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products': () => json([]) })
    renderAt('/san-pham')

    expect(await screen.findByText('Chưa có sản phẩm nào.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Đăng công việc' })).toHaveAttribute('href', '/cong-viec/moi')
    expect(screen.queryByRole('link', { name: 'Đăng ký sản phẩm' })).toBeNull()
    expect(screen.getAllByRole('link', { name: /Sản phẩm/ }).length).toBeGreaterThan(0)
  })

  it('lists the own Products of a user with no role (Story 20.3)', async () => {
    const seen = fakeBackend(signedInWithGoogle, { 'GET /api/v1/products': () => json([]) })
    renderAt('/san-pham')

    expect(await screen.findByText('Chưa có sản phẩm nào.')).toBeInTheDocument()
    expect(seen.some((request) => new URL(request.url, 'http://localhost').pathname === '/api/v1/products')).toBe(true)
  })

  it('lists each Product with its Source Repository and no scan state (Story 23.1)', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products': () => json([product]) })
    renderAt('/san-pham')

    const list = await screen.findByRole('list', { name: 'Sản phẩm của bạn' })
    expect(within(list).getByRole('link', { name: 'Shop Gốm Bát Tràng' })).toHaveAttribute('href', '/san-pham/p1')
    expect(within(list).getByText(/Repo nguồn: lan-nguyen\/shop-gom/)).toBeInTheDocument()
    expect(within(list).queryByText(/kiểm tra|vấn đề/i)).toBeNull()
  })

  it('shows on each card the title and state of the Product\'s Job, joined from the Customer\'s Job list', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products': () => json([product, { ...product, id: 'p2', name: 'Quán Mây' }]),
      'GET /api/v1/jobs': () =>
        json([jobOf('j1', 'ACTIVE', 'p1', 'Sửa giỏ hàng'), jobOf('j3', 'DRAFT', 'p9', 'Việc của sản phẩm khác')]),
    })
    renderAt('/san-pham')

    const list = await screen.findByRole('list', { name: 'Sản phẩm của bạn' })
    const [first, second] = await within(list).findAllByRole('listitem')
    expect(await within(first).findByText('Sửa giỏ hàng')).toBeInTheDocument()
    expect(within(first).getByText('Đang thực hiện')).toBeInTheDocument()
    expect(within(second).getByText(/Chưa có công việc/)).toBeInTheDocument()
    expect(within(list).queryByText('Việc của sản phẩm khác')).toBeNull()
  })

  it('shows a Product with no linked repository with no repository line and no Workflow status badge', async () => {
    const unlinked = {
      id: 'p3',
      name: 'Sổ đặt bàn Quán Mây',
      description: 'Đặt bàn cho quán.',
      tools: ['LOVABLE'],
      createdAt: '2026-10-16T03:00:00Z',
      jobs: 0,
    }
    fakeBackend(signedInUser, {
      'GET /api/v1/products': () => json([unlinked]),
      'GET /api/v1/jobs': () => json([jobOf('j3', 'DRAFT', 'p3', 'Thêm thanh toán online')]),
    })
    renderAt('/san-pham')

    const list = await screen.findByRole('list', { name: 'Sản phẩm của bạn' })
    expect(await within(list).findByText('Thêm thanh toán online')).toBeInTheDocument()
    expect(within(list).getByText('Bản nháp')).toBeInTheDocument()
    expect(within(list).queryByText(/Repo nguồn/)).toBeNull()
    expect(within(list).queryByText(/Ứng dụng GitHub của nền tảng và file workflow/)).toBeNull()
  })

  it('shows each Product\'s recorded Workflow status badge, with no other read (Story 23.5c)', async () => {
    const statuses = ['READY', 'SOURCE_APP_MISSING', 'SOURCE_APP_WRONG_REPOSITORY', 'WORKFLOW_MISSING', 'WORKFLOW_MISMATCH']
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/products': () =>
        json(statuses.map((sourceStatus, n) => ({ ...product, id: `p${n}`, name: `Sản phẩm ${n}`, sourceStatus }))),
    })
    renderAt('/san-pham')

    const list = await screen.findByRole('list', { name: 'Sản phẩm của bạn' })
    const badges = within(list)
      .getAllByRole('listitem')
      .map((item) => within(item).getByText(/^(Sẵn sàng|Chưa cài ứng dụng GitHub của nền tảng|Thiếu file workflow|File workflow khác bản mẫu)$/).textContent)
    expect(badges).toEqual([
      'Ứng dụng GitHub của nền tảng và file workflow: Sẵn sàng',
      'Ứng dụng GitHub của nền tảng và file workflow: Chưa cài ứng dụng GitHub của nền tảng',
      'Ứng dụng GitHub của nền tảng và file workflow: Chưa cài ứng dụng GitHub của nền tảng',
      'Ứng dụng GitHub của nền tảng và file workflow: Thiếu file workflow',
      'Ứng dụng GitHub của nền tảng và file workflow: File workflow khác bản mẫu',
    ])
    const reads = seen
      .map((request) => new URL(request.url, 'http://localhost').pathname)
      .filter((pathname) => pathname.startsWith('/api/v1/products'))
    expect(new Set(reads)).toEqual(new Set(['/api/v1/products']))
  })
})

describe('CUS-4, a Product (FR-7)', () => {
  it('shows the Product\'s Job, with its title as a link to the Job and its state', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(product),
      'GET /api/v1/jobs': () =>
        json([jobOf('j1', 'ACTIVE', 'p1', 'Việc đang làm'), jobOf('j9', 'ACTIVE', 'p9', 'Việc của sản phẩm khác')]),
    })
    renderAt('/san-pham/p1')

    const section = await screen.findByRole('region', { name: 'Công việc' })
    expect(await within(section).findByRole('link', { name: 'Việc đang làm' })).toHaveAttribute('href', '/cong-viec/j1')
    expect(within(section).getByText('Đang thực hiện')).toBeInTheDocument()
    expect(screen.queryByText('Việc của sản phẩm khác')).toBeNull()
    // The Product is created with its Job on CUS-6: there is no second Job to post here (2026-12-02).
    expect(screen.queryByRole('link', { name: 'Đăng công việc' })).toBeNull()
  })

  it('says a Product with no Job has none yet', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products/p1': () => json(product) })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Sản phẩm này chưa có công việc nào.')).toBeInTheDocument()
  })

  it('shows a Product with no linked repository with no repository, no Workflow setup card and no "Kiểm tra lại"', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p3': () =>
        json({
          id: 'p3',
          name: 'Sổ đặt bàn Quán Mây',
          description: 'Đặt bàn cho quán.',
          tools: ['LOVABLE', 'CURSOR'],
          createdAt: '2026-10-16T03:00:00Z',
          jobs: 0,
        }),
      'GET /api/v1/jobs': () => json([jobOf('j3', 'DRAFT', 'p3', 'Thêm thanh toán online')]),
    })
    renderAt('/san-pham/p3')

    expect(await screen.findByRole('heading', { level: 1, name: 'Sổ đặt bàn Quán Mây' })).toBeInTheDocument()
    expect(await screen.findByRole('link', { name: 'Thêm thanh toán online' })).toHaveAttribute('href', '/cong-viec/j3')
    expect(screen.getByText('Lovable, Cursor')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Mở repo nguồn/ })).toBeNull()
    expect(screen.queryByRole('heading', { name: 'Ứng dụng GitHub của nền tảng và file workflow' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Kiểm tra lại' })).toBeNull()
  })

  it('offers the deletion of a Product with no repository with no Source App guidance', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p3': () =>
        json({ id: 'p3', name: 'Sổ đặt bàn Quán Mây', description: 'Đặt bàn cho quán.', tools: ['LOVABLE'], createdAt: '2026-10-16T03:00:00Z', jobs: 0 }),
    })
    renderAt('/san-pham/p3')

    await user.click(await screen.findByRole('button', { name: 'Xóa sản phẩm' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xóa Sổ đặt bàn Quán Mây?' })
    expect(within(dialog).getByText('Thông tin sản phẩm, công việc của nó và các lưu ý bạn đã xác nhận (nếu có)')).toBeInTheDocument()
    expect(within(dialog).queryByText('Liên kết giữa sản phẩm và ứng dụng GitHub của nền tảng trên repo nguồn')).toBeNull()
    expect(within(dialog).queryByText('Ứng dụng của nền tảng trên GitHub')).toBeNull()
    expect(within(dialog).queryByText('Repo nguồn trên GitHub không bị ảnh hưởng.')).toBeNull()
  })

  it('shows the Product with its source and information (Story 23.1)', async () => {
    const seen = fakeBackend(signedInUser, { 'GET /api/v1/products/p1': () => json(product) })
    renderAt('/san-pham/p1')

    expect(await screen.findByRole('heading', { level: 1, name: 'Shop Gốm Bát Tràng' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Mở repo nguồn/ })).toHaveAttribute('href', 'https://github.com/lan-nguyen/shop-gom')
    expect(screen.getByText('Lovable')).toBeInTheDocument()
    expect(screen.getByText('lovable-templates/shop-starter')).toBeInTheDocument()
    // vibefix does not scan code: no scan result or history, and no read but the Product. "Kiểm tra lại" reads the
    // Source App and the workflow file again (Story 23.5c), and the optional scan runs on GitHub only.
    expect(screen.getByText('Sẵn sàng')).toBeInTheDocument()
    expect(screen.getByText('Kiểm tra lần cuối lúc 10:00 16/10')).toBeInTheDocument()
    expect(
      screen.getByText('Ứng dụng GitHub của nền tảng được cài cho đúng repo lan-nguyen/shop-gom, và file workflow đúng bản nền tảng công bố.'),
    ).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Kiểm tra lại' })).toBeEnabled()
    expect(screen.getByRole('link', { name: /Tự kiểm tra secret trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/lan-nguyen/shop-gom/actions/workflows/vibefix.yml',
    )
    expect(screen.queryByRole('link', { name: /Thêm file workflow/ })).toBeNull()
    expect(screen.queryByText(/vấn đề/)).toBeNull()
    expect(screen.queryByRole('table')).toBeNull()
    const reads = seen
      .map((request) => new URL(request.url, 'http://localhost').pathname)
      .filter((pathname) => pathname.startsWith('/api/v1/products/'))
    expect(new Set(reads)).toEqual(new Set(['/api/v1/products/p1']))
  })

  it('shows a missing Source App with the plain install page, and "Kiểm tra lại" records it ready (Story 23.5c)', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let status = 'SOURCE_APP_MISSING'
    let checks = 0
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () =>
        json({
          ...product,
          sourceStatus: status,
          installUrl: status === 'SOURCE_APP_MISSING' ? 'https://github.com/apps/vibefix-dev-source/installations/new' : null,
        }),
      'POST /api/v1/products/p1/source-check': () => {
        checks++
        status = 'READY'
        return json({ status: 'READY', checkedAt: '2026-11-13T03:00:00Z', lineEndings: false })
      },
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Chưa cài ứng dụng GitHub của nền tảng')).toBeInTheDocument()
    expect(
      screen.getByText(
        'Ứng dụng GitHub của nền tảng chưa được cài trên lan-nguyen/shop-gom. Nền tảng cần ứng dụng này để đọc dự án và chạy việc sao chép.',
      ),
    ).toBeInTheDocument()
    const install = screen.getByRole('link', { name: /Cài ứng dụng của nền tảng trên GitHub/ })
    expect(install).toHaveAttribute('href', 'https://github.com/apps/vibefix-dev-source/installations/new')
    expect(install).toHaveAttribute('target', '_blank')
    expect(screen.getByText(/GitHub đưa bạn về trang Sản phẩm/)).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Kiểm tra lại' }))

    expect(await screen.findByText('Sẵn sàng')).toBeInTheDocument()
    expect(checks).toBe(1)
    expect(screen.queryByRole('link', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeNull()
  })

  it('shows the selection link of a Source App on the wrong repositories (Story 23.5c)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, sourceStatus: 'SOURCE_APP_WRONG_REPOSITORY', sourceApp }),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText(/Ứng dụng GitHub của nền tảng phải được cài cho lan-nguyen\/shop-gom/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Chọn lại trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/settings/installations/21',
    )
  })

  it('offers "Thêm file workflow" on GitHub\'s new-file page for a missing file (Story 23.5c)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, sourceStatus: 'WORKFLOW_MISSING' }),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Thiếu file workflow')).toBeInTheDocument()
    expect(screen.getByText('Chưa có file workflow trong lan-nguyen/shop-gom')).toBeInTheDocument()
    const add = await screen.findByRole('link', { name: /Thêm file workflow/ })
    expect(add).toHaveAttribute(
      'href',
      'https://github.com/lan-nguyen/shop-gom/new/main?filename=.github%2Fworkflows%2Fvibefix.yml',
    )
    expect(add).toHaveAttribute('target', '_blank')
    expect(screen.queryByRole('link', { name: /Sửa file workflow/ })).toBeNull()
    expect(screen.getByRole('link', { name: /Tải file vibefix.yml/ })).toHaveAttribute('download', 'vibefix.yml')
    expect(screen.getByRole('button', { name: 'Sao chép nội dung' })).toBeInTheDocument()
  })

  it('offers the copy and "Sửa file workflow" for a different file in one tone, and the CRLF hint "Kiểm tra lại" found (Story 23.5c)', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let checkedAt = '2026-10-16T03:00:00Z'
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () =>
        json({ ...product, sourceStatus: 'WORKFLOW_MISMATCH', sourceCheckedAt: checkedAt, defaultBranch: 'release/v2' }),
      'POST /api/v1/products/p1/source-check': () => {
        checkedAt = '2026-11-13T03:00:00Z'
        return json({ status: 'WORKFLOW_MISMATCH', checkedAt, lineEndings: true })
      },
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('File workflow khác bản mẫu')).toBeInTheDocument()
    expect(screen.getByText('File workflow khác bản nền tảng công bố')).toBeInTheDocument()
    const edit = await screen.findByRole('link', { name: /Sửa file workflow/ })
    expect(edit).toHaveAttribute(
      'href',
      'https://github.com/lan-nguyen/shop-gom/edit/release/v2/.github/workflows/vibefix.yml',
    )
    expect(edit).toHaveAttribute('target', '_blank')
    expect(screen.queryByRole('link', { name: /Thêm file workflow/ })).toBeNull()
    const copy = screen.getAllByRole('button', { name: 'Sao chép nội dung' })
    expect(copy).toHaveLength(1)
    expect(copy[0].compareDocumentPosition(edit) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(screen.getByRole('link', { name: /Tải file vibefix.yml/ })).toHaveAttribute('download', 'vibefix.yml')
    expect(screen.queryByText(/kiểu xuống dòng của Windows/)).toBeNull()
    // One tone per status: CUS-2's badge and CUS-4's alert alike.
    expect(screen.getByText('File workflow khác bản mẫu')).toHaveClass('bg-warning-soft')
    expect(screen.getByText('File workflow khác bản nền tảng công bố').closest('[role="alert"]')).toHaveClass('bg-warning-soft')

    await user.click(screen.getByRole('button', { name: 'Kiểm tra lại' }))

    expect(await screen.findByText(/kiểu xuống dòng của Windows \(CRLF\)/)).toBeInTheDocument()
  })

  it('drops an earlier "Kiểm tra lại" answer once a later check is recorded (Story 23.5c)', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let checkedAt = '2026-10-16T03:00:00Z'
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, sourceStatus: 'WORKFLOW_MISMATCH', sourceCheckedAt: checkedAt }),
      'POST /api/v1/products/p1/source-check': () => {
        checkedAt = '2026-11-13T03:00:00Z'
        return json({ status: 'WORKFLOW_MISMATCH', checkedAt, lineEndings: true })
      },
    })
    const queryClient = createQueryClient()
    render(
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={createMemoryRouter(routes, { initialEntries: ['/san-pham/p1'] })} />
      </QueryClientProvider>,
    )

    await user.click(await screen.findByRole('button', { name: 'Kiểm tra lại' }))
    expect(await screen.findByText(/kiểu xuống dòng của Windows \(CRLF\)/)).toBeInTheDocument()

    // Another check (the drift read a Source App event requests, say) records the same status later: its CRLF state
    // is unknown here.
    checkedAt = '2026-11-14T03:00:00Z'
    await queryClient.invalidateQueries({ queryKey: ['product', 'detail', 'p1'] })
    await waitFor(() => expect(screen.queryByText(/kiểu xuống dòng của Windows/)).toBeNull())
    expect(screen.getByText('Kiểm tra lần cuối lúc 10:00 14/11')).toBeInTheDocument()
  })

  it('says a Product no check has read yet is not checked, instead of ready (Story 23.5c)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, sourceCheckedAt: null }),
    })
    renderAt('/san-pham/p1')

    expect(
      await screen.findByText(
        'Nền tảng chưa kiểm tra ứng dụng GitHub và file workflow của lan-nguyen/shop-gom. Bấm “Kiểm tra lại” để kiểm tra ngay.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('Chưa kiểm tra')).toBeInTheDocument()
    expect(screen.queryByText(/đúng bản nền tảng công bố/)).toBeNull()
    expect(screen.queryByText(/từ khi đăng ký/)).toBeNull()
    expect(screen.getByRole('button', { name: 'Kiểm tra lại' })).toBeEnabled()
  })

  it('warns of a workflow file nearing its end date, with the copy and the edit page (R12, Story 23.5c)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, workflowEndsOn: '2026-01-25' }),
    })
    renderAt('/san-pham/p1')

    expect(
      await screen.findByText(
        'Nền tảng đã cập nhật file workflow. Hãy thêm lại bản mới trước 25/01/2026, nếu không các công việc của sản phẩm này sẽ không bắt đầu hay kết thúc được.',
      ),
    ).toBeInTheDocument()
    expect(await screen.findByRole('link', { name: /Sửa file workflow/ })).toHaveAttribute(
      'href',
      'https://github.com/lan-nguyen/shop-gom/edit/main/.github/workflows/vibefix.yml',
    )
    expect(screen.queryByRole('link', { name: /Thêm file workflow/ })).toBeNull()
    expect(screen.getAllByRole('button', { name: 'Sao chép nội dung' })).toHaveLength(1)
    expect(screen.getByText('Sẵn sàng')).toBeInTheDocument()
  })

  it('says when to try "Kiểm tra lại" again past the limit, and that GitHub did not answer (Story 23.5c)', { timeout: 15_000 }, async () => {
    // The moment comes from the clock (now plus Retry-After), so its year is read against the clock too.
    pinToday()
    const user = userEvent.setup()
    let answer = 0
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(product),
      'POST /api/v1/products/p1/source-check': () => {
        answer++
        return answer === 1
          ? new Response(JSON.stringify({ status: 429, code: 'RATE_LIMITED', reason: 'CHECK_LIMIT' }), {
              status: 429,
              headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '600' },
            })
          : refusal(422, { code: 'GUARD_FAILED', reason: 'GITHUB_UNAVAILABLE' })
      },
    })
    renderAt('/san-pham/p1')

    await user.click(await screen.findByRole('button', { name: 'Kiểm tra lại' }))
    expect(
      await screen.findByText(/^Bạn đã bấm “Kiểm tra” quá nhiều lần trong một giờ\. Hãy thử lại sau \d\d:\d\d \d\d\/\d\d\.$/),
    ).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Kiểm tra lại' }))
    expect(await screen.findByText('Chưa đọc được repo từ GitHub. Hãy thử lại sau ít phút.')).toBeInTheDocument()
    expect(screen.getByText('Sẵn sàng')).toBeInTheDocument()
  })

  it('shows the not-found screen for an old CUS-5 link (Story 23.1)', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/products/p1': () => json(product) })
    renderAt('/san-pham/p1/van-de/f1')

    expect(await screen.findByText('Không tìm thấy nội dung này.')).toBeInTheDocument()
  })

  it('deletes the Product after the destructive dialog lists what goes, then shows CUS-2', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let deleted = false
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(product),
      'GET /api/v1/products': () => json([]),
      'DELETE /api/v1/products/p1': () => {
        deleted = true
        return new Response(null, { status: 204 })
      },
    })
    renderAt('/san-pham/p1')

    await user.click(await screen.findByRole('button', { name: 'Xóa sản phẩm' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xóa Shop Gốm Bát Tràng?' })
    expect(within(dialog).getByText('Thông tin sản phẩm, công việc của nó và các lưu ý bạn đã xác nhận (nếu có)')).toBeInTheDocument()
    expect(within(dialog).queryByText(/Kết quả kiểm tra/)).toBeNull()
    expect(within(dialog).getByText('Repo nguồn trên GitHub không bị ảnh hưởng.')).toBeInTheDocument()
    expect(deleted).toBe(false)
    await user.click(within(dialog).getByRole('button', { name: 'Xóa sản phẩm' }))

    await waitFor(() => expect(deleted).toBe(true))
    expect(await screen.findByText('Chưa có sản phẩm nào.')).toBeInTheDocument()
    expect(await screen.findAllByText('Đã xóa Shop Gốm Bát Tràng.')).not.toHaveLength(0)
  })

  it('tells the Customer to uninstall the Source App before and after the deletion (R23)', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, sourceApp }),
      'GET /api/v1/products': () => json([]),
      'DELETE /api/v1/products/p1': () => new Response(null, { status: 204 }),
    })
    renderAt('/san-pham/p1')

    await user.click(await screen.findByRole('button', { name: 'Xóa sản phẩm' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xóa Shop Gốm Bát Tràng?' })
    expect(within(dialog).getByText('Liên kết giữa sản phẩm và ứng dụng GitHub của nền tảng trên repo nguồn')).toBeInTheDocument()
    expect(within(dialog).getByText(/hãy gỡ ứng dụng trên GitHub/)).toBeInTheDocument()
    expect(within(dialog).getByRole('link', { name: /Mở cài đặt ứng dụng trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/settings/installations/21',
    )
    await user.click(within(dialog).getByRole('button', { name: 'Xóa sản phẩm' }))

    expect(await screen.findByText('Đã xóa Shop Gốm Bát Tràng. Còn một việc trên GitHub:')).toBeInTheDocument()
    expect(screen.getByText(/hãy gỡ ứng dụng trên GitHub/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Mở cài đặt ứng dụng trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/settings/installations/21',
    )
  })

  it('tells the Customer to deselect the repository when another Product uses the Source App (R23)', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () =>
        json({
          ...product,
          sourceApp: {
            ...sourceApp,
            accountLogin: 'cong-ty',
            accountType: 'Organization',
            settingsUrl: 'https://github.com/organizations/cong-ty/settings/installations/21',
            otherProducts: 1,
          },
        }),
    })
    renderAt('/san-pham/p1')

    await user.click(await screen.findByRole('button', { name: 'Xóa sản phẩm' }))
    const dialog = await screen.findByRole('dialog', { name: 'Xóa Shop Gốm Bát Tràng?' })
    expect(within(dialog).getByText(/bỏ chọn lan-nguyen\/shop-gom khỏi các repo của ứng dụng/)).toBeInTheDocument()
    expect(within(dialog).getByRole('link', { name: /Mở cài đặt ứng dụng trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/organizations/cong-ty/settings/installations/21',
    )
  })

  it('disables the deletion, with the reason, while the Product\'s Job runs', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(product),
      'GET /api/v1/jobs': () => json([jobOf('j1', 'ACTIVE')]),
    })
    renderAt('/san-pham/p1')

    const reason = /Chưa xóa được vì công việc của sản phẩm chưa kết thúc\./
    expect(await screen.findByText(reason)).toBeInTheDocument()
    const button = screen.getByRole('button', { name: 'Xóa sản phẩm' })
    expect(button).toBeDisabled()
    expect(button).toHaveAccessibleDescription(reason)
  })

  it('says a Product a running Job uses cannot be deleted', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(product),
      'DELETE /api/v1/products/p1': () =>
        new Response(JSON.stringify({ status: 422, code: 'GUARD_FAILED', reason: 'PRODUCT_HAS_ACTIVE_JOB' }), {
          status: 422,
          headers: { 'Content-Type': 'application/problem+json' },
        }),
    })
    renderAt('/san-pham/p1')

    await user.click(await screen.findByRole('button', { name: 'Xóa sản phẩm' }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Xóa sản phẩm' }))

    expect(await screen.findAllByText('Không thể xóa sản phẩm khi còn công việc đang thực hiện.')).not.toHaveLength(0)
    expect(screen.getByRole('heading', { level: 1, name: 'Shop Gốm Bát Tràng' })).toBeInTheDocument()
  })

  it('shows the not-found screen for a Product that is not the Customer\'s', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p9': () => refusal(404, { code: 'NOT_FOUND' }),
    })
    renderAt('/san-pham/p9')

    expect(await screen.findByText('Không tìm thấy nội dung này.')).toBeInTheDocument()
  })

  it('keeps planted payloads as text', async () => {
    const payload = '<img src=x onerror=alert(1)>'
    fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json({ ...product, name: payload, description: payload }),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByRole('heading', { level: 1, name: payload })).toBeInTheDocument()
    expect(document.querySelector('img[src="x"]')).toBeNull()
  })
})

describe('CUS-4, the Product as the record of its Job (Story 26.9)', () => {
  const plain = {
    id: 'p1',
    name: 'Sổ đặt bàn Quán Mây',
    description: 'Đặt bàn cho quán.',
    tools: ['LOVABLE'],
    createdAt: '2026-10-16T03:00:00Z',
    jobs: 1,
  }

  /** The Job's own read (`GET /api/v1/jobs/{jobId}`) as it is after the Mentor was chosen. */
  const jobView = (overrides: Record<string, unknown> = {}) => ({
    id: 'j1',
    productId: 'p1',
    productName: plain.name,
    state: 'CLOSED',
    title: 'Sửa lỗi đặt bàn trùng giờ',
    jobTypes: ['BUG_FIX'],
    skills: [],
    screenshots: [],
    wantedObjects: [],
    createdAt: '2026-10-16T03:00:00Z',
    updatedAt: '2026-10-16T03:00:00Z',
    version: 3,
    selfMentored: false,
    agreementShared: true,
    agreementConfirmed: true,
    canCancelSelection: false,
    continuedBy: [],
    mentor: { displayName: 'Trần Minh', githubLogin: 'tran-minh' },
    ...overrides,
  })

  const milestone = (number: number, state: string, objects: string[]) => ({
    milestoneId: `m${number}`,
    number,
    title: number === 1 ? 'Giao diện đặt bàn' : 'Báo cáo cuối',
    state,
    objects,
    autoAccepted: false,
    refunded: false,
    roundsLeft: 2,
  })

  const progress = (milestones: unknown[]) => ({
    assessment: false,
    audience: 'CUSTOMER',
    boardId: 'j1',
    crew: [],
    mentorName: 'Trần Minh',
    milestones,
    productName: plain.name,
    state: 'CLOSED',
    title: 'Sửa lỗi đặt bàn trùng giờ',
  })

  const summary = (id: string, number: number, status: string, round = 1) => ({
    id,
    number,
    milestoneTitle: `Giai đoạn ${number}`,
    round,
    status,
    auto: false,
    returned: false,
    checkBy: '2026-11-10T03:00:00Z',
    createdAt: `2026-11-0${round}T03:00:00Z`,
  })

  const handovers = (summaries: unknown[]) => ({
    assessment: false,
    audience: 'CUSTOMER',
    canHandOver: false,
    handovers: summaries,
    jobId: 'j1',
    selfMentored: false,
    title: 'Sửa lỗi đặt bàn trùng giờ',
  })

  const report = (overrides: Record<string, unknown> = {}) => ({ id: 'h1', jobId: 'j1', files: [], links: [], status: 'ACCEPTED', ...overrides })

  const merged = {
    audience: 'CUSTOMER',
    id: 'fm1',
    productId: 'p1',
    repository: 'quan-may/so-dat-ban',
    status: 'DONE',
    outcome: 'MERGED',
    merge: {
      status: 'MERGED',
      branch: 'vibefix/sua-loi',
      branchUrl: 'https://github.com/quan-may/so-dat-ban/tree/vibefix/sua-loi',
      sensitive: [],
      workflows: [],
    },
  }

  /** CUS-4 of Product p1 with its one Job; `extra` answers the Job's other reads. */
  function open(job: Record<string, unknown>, extra: Record<string, () => Response> = {}, linkedProduct = false) {
    return fakeBackend(signedInUser, {
      'GET /api/v1/products/p1': () => json(linkedProduct ? product : plain),
      'GET /api/v1/jobs': () => json([jobOf('j1', String(job.state), 'p1', String(job.title))]),
      'GET /api/v1/jobs/j1': () => json(job),
      ...extra,
    })
  }

  it('names the Mentor of the Job', async () => {
    open(jobView({ state: 'ACTIVE' }))
    renderAt('/san-pham/p1')
    expect(await screen.findByText('Người hướng dẫn: Trần Minh')).toBeInTheDocument()
  })

  it('says the Customer guides a Self-mentored Job', async () => {
    open(jobView({ state: 'ACTIVE', selfMentored: true, mentor: undefined }))
    renderAt('/san-pham/p1')
    expect(await screen.findByText('Bạn tự hướng dẫn công việc này.')).toBeInTheDocument()
    expect(screen.queryByText(/Người hướng dẫn:/)).toBeNull()
  })

  it('says the Customer guides a Self-mentored Job even though the Customer is stored as its Mentor', async () => {
    open(jobView({ state: 'ACTIVE', selfMentored: true, mentor: { displayName: 'Lan Nguyễn', githubLogin: 'lan-nguyen' } }))
    renderAt('/san-pham/p1')
    expect(await screen.findByText('Bạn tự hướng dẫn công việc này.')).toBeInTheDocument()
    expect(screen.queryByText(/Người hướng dẫn:/)).toBeNull()
  })

  it('shows no Mentor line while no Mentor is chosen', async () => {
    open(jobView({ state: 'OPEN', mentor: undefined }))
    renderAt('/san-pham/p1')
    await screen.findByRole('link', { name: 'Sửa lỗi đặt bàn trùng giờ' })
    expect(screen.queryByText(/Người hướng dẫn/)).toBeNull()
    expect(screen.queryByText('Bạn tự hướng dẫn công việc này.')).toBeNull()
    expect(screen.queryByRole('heading', { name: 'Đã bàn giao' })).toBeNull()
  })

  it('links "Tiếp nối từ" and "Được tiếp nối bởi" to the other Products, only when they exist', { timeout: 15_000 }, async () => {
    open(
      jobView({
        continuesFrom: { jobId: 'j0', title: 'Đánh giá ban đầu', state: 'CLOSED', productId: 'p0', productName: 'Sổ đặt bàn bản đầu' },
        continuedBy: [
          { jobId: 'j2', title: 'Thêm thanh toán', state: 'DRAFT', productId: 'p2', productName: 'Sổ đặt bàn tiếp nối' },
          { jobId: 'j3', title: 'Thêm báo cáo', state: 'OPEN', productId: 'p3', productName: 'Sổ đặt bàn báo cáo' },
        ],
      }),
      { 'GET /api/v1/boards/j1/progress': () => json(progress([])), 'GET /api/v1/boards/j1/handovers': () => json(handovers([])) },
    )
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Tiếp nối từ:')).toBeInTheDocument()
    const from = screen.getByRole('link', { name: 'Sổ đặt bàn bản đầu' })
    expect(from).toHaveAttribute('href', '/san-pham/p0')
    expect(screen.getByText('Đánh giá ban đầu')).toBeInTheDocument()
    expect(screen.getByText('Được tiếp nối bởi:')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Sổ đặt bàn tiếp nối' })).toHaveAttribute('href', '/san-pham/p2')
    expect(screen.getByRole('link', { name: 'Sổ đặt bàn báo cáo' })).toHaveAttribute('href', '/san-pham/p3')
  })

  it('shows neither continuation label for a Job with no neighbours', async () => {
    open(jobView({ state: 'ACTIVE' }))
    renderAt('/san-pham/p1')
    await screen.findByText('Người hướng dẫn: Trần Minh')
    expect(screen.queryByText('Tiếp nối từ:')).toBeNull()
    expect(screen.queryByText('Được tiếp nối bởi:')).toBeNull()
  })

  it('offers "Đăng công việc tiếp nối" only on a Closed Job, to CUS-6 with the Job', { timeout: 15_000 }, async () => {
    open(jobView({ state: 'CLOSED' }), { 'GET /api/v1/boards/j1/progress': () => json(progress([])), 'GET /api/v1/boards/j1/handovers': () => json(handovers([])) })
    renderAt('/san-pham/p1')
    const followUp = await screen.findByRole('link', { name: 'Đăng công việc tiếp nối' })
    expect(followUp).toHaveAttribute('href', '/cong-viec/moi?tiep-noi=j1')
    // The hint is tied to the link, and says the earlier repository is offered for linking.
    expect(followUp).toHaveAccessibleDescription(/repo đó được gợi ý để bạn liên kết/)
  })

  it.each(['DRAFT', 'OPEN', 'ACTIVE', 'CLOSING', 'CANCELLED'])('offers no follow-up on a Job in %s', { timeout: 15_000 }, async (state) => {
    open(jobView({ state }), { 'GET /api/v1/boards/j1/progress': () => json(progress([])), 'GET /api/v1/boards/j1/handovers': () => json(handovers([])) })
    renderAt('/san-pham/p1')
    await screen.findByRole('link', { name: 'Sửa lỗi đặt bàn trùng giờ' })
    await screen.findByText('Người hướng dẫn: Trần Minh')
    expect(screen.queryByRole('link', { name: 'Đăng công việc tiếp nối' })).toBeNull()
  })

  it('lists the files and links an accepted Milestone delivered, with its Delivery Report, and no objects for one not accepted (no repository)', { timeout: 15_000 }, async () => {
    open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['FILE', 'LINK']), milestone(2, 'FUNDED', ['FILE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED'), summary('h2', 2, 'SUBMITTED')])),
      'GET /api/v1/handovers/h1': () =>
        json(
          report({
            files: [
              { fileId: 'f1', fileName: 'huong-dan.pdf', size: 2048, available: true },
              { fileId: 'f2', fileName: 'ban-cu.zip', size: 4096, available: false },
            ],
            links: [
              { kind: 'DELIVERABLE', label: 'Bản chạy thử', url: 'https://so-dat-ban.lovable.app/demo', domain: 'so-dat-ban.lovable.app' },
              { kind: 'VIDEO', label: 'Video quay màn hình', url: 'https://video.example/quay', domain: 'video.example' },
            ],
          }),
        ),
    })
    renderAt('/san-pham/p1')

    const first = (await screen.findByRole('heading', { name: 'Giai đoạn 1 · Giao diện đặt bàn' })).closest('li') as HTMLElement
    expect(within(first).getByText('Đã nghiệm thu')).toBeInTheDocument()
    expect(await within(first).findByRole('link', { name: 'huong-dan.pdf' })).toHaveAttribute('href', '/api/v1/files/f1')
    expect(within(first).getByText('ban-cu.zip')).toBeInTheDocument()
    expect(within(first).queryByRole('link', { name: 'ban-cu.zip' })).toBeNull()
    expect(within(first).getByText('Không còn tải được.')).toBeInTheDocument()
    const link = within(first).getByRole('link', { name: /Bản chạy thử/ })
    expect(link).toHaveAttribute('href', 'https://so-dat-ban.lovable.app/demo')
    expect(link).toHaveAttribute('target', '_blank')
    expect(link).toHaveAttribute('rel', expect.stringContaining('noopener'))
    expect(within(first).getByText('(so-dat-ban.lovable.app)')).toBeInTheDocument()
    // N-11 under a link the team wrote (AD-35), as on the Delivery Report.
    expect(
      within(first).getByText('Trang này nằm ngoài nền tảng (so-dat-ban.lovable.app). Đừng nhập mật khẩu GitHub hoặc mật khẩu của nền tảng ở đó.'),
    ).toBeInTheDocument()
    // A link that supports the check is not something delivered: it stays on the report.
    expect(within(first).queryByRole('link', { name: /Video quay màn hình/ })).toBeNull()
    expect(within(first).getByRole('link', { name: 'Xem báo cáo bàn giao của giai đoạn 1' })).toHaveAttribute('href', '/cong-viec/j1/ban-giao/h1')
    // No code was asked of this Milestone, and the repository is not linked.
    expect(within(first).queryByText('Mã nguồn')).toBeNull()
    expect(screen.queryByRole('link', { name: /Mở repo nguồn/ })).toBeNull()

    const second = screen.getByRole('heading', { name: 'Giai đoạn 2 · Báo cáo cuối' }).closest('li') as HTMLElement
    expect(within(second).getByText('Đang làm')).toBeInTheDocument()
    expect(within(second).queryByRole('link')).toBeNull()
    expect(within(second).queryByText('Tệp')).toBeNull()
  })

  it('uses the latest handover of a Milestone: an accepted round 2 shows its objects, and the revision-requested round 1 is never read', { timeout: 15_000 }, async () => {
    const seen = open(jobView({ state: 'ACTIVE' }), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['FILE'])])),
      // Listed with the older round last, and round 2 created after round 1.
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h2', 1, 'ACCEPTED', 2), summary('h1', 1, 'REVISION_REQUESTED', 1)])),
      'GET /api/v1/handovers/h2': () =>
        json(report({ id: 'h2', files: [{ fileId: 'f2', fileName: 'ban-sua.pdf', size: 1024, available: true }] })),
    })
    renderAt('/san-pham/p1')

    const entry = (await screen.findByRole('heading', { name: 'Giai đoạn 1 · Giao diện đặt bàn' })).closest('li') as HTMLElement
    expect(within(entry).getByText('Đã nghiệm thu')).toBeInTheDocument()
    expect(await within(entry).findByRole('link', { name: 'ban-sua.pdf' })).toHaveAttribute('href', '/api/v1/files/f2')
    expect(within(entry).getByRole('link', { name: 'Xem báo cáo bàn giao của giai đoạn 1' })).toHaveAttribute('href', '/cong-viec/j1/ban-giao/h2')
    const paths = seen.map((request) => new URL(request.url, 'http://localhost').pathname)
    expect(paths).toContain('/api/v1/handovers/h2')
    expect(paths).not.toContain('/api/v1/handovers/h1')
  })

  it('compares the times of two handovers of one round as times, not as text', { timeout: 15_000 }, async () => {
    const seen = open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['FILE'])])),
      'GET /api/v1/boards/j1/handovers': () =>
        json(
          handovers([
            // 09:00+07:00 is 02:00Z: as text it sorts after 03:00Z, as a time it is the earlier one.
            { ...summary('h1', 1, 'ACCEPTED', 1), createdAt: '2026-11-02T09:00:00+07:00' },
            { ...summary('h2', 1, 'REVISION_REQUESTED', 1), createdAt: '2026-11-02T03:00:00Z' },
          ]),
        ),
      'GET /api/v1/handovers/h1': () => json(report()),
    })
    renderAt('/san-pham/p1')

    const entry = (await screen.findByRole('heading', { name: 'Giai đoạn 1 · Giao diện đặt bàn' })).closest('li') as HTMLElement
    // The handovers are read (the entry's placeholder is gone): the later one, not accepted, is the latest.
    await waitFor(() => expect(entry.querySelector('[class*="animate-pulse"]')).toBeNull())
    expect(seen.some((request) => request.url.includes('/api/v1/boards/j1/handovers'))).toBe(true)
    expect(seen.some((request) => request.url.includes('/api/v1/handovers/h1'))).toBe(false)
    expect(within(entry).queryByRole('link')).toBeNull()
  })

  it('shows nothing delivered when the latest round of a Milestone is not accepted', { timeout: 15_000 }, async () => {
    open(jobView({ state: 'ACTIVE' }), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'REVISION_REQUESTED', ['FILE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'REVISION_REQUESTED', 1), summary('h3', 1, 'SUBMITTED', 2)])),
    })
    renderAt('/san-pham/p1')

    const entry = (await screen.findByRole('heading', { name: 'Giai đoạn 1 · Giao diện đặt bàn' })).closest('li') as HTMLElement
    expect(within(entry).getByText('Đang sửa theo yêu cầu')).toBeInTheDocument()
    expect(within(entry).queryByRole('link')).toBeNull()
  })

  it('shows the branch the code went to, in the linked repository, with "Xem nhánh"', { timeout: 15_000 }, async () => {
    open(
      jobView(),
      {
        'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
        'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
        'GET /api/v1/handovers/h1': () => json(report()),
        'GET /api/v1/jobs/j1/final-merge': () => json(merged),
      },
      true,
    )
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Mã đã vào nhánh vibefix/sua-loi của repo quan-may/so-dat-ban.')).toBeInTheDocument()
    const branch = screen.getByRole('link', { name: /Xem nhánh/ })
    expect(branch).toHaveAttribute('href', 'https://github.com/quan-may/so-dat-ban/tree/vibefix/sua-loi')
    expect(branch).toHaveAttribute('target', '_blank')
    // Like every outside link, it shows its domain (and no N-11 line: vibefix built this link).
    expect(within(branch.closest('p') as HTMLElement).getByText('(github.com)')).toBeInTheDocument()
    expect(screen.queryByText(/Trang này nằm ngoài nền tảng/)).toBeNull()
    // The repository and its setup stay on the page.
    expect(screen.getByRole('link', { name: /Mở repo nguồn/ })).toBeInTheDocument()
  })

  it('shows the day the Customer confirmed downloading the code', { timeout: 15_000 }, async () => {
    open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
      'GET /api/v1/handovers/h1': () => json(report()),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...merged, outcome: 'SELF_DOWNLOAD', merge: undefined, receipt: { confirmedAt: '2026-11-20T03:00:00Z', confirmedBy: 'a1' } }),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Bạn đã xác nhận tải mã về ngày 20/11/2026.')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Xem nhánh/ })).toBeNull()
  })

  it.each([
    ['no closing choice and no receipt (404)', () => json({ status: 404, code: 'NOT_FOUND' }, 404)],
    ['an unconfirmed outcome', () => json({ ...merged, outcome: 'UNCONFIRMED', merge: undefined })],
  ])('says "Chưa xác nhận" for code with %s', { timeout: 15_000 }, async (_name, answer) => {
    open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
      'GET /api/v1/handovers/h1': () => json(report()),
      'GET /api/v1/jobs/j1/final-merge': answer,
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Chưa xác nhận')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Xem nhánh/ })).toBeNull()
    expect(screen.queryByText(/Bạn đã xác nhận tải mã/)).toBeNull()
  })

  it('says the code is handed over when an Active Job ends, and never reads the Final Merge', { timeout: 15_000 }, async () => {
    const seen = open(jobView({ state: 'ACTIVE' }), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
      'GET /api/v1/handovers/h1': () => json(report()),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Mã được bàn giao khi công việc kết thúc.')).toBeInTheDocument()
    expect(screen.getByText('Mã nguồn')).toBeInTheDocument()
    expect(screen.queryByText('Chưa xác nhận')).toBeNull()
    expect(seen.some((request) => request.url.includes('/final-merge'))).toBe(false)
  })

  it('points a Closing Job to its page for choosing how to receive the code, and never reads the Final Merge', { timeout: 15_000 }, async () => {
    const seen = open(jobView({ state: 'CLOSING' }), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
      'GET /api/v1/handovers/h1': () => json(report()),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText(/Công việc đang kết thúc\. Bạn chọn cách nhận mã ngay trên trang của công việc\./)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Mở trang công việc' })).toHaveAttribute('href', '/cong-viec/j1')
    expect(screen.queryByText('Chưa xác nhận')).toBeNull()
    expect(seen.some((request) => request.url.includes('/final-merge'))).toBe(false)
  })

  it('reads the Final Merge once the Job is Closed, and says "Chưa xác nhận" once, with a different sentence after it', { timeout: 15_000 }, async () => {
    const seen = open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json(progress([milestone(1, 'ACCEPTED', ['CODE'])])),
      'GET /api/v1/boards/j1/handovers': () => json(handovers([summary('h1', 1, 'ACCEPTED')])),
      'GET /api/v1/handovers/h1': () => json(report()),
      'GET /api/v1/jobs/j1/final-merge': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByText('Chưa xác nhận')).toBeInTheDocument()
    expect(screen.getByText(/Công việc đã kết thúc mà chưa có xác nhận bạn đã nhận mã\./)).toBeInTheDocument()
    expect(screen.queryByText(/Bạn chưa xác nhận đã nhận mã/)).toBeNull()
    expect(seen.some((request) => request.url.includes('/final-merge'))).toBe(true)
  })

  it('keeps the rest of the page when the Milestones cannot be read, with a retry of its own', { timeout: 15_000 }, async () => {
    open(jobView(), {
      'GET /api/v1/boards/j1/progress': () => json({ status: 500, code: 'INTERNAL' }, 500),
    })
    renderAt('/san-pham/p1')

    expect(await screen.findByRole('heading', { name: 'Đã bàn giao' })).toBeInTheDocument()
    expect(await screen.findByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Sửa lỗi đặt bàn trùng giờ' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Xóa sản phẩm' })).toBeInTheDocument()
  })

  it('shows no "Đã bàn giao" for a Job that has not started', async () => {
    const seen = open(jobView({ state: 'OPEN' }))
    renderAt('/san-pham/p1')

    await screen.findByText('Người hướng dẫn: Trần Minh')
    expect(screen.queryByRole('heading', { name: 'Đã bàn giao' })).toBeNull()
    expect(seen.some((request) => request.url.includes('/progress'))).toBe(false)
  })
})
