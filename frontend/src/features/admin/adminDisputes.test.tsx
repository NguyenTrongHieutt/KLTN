import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import type { Session } from '@/features/identity/api'
import { administratorAccount, fakeBackend, json } from '@/test/fakeBackend'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const minutes = (n: number) => new Date(Date.now() + n * 60_000).toISOString()

const administrator: Session = {
  status: 'SIGNED_IN',
  privacyNoticeVersion: '2.0',
  selfMentoredJobs: false,
  account: administratorAccount,
  administrator: {
    email: 'phuong@vibefix.vn',
    displayName: 'Hà Phương',
    idleExpiresAt: minutes(30),
    absoluteExpiresAt: minutes(480),
  },
}

afterEach(() => {
  vi.unstubAllGlobals()
})

const row = {
  id: 'd1',
  jobId: 'j1',
  jobTitle: 'Đánh giá sổ đặt bàn',
  openedBy: 'CUSTOMER',
  openedAt: '2026-10-20T03:00:00Z',
  status: 'OPEN',
  assigned: false,
  assignedToMe: false,
  executionStatus: null,
}

const detail = (overrides: object = {}) => ({
  id: 'd1',
  jobId: 'j1',
  jobTitle: 'Đánh giá sổ đặt bàn',
  openedBy: 'CUSTOMER',
  reason: 'Giai đoạn chưa đạt',
  concern: 'HELD_MILESTONE',
  openedAt: '2026-10-20T03:00:00Z',
  status: 'OPEN',
  assigned: false,
  assignedToMe: false,
  held: { milestoneId: 'm1', number: 1, title: 'Báo cáo', releasableVnd: 800000 },
  plannedRemains: true,
  decision: null,
  execution: null,
  statements: [],
  statementDueAt: '2026-10-25T03:00:00Z',
  decidable: true,
  evidenceReadable: false,
  evidenceSnapshot: null,
  ...overrides,
})

const overview = {
  failedOperations: { count: 0 },
  stalledEvents: { count: 0 },
  activeAdministrators: 2,
  disputes: { count: 1, oldestAt: '2026-10-20T03:00:00Z' },
}

