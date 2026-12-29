import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { Toaster } from '@/components/Toaster'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { FinalMergeStep } from './FinalMergeStep'

const requested = {
  id: 'a1',
  status: 'REQUESTED',
  repository: 'quan-may/so-dat-ban',
  deadlineAt: '2026-10-29T03:00:00Z',
  audience: 'CUSTOMER',
  productId: 'pr1',
  choice: { deadlineAt: '2026-10-29T03:00:00Z', near: false, finalMerge: true, selfDownload: true },
}

const ready = {
  ...requested,
  merge: {
    status: 'READY',
    sensitive: [{ path: 'package.json', kind: 'DEPENDENCIES' }],
    workflows: [],
  },
}

function renderStep(path = '/cong-viec/j1') {
  const router = createMemoryRouter([{ path: '/cong-viec/:jobId', element: <FinalMergeStep jobId="j1" /> }], {
    initialEntries: [path],
  })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Toaster>
        <RouterProvider router={router} />
      </Toaster>
    </QueryClientProvider>,
  )
}

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('The Final Merge on the Customer’s own Actions (FR-37, UX-DR116, Story 23.9a)', () => {
  it('shows the whole Job’s Sensitive Changes and starts the run only after N-18', async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(ready),
      'POST /api/v1/jobs/j1/final-merge/confirm': async (request) => {
        sent.push(await request.json())
        return json({ ...ready, merge: { ...ready.merge, status: 'RUNNING', run: { state: 'QUEUED' } } }, 202)
      },
    })
    renderStep()

    expect(await screen.findByText('Hạn chọn cách nhận mã: 29/10.')).toBeInTheDocument()
    expect(screen.getByText('package.json')).toBeInTheDocument()
    expect(screen.getByText(/Sau khi bạn merge nhánh vibefix\/final-… trên GitHub/)).toBeInTheDocument()
    const run = screen.getByRole('button', { name: 'Chép mã vào dự án của tôi' })
    expect(run).toBeDisabled()
    await user.click(screen.getByRole('checkbox', { name: 'Tôi đã xem và muốn chép mã vào dự án của tôi.' }))
    await user.click(run)

    const row = await screen.findByRole('group', { name: 'Merge cuối' })
    expect(row).toHaveTextContent('Đang chờ GitHub')
    expect(sent).toEqual([{ agreed: true }])
  })

  it('reads the run as running once GitHub started it', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: {
            ...ready.merge,
            status: 'RUNNING',
            run: { state: 'IN_PROGRESS', htmlUrl: 'https://github.com/quan-may/so-dat-ban/actions/runs/7' },
          },
        }),
    })
    renderStep()

    const row = await screen.findByRole('group', { name: 'Merge cuối' })
    expect(row).toHaveTextContent('Đang chạy')
    expect(within(row).getByRole('link', { name: /Xem lần chạy/ })).toHaveAttribute(
      'href',
      'https://github.com/quan-may/so-dat-ban/actions/runs/7',
    )
  })

  it('names the branch and links GitHub’s compare page once vibefix read it back', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          status: 'USED',
          merge: {
            ...ready.merge,
            status: 'DONE',
            branch: 'vibefix/final-j1',
            branchUrl: 'https://github.com/quan-may/so-dat-ban/tree/vibefix/final-j1',
            compareUrl: 'https://github.com/quan-may/so-dat-ban/compare/main...vibefix/final-j1?expand=1',
            run: { state: 'COMPLETED', conclusion: 'success' },
          },
        }),
    })
    renderStep()

    expect(await screen.findByText('Nhánh vibefix/final-j1 đã sẵn sàng')).toBeInTheDocument()
    expect(screen.getByRole('group', { name: 'Merge cuối' })).toHaveTextContent('Xong')
    expect(screen.getByRole('link', { name: /Mở trang merge trên GitHub/ })).toHaveAttribute(
      'href',
      'https://github.com/quan-may/so-dat-ban/compare/main...vibefix/final-j1?expand=1',
    )
    expect(screen.getByRole('link', { name: /Xem nhánh/ })).toHaveAttribute(
      'href',
      'https://github.com/quan-may/so-dat-ban/tree/vibefix/final-j1',
    )
    expect(screen.queryByRole('button', { name: 'Chép mã vào dự án của tôi' })).toBeNull()
  })

  /** UX-DR35, deferred-work 626: the run can never push a workflow file, so N-18's checkbox gives way. */
  it('replaces N-18 with its workflow-file state when the accepted code changes one', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...ready, merge: { ...ready.merge, workflows: ['.github/workflows/ci.yml'] } }),
    })
    renderStep()

    expect(await screen.findByText('Mã đã nghiệm thu có thay đổi trong thư mục .github/workflows')).toBeInTheDocument()
    expect(screen.getByText('.github/workflows/ci.yml')).toBeInTheDocument()
    expect(screen.getByText(/GitHub không cho bước merge cuối ghi các tệp này/)).toBeInTheDocument()
    expect(screen.queryByRole('checkbox')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Chép mã vào dự án của tôi' })).toBeNull()
    // Story 23.10c: the way forward is the self-download card above; vibefix stores no ZIP of its own any more.
    expect(screen.queryByRole('link', { name: /ZIP/ })).toBeNull()
  })

  it('names the reason of a run that could not finish', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: {
            ...ready.merge,
            status: 'REFUSED',
            refusal: 'ACTIONS_QUOTA',
            run: { state: 'COMPLETED', conclusion: 'failure' },
          },
        }),
    })
    renderStep()

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Chưa chép được mã vào dự án của bạn: GitHub Actions của repo nguồn đã hết số phút trong tháng. Bạn vẫn có thể bấm “Tải mã về máy” để nhận mã',
    )
    expect(screen.getByRole('group', { name: 'Merge cuối' })).toHaveTextContent('Không chạy được')
  })

  /**
   * Story 23.10c: a refusal leaves the closing choice open, so the reason keeps its own notice -- with the Job's
   * Sensitive Changes and "Đăng công việc ghép mã" under it, and no ZIP of vibefix's own anywhere.
   */
  it('keeps the refusal, its Sensitive Changes and the merge-Job link', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: { ...ready.merge, status: 'REFUSED', refusal: 'WORKFLOW_FILES_CHANGED', run: null },
        }),
    })
    renderStep()

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Chưa chép được mã vào dự án của bạn: mã đã nghiệm thu có thay đổi trong thư mục .github/workflows, mà GitHub không cho bước này ghi',
    )
    expect(screen.getByText('package.json')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Đăng công việc ghép mã' })).toHaveAttribute(
      'href',
      '/cong-viec/moi?tu-san-pham=pr1&ghep-ma=j1',
    )
    expect(screen.queryByRole('link', { name: /ZIP/ })).toBeNull()
  })

  /**
   * Story 23.10c: nothing follows a refusal any more, so the step reads once and stops. It used to read again until
   * the closure fallback's own row appeared. The clock is faked, so the poll it must not make is long overdue.
   */
  it('reads once after a refusal and does not poll', { timeout: 20_000 }, async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let reads = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => {
        reads += 1
        return json({ ...ready, merge: { ...ready.merge, status: 'REFUSED', refusal: 'MERGE_REFUSED', run: null } })
      },
    })
    renderStep()

    expect(await screen.findByRole('alert')).toHaveTextContent('Chưa chép được mã vào dự án của bạn')
    expect(reads).toBe(1)

    // Six times RUNNING_POLL_MS: a step that still polled would have read many times over.
    await vi.advanceTimersByTimeAsync(30_000)

    expect(reads).toBe(1)
    expect(screen.getByRole('alert')).toBeInTheDocument()
  })

  it('says the code is checked first', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json({ ...ready, merge: { ...ready.merge, status: 'CHECKING' } }),
    })
    renderStep()
    expect(await screen.findByRole('status')).toHaveTextContent('Đang kiểm tra mã đã nghiệm thu…')
    expect(screen.queryByRole('button', { name: 'Chép mã vào dự án của tôi' })).toBeNull()
  })

  /** Story 24.5b: J8 waits for the team's revocation, and the check starts as soon as it reads back. */
  it('says the check waits for the team’s access to be revoked, with no time yet', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...ready, merge: { ...ready.merge, status: 'CHECKING', wait: { reason: 'REVOCATION' } } }),
    })
    renderStep()

    expect(await screen.findByRole('status')).toHaveTextContent(
      'Đang chờ thu hồi quyền truy cập của nhóm trên GitHub. Nền tảng kiểm tra mã ngay khi thu hồi xong.',
    )
    expect(screen.queryByText('Đang kiểm tra mã đã nghiệm thu…')).toBeNull()
    expect(screen.queryByRole('link', { name: 'Mở trang sản phẩm' })).toBeNull()
  })

  /** Story 24.5b: a re-check that still found an access left names when it looks again. */
  it('names the time of the next look while the revocation is still read back', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: {
            ...ready.merge,
            status: 'CHECKING',
            wait: { reason: 'REVOCATION', nextCheckAt: '2026-10-28T03:10:00Z' },
          },
        }),
    })
    renderStep()

    const status = await screen.findByRole('status')
    expect(status).toHaveTextContent(
      'Đang chờ thu hồi quyền truy cập của nhóm trên GitHub. Nền tảng kiểm tra lại lúc 10:10 28/10.',
    )
    expect(status).not.toHaveTextContent('ngay khi thu hồi xong')
  })

  /** Story 24.5b: a Source block is the Customer's to fix on CUS-4, which shows the block itself. */
  it('asks the Customer to fix their project on the Product page, with the time of the next look', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: {
            ...ready.merge,
            status: 'CHECKING',
            wait: { reason: 'CUSTOMER', nextCheckAt: '2026-10-28T03:30:00Z' },
          },
        }),
    })
    renderStep()

    expect(await screen.findByRole('status')).toHaveTextContent(
      'Đang chờ bạn sửa repo nguồn: nền tảng chưa đọc được repo nguồn trên GitHub. Nền tảng kiểm tra lại lúc 10:30 28/10.',
    )
    expect(screen.getByRole('link', { name: 'Mở trang sản phẩm' })).toHaveAttribute('href', '/san-pham/pr1')
  })

  /** Story 24.5b: a dispute pauses the Job, and the check looks again later. */
  it('says the Job is paused by a dispute, with the time of the next look', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          merge: { ...ready.merge, status: 'CHECKING', wait: { reason: 'FROZEN', nextCheckAt: '2026-10-28T03:10:00Z' } },
        }),
    })
    renderStep()

    expect(await screen.findByRole('status')).toHaveTextContent(
      'Công việc đang tạm dừng vì có tranh chấp. Nền tảng kiểm tra lại lúc 10:10 28/10.',
    )
    expect(screen.queryByRole('link', { name: 'Mở trang sản phẩm' })).toBeNull()
  })

  /** Story 23.10a: the Closing choice cards show that outcome alone, so this step steps aside. */
  it('shows nothing once the Customer took the code themselves', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...requested,
          status: 'USED',
          outcome: 'SELF_DOWNLOAD',
          receipt: { confirmedBy: '00000000-0000-7000-8000-000000000001', confirmedAt: '2026-10-28T07:30:00Z' },
        }),
    })
    renderStep()

    await vi.waitFor(() => expect(screen.queryByText(/Hạn chọn cách nhận mã/)).toBeNull())
    expect(screen.queryByRole('button', { name: 'Chép mã vào dự án của tôi' })).toBeNull()
  })

  it('shows nothing to someone else', async () => {
    let read = false
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/jobs/j1/final-merge': () => {
        read = true
        return json({ status: 404, code: 'NOT_FOUND' }, 404)
      },
    })
    renderStep()
    await vi.waitFor(() => expect(read).toBe(true))
    expect(screen.queryByText(/Merge vào repo nguồn/)).toBeNull()
  })

  /** While a closure proposal waits: the row stands already, with no run and no deadline to speak of. */
  it('draws no heading over nothing for a row with no run and no deadline', async () => {
    let read = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => {
        read = true
        return json({ ...requested, deadlineAt: null, choice: { ...requested.choice, deadlineAt: null } })
      },
    })
    renderStep()

    await vi.waitFor(() => expect(read).toBe(true))
    await new Promise((done) => setTimeout(done, 50))
    expect(screen.queryByRole('heading')).toBeNull()
  })
})

