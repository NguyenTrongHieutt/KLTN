import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { Toaster } from '@/components/Toaster'
import messages from '@/i18n/vi.json'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { SetupTracker } from './SetupTracker'

const HEAD = 'e4f5a6b7c8d9e0f1a2b3c4d5e6f7a8b9c0d1e2f3'
const MOVED = 'f00ba12345678901234567890123456789012345'
const SOURCE_URL = 'https://github.com/lan-nguyen/so-dat-ban'

/** 07:05 UTC: 14:05 on 13/11 in Vietnam. */
const READ_AT = '2026-11-13T07:05:00Z'

const KEYS = ['CHECK', 'CONFIRM', 'REPOSITORIES', 'COPY', 'INVITE', 'VERIFY']

/**
 * R6 (Stories 23.11a, 23.11b): an Assessment Job's Setup makes one read-only copy and ends at the read invitations to
 * it, with no Verify.
 */
const ASSESSMENT_KEYS = ['CHECK', 'CONFIRM', 'REPOSITORIES', 'COPY', 'INVITE']

/** The steps' states in order, the rest pending. */
const steps = (...states: string[]) => KEYS.map((key, index) => ({ key, state: states[index] ?? 'PENDING' }))

const assessmentSteps = (...states: string[]) =>
  ASSESSMENT_KEYS.map((key, index) => ({ key, state: states[index] ?? 'PENDING' }))

/** The Setup as the Customer reads it, unless `extra` names another viewer. */
const setup = (status: string, states: string[], extra: Record<string, unknown> = {}) => ({
  jobId: 'j1',
  jobState: 'STARTING',
  viewer: 'CUSTOMER',
  assessment: false,
  productId: 'p1',
  sourceFullName: 'lan-nguyen/so-dat-ban',
  defaultBranch: 'main',
  sourceUrl: SOURCE_URL,
  status,
  steps: steps(...states),
  canRetry: false,
  people: [],
  ...extra,
})

/** An Assessment Job's Setup: the same four first steps, one private read-only repository, then the read invitations. */
const assessment = (status: string, states: string[], extra: Record<string, unknown> = {}) =>
  setup(status, states, { assessment: true, steps: assessmentSteps(...states), ...extra })

/** Waiting for the Customer at the head read: the check done, the confirmation current. */
const confirming = (extra: Record<string, unknown> = {}) =>
  setup('CONFIRMING', ['DONE', 'CURRENT'], { head: { sha: HEAD, readAt: READ_AT }, ...extra })

/** Copying the confirmed head on the Customer's Actions. */
const copying = (run: Record<string, unknown>, extra: Record<string, unknown> = {}) =>
  setup('RUNNING', ['DONE', 'DONE', 'DONE', 'CURRENT'], {
    head: { sha: HEAD, readAt: READ_AT },
    confirmation: { sha: HEAD, confirmedAt: READ_AT },
    run,
    ...extra,
  })

/** Blocked at the copy: the run's own reason. */
const copyBlocked = (reason: string, extra: Record<string, unknown> = {}) =>
  copying(
    { state: 'COMPLETED', conclusion: 'failure' },
    { status: 'BLOCKED', blockedReason: reason, ...extra, steps: steps('DONE', 'DONE', 'DONE', 'BLOCKED') },
  )

const mentor = { viewer: 'MENTOR' }