describe('ADM-4 Dispute decisions (FR-54, UX-DR58)', () => {
  it('takes the Dispute and records a split decision through the step-up', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    let current = detail()
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([row]),
      'GET /api/v1/admin/disputes/d1': () => json(current),
      'POST /api/v1/admin/disputes/d1/take': () => {
        current = detail({ assigned: true, assignedToMe: true })
        return json(current)
      },
      'POST /api/v1/admin/disputes/d1/decision': async (request) => {
        sent.push(await request.json())
        current = detail({
          assigned: true,
          assignedToMe: true,
          status: 'DECIDED',
          decision: { releaseVnd: 500000, refundVnd: 300000, nextState: 'CANCEL', reasoning: 'Hai bên cùng có lỗi', decidedAt: '2026-10-21T03:00:00Z' },
          execution: { status: 'DONE', step: 4, failure: null },
        })
        return json(current)
      },
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findByText(/Giai đoạn 1: Báo cáo · đang giữ/)).toBeInTheDocument()
    expect(screen.getByText('Nhận xử lý để xem hồ sơ bằng chứng.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Nhận xử lý' }))
    await user.type(await screen.findByLabelText('Giải ngân cho nhóm thực hiện (VND)'), '500000')
    await user.type(screen.getByLabelText('Hoàn lại cho khách hàng (VND)'), '200000')
    expect(screen.getByText(/Chưa khớp số tiền đang giữ/)).toBeInTheDocument()
    await user.clear(screen.getByLabelText('Hoàn lại cho khách hàng (VND)'))
    await user.type(screen.getByLabelText('Hoàn lại cho khách hàng (VND)'), '300000')
    expect(screen.getByText(/Khớp số tiền đang giữ/)).toBeInTheDocument()
    await user.click(screen.getByRole('radio', { name: 'Hủy' }))
    await user.type(screen.getByLabelText('Lý do quyết định'), 'Hai bên cùng có lỗi')
    await user.click(screen.getByRole('button', { name: 'Xem lại và ghi quyết định' }))
    await user.click(screen.getByRole('button', { name: 'Ghi quyết định' }))
    const dialog = await screen.findByRole('dialog')
    await user.type(within(dialog).getByRole('textbox'), '123456')
    await user.click(within(dialog).getByRole('button', { name: 'Ghi quyết định' }))
    await waitFor(() =>
      expect(sent).toEqual([
        { releaseVnd: 500000, refundVnd: 300000, nextState: 'CANCEL', reasoning: 'Hai bên cùng có lỗi', stepUpCode: '123456' },
      ]),
    )
    expect(await screen.findByText(/Bước 4\/4 · Đã thực hiện xong/)).toBeInTheDocument()
  })

  it('says what the two amounts must make while one is empty, and flags one already too large', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ assigned: true, assignedToMe: true })),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    const release = await screen.findByLabelText('Giải ngân cho nhóm thực hiện (VND)')
    await user.type(release, '500000')
    expect(screen.getByText(/Tổng hai khoản phải bằng 800\.000\sVND đang giữ\./)).toBeInTheDocument()
    await user.clear(release)
    await user.type(release, '900000')
    expect(screen.queryByText(/Tổng hai khoản phải bằng/)).toBeNull()
    expect(screen.getByText(/Chưa khớp số tiền đang giữ/)).toBeInTheDocument()
  })

  it('shows the assignee the Evidence Package, one audited tab at a time', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ assigned: true, assignedToMe: true, evidenceReadable: true })),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () =>
        json([
          {
            versionNo: 1,
            approvedAt: '2026-10-01T03:00:00Z',
            confirmedAt: '2026-10-01T05:00:00Z',
            scope: 'Đánh giá sổ đặt bàn',
            priceVnd: 800000,
            milestones: [
              {
                milestoneId: 'm1',
                number: 1,
                title: 'Báo cáo',
                priceVnd: 800000,
                dueOn: '2026-11-20',
                dueInForce: '2026-11-27',
                objects: ['CODE'],
                criteria: [{ criterionId: 'c1', number: 1, statement: 'Báo cáo nêu đủ lỗi', checkSteps: 'Đọc' }],
              },
            ],
          },
        ]),
      'GET /api/v1/admin/disputes/d1/evidence/payments': () =>
        json([
          {
            milestoneId: 'm1',
            number: 1,
            title: 'Báo cáo',
            moneyIn: [{ type: 'FUND', bucket: 'MILESTONE', amountVnd: 800000, at: '2026-10-02T03:00:00Z' }],
            refunds: [],
            releasedTotalVnd: 0,
            releasableVnd: 800000,
          },
        ]),
      'GET /api/v1/jobs/j1/chat/messages': () =>
        json({
          items: [
            {
              id: 'x1',
              author: 'Đỗ Mạnh Hùng',
              mine: false,
              body: 'Bản sửa đã gửi hôm qua: https://so-dat-ban.vercel.app/ban-sua',
              sentAt: '2026-10-19T03:00:00Z',
            },
          ],
          hasOlder: false,
        }),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findByText('Mỗi lần xem hồ sơ được ghi vào nhật ký hệ thống.')).toBeInTheDocument()
    expect(await screen.findByText('Báo cáo nêu đủ lỗi')).toBeInTheDocument()
    // FR-87, AD-48: the agreed date, and the date in force a rework or late funding moved the Milestone to.
    expect(screen.getByText('Hạn theo thỏa thuận 20/11 · hạn đang có hiệu lực 27/11')).toBeInTheDocument()
    expect(screen.getByText('Bàn giao: Mã nguồn')).toBeInTheDocument()
    expect(screen.getAllByRole('tab')).toHaveLength(7)
    expect(seen.some((request) => request.url.includes('/evidence/payments'))).toBe(false)
    await user.click(screen.getByRole('tab', { name: 'Thanh toán' }))
    expect(await screen.findByText(/Đã giải ngân/)).toBeInTheDocument()
    expect(screen.getByText(/Nạp tiền Giai đoạn/)).toBeInTheDocument()
    await user.click(screen.getByRole('tab', { name: 'Trò chuyện' }))
    const fix = await screen.findByRole('link', { name: 'https://so-dat-ban.vercel.app/ban-sua' })
    expect(fix).toHaveAttribute('href', 'https://so-dat-ban.vercel.app/ban-sua')
    expect(fix).toHaveAttribute('target', '_blank')
    expect(fix).toHaveAttribute('rel', 'noopener noreferrer')
    expect(screen.getByText('(so-dat-ban.vercel.app)')).toBeInTheDocument()
    expect(screen.getByText(/^Bản sửa đã gửi hôm qua:/)).toBeInTheDocument()
    expect(seen.some((request) => request.url.includes('crew-chat'))).toBe(false)
  })

  it('reads the older messages of the Job Chat a page at a time', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const message = (id: string, body: string) => ({ id, author: 'Đỗ Mạnh Hùng', mine: false, body, sentAt: '2026-10-19T03:00:00Z' })
    const seen = fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ assigned: true, assignedToMe: true, evidenceReadable: true })),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () => json([]),
      'GET /api/v1/jobs/j1/chat/messages': (request) =>
        json(
          new URL(request.url, 'http://localhost').searchParams.get('before') === 'x51'
            ? { items: [message('x1', 'Tin đầu tiên')], hasOlder: false }
            : { items: [message('x51', 'Tin mới nhất')], hasOlder: true },
        ),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    await user.click(await screen.findByRole('tab', { name: 'Trò chuyện' }))
    await user.click(await screen.findByRole('button', { name: 'Xem tin cũ hơn' }))
    const older = await screen.findByText('Tin đầu tiên')
    // The older page stands above the newer one, and there is nothing further back to ask for.
    expect(older.compareDocumentPosition(screen.getByText('Tin mới nhất')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Xem tin cũ hơn' })).toBeNull()
    expect(seen.filter((request) => request.url.includes('/jobs/j1/chat/messages'))).toHaveLength(2)
  })

  it('shows each handover with its criteria, preview or reason, links and images (Story 24.3b)', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const criterion = {
      criterionId: 'c1',
      number: 1,
      statement: 'Hai khách không đặt trùng bàn',
      reportedMet: true,
      reportNote: 'Đã kiểm tra trên điện thoại',
      customerMet: false,
      customerComment: 'Vẫn đặt trùng bàn',
    }
    const seen = fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ assigned: true, assignedToMe: true, evidenceReadable: true })),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () => json([]),
      'GET /api/v1/admin/disputes/d1/evidence/criteria': () =>
        json([
          {
            handoverId: 'h1',
            milestoneNumber: 1,
            milestoneTitle: 'Báo cáo',
            round: 1,
            status: 'REVISION_REQUESTED',
            submittedAt: '2026-10-18T03:00:00Z',
            decidedAt: '2026-10-19T03:00:00Z',
            daysLate: 2,
            auto: false,
            criteria: [criterion],
            preview: { url: 'https://so-dat-ban.vercel.app/dat-ban', domain: 'so-dat-ban.vercel.app' },
            files: [
              { fileId: 'd1', fileName: 'ban-giao.zip', size: 4096 },
              { fileId: 'd2', fileName: 'anh-sản-phẩm.png', size: 1024 },
            ],
            images: [
              { fileId: 'f1', fileName: 'man-hinh-dat-ban.png', size: 2048 },
              { fileId: 'f2', fileName: 'man-hinh-lich.png', size: 4096 },
            ],
            links: [
              {
                kind: 'DOCUMENT',
                label: 'Ghi chú phát hành',
                url: 'https://docs.google.com/document/d/ghi-chu',
                domain: 'docs.google.com',
              },
              { kind: 'VIDEO', label: 'Video thao tác', url: 'https://www.loom.com/share/dat-ban', domain: 'www.loom.com' },
              {
                kind: 'DELIVERABLE',
                label: 'Bản thiết kế',
                url: 'https://www.figma.com/file/thiet-ke',
                domain: 'www.figma.com',
              },
            ],
          },
          {
            handoverId: 'h2',
            milestoneNumber: 1,
            milestoneTitle: 'Báo cáo',
            round: 2,
            status: 'SUBMITTED',
            submittedAt: '2026-10-20T03:00:00Z',
            auto: false,
            criteria: [{ ...criterion, customerMet: undefined, customerComment: undefined }],
            noPreviewReason: 'Ứng dụng chỉ chạy trên máy của quán',
            images: [],
            files: [],
            links: [{ kind: 'VIDEO', label: 'Video quay màn hình', url: 'https://youtu.be/quay', domain: 'youtu.be' }],
          },
          {
            handoverId: 'h3',
            milestoneNumber: 2,
            milestoneTitle: 'Bản sửa',
            round: 1,
            status: 'ACCEPTED',
            submittedAt: '2026-10-21T03:00:00Z',
            decidedAt: '2026-10-28T03:00:00Z',
            auto: true,
            criteria: [{ ...criterion, customerMet: undefined, customerComment: undefined }],
            images: [],
            files: [],
            links: [],
          },
        ]),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    await user.click(await screen.findByRole('tab', { name: 'Tiêu chí trong báo cáo bàn giao' }))
    const first = (await screen.findByText('Giai đoạn 1: Báo cáo · lần 1')).closest('li') as HTMLElement
    const second = screen.getByText('Giai đoạn 1: Báo cáo · lần 2').closest('li') as HTMLElement
    expect(within(first).getByText(/Đã kiểm tra trên điện thoại/)).toBeInTheDocument()
    expect(within(first).getByText(/Vẫn đặt trùng bàn/)).toBeInTheDocument()
    expect(within(first).getByRole('link', { name: 'Mở preview' })).toHaveAttribute(
      'href',
      'https://so-dat-ban.vercel.app/dat-ban',
    )
    for (const [name, url] of [
      ['Ghi chú phát hành', 'https://docs.google.com/document/d/ghi-chu'],
      ['Video thao tác', 'https://www.loom.com/share/dat-ban'],
      ['Mở preview', 'https://so-dat-ban.vercel.app/dat-ban'],
    ]) {
      const link = within(first).getByRole('link', { name })
      expect(link).toHaveAttribute('href', url)
      expect(link).toHaveAttribute('target', '_blank')
      expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    }
    expect(within(first).getByText('Tài liệu')).toBeInTheDocument()
    expect(within(first).getByText('Bản ghi / video')).toBeInTheDocument()
    expect(within(first).getByText('(docs.google.com)')).toBeInTheDocument()
    expect(within(first).getByText('(www.loom.com)')).toBeInTheDocument()
    expect(within(first).getAllByText(/Trang này nằm ngoài nền tảng/)).toHaveLength(4)
    const image = within(first).getByRole('img', { name: 'man-hinh-dat-ban.png' })
    expect(image).toHaveAttribute('src', '/api/v1/files/f1')
    expect(image.closest('a')).toHaveAttribute('href', '/api/v1/files/f1')
    expect(image.closest('a')).toHaveAttribute('rel', 'noopener noreferrer')
    expect(within(first).getAllByRole('img')).toHaveLength(2)
    // Story 26.4: a deliverable link carries its kind, and the handover's files are downloads, never images.
    expect(within(first).getByText('Sản phẩm bàn giao')).toBeInTheDocument()
    expect(within(first).getByRole('link', { name: 'Bản thiết kế' })).toHaveAttribute('href', 'https://www.figma.com/file/thiet-ke')
    const zip = within(first).getByRole('link', { name: 'ban-giao.zip' })
    expect(zip).toHaveAttribute('href', '/api/v1/files/d1')
    expect(zip).toHaveAttribute('download', 'ban-giao.zip')
    expect(zip).not.toHaveAttribute('target')
    expect(within(first).getByRole('link', { name: 'anh-sản-phẩm.png' })).toHaveAttribute('href', '/api/v1/files/d2')
    expect(within(first).getByText('Nền tảng không quét các tệp bàn giao.')).toBeInTheDocument()
    expect(within(second).queryByText('Tệp bàn giao')).toBeNull()

    expect(within(second).getByText('Ứng dụng chỉ chạy trên máy của quán')).toBeInTheDocument()
    expect(within(second).queryByRole('link', { name: 'Mở preview' })).toBeNull()
    expect(within(second).getByRole('link', { name: 'Video quay màn hình' })).toHaveAttribute('href', 'https://youtu.be/quay')
    expect(within(second).queryByRole('img')).toBeNull()
    expect(within(second).queryByText(/quyết định lúc/)).toBeNull()
    // FR-87: the handover's days late sit between when it came and when it was decided.
    expect(within(first).getByText(/Yêu cầu sửa · .* · bàn giao trễ 2 ngày · quyết định lúc /)).toBeInTheDocument()
    expect(within(second).queryByText(/bàn giao trễ/)).toBeNull()

    // A round the System accepted when the check period ran out says so beside its unchecked criteria.
    const auto = screen.getByText('Giai đoạn 2: Bản sửa · lần 1').closest('li') as HTMLElement
    expect(within(auto).getByText(/^Tự động chấp nhận khi hết hạn kiểm tra · .* · quyết định lúc /)).toBeInTheDocument()
    expect(within(auto).queryByText(/Đã chấp nhận/)).toBeNull()
    expect(within(auto).getByText('Chưa kiểm tra')).toBeInTheDocument()
    expect(seen.some((request) => request.url.includes('/evidence/criteria'))).toBe(true)
  })

  it('names each Source App drift in the Evidence Package drift tab (Story 23.5b)', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const drift = (id: string, kind: string, fullName: string | null) => ({
      id,
      kind,
      headSha: null,
      fullName,
      commits: [],
      detectedAt: '2026-10-22T03:00:00Z',
      reconfirmedAt: null,
    })
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ assigned: true, assignedToMe: true, evidenceReadable: true })),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () => json([]),
      'GET /api/v1/admin/disputes/d1/evidence/drift': () =>
        json([
          drift('w1', 'GONE', 'lan/so-dat-ban'),
          drift('w2', 'APP_UNINSTALLED', 'lan/so-dat-ban'),
          drift('w3', 'WORKFLOW_CHANGED', 'lan/so-dat-ban'),
        ]),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    await user.click(await screen.findByRole('tab', { name: 'Cảnh báo thay đổi' }))
    expect(
      await screen.findByText(
        'Ứng dụng GitHub của nền tảng không còn đến được repo nguồn lan/so-dat-ban: repo bị xóa hoặc chuyển đi, hoặc danh sách repo của ứng dụng đã đổi',
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('Ứng dụng GitHub của nền tảng trên repo nguồn bị gỡ, bị tạm ngưng hoặc thiếu quyền')).toBeInTheDocument()
    expect(screen.getByText('File workflow vibefix.yml trong repo nguồn bị xóa hoặc sửa')).toBeInTheDocument()
    expect(screen.queryByText(/screen\.admin\.disputes\.evidence\.drift/)).toBeNull()
  })

  it('shows any Administrator what a decided Dispute was decided on', { timeout: 20_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, status: 'DECIDED', executionStatus: 'DONE' }]),
      'GET /api/v1/admin/disputes/d1': () =>
        json(
          detail({
            status: 'DECIDED',
            assigned: true,
            decision: { releaseVnd: 500000, refundVnd: 300000, nextState: 'END', reasoning: 'Lý do', decidedAt: '2026-10-21T03:00:00Z' },
            execution: { status: 'DONE', step: 4, failure: null },
            evidenceSnapshot: {
              takenAt: '2026-10-21T03:00:00Z',
              agreementVersions: [1, 2],
              reports: [
                {
                  handoverId: 'h1',
                  milestoneNumber: 1,
                  round: 1,
                  status: 'REVISION_REQUESTED',
                  criteria: 3,
                  reportedMet: 3,
                  checkedMet: 1,
                  images: 2,
                  links: 1,
                },
              ],
              jobChat: { messageCount: 14, lastMessageId: 'x14', lastSentAt: '2026-10-20T03:00:00Z' },
              payments: [
                { milestoneId: 'm1', number: 1, moneyInVnd: 800000, refundsVnd: 0, releasedTotalVnd: 0, releasableVnd: 800000 },
              ],
              driftWarnings: [],
              statements: [{ side: 'MENTOR', submittedAt: '2026-10-20T05:00:00Z' }],
            },
          }),
        ),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findByRole('heading', { name: 'Bằng chứng khi quyết định' })).toBeInTheDocument()
    expect(screen.getByText('Thỏa thuận: phiên bản 1, 2')).toBeInTheDocument()
    expect(screen.getByText(/Trò chuyện: 14 tin nhắn/)).toBeInTheDocument()
    expect(screen.getByText(/khách hàng xác nhận đạt 1\/3 · 2 hình ảnh, 1 liên kết/)).toBeInTheDocument()
    expect(screen.getByText(/Hồ sơ bằng chứng chỉ mở cho quản trị viên nhận xử lý/)).toBeInTheDocument()
  })

  it('retries a failed execution', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let retried = false
    const failed = {
      assigned: true,
      assignedToMe: true,
      decision: { releaseVnd: 500000, refundVnd: 300000, nextState: 'END', reasoning: 'Lý do', decidedAt: '2026-10-21T03:00:00Z' },
      execution: { status: 'EXECUTION_FAILED', step: 1, failure: 'IllegalStateException: refund' },
    }
    let current = detail(failed)
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, executionStatus: 'EXECUTION_FAILED' }]),
      'GET /api/v1/admin/disputes/d1': () => json(current),
      'POST /api/v1/admin/disputes/d1/retry': () => {
        retried = true
        current = detail({ ...failed, status: 'DECIDED', execution: { status: 'DONE', step: 4, failure: null } })
        return json(current)
      },
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findByText(/Lỗi: IllegalStateException: refund/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Thử lại' }))
    await waitFor(() => expect(retried).toBe(true))
    expect(await screen.findByText(/Đã thực hiện xong/)).toBeInTheDocument()
  })
})

