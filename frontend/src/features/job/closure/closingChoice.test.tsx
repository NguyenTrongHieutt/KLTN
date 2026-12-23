import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { Toaster } from '@/components/Toaster'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, json, signedInUser, inEveryJob } from '@/test/fakeBackend'
import { ClosingChoice } from './ClosingChoice'

vi.mock('@/lib/redirect', () => ({ redirectTo: vi.fn() }))

const open = {
  id: 'a1',
  status: 'REQUESTED',
  repository: 'quan-may/so-dat-ban',
  deadlineAt: '2026-11-13T03:00:00Z',
  audience: 'CUSTOMER',
  productId: 'pr1',
  choice: {
    deadlineAt: '2026-11-13T03:00:00Z',
    near: false,
    finalMerge: true,
    selfDownload: true,
    download: true,
    intermediaryUrl: 'https://github.com/vibefix-dev/job-7-intermediary',
  },
}

function renderChoice() {
  const router = createMemoryRouter(
    [{ path: '/cong-viec/:jobId', element: <ClosingChoice jobId="j1" version={8} /> }],
    { initialEntries: ['/cong-viec/j1'] },
  )
  render(
    <QueryClientProvider client={createQueryClient()}>
      <Toaster>
        <RouterProvider router={router} />
      </Toaster>
    </QueryClientProvider>,
  )
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.mocked(redirectTo).mockClear()
})