function renderTracker(required = false) {
  render(
    <MemoryRouter>
      <QueryClientProvider client={createQueryClient()}>
        <Toaster>
          <SetupTracker jobId="j1" required={required} />
        </Toaster>
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

/** The copy's Actions run status row. */
const copyRow = () => screen.getByRole('group', { name: 'Sao chép repo nguồn' })

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('JOB-H step tracker (UX-DR114, AD-11, Stories 23.6c and 23.11b)', () => {
  it("shows the Mentor EXPERIENCE.md's steps in order, the confirmed head, and that they need not act", async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          setup('RUNNING', ['DONE', 'DONE', 'CURRENT'], {
            ...mentor,
            head: { sha: HEAD, readAt: READ_AT },
            confirmation: { sha: HEAD, confirmedAt: READ_AT },
          }),
        ),
    })
    renderTracker()

    expect(await screen.findByRole('heading', { name: 'Chuẩn bị repo' })).toBeInTheDocument()
    const items = within(screen.getByRole('list')).getAllByRole('listitem')
    expect(items.map((item) => item.querySelector('span')?.textContent)).toEqual([
      'Kiểm tra ứng dụng GitHub của nền tảng và file workflow',
      'Khách hàng xác nhận repo nguồn đã sạch',
      'Tạo repo trung gian và repo làm việc (riêng tư)',
      'Sao chép trên GitHub Actions của khách hàng',
      'Mời trên GitHub',
      'Cấp quyền write và kiểm tra',
    ])
    expect(screen.getByText(/Đã xác nhận commit/)).toHaveTextContent('Đã xác nhận commit e4f5a6b')
    expect(screen.getByText('e4f5a6b').tagName).toBe('CODE')
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
    expect(screen.getByText('Tạo repo trung gian và repo làm việc (riêng tư): Đang làm')).toHaveAttribute('aria-live', 'polite')
  })

  it('tells the Mentor to wait for the Customer, with no card', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(confirming(mentor)) })
    renderTracker()

    expect(await screen.findByText('Chờ khách hàng xác nhận')).toBeInTheDocument()
    expect(screen.queryByRole('checkbox')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Xác nhận và bắt đầu sao chép' })).toBeNull()
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
  })

  it('shows the Customer the SHA confirmation card, enabled once ticked, and records the head with N-32 1.1', async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(confirming()),
      'POST /api/v1/jobs/j1/setup/confirmation': async (request) => {
        sent.push(await request.json())
        return json(copying({ state: 'DISPATCHED' }))
      },
    })
    renderTracker()

    expect(await screen.findByText('Bạn xác nhận repo nguồn đã sạch')).toBeInTheDocument()
    expect(screen.getByText('Repo nguồn: lan-nguyen/so-dat-ban')).toBeInTheDocument()
    expect(screen.getByText(/Commit mới nhất:/)).toHaveTextContent('Commit mới nhất: e4f5a6b · 14:05 13/11')
    expect(screen.getByRole('button', { name: 'Sao chép mã commit' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Xác nhận repo nguồn đã sạch' })).toBeInTheDocument()
    const box = screen.getByRole('checkbox', {
      name: /Tôi xác nhận: trong toàn bộ lịch sử của lan-nguyen\/so-dat-ban đến commit e4f5a6b, mọi secret/,
    })
    expect(screen.getByRole('button', { name: 'Chưa chắc? Xem lại hướng dẫn' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Tự kiểm tra secret trên GitHub/ })).toHaveAttribute(
      'href',
      `${SOURCE_URL}/actions/workflows/vibefix.yml`,
    )
    // The confirmation step is the Customer's own: they are never told they need not act on it.
    expect(screen.queryByText('Bạn không cần làm gì.')).toBeNull()
    const confirm = screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' })
    expect(confirm).toBeDisabled()

    await user.click(box)
    expect(confirm).toBeEnabled()
    await user.click(confirm)

    expect(await screen.findByText(/Đã xác nhận commit/)).toHaveTextContent('Đã xác nhận commit e4f5a6b lúc 14:05 13/11')
    expect(sent).toEqual([{ sha: HEAD, noticeVersion: '1.1' }])
    expect(messages.notice.selfConfirmation.version).toBe('1.1')
    expect(screen.getByText('Sao chép trên GitHub Actions của bạn')).toBeInTheDocument()
    expect(within(copyRow()).getByText('Đang chờ GitHub')).toHaveTextContent('Trạng thái lần chạy: Đang chờ GitHub')
  })

  it('keeps the confirmation disabled until the Setup names the repository', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(confirming({ sourceFullName: undefined, sourceUrl: undefined })),
    })
    renderTracker()

    await user.click(await screen.findByRole('checkbox'))

    expect(screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' })).toBeDisabled()
    expect(screen.queryByText(/^Repo nguồn:/)).toBeNull()
  })

  it('copies the full head and says so', async () => {
    const user = userEvent.setup()
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } })
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(confirming()) })
    renderTracker()

    await user.click(await screen.findByRole('button', { name: 'Sao chép mã commit' }))

    expect(writeText).toHaveBeenCalledWith(HEAD)
    expect(HEAD).toHaveLength(40)
    expect(await screen.findByText('Đã sao chép mã commit.')).toBeInTheDocument()
  })

  it("opens N-2's guidance in a Sheet", async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(confirming()) })
    renderTracker()

    await user.click(await screen.findByRole('button', { name: 'Chưa chắc? Xem lại hướng dẫn' }))

    const sheet = await screen.findByRole('dialog', { name: 'Tự kiểm tra trước khi người khác đọc mã' })
    expect(within(sheet).getByText(messages.notice.product.guidance)).toBeInTheDocument()
    expect(within(sheet).getByRole('link', { name: /Mở trang khóa của Supabase/ })).toBeInTheDocument()
  })

  it('opens the Stale dialog when the head moved, and shows the new head unticked', async () => {
    const user = userEvent.setup()
    let head = HEAD
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(confirming({ head: { sha: head, readAt: READ_AT } })),
      'POST /api/v1/jobs/j1/setup/confirmation': () => {
        head = MOVED
        return json({ status: 409, code: 'STALE', head: MOVED }, 409)
      },
    })
    renderTracker()

    await user.click(await screen.findByRole('checkbox'))
    await user.click(screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' }))

    const dialog = await screen.findByRole('dialog', { name: 'Thông tin đã thay đổi trong lúc bạn xem.' })
    expect(within(dialog).getByText(/lần xác nhận của bạn chưa được gửi/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Tải lại và xem' }))

    expect(await screen.findAllByText('f00ba12')).not.toHaveLength(0)
    expect(screen.getByText(/Commit mới nhất:/)).toHaveTextContent('Commit mới nhất: f00ba12 · 14:05 13/11')
    expect(screen.getByRole('checkbox')).not.toBeChecked()
    expect(screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' })).toBeDisabled()
    expect(seen.filter((request) => request.method === 'POST')).toHaveLength(1)
  })

  it.each([
    [422, { code: 'VALIDATION', reason: 'NOTICE_REQUIRED' }, messages.screen.job.setup.card.noticeChanged],
    [
      409,
      { code: 'CONFLICT', reason: 'SETUP_NOT_CONFIRMING' },
      'Không thể làm việc này vì dữ liệu đã thay đổi. Việc chuẩn bị repo không còn chờ bạn xác nhận. Hãy tải lại trang.',
    ],
    [
      409,
      { code: 'STALE', reason: 'JOB_NOT_STARTING' },
      'Thông tin đã thay đổi trong lúc bạn xem. Công việc không còn ở bước chờ bắt đầu.',
    ],
    [422, { code: 'GUARD_FAILED', reason: 'SOURCE_APP_MISSING' }, undefined],
  ])('answers a %i %o refusal of the confirmation without the head-moved dialog', async (status, problem, text) => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(confirming()),
      'POST /api/v1/jobs/j1/setup/confirmation': () => json({ status, ...problem }, status),
    })
    renderTracker()

    await user.click(await screen.findByRole('checkbox'))
    const reads = () => seen.filter((request) => request.method === 'GET' && request.url.endsWith('/setup')).length
    const before = reads()
    await user.click(screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' }))

    if (text) {
      expect(await screen.findByRole('alert')).toHaveTextContent(text)
    } else {
      // The Source App's block blocks the Setup: it is read again, and the tracker then says why.
      await vi.waitFor(() => expect(reads()).toBeGreaterThan(before))
      expect(screen.queryByRole('alert')).toBeNull()
    }
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryAllByRole('button', { name: 'Tải lại trang' })).toHaveLength(
      problem.reason === 'NOTICE_REQUIRED' ? 1 : 0,
    )
  })

  it('brings the card back after the head moved past the confirmation (sha)', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(confirming({ head: { sha: MOVED, readAt: READ_AT }, exchangeReason: 'sha' })),
    })
    renderTracker()

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Repo nguồn có commit mới (f00ba12) sau khi bạn xác nhận. Hãy xác nhận lại cho commit này.',
    )
    expect(screen.getByRole('button', { name: 'Xác nhận và bắt đầu sao chép' })).toBeDisabled()
  })

  it('tells the Mentor that the Customer confirms again after the head moved', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(confirming({ ...mentor, head: { sha: MOVED, readAt: READ_AT }, exchangeReason: 'sha' })),
    })
    renderTracker()

    expect(await screen.findByText(/sau khi khách hàng xác nhận/)).toHaveTextContent(
      'Repo nguồn có commit mới (f00ba12) sau khi khách hàng xác nhận. Chờ khách hàng xác nhận lại cho commit này.',
    )
  })

  it.each([
    ['DISPATCHED', undefined, 'Đang chờ GitHub'],
    ['QUEUED', undefined, 'Đang chờ GitHub'],
    ['IN_PROGRESS', undefined, 'Đang chạy'],
    // Completed, but the copy is read back first: still running.
    ['COMPLETED', 'success', 'Đang chạy'],
    // Completed without success while the step is current: vibefix runs it again, so it is no failure yet.
    ['COMPLETED', 'failure', 'Đang chạy'],
  ])('shows a %s (%s) run on the current copy step as "%s"', async (state, conclusion, badge) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(copying({ state, conclusion }, mentor)),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(within(row).getByText(badge)).toBeInTheDocument()
    expect(within(row).queryByText('Xong')).toBeNull()
    expect(within(row).queryByText('Không chạy được')).toBeNull()
  })

  it("links the Customer's own run while it runs", async () => {
    const run = { state: 'IN_PROGRESS', htmlUrl: `${SOURCE_URL}/actions/runs/42` }
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(copying(run)) })
    renderTracker()

    expect(await screen.findByText('Đang chạy')).toHaveTextContent('Trạng thái lần chạy: Đang chạy')
    expect(within(copyRow()).getByRole('link', { name: /Xem lần chạy/ })).toHaveAttribute('href', run.htmlUrl)
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
  })

  it('never links the run for the Crew, whose repository it is not', async () => {
    const run = { state: 'IN_PROGRESS', htmlUrl: `${SOURCE_URL}/actions/runs/42` }
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(copying(run, { viewer: 'CREW' })) })
    renderTracker()

    expect(await screen.findByText('Sao chép trên GitHub Actions của khách hàng')).toBeInTheDocument()
    expect(screen.getByText('Đang chạy')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Xem lần chạy/ })).toBeNull()
  })

  it('shows the copy as done only once its step is done', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          copying(
            { state: 'COMPLETED', conclusion: 'success' },
            { ...mentor, status: 'DONE', steps: steps('DONE', 'DONE', 'DONE', 'DONE', 'CURRENT') },
          ),
        ),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(within(row).getByText('Xong')).toHaveTextContent('Trạng thái lần chạy: Xong')
  })

  it('names the quota for the Customer in the row, with "Thử lại"', async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(copyBlocked('ACTIONS_QUOTA', { canRetry: true })),
      'POST /api/v1/jobs/j1/setup/retry': () => json(setup('CONFIRMING', ['CURRENT'])),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(within(row).getByText('Không chạy được')).toBeInTheDocument()
    expect(within(row).getByText(messages.screen.job.setup.blockedACTIONS_QUOTA)).toBeInTheDocument()
    await user.click(within(row).getByRole('button', { name: 'Thử lại' }))
    expect(seen.some((request) => request.method === 'POST' && request.url.endsWith('/setup/retry'))).toBe(true)
  })

  it.each([
    ['EXCHANGE_REFUSED', 'blob', messages.screen.job.setup.blockedExchangeBlob, true],
    [
      'EXCHANGE_REFUSED',
      'actor',
      'GitHub chưa xác nhận được lần chạy này. Nền tảng đã báo quản trị viên; bạn chưa cần làm gì.',
      false,
    ],
    ['EXCHANGE_REFUSED', undefined, messages.screen.job.setup.blockedEXCHANGE_REFUSED, false],
    ['RUN_FAILED', undefined, messages.screen.job.setup.blockedRUN_FAILED, true],
  ])('tells the Customer about a %s (%s) copy in its row, with "Thử lại" only where it helps', async (reason, exchangeReason, text, retry) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(copyBlocked(reason, { exchangeReason, canRetry: true })),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(within(row).getByText(text)).toBeInTheDocument()
    expect(within(row).getByText('Không chạy được')).toBeInTheDocument()
    expect(within(row).queryAllByRole('button', { name: 'Thử lại' })).toHaveLength(retry ? 1 : 0)
    expect(screen.queryAllByRole('button', { name: 'Thử lại' })).toHaveLength(retry ? 1 : 0)
  })

  it('gives the Customer the published vibefix.yml to put back after a blob refusal', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(copyBlocked('EXCHANGE_REFUSED', { exchangeReason: 'blob', canRetry: true })),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(await within(row).findByRole('link', { name: /Sửa file workflow/ })).toHaveAttribute(
      'href',
      `${SOURCE_URL}/edit/main/.github/workflows/vibefix.yml`,
    )
    expect(within(row).getByRole('button', { name: 'Sao chép nội dung' })).toBeInTheDocument()
    expect(within(row).getByText(/rồi quay lại đây và bấm “Thử lại”/)).toBeInTheDocument()
  })

  it('says RUN_FAILED starts over from the confirmation of the newest commit', () => {
    expect(messages.screen.job.setup.blockedRUN_FAILED).toContain(
      'Bấm Thử lại để bắt đầu lại từ bước xác nhận, cho commit mới nhất của repo nguồn.',
    )
  })

  it.each([
    ['RUN_FAILED', undefined, 'Lần chạy trên GitHub Actions chưa xong: sao chép repo nguồn. Nền tảng đã báo quản trị viên.'],
    ['EXCHANGE_REFUSED', 'blob', messages.screen.job.setup.teamExchangeBlob],
    ['EXCHANGE_REFUSED', 'run', messages.screen.job.setup.teamEXCHANGE_REFUSED],
    ['ACTIONS_QUOTA', undefined, 'GitHub Actions của repo nguồn đã hết số phút trong tháng, nên việc sao chép chưa chạy được.'],
  ])("gives the Mentor a %s (%s) block's own text, never the Customer's actions", async (reason, exchangeReason, text) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(copyBlocked(reason, { ...mentor, exchangeReason })),
    })
    renderTracker()

    const row = await screen.findByRole('group', { name: 'Sao chép repo nguồn' })
    expect(within(row).getByText(text)).toBeInTheDocument()
    expect(screen.queryByText(/Đang chờ khách hàng xử lý/)).toBeNull()
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull()
    expect(screen.queryByRole('link', { name: /file workflow/ })).toBeNull()
  })

  it('tells the Customer what to fix after a block, and starts again on "Thử lại"', async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(setup('BLOCKED', ['BLOCKED'], { blockedReason: 'NO_ADMIN_PERMISSION', canRetry: true })),
      'POST /api/v1/jobs/j1/setup/retry': () => json(setup('CONFIRMING', ['CURRENT'])),
    })
    renderTracker()

    expect(
      await screen.findByText('Tài khoản GitHub của bạn không còn quyền admin repo nguồn. Hãy lấy lại quyền rồi bấm Thử lại.'),
    ).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Thử lại' }))

    // The check is not the Customer's step.
    expect(await screen.findByText('Bạn không cần làm gì.')).toBeInTheDocument()
    expect(seen.some((request) => request.method === 'POST' && request.url.endsWith('/api/v1/jobs/j1/setup/retry'))).toBe(true)
  })

  it('says why a retry was refused, naming what keeps the Job busy', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(setup('BLOCKED', ['BLOCKED'], { blockedReason: 'NO_ADMIN_PERMISSION', canRetry: true })),
      'POST /api/v1/jobs/j1/setup/retry': () => json({ status: 409, code: 'JOB_BUSY' }, 409),
    })
    renderTracker()

    await user.click(await screen.findByRole('button', { name: 'Thử lại' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Đợi việc đang chạy trên công việc này xong rồi thử lại.')
  })

  it.each([
    ['SOURCE_APP_MISSING', messages.screen.job.setup.blockedSOURCE_APP_MISSING],
    ['SOURCE_APP_WRONG_REPOSITORY', messages.screen.job.setup.blockedSOURCE_APP_WRONG_REPOSITORY],
  ])('sends the Customer to the Product page to fix a %s block', async (reason, text) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('BLOCKED', ['BLOCKED'], { blockedReason: reason, canRetry: true })),
    })
    renderTracker()

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Mở trang sản phẩm' })).toHaveAttribute('href', '/san-pham/p1')
    expect(screen.getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })

  it.each([
    ['WORKFLOW_MISSING', messages.screen.job.setup.blockedWORKFLOW_MISSING, /Thêm file workflow/, `${SOURCE_URL}/new/main?`],
    ['WORKFLOW_MISMATCH', messages.screen.job.setup.blockedWORKFLOW_MISMATCH, /Sửa file workflow/, `${SOURCE_URL}/edit/main/`],
  ])('gives the Customer the published vibefix.yml to add after a %s block', async (reason, text, link, href) => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('BLOCKED', ['BLOCKED'], { blockedReason: reason, canRetry: true })),
    })
    renderTracker()

    expect(await screen.findByText(text)).toBeInTheDocument()
    expect((await screen.findByRole('link', { name: link })).getAttribute('href')).toContain(href)
    expect(screen.getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })

  it('shows the Mentor what the Customer must fix, without a retry or the means to fix it', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(setup('BLOCKED', ['BLOCKED'], { ...mentor, blockedReason: 'SOURCE_APP_MISSING' })),
    })
    renderTracker()

    expect(await screen.findByText('Ứng dụng GitHub của nền tảng chưa được cài trên repo nguồn. Đang chờ khách hàng cài lại.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull()
    expect(screen.queryByRole('link', { name: 'Mở trang sản phẩm' })).toBeNull()
  })

  it('reads a block it does not know neutrally to the team', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('BLOCKED', ['BLOCKED'], { ...mentor, blockedReason: 'SOMETHING_NEW' })),
    })
    renderTracker()

    expect(await screen.findByText('Việc chuẩn bị repo đang tạm dừng.')).toBeInTheDocument()
    expect(screen.queryByText(/khách hàng xử lý/)).toBeNull()
  })

  it("lists each invitee with their state and a GitHub link on the viewer's own row", async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'CURRENT', 'PENDING'], {
            viewer: 'CREW',
            people: [
              { role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'ACCEPTED' },
              {
                role: 'CREW',
                name: 'Lê Thảo Vy',
                state: 'INVITED',
                expiresAt: '2026-10-28T03:00:00Z',
                githubUrl: 'https://github.com/vibefix-dev/job-1-working/invitations',
              },
              { role: 'CREW', name: '@hai-dev', state: 'TWO_FACTOR_MISSING' },
            ],
          }),
        ),
    })
    renderTracker()

    expect(await screen.findByText('Mời trên GitHub')).toBeInTheDocument()
    expect(screen.getByText('· đã chấp nhận')).toBeInTheDocument()
    expect(screen.getByText('· chờ chấp nhận lời mời · hết hạn 28/10')).toBeInTheDocument()
    expect(screen.getByText('· cần bật 2FA')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Mở trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/vibefix-dev/job-1-working/invitations',
    )
    // Spike S4 under 2FA: GitHub greys out the acceptance until it is on, so the own row says it first.
    expect(screen.getByText(/Bật 2FA trên GitHub trước \(nếu chưa bật\), rồi chấp nhận lời mời/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /^Bật 2FA/ })).toHaveAttribute('href', 'https://github.com/settings/security')
    expect(screen.queryByText('Bạn không cần làm gì.')).not.toBeInTheDocument()
    expect(screen.getByText('Mời trên GitHub: Đang làm')).toHaveAttribute('aria-live', 'polite')
  })

  it('shows the Customer their own read row on the Intermediary, with the 2FA note and that it is not required', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'CURRENT', 'PENDING'], {
            people: [
              { role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'ACCEPTED' },
              { role: 'CREW', name: '@thao-vy', state: 'INVITED', expiresAt: '2026-10-28T03:00:00Z' },
              {
                role: 'CUSTOMER',
                name: '@lan-dev',
                state: 'INVITED',
                expiresAt: '2026-10-28T03:00:00Z',
                githubUrl: 'https://github.com/vibefix-dev/job-1-intermediary/invitations',
              },
            ],
          }),
        ),
    })
    renderTracker()

    const own = (await screen.findByText('@lan-dev (bạn)')).closest('li')!
    expect(within(own).getByText('· quyền đọc repo trung gian')).toBeInTheDocument()
    expect(within(own).getByText('· chờ chấp nhận lời mời · hết hạn 28/10')).toBeInTheDocument()
    expect(within(own).getByRole('link', { name: /Mở trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/vibefix-dev/job-1-intermediary/invitations',
    )
    expect(within(own).getByText(/Bật 2FA trên GitHub trước \(nếu chưa bật\)/)).toBeInTheDocument()
    expect(within(own).getByRole('link', { name: /^Bật 2FA/ })).toHaveAttribute(
      'href',
      'https://github.com/settings/security',
    )
    expect(
      within(own).getByText(
        'Không bắt buộc: công việc vẫn bắt đầu khi bạn chưa chấp nhận, và bạn vẫn xem bàn giao trên nền tảng.',
      ),
    ).toBeInTheDocument()
    // Only the viewer's own row carries a link: the Crew member's row has none.
    expect(screen.getAllByRole('link', { name: /Mở trên GitHub/ })).toHaveLength(1)
  })

  it('says nothing optional once the Customer accepted their read invitation', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'CURRENT', 'PENDING'], {
            people: [
              { role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'INVITED', expiresAt: '2026-10-28T03:00:00Z' },
              {
                role: 'CUSTOMER',
                name: '@lan-dev',
                state: 'ACCEPTED',
                githubUrl: 'https://github.com/vibefix-dev/job-1-intermediary',
              },
            ],
          }),
        ),
    })
    renderTracker()

    const own = (await screen.findByText('@lan-dev (bạn)')).closest('li')!
    expect(within(own).getByText('· đã chấp nhận')).toBeInTheDocument()
    expect(screen.queryByText(/^Không bắt buộc:/)).toBeNull()
    expect(screen.queryByText(/Bật 2FA trên GitHub trước/)).toBeNull()
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
  })

  it('shows the team the Customer\'s read row as "Khách hàng", with no link or note of theirs', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'CURRENT', 'PENDING'], {
            ...mentor,
            people: [
              { role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'ACCEPTED' },
              { role: 'CREW', name: 'Lê Thảo Vy', state: 'ACCEPTED' },
              { role: 'CUSTOMER', name: '', state: 'INVITED', expiresAt: '2026-10-28T03:00:00Z' },
            ],
          }),
        ),
    })
    renderTracker()

    const row = (await screen.findByText('Khách hàng')).closest('li')!
    expect(within(row).getByText('· quyền đọc repo trung gian')).toBeInTheDocument()
    expect(within(row).getByText('· chờ chấp nhận lời mời · hết hạn 28/10')).toBeInTheDocument()
    expect(within(row).queryByRole('link')).toBeNull()
    expect(screen.queryByText(/^Không bắt buộc:/)).toBeNull()
    expect(screen.queryByText(/Bật 2FA trên GitHub trước/)).toBeNull()
    // The Customer's pending read is not the Mentor's to act on.
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
  })

  it('says the start ended, not that administrators were told', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('ENDED', ['DONE', 'PENDING'], { head: { sha: HEAD, readAt: READ_AT } })),
    })
    renderTracker()

    expect(await screen.findByText('Công việc không còn ở bước bắt đầu, nên việc chuẩn bị repo đã dừng.')).toBeInTheDocument()
    expect(screen.queryByText(/quản trị viên/)).toBeNull()
    expect(screen.queryByRole('checkbox')).toBeNull()
  })

  it("shows an Assessment Job's five steps, its one read-only repository and the read invitations (R6)", async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          assessment('RUNNING', ['DONE', 'DONE', 'DONE', 'CURRENT'], {
            ...mentor,
            head: { sha: HEAD, readAt: READ_AT },
            confirmation: { sha: HEAD, confirmedAt: READ_AT },
            run: { state: 'IN_PROGRESS' },
          }),
        ),
    })
    renderTracker()

    expect(await screen.findByRole('heading', { name: 'Chuẩn bị repo' })).toBeInTheDocument()
    const items = within(screen.getByRole('list')).getAllByRole('listitem')
    expect(items.map((item) => item.querySelector('span')?.textContent)).toEqual([
      'Kiểm tra ứng dụng GitHub của nền tảng và file workflow',
      'Khách hàng xác nhận repo nguồn đã sạch',
      'Tạo repo trung gian (riêng tư, chỉ đọc)',
      'Sao chép trên GitHub Actions của khách hàng',
      'Mời đọc repo trung gian trên GitHub',
    ])
    expect(screen.queryByText('Mời trên GitHub')).toBeNull()
    expect(screen.queryByText('Cấp quyền write và kiểm tra')).toBeNull()
    expect(copyRow()).toBeInTheDocument()
  })

  /**
   * R6 (Story 23.11b): an Assessment Job reaches J7 with its read invitations still out, so the tracker stays on an
   * Active Job -- with the per-person rows, the only place the Mentor sees who has not accepted -- and the Mentor's
   * own row carries their link.
   */
  it("keeps an Active Assessment Job's invitations and rows while they are still out", async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          assessment('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'CURRENT'], {
            ...mentor,
            jobState: 'ACTIVE',
            head: { sha: HEAD, readAt: READ_AT },
            confirmation: { sha: HEAD, confirmedAt: READ_AT },
            run: { state: 'COMPLETED', conclusion: 'success' },
            people: [
              {
                role: 'MENTOR',
                name: 'Đỗ Mạnh Hùng',
                state: 'INVITED',
                expiresAt: '2026-10-28T03:00:00Z',
                githubUrl: 'https://github.com/vibefix-dev/job-intermediary/invitations',
              },
              { role: 'CREW', name: 'Lê Thảo Vy', state: 'ACCEPTED' },
              { role: 'CUSTOMER', name: '', state: 'INVITING' },
            ],
          }),
        ),
    })
    renderTracker()

    expect(await screen.findByText('Mời đọc repo trung gian trên GitHub')).toBeInTheDocument()
    const own = screen.getByText('Đỗ Mạnh Hùng').closest('li')!
    expect(within(own).getByRole('link', { name: /Mở trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/vibefix-dev/job-intermediary/invitations',
    )
    const crew = screen.getByText('Lê Thảo Vy').closest('li')!
    expect(within(crew).getByText('· đã chấp nhận')).toBeInTheDocument()
    expect(within(screen.getByText('Khách hàng').closest('li')!).getByText('· đang gửi lời mời')).toBeInTheDocument()
  })

  /** Once every team row is accepted the step is done, so the tracker leaves the Active Job's page. */
  it('shows nothing once an Active Assessment Job needs no invitation any more', async () => {
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(
          assessment('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'DONE'], {
            ...mentor,
            jobState: 'ACTIVE',
            people: [{ role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'ACCEPTED' }],
          }),
        ),
    })
    renderTracker()

    await waitFor(() => expect(seen.some((request) => request.url.includes('/setup'))).toBe(true))
    expect(screen.queryByRole('heading', { name: 'Chuẩn bị repo' })).toBeNull()
    expect(screen.queryByText('Mời đọc repo trung gian trên GitHub')).toBeNull()
  })

  /** A Code Job's Verify holds J7, so by the time it is Active there is nothing of its Setup left to show. */
  it('shows nothing on an Active Code Job', async () => {
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'DONE', 'DONE'], { ...mentor, jobState: 'ACTIVE' })),
    })
    renderTracker()

    await waitFor(() => expect(seen.some((request) => request.url.includes('/setup'))).toBe(true))
    expect(screen.queryByRole('heading', { name: 'Chuẩn bị repo' })).toBeNull()
  })

  it('still names the Working Repository for a Code Job', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('RUNNING', ['DONE', 'DONE', 'CURRENT'], mentor)),
    })
    renderTracker()

    expect(await screen.findByText('Tạo repo trung gian và repo làm việc (riêng tư)')).toBeInTheDocument()
    expect(screen.queryByText('Tạo repo trung gian (riêng tư, chỉ đọc)')).toBeNull()
    expect(screen.getByText('Mời trên GitHub')).toBeInTheDocument()
    expect(screen.getByText('Cấp quyền write và kiểm tra')).toBeInTheDocument()
  })

  it('gives the Customer of an Assessment Job the published vibefix.yml to add again when theirs is too old', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(assessment('BLOCKED', ['BLOCKED'], { blockedReason: 'WORKFLOW_TOO_OLD', canRetry: true })),
    })
    renderTracker()

    expect(await screen.findByText(messages.screen.job.setup.blockedWORKFLOW_TOO_OLD)).toBeInTheDocument()
    expect((await screen.findByRole('link', { name: /Sửa file workflow/ })).getAttribute('href')).toContain(
      `${SOURCE_URL}/edit/main/`,
    )
    expect(screen.getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })

  it('tells the team of an Assessment Job that the Customer must add the newest workflow', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(assessment('BLOCKED', ['BLOCKED'], { ...mentor, blockedReason: 'WORKFLOW_TOO_OLD' })),
    })
    renderTracker()

    expect(await screen.findByText(messages.screen.job.setup.teamWORKFLOW_TOO_OLD)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull()
  })
})