describe('A Final Merge that could not run (FR-38, D10, Story 23.10c)', () => {
  /** The deadline ends the row after the refusal, and the reason it carries is still the Customer's answer. */
  it('still names its reason and offers the merge Job once the row has ended', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...ready,
          status: 'ENDED',
          endReason: 'DEADLINE',
          deadlineAt: null,
          merge: { ...ready.merge, status: 'REFUSED', refusal: 'ACTIONS_QUOTA', run: null },
          choice: { deadlineAt: null, near: false, finalMerge: false, selfDownload: true },
        }),
    })
    renderStep()

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Chưa chép được mã vào dự án của bạn: GitHub Actions của repo nguồn đã hết số phút trong tháng',
    )
    expect(screen.getByRole('link', { name: 'Đăng công việc ghép mã' })).toHaveAttribute(
      'href',
      '/cong-viec/moi?tu-san-pham=pr1&ghep-ma=j1',
    )
    expect(screen.queryByRole('link', { name: /ZIP/ })).toBeNull()
  })

  /** A row that ended with no Final Merge of its own: a cancellation at J10, or a proposal that ended. */
  it('shows nothing for a row that ended with no Final Merge of its own', async () => {
    let read = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => {
        read = true
        return json({
          ...requested,
          status: 'ENDED',
          endReason: 'CANCELLED',
          deadlineAt: null,
          choice: { deadlineAt: null, near: false, finalMerge: false, selfDownload: true },
        })
      },
    })
    renderStep()

    await vi.waitFor(() => expect(read).toBe(true))
    expect(screen.queryByRole('alert')).toBeNull()
    expect(screen.queryByRole('link', { name: 'Đăng công việc ghép mã' })).toBeNull()
  })
})