describe('The Closing choice cards (FR-37, FR-38, D10, UX-DR116, Stories 23.10a and 23.10b)', () => {
  it('shows both ways of receiving the code under the deadline chip, neither preselected', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
    })
    renderChoice()

    expect(await screen.findByText('Chọn trước 13/11')).toBeInTheDocument()
    expect(screen.getByText('Merge vào repo nguồn')).toBeInTheDocument()
    expect(screen.getByText(/GitHub Actions trong quan-may\/so-dat-ban chép mã đã nghiệm thu/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Xem bước merge cuối' })).toHaveAttribute('href', '#hop-nhat-cuoi')
    expect(screen.getByRole('heading', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.queryByRole('radio')).toBeNull()
    expect(screen.queryByText(/khuyến nghị/)).toBeNull()
  })

  it('links the Intermediary Repository and numbers the steps without asking for a command', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
    })
    renderChoice()

    expect(await screen.findByRole('link', { name: /Mở repo trung gian/ })).toHaveAttribute(
      'href',
      'https://github.com/vibefix-dev/job-7-intermediary',
    )
    const steps = screen.getByRole('list')
    expect(within(steps).getAllByRole('listitem')).toHaveLength(4)
    expect(steps).toHaveTextContent('Download ZIP')
    expect(screen.getByText('Bạn không cần chạy lệnh nào.')).toBeInTheDocument()
  })

  it('records the code receipt after the confirmation dialog, which names the deletion date', async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    const confirmed = {
      ...open,
      status: 'USED',
      outcome: 'SELF_DOWNLOAD',
      receipt: { confirmedBy: '00000000-0000-7000-8000-000000000001', confirmedAt: '2026-11-10T07:30:00Z' },
      choice: { ...open.choice, finalMerge: false, selfDownload: false },
    }
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...open, choice: { ...open.choice, deletionAt: '2026-12-10T03:00:00Z' } }),
      'POST /api/v1/jobs/j1/code-receipt': async (request) => {
        sent.push(await request.json())
        return json(confirmed)
      },
    })
    renderChoice()

    await user.click(await screen.findByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' }))
    const dialog = await screen.findByRole('dialog', { name: 'Bạn đã có bản mã cuối cùng?' })
    expect(dialog).toHaveTextContent('đến 10/12')
    expect(dialog).toHaveTextContent('không hoàn tác được')
    await user.click(within(dialog).getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' }))

    expect(await screen.findByText('Bạn đã xác nhận đã nhận mã lúc 14:30 10/11.')).toBeInTheDocument()
    expect(sent).toEqual([{ confirmed: true, version: 8 }])
    expect(screen.queryByText('Chọn trước 13/11')).toBeNull()
  })

  /** Story 26.8 (R97): one press asks for GitHub's address of the archive and sends the browser there. */
  it('sends the browser to GitHub’s archive of the accepted code on “Tải mã về máy”', async () => {
    const user = userEvent.setup()
    const address = 'https://codeload.github.com/vibefix-dev/job-7-intermediary/legacy.zip/abc?token=signed'
    let asked = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
      'POST /api/v1/jobs/j1/code-download': () => {
        asked += 1
        return json({ url: address })
      },
    })
    renderChoice()

    expect(await screen.findByText(/Bạn không cần tài khoản GitHub/)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Tải mã về máy' }))

    await vi.waitFor(() => expect(redirectTo).toHaveBeenCalledWith(address))
    expect(asked).toBe(1)
    // Asking for the address confirms nothing: the receipt is still the Customer's to give.
    expect(screen.getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.queryByText(address)).toBeNull()
  })

  it('reads out a refusal under “Tải mã về máy” and leaves the page where it is', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
      'POST /api/v1/jobs/j1/code-download': () =>
        json({ status: 422, code: 'GUARD_FAILED', reason: 'DOWNLOAD_UNAVAILABLE' }, 422),
    })
    renderChoice()

    await user.click(await screen.findByRole('button', { name: 'Tải mã về máy' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('GitHub chưa cấp được địa chỉ tải mã. Hãy thử lại sau ít phút.')
    expect(redirectTo).not.toHaveBeenCalled()
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeEnabled()
  })

  /** Ten addresses in ten minutes: the eleventh press reads the download's own sentence, with the time to wait. */
  it('says from when the download can be asked for again once the limit is reached', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
      'POST /api/v1/jobs/j1/code-download': () =>
        new Response(JSON.stringify({ status: 429, code: 'RATE_LIMITED', reason: 'DOWNLOAD_LIMIT' }), {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '300' },
        }),
    })
    renderChoice()

    await user.click(await screen.findByRole('button', { name: 'Tải mã về máy' }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent(/Bạn đã bấm “Tải mã về máy” quá nhiều lần trong ít phút\. Bạn bấm lại được từ \d{2}:\d{2} \d{1,2}\/\d{1,2}\./)
    expect(alert).not.toHaveTextContent('Hãy thử lại sau .')
    expect(redirectTo).not.toHaveBeenCalled()
  })

  it('says there is no code left to download when the server finds none', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
      'POST /api/v1/jobs/j1/code-download': () =>
        json({ status: 409, code: 'CONFLICT', reason: 'NO_CODE_TO_DOWNLOAD' }, 409),
    })
    renderChoice()

    await user.click(await screen.findByRole('button', { name: 'Tải mã về máy' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Không còn mã để tải')
    expect(redirectTo).not.toHaveBeenCalled()
  })

  /** While the address is asked for, the button says so and a second press asks nothing. */
  it('asks once while the address is on its way, and says it is waiting', async () => {
    const user = userEvent.setup()
    let asked = 0
    let answer: (response: Response) => void = () => {}
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(open),
      'POST /api/v1/jobs/j1/code-download': () => {
        asked += 1
        return new Promise<Response>((resolve) => {
          answer = resolve
        })
      },
    })
    renderChoice()

    await user.click(await screen.findByRole('button', { name: 'Tải mã về máy' }))
    const waiting = await screen.findByRole('button', { name: 'Đang lấy địa chỉ tải…' })
    expect(waiting).toHaveAttribute('aria-disabled', 'true')
    await user.click(waiting)
    expect(asked).toBe(1)

    answer(json({ url: 'https://codeload.github.com/x.zip' }))
    await vi.waitFor(() => expect(redirectTo).toHaveBeenCalledTimes(1))
    expect(await screen.findByRole('button', { name: 'Tải mã về máy' })).not.toHaveAttribute('aria-disabled', 'true')
  })

  /** A choice the earlier rule opened for a Job with no accepted code: nothing to download, and the card says so. */
  it('does not tell the Customer to press a download that is not offered', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...open, choice: { ...open.choice, finalMerge: false, download: false, intermediaryUrl: null } }),
    })
    renderChoice()

    expect(await screen.findByText(/chưa có mã nào được nghiệm thu/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Tải mã về máy' })).toBeNull()
    expect(screen.queryByText(/Bấm “Tải mã về máy” để tải bản mã cuối/)).toBeNull()
    expect(screen.getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
  })

  /** A Job that ended another way, such as a cancellation with accepted code: the hint names the deletion date. */
  it('names the date the code is deleted under the download of a Job that has ended', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'ENDED',
          endReason: 'CANCELLED',
          deadlineAt: null,
          choice: {
            ...open.choice,
            deadlineAt: null,
            finalMerge: false,
            intermediaryUrl: null,
            deletionAt: '2026-12-10T03:00:00Z',
          },
        }),
    })
    renderChoice()

    expect(await screen.findByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByText(/Bạn vẫn tải được mã đến 10\/12/)).toBeInTheDocument()
  })

  /**
   * R95: a Job with repositories and no linked repository reads the self-download card alone under the deadline chip.
   * The Customer does not read the Intermediary Repository on GitHub, so there is no link to it and no GitHub steps.
   */
  it('offers the download alone, with no GitHub link or steps, to a Job with no linked repository', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          repository: '',
          choice: { ...open.choice, finalMerge: false, intermediaryUrl: null },
        }),
    })
    renderChoice()

    expect(await screen.findByText('Chọn trước 13/11')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.getByText('Bạn không cần chạy lệnh nào.')).toBeInTheDocument()
    expect(screen.queryByText('Merge vào repo nguồn')).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.queryByRole('list')).toBeNull()
    expect(screen.queryByText(/Download ZIP/)).toBeNull()
  })

  /** R98: the code stays downloadable after the receipt, until the repositories are deleted. */
  it('keeps “Tải mã về máy” after the receipt and names the date the code is deleted', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'USED',
          outcome: 'SELF_DOWNLOAD',
          receipt: { confirmedBy: '00000000-0000-7000-8000-000000000001', confirmedAt: '2026-11-10T07:30:00Z' },
          choice: {
            ...open.choice,
            deadlineAt: null,
            finalMerge: false,
            selfDownload: false,
            deletionAt: '2026-12-10T03:00:00Z',
          },
        }),
    })
    renderChoice()

    expect(await screen.findByText('Bạn đã xác nhận đã nhận mã lúc 14:30 10/11.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByText(/Bạn vẫn tải được mã đến 10\/12/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeNull()
  })

  /** A Job Cancelled with accepted work: the self-download path only, until the repositories are deleted. */
  it('offers the self-download alone when the Final Merge is no longer open', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'ENDED',
          endReason: 'CANCELLED',
          deadlineAt: null,
          choice: { ...open.choice, deadlineAt: null, finalMerge: false, selfDownload: true },
        }),
    })
    renderChoice()

    expect(await screen.findByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.queryByText('Merge vào repo nguồn')).toBeNull()
    expect(screen.queryByText(/Chọn trước/)).toBeNull()
  })

  it('shows nothing once neither path is open and nothing was received', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'USED',
          choice: { ...open.choice, finalMerge: false, selfDownload: false, download: false },
        }),
    })
    renderChoice()

    await vi.waitFor(() => expect(screen.queryByText(/Chọn trước/)).toBeNull())
    expect(screen.queryByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeNull()
  })

  /** Story 23.10b: the deadline passed with neither path taken, so the Job ended without the Customer's word. */
  it('tells the Customer the Job ended unconfirmed and keeps the self-download open until the deletion', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'ENDED',
          endReason: 'DEADLINE',
          deadlineAt: null,
          outcome: 'UNCONFIRMED',
          choice: {
            ...open.choice,
            deadlineAt: null,
            finalMerge: false,
            selfDownload: true,
            deletionAt: '2026-12-10T03:00:00Z',
          },
        }),
    })
    renderChoice()

    expect(await screen.findByRole('heading', { name: 'Bạn chưa xác nhận đã nhận mã' })).toBeInTheDocument()
    expect(screen.getByText(/Bạn vẫn tải được mã đến 10\/12; sau ngày đó mã bị xóa/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Mở repo trung gian/ })).toBeInTheDocument()
    expect(screen.queryByText(/Chọn trước/)).toBeNull()
    expect(screen.queryByText('Merge vào repo nguồn')).toBeNull()
  })

  /** The repositories went with the deletion: the ending still reads, and says the code is gone from vibefix. */
  it('says the Intermediary has been deleted once there is nothing left to download', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          status: 'ENDED',
          endReason: 'DEADLINE',
          deadlineAt: null,
          outcome: 'UNCONFIRMED',
          choice: {
            deadlineAt: null,
            near: false,
            finalMerge: false,
            selfDownload: false,
            download: false,
            intermediaryUrl: null,
          },
        }),
    })
    renderChoice()

    expect(await screen.findByRole('heading', { name: 'Bạn chưa xác nhận đã nhận mã' })).toBeInTheDocument()
    expect(screen.getByText(/Repo trung gian đã bị xóa/)).toBeInTheDocument()
    expect(screen.queryByText(/vẫn tải được mã/)).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('gives the Mentor one line saying the Customer never confirmed, with no date or action', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          audience: 'MENTOR',
          status: 'ENDED',
          endReason: 'DEADLINE',
          deadlineAt: null,
          outcome: 'UNCONFIRMED',
          receipt: null,
          merge: null,
          choice: { ...open.choice, deadlineAt: null, intermediaryUrl: null, finalMerge: false, selfDownload: true },
        }),
    })
    renderChoice()

    expect(await screen.findByText('Khách hàng chưa xác nhận đã nhận code.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.queryByText(/10\/12/)).toBeNull()
  })

  it('gives the Mentor one read-only line with the deadline, then the outcome', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...open, audience: 'MENTOR', receipt: null, merge: null }),
    })
    renderChoice()

    expect(await screen.findByText('Khách hàng đang chọn cách nhận mã (hạn 13/11)')).toBeInTheDocument()
    expect(screen.queryByRole('button')).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
  })

  /** A Job cancelled at J10 has no choice left to report and no outcome of this story's: nothing shows. */
  it('tells the Mentor nothing about a Job that ended another way', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          audience: 'MENTOR',
          status: 'ENDED',
          endReason: 'CANCELLED',
          outcome: null,
          choice: { ...open.choice, deadlineAt: null, finalMerge: false, selfDownload: true },
        }),
    })
    renderChoice()

    await vi.waitFor(() => expect(screen.queryByText(/đang chọn cách nhận mã/)).toBeNull())
    expect(screen.queryByText(/Khách hàng/)).toBeNull()
  })

  it('tells the Mentor the outcome once the Customer took the code themselves', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          ...open,
          audience: 'MENTOR',
          status: 'USED',
          outcome: 'SELF_DOWNLOAD',
          choice: { ...open.choice, intermediaryUrl: null, finalMerge: false, selfDownload: false },
        }),
    })
    renderChoice()

    expect(await screen.findByText('Khách hàng đã tự tải mã từ repo trung gian.')).toBeInTheDocument()
    expect(screen.queryByText(/Chọn trước/)).toBeNull()
  })
})