describe("the tracker's one line on a Job's other tabs (the layout of 2026-11-24)", () => {
  function renderLine() {
    render(
      <MemoryRouter>
        <QueryClientProvider client={createQueryClient()}>
          <SetupTracker jobId="j1" compact />
        </QueryClientProvider>
      </MemoryRouter>,
    )
  }

  it("names the step the Setup is at and links to Tổng quan, with none of the steps or the Customer's card", async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(confirming()) })
    renderLine()

    expect(await screen.findByRole('heading', { name: 'Chuẩn bị repo' })).toBeInTheDocument()
    expect(screen.getByText('Bước 2/6: Bạn xác nhận repo nguồn đã sạch')).toBeInTheDocument()
    expect(screen.getByText('· Đang làm')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Xem các bước' })).toHaveAttribute('href', '/cong-viec/j1')
    expect(screen.queryByRole('list')).toBeNull()
    expect(screen.queryByRole('checkbox')).toBeNull()
    expect(screen.queryByText('Kiểm tra ứng dụng GitHub của nền tảng và file workflow')).toBeNull()
  })

  it('shows nothing once the Job has left Starting', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup('DONE', ['DONE', 'DONE', 'DONE', 'DONE', 'DONE', 'DONE'], { jobState: 'ACTIVE' })),
    })
    renderLine()

    await waitFor(() => expect(screen.queryByText('Chuẩn bị repo')).toBeNull())
    expect(screen.queryByRole('link', { name: 'Xem các bước' })).toBeNull()
  })
})