describe('ADM-4 Dispute decisions on a Milestone nobody worked on (Story 25.6)', () => {
  const refundOnly = (overrides: object = {}) =>
    detail({
      assigned: true,
      assignedToMe: true,
      held: { milestoneId: 'm1', number: 1, title: 'Báo cáo', releasableVnd: 800000, refundOnly: true },
      ...overrides,
    })

  it('says nothing can be released, fixes the amounts, and sends a refund of all that is held', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(refundOnly()),
      'POST /api/v1/admin/disputes/d1/decision': async (request) => {
        sent.push(await request.json())
        return json(
          refundOnly({
            status: 'DECIDED',
            decision: {
              releaseVnd: 0,
              refundVnd: 800000,
              nextState: 'CONTINUE',
              reasoning: 'Không có thành viên',
              decidedAt: '2026-10-21T03:00:00Z',
            },
            execution: { status: 'DONE', step: 4, failure: null },
          }),
        )
      },
    })
    renderAt('/quan-tri/tranh-chap/d1')

    const reason = await screen.findByText(
      'Giai đoạn này không có thành viên nào được chia tiền, nên chỉ có thể hoàn tiền cho khách hàng.',
    )
    const release = screen.getByLabelText('Giải ngân cho nhóm thực hiện (VND)')
    const refund = screen.getByLabelText('Hoàn lại cho khách hàng (VND)')
    // Above the amounts, and the amounts are the only ones that can be sent.
    expect(reason.compareDocumentPosition(release) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(release).toHaveValue('0')
    expect(release).toHaveAttribute('readonly')
    expect(release).toHaveAccessibleDescription(/chỉ có thể hoàn tiền cho khách hàng/)
    expect(refund).toHaveValue('800000')
    expect(refund).toHaveAttribute('readonly')
    expect(screen.getByText(/Khớp số tiền đang giữ/)).toBeInTheDocument()

    await user.type(screen.getByLabelText('Lý do quyết định'), 'Không có thành viên')
    await user.click(screen.getByRole('button', { name: 'Xem lại và ghi quyết định' }))
    await user.click(screen.getByRole('button', { name: 'Ghi quyết định' }))
    const dialog = await screen.findByRole('dialog')
    await user.type(within(dialog).getByRole('textbox'), '123456')
    await user.click(within(dialog).getByRole('button', { name: 'Ghi quyết định' }))

    await waitFor(() =>
      expect(sent).toEqual([
        {
          releaseVnd: 0,
          refundVnd: 800000,
          nextState: 'CONTINUE',
          reasoning: 'Không có thành viên',
          stepUpCode: '123456',
        },
      ]),
    )
  })

  it('says why when the server refuses a release, and closes the step-up', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(refundOnly()),
      'POST /api/v1/admin/disputes/d1/decision': () =>
        json({ status: 400, code: 'VALIDATION', reason: 'NO_SPLIT_PARTY' }, 400),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    await user.type(await screen.findByLabelText('Lý do quyết định'), 'Không có thành viên')
    await user.click(screen.getByRole('button', { name: 'Xem lại và ghi quyết định' }))
    await user.click(screen.getByRole('button', { name: 'Ghi quyết định' }))
    const dialog = await screen.findByRole('dialog')
    await user.type(within(dialog).getByRole('textbox'), '123456')
    await user.click(within(dialog).getByRole('button', { name: 'Ghi quyết định' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Giai đoạn này không có bên nhận tiền, nên chỉ có thể hoàn tiền.',
    )
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  })

  it('leaves the amounts to the Administrator when something can be released', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () =>
        json(
          detail({
            assigned: true,
            assignedToMe: true,
            held: { milestoneId: 'm1', number: 1, title: 'Báo cáo', releasableVnd: 800000, refundOnly: false },
          }),
        ),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    const release = await screen.findByLabelText('Giải ngân cho nhóm thực hiện (VND)')
    expect(release).toHaveValue('')
    expect(release).not.toHaveAttribute('readonly')
    expect(screen.queryByText(/chỉ có thể hoàn tiền cho khách hàng/)).toBeNull()
  })
})

