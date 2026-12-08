import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, inEveryJob, json, signedInUser } from '@/test/fakeBackend'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const milestone = {
  id: 'm1',
  title: 'Sửa lỗi trùng giờ',
  priceVnd: 800000,
  dueOn: '2026-10-30',
  revisionRounds: 2,
  criteria: [{ id: 'm1-c1', statement: 'Mỗi bàn chỉ một khách.', checkSteps: '1. Mở trang.\n2. Đặt bàn.' }],
}

const repository = { githubId: 4001, fullName: 'lan-nguyen/so-dat-ban' }

const content = (named: boolean, overrides: object = {}) => ({
  scope: 'Sửa lỗi hai khách đặt trùng bàn.',
  priceVnd: 800000,
  codeJob: false,
  assessment: false,
  skills: [],
  milestones: [milestone],
  externalAccess: [],
  ...(named ? { repository } : {}),
  ...overrides,
})

const job = {
  id: 'j1',
  productId: 'p1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'AGREEMENT',
  title: 'Sửa lỗi đặt bàn',
  jobTypes: ['BUG_FIX'],
  skills: [],
  screenshots: [],
  wantedObjects: [],
  createdAt: '2026-10-12T03:00:00Z',
  updatedAt: '2026-10-18T03:00:00Z',
  version: 7,
  selfMentored: false,
  agreementShared: true,
  agreementConfirmed: false,
  canCancelSelection: false,
  mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' },
}

const shared = (named: boolean) => ({
  reworkDays: 5,
  versionNo: 1,
  sharedAt: '2026-10-20T09:20:00Z',
  versions: [{ versionNo: 1, sharedAt: '2026-10-20T09:20:00Z' }],
  crew: [],
  latestVersionNo: 1,
  agreementStartedAt: '2026-10-19T03:00:00Z',
  comments: [],
  changeRequested: false,
  content: content(named),
})

const refusal = (reason: string) =>
  new Response(JSON.stringify({ status: 422, code: 'GUARD_FAILED', reason }), {
    status: 422,
    headers: { 'Content-Type': 'application/problem+json' },
  })