// Story 26.7 (R87): a Job that names code with no linked repository starts from a commit of the platform's own.
describe('JOB-H step tracker for a start from the platform commit (Story 26.7)', () => {
  const SEEDED_KEYS = ['REPOSITORIES', 'INVITE', 'VERIFY']
  const seeded = (status: string, states: string[], extra: Record<string, unknown> = {}) =>
    setup(status, states, {
      seeded: true,
      sourceFullName: undefined,
      defaultBranch: undefined,
      sourceUrl: undefined,
      steps: SEEDED_KEYS.map((key, index) => ({ key, state: states[index] ?? 'PENDING' })),
      ...extra,
    })
  const N36 = messages.screen.job.form.noCodeDuty

  it('shows the Customer three steps, N-36 and where existing code goes', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(seeded('RUNNING', ['CURRENT'])) })
    renderTracker()

    expect(await screen.findByText('Tạo repo trung gian và repo làm việc (riêng tư)')).toBeInTheDocument()
    expect(screen.getAllByRole('listitem')).toHaveLength(3)
    expect(screen.getByText(messages.screen.job.setup.seededRepositories)).toBeInTheDocument()
    expect(screen.getByRole('note')).toHaveTextContent(N36)
    expect(N36).toBe(
      'Bạn có trách nhiệm gỡ secret, mật khẩu và dữ liệu cá nhân của người dùng cuối khỏi mọi nội dung bạn gửi cho nhóm ngoài GitHub.',
    )
    expect(screen.getByText(messages.screen.job.setup.seededCustomer)).toBeInTheDocument()
    expect(screen.getByText('Bạn không cần làm gì.')).toBeInTheDocument()
    // No Source to check, nothing to confirm, no run on the Customer's Actions.
    expect(screen.queryByText('Kiểm tra ứng dụng GitHub của nền tảng và file workflow')).toBeNull()
    expect(screen.queryByText(/xác nhận repo nguồn đã sạch/)).toBeNull()
    expect(screen.queryByText(/Sao chép trên GitHub Actions/)).toBeNull()
    expect(screen.queryByRole('checkbox')).toBeNull()
  })

  it('sends the Customer of a Self-mentored Job to "Trao đổi nhóm" with existing code (FR-85)', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER_MENTOR'),
      'GET /api/v1/jobs/j1/setup': () => json(seeded('RUNNING', ['CURRENT'])),
    })
    renderTracker()

    expect(await screen.findByText(/hãy gửi cho nhóm trong Trao đổi nhóm/)).toBeInTheDocument()
    expect(screen.queryByText(messages.screen.job.setup.seededCustomer)).toBeNull()
  })

  it('says the first read failed, with a retry, where the tracker is the page', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json({ status: 500, code: 'INTERNAL' }, 500) })
    renderTracker(true)

    expect(await screen.findByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })

  it('shows the Mentor the same steps without the Customer\'s notice', async () => {
    fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(seeded('DONE', ['DONE', 'CURRENT'], mentor)) })
    renderTracker()

    expect(await screen.findByText('Mời trên GitHub')).toBeInTheDocument()
    expect(screen.getAllByRole('listitem')).toHaveLength(3)
    expect(screen.getByText(messages.screen.job.setup.seededRepositories)).toBeInTheDocument()
    expect(screen.queryByRole('note')).toBeNull()
    expect(screen.queryByText(messages.screen.job.setup.seededCustomer)).toBeNull()
  })

  it('tells the Customer of a start that kept failing, with "Thử lại"', async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () =>
        json(seeded('BLOCKED', ['BLOCKED'], { blockedReason: 'SEED_FAILED', canRetry: true })),
      'POST /api/v1/jobs/j1/setup/retry': () => json(seeded('RUNNING', ['CURRENT'])),
    })
    renderTracker()

    expect(await screen.findByText(messages.screen.job.setup.blockedSEED_FAILED)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Thử lại' }))
    expect(seen.some((request) => request.method === 'POST' && request.url.endsWith('/setup/retry'))).toBe(true)
  })

  it('tells the Mentor the same reason with nothing to do', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(seeded('BLOCKED', ['BLOCKED'], { blockedReason: 'SEED_FAILED', ...mentor })),
    })
    renderTracker()

    expect(await screen.findByText(messages.screen.job.setup.teamSEED_FAILED)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Thử lại' })).toBeNull()
  })
})