describe('ADM-4 Disputes of a Self-mentored Job (Story 25.7c)', () => {
  const selfMentored = (overrides: object = {}) =>
    detail({
      assigned: true,
      assignedToMe: true,
      evidenceReadable: true,
      selfMentored: true,
      crewSide: 3,
      openedBy: 'CREW',
      statements: [{ side: 'CUSTOMER', text: 'Giai đoạn chưa chạy được.', submittedAt: '2026-10-21T03:00:00Z' }],
      ...overrides,
    })

  it('says the sides are the Customer and the Crew, and how many members the Crew side holds', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, openedBy: 'CREW', assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () =>
        json(
          selfMentored({
            statements: [
              { side: 'CUSTOMER', text: 'Giai đoạn chưa chạy được.', submittedAt: '2026-10-21T03:00:00Z' },
              { side: 'CREW', text: 'Chúng tôi đã sửa đúng thỏa thuận.', submittedAt: '2026-10-22T03:00:00Z' },
            ],
          }),
        ),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(
      await screen.findByText(/hai bên của tranh chấp là khách hàng và nhóm thực hiện, bên nhóm có 3 thành viên/),
    ).toBeInTheDocument()
    expect(screen.getByText(/Hồ sơ bằng chứng có Trao đổi nhóm thay cho Trò chuyện/)).toBeInTheDocument()
    expect(screen.getByText(/^Nhóm thực hiện mở · .* · Giai đoạn đang giữ tiền$/)).toBeInTheDocument()
    expect(screen.getByText(/Nhóm thực hiện trình bày lúc/)).toBeInTheDocument()
    expect(screen.getByText(/Khách hàng trình bày lúc/)).toBeInTheDocument()
    // The list names who opened it too.
    expect(screen.getAllByText(/^Nhóm thực hiện mở · /).length).toBeGreaterThanOrEqual(2)
  })

  it('says nothing of a Crew side in a normal Job\'s Dispute', { timeout: 30_000 }, async () => {
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([row]),
      'GET /api/v1/admin/disputes/d1': () => json(detail({ selfMentored: false, crewSide: 0 })),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findByText(/Giai đoạn 1: Báo cáo · đang giữ/)).toBeInTheDocument()
    expect(screen.queryByText(/bên nhóm có/)).toBeNull()
  })

  it('reads the Crew Chat in place of the Job Chat', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(selfMentored()),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () => json([]),
      'GET /api/v1/boards/j1/crew-chat/messages': () =>
        json({
          items: [
            { id: 'y1', author: 'Lê Minh', mine: false, body: 'Em đã đẩy bản sửa lên rồi anh.', sentAt: '2026-10-19T03:00:00Z' },
          ],
          hasOlder: false,
        }),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    expect(await screen.findAllByRole('tab')).toHaveLength(7)
    expect(screen.queryByRole('tab', { name: 'Trò chuyện' })).toBeNull()
    expect(seen.some((request) => request.url.includes('crew-chat'))).toBe(false)
    await user.click(screen.getByRole('tab', { name: 'Trao đổi nhóm' }))
    expect(await screen.findByText('Em đã đẩy bản sửa lên rồi anh.')).toBeInTheDocument()
    expect(screen.getByText(/Công việc tự hướng dẫn không có Trò chuyện/)).toBeInTheDocument()
    expect(seen.some((request) => request.url.includes('/jobs/j1/chat/messages'))).toBe(false)
  })

  it('names the member who handed over, and marks a handover the Customer returned with the reason', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const criterion = {
      criterionId: 'c1',
      number: 1,
      statement: 'Hai khách không đặt trùng bàn',
      reportedMet: true,
    }
    const report = (handoverId: string, round: number, overrides: object = {}) => ({
      handoverId,
      milestoneNumber: 1,
      milestoneTitle: 'Báo cáo',
      round,
      status: 'SUBMITTED',
      submittedAt: '2026-10-18T03:00:00Z',
      auto: false,
      criteria: [criterion],
      images: [],
      files: [],
      links: [],
      returned: false,
      ...overrides,
    })
    fakeBackend(administrator, {
      'GET /api/v1/admin/overview': () => json(overview),
      'GET /api/v1/admin/disputes': () => json([{ ...row, assigned: true, assignedToMe: true }]),
      'GET /api/v1/admin/disputes/d1': () => json(selfMentored()),
      'GET /api/v1/admin/disputes/d1/evidence/agreement': () => json([]),
      'GET /api/v1/admin/disputes/d1/evidence/criteria': () =>
        json([
          report('h1', 1, { handedOverByName: 'Lê Minh', returned: true, returnReason: 'Thiếu ảnh chụp màn hình' }),
          report('h2', 2, { handedOverByName: 'Trần Hoa' }),
        ]),
    })
    renderAt('/quan-tri/tranh-chap/d1')

    await user.click(await screen.findByRole('tab', { name: 'Tiêu chí trong báo cáo bàn giao' }))
    const first = (await screen.findByText('Giai đoạn 1: Báo cáo · lần 1')).closest('li') as HTMLElement
    const second = screen.getByText('Giai đoạn 1: Báo cáo · lần 2').closest('li') as HTMLElement
    expect(within(first).getByText('Người bàn giao: Lê Minh')).toBeInTheDocument()
    expect(within(first).getByText('Khách hàng đã trả lại')).toBeInTheDocument()
    expect(within(first).getByText('Lý do trả lại: Thiếu ảnh chụp màn hình')).toBeInTheDocument()
    expect(within(first).getByText('Thành viên báo cáo')).toBeInTheDocument()
    expect(within(second).getByText('Người bàn giao: Trần Hoa')).toBeInTheDocument()
    expect(within(second).queryByText('Khách hàng đã trả lại')).toBeNull()
  })
})