const unlinkedProduct = { id: 'p1', name: 'Sổ đặt bàn Quán Mây', description: 'Đặt bàn.', tools: ['LOVABLE'], createdAt: '2026-10-16T03:00:00Z', jobs: 1 }

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('JOB-6 names the repository link (R82, Story 26.5)', () => {
  const customer = (agreement: () => Response, extra: Record<string, (request: Request) => Response | Promise<Response>> = {}) =>
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/products/p1': () => json(unlinkedProduct),
      'GET /api/v1/jobs/j1/agreement': agreement,
      ...extra,
    })

  it("shows the Customer 'Kho GitHub: owner/name' in the version they review", { timeout: 25_000 }, async () => {
    customer(() => json(shared(true)))
    renderAt('/cong-viec/j1/thoa-thuan')

    const line = await screen.findByRole('region', { name: 'Kho GitHub' })
    expect(line).toHaveTextContent('Kho GitHub: lan-nguyen/so-dat-ban')
  })

  it('says to the Customer that no repository is linked when the version names none', { timeout: 25_000 }, async () => {
    customer(() => json(shared(false)))
    renderAt('/cong-viec/j1/thoa-thuan')

    const line = await screen.findByRole('region', { name: 'Kho GitHub' })
    expect(line).toHaveTextContent('Kho GitHub: chưa liên kết')
  })

  it('tells the Customer plainly when approving answers DRAFT_CHANGED after a change of link', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    customer(() => json(shared(true)), {
      'POST /api/v1/jobs/j1/agreement/approve': () => refusal('DRAFT_CHANGED'),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    await user.click(await screen.findByRole('button', { name: 'Duyệt thỏa thuận' }))
    const dialog = await screen.findByRole('dialog', { name: 'Duyệt bản nháp 1?' })
    await user.click(within(dialog).getByRole('button', { name: 'Duyệt' }))

    expect(
      (
        await screen.findAllByText(
          'Liên kết repo GitHub của công việc vừa thay đổi nên bản này không còn đúng. Hãy chờ người hướng dẫn gửi lại thỏa thuận.',
        )
      ).length,
    ).toBeGreaterThan(0)
  })

  const mentorJob = {
    id: 'j1',
    title: 'Sửa lỗi đặt bàn',
    productName: 'Sổ đặt bàn Quán Mây',
    state: 'AGREEMENT',
    version: 9,
    jobTypes: ['BUG_FIX'],
    selectedAt: '2026-10-18T03:00:00Z',
    codeJob: false,
    commitEmailNoticeAcknowledged: true,
  }

  const draft = (named: boolean) => ({
    reworkDays: 5,
    revision: 4,
    state: 'AGREEMENT',
    codeAllowed: named,
    wantedObjects: [],
    selfMentored: false,
    versions: [{ versionNo: 1, sharedAt: '2026-10-20T09:20:00Z' }],
    problems: [],
    content: content(named),
    review: { latestVersionNo: 1, comments: [], approvedAt: '2026-10-20T11:00:00Z', draftMatchesShared: true },
  })

  const mentor = (extra: Record<string, (request: Request) => Response | Promise<Response>> = {}) =>
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/mentor/jobs/j1/agreement': () => json(draft(true)),
      'GET /api/v1/mentor/jobs/j1/crew': () => json({ crewVersion: 2, signedMember: false, members: [], waiting: 0 }),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/catalog': () => json({ categories: [] }),
      ...extra,
    })

  it("shows the Mentor's editor the repository the Agreement names, and that a change means sending it again", { timeout: 25_000 }, async () => {
    mentor()
    renderAt('/cong-viec/j1/thoa-thuan')

    const line = await screen.findByRole('region', { name: 'Kho GitHub' })
    expect(line).toHaveTextContent('Kho GitHub: lan-nguyen/so-dat-ban')
    expect(within(line).getByText('Khách hàng đổi liên kết thì bạn cần gửi lại thỏa thuận cho khách hàng.')).toBeInTheDocument()
  })

  it("links the Self-mentored Customer's editor to the Job page, where the link changes", { timeout: 25_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER_MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/mentor/jobs/j1/agreement': () => json({ ...draft(true), selfMentored: true }),
      'GET /api/v1/mentor/jobs/j1/crew': () => json({ crewVersion: 2, signedMember: false, members: [], waiting: 0 }),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/catalog': () => json({ categories: [] }),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const line = await screen.findByRole('region', { name: 'Kho GitHub' })
    expect(within(line).getByRole('link', { name: 'trang công việc' })).toHaveAttribute('href', '/cong-viec/j1')
    expect(line).toHaveTextContent('Đổi liên kết ở trang công việc. Bản nháp này nêu repo đang liên kết lúc bạn xác nhận.')
  })

  it('tells the Mentor to send the Agreement again when confirming answers DRAFT_CHANGED', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let asked = false
    mentor({
      'POST /api/v1/mentor/jobs/j1/agreement/confirm': () => {
        asked = true
        return refusal('DRAFT_CHANGED')
      },
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    await user.click(await screen.findByRole('button', { name: 'Xác nhận thỏa thuận' }))
    const dialog = await screen.findByRole('dialog')
    await user.click(within(dialog).getByRole('button', { name: 'Xác nhận thỏa thuận' }))

    await waitFor(() => expect(asked).toBe(true))
    expect(
      (
        await screen.findAllByText(
          'Thỏa thuận có thay đổi chưa gửi cho khách hàng, kể cả khi khách hàng đổi liên kết repo GitHub. Hãy gửi lại thỏa thuận, rồi chờ khách hàng duyệt.',
        )
      ).length,
    ).toBeGreaterThan(0)
  })

  it('shows the confirmed Agreement to the Mentor with the repository it names', { timeout: 25_000 }, async () => {
    mentor({
      'GET /api/v1/mentor/jobs/j1/agreement': () =>
        json({
          ...draft(true),
          confirmed: {
            versionNo: 1,
            draftVersionNo: 1,
            crew: [],
            liveAccessIds: [],
            freezeCommitted: false,
            approvedAt: '2026-10-20T11:00:00Z',
            confirmedAt: '2026-10-20T12:00:00Z',
            content: content(true),
          },
        }),
    })
    renderAt('/cong-viec/j1/thoa-thuan')

    const line = await screen.findByRole('region', { name: 'Kho GitHub' })
    expect(line).toHaveTextContent('Kho GitHub: lan-nguyen/so-dat-ban')
  })
})