describe('A Final Merge into a repository linked at the closing choice (R96, Story 26.8 Tier 2)', () => {
  const linkedAtClosing = {
    ...ready,
    linkedAtClosing: true,
    choice: { ...ready.choice, download: true, link: false },
  }
  const branch = 'vibefix/final-j1'
  const branchUrl = 'https://github.com/quan-may/so-dat-ban/tree/vibefix/final-j1'

  function reading(view: object) {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(view),
    })
    renderStep()
  }

  it('shows the branch, how to use it, the merge Job and the download, and no compare link', async () => {
    reading({
      ...linkedAtClosing,
      status: 'USED',
      deadlineAt: null,
      outcome: 'MERGED',
      merge: { ...ready.merge, status: 'DONE', branch, branchUrl, run: { state: 'COMPLETED', conclusion: 'success' } },
      choice: {
        deadlineAt: null,
        near: false,
        finalMerge: false,
        selfDownload: false,
        download: true,
        link: false,
        deletionAt: '2026-12-10T03:00:00Z',
      },
    })

    expect(await screen.findByText('Nhánh vibefix/final-j1 đã sẵn sàng')).toBeInTheDocument()
    expect(screen.getByText(/nên GitHub không mở được pull request từ nó vào nhánh chính của repo\./)).toBeInTheDocument()
    expect(screen.queryByText(/hãy mở trang merge trên GitHub/)).toBeNull()
    expect(screen.queryByRole('link', { name: /Mở trang merge trên GitHub/ })).toBeNull()
    expect(screen.getByRole('link', { name: /Xem nhánh/ })).toHaveAttribute('href', branchUrl)
    const ways = screen.getByRole('list', { name: 'Cách dùng nhánh này' })
    const items = within(ways).getAllByRole('listitem')
    expect(items).toHaveLength(3)
    expect(items[0]).toHaveTextContent('đổi nhánh mặc định sang vibefix/final-j1.')
    expect(items[1]).toHaveTextContent('nhánh cũ vẫn còn nguyên')
    // A clone made before the run knows nothing of the branch until it is fetched.
    expect(within(items[2]).getByText('git fetch origin').tagName).toBe('CODE')
    expect(within(items[2]).getByText('git merge --allow-unrelated-histories origin/vibefix/final-j1').tagName).toBe('CODE')
    // The post it pre-fills names the branch the code lies in, not a copy that failed.
    expect(screen.getByRole('link', { name: 'Đăng công việc ghép mã' })).toHaveAttribute(
      'href',
      '/cong-viec/moi?tu-san-pham=pr1&ghep-ma=j1&nhanh=vibefix%2Ffinal-j1',
    )
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByText(/Bạn vẫn tải được mã đến 10\/12/)).toBeInTheDocument()
  })

  it('reviews the code for a separate branch, and says a cut list may be short', async () => {
    reading({ ...linkedAtClosing, merge: { ...ready.merge, sensitiveTruncated: true } })

    expect(
      await screen.findByText(
        /Mã sẽ vào nhánh riêng vibefix\/final-… trong quan-may\/so-dat-ban; công cụ tự động và dịch vụ lưu trữ của bạn chỉ chạy mã mới khi bạn dùng nhánh đó\./,
      ),
    ).toBeInTheDocument()
    expect(screen.queryByText(/Sau khi bạn merge nhánh/)).toBeNull()
    expect(screen.getByRole('note')).toHaveTextContent(
      'Danh sách này có thể chưa đầy đủ: mã thay đổi quá nhiều tệp nên GitHub chỉ liệt kê một phần. Hãy xem toàn bộ mã trước khi chép.',
    )
  })

  it('shows no Final Merge section for a Job with no linked repository', async () => {
    let read = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => {
        read = true
        return json({
          ...ready,
          repository: '',
          linkedAtClosing: false,
          merge: null,
          choice: { ...ready.choice, finalMerge: false, link: true },
        })
      },
    })
    renderStep()

    // The read answered, and nothing of a merge into a repository is drawn.
    await vi.waitFor(() => expect(read).toBe(true))
    await new Promise((done) => setTimeout(done, 50))
    expect(screen.queryByRole('heading')).toBeNull()
    expect(screen.queryByText(/Hạn chọn cách nhận mã/)).toBeNull()
  })

  it('says a cut list may be short under a refusal, and names a run the project never allowed', async () => {
    reading({
      ...linkedAtClosing,
      merge: { ...ready.merge, status: 'REFUSED', refusal: 'SOURCE_BLOCKED', sensitiveTruncated: true, run: null },
    })

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Chưa chép được mã vào dự án của bạn: nền tảng không hoàn tất được bước này trong repo của bạn trước khi hết hạn, vì ứng dụng GitHub của nền tảng hoặc tệp vibefix.yml không còn ở đó',
    )
    // Nothing is left to copy, so the note does not ask to read the code before copying.
    expect(screen.getByRole('note')).toHaveTextContent('Danh sách này có thể chưa đầy đủ')
    expect(screen.getByRole('note')).not.toHaveTextContent('trước khi chép')
  })

  it.each(['CONFIRMED', 'RUNNING'])('says what a %s run waits for on the Customer’s side', async (status) => {
    reading({
      ...linkedAtClosing,
      merge: {
        ...ready.merge,
        status,
        run: { state: 'DISPATCHED' },
        wait: { reason: 'CUSTOMER', nextCheckAt: '2026-10-28T03:30:00Z' },
      },
    })

    const wait = await screen.findByText(/Đang chờ bạn sửa repo: ứng dụng GitHub của nền tảng hoặc tệp vibefix\.yml không còn dùng được trong repo/)
    expect(wait).toHaveTextContent('Nếu đến hạn chọn cách nhận mã mà repo chưa được sửa, công việc kết thúc mà chưa chép mã.')
    expect(wait).toHaveTextContent('Nền tảng kiểm tra lại lúc 10:30 28/10.')
    // The check's own sentence is not the run's.
    expect(screen.queryByText(/nền tảng chưa đọc được repo nguồn trên GitHub/)).toBeNull()
    expect(screen.getByRole('link', { name: 'Mở trang sản phẩm' })).toHaveAttribute('href', '/san-pham/pr1')
    expect(screen.getByRole('group', { name: 'Merge cuối' })).toBeInTheDocument()
  })
})
