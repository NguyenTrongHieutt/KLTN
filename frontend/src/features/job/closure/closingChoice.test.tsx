import { act, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { Toaster } from '@/components/Toaster'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, gitHubLink, json, signedInUser, signedInWithGoogle, inEveryJob } from '@/test/fakeBackend'
import { ClosingChoice } from './ClosingChoice'
import { pinToday } from '@/lib/dates'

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
  const client = createQueryClient()
  render(
    <QueryClientProvider client={client}>
      <Toaster>
        <RouterProvider router={router} />
      </Toaster>
    </QueryClientProvider>,
  )
  return client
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
    // The moment comes from the clock (now plus Retry-After), so its year is read against the clock too.
    pinToday()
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

/** A Job with repositories and no linked repository, Closing, with the choice open (Story 26.8 Tier 2). */
const unlinked = {
  ...open,
  repository: '',
  linkedAtClosing: false,
  choice: { ...open.choice, finalMerge: false, intermediaryUrl: null, link: true },
}

const URL_OF_REPO = 'https://github.com/lan-nguyen/ma-nhan'

/** The reads of the closing link step as far as "Liên kết": both checks pass. */
const linkStepChecks = {
  'POST /api/v1/products/repository-check': () =>
    json({
      githubId: 4001,
      fullName: 'lan-nguyen/ma-nhan',
      htmlUrl: URL_OF_REPO,
      ownerType: 'User',
      sizeKb: 1,
      defaultBranch: 'main',
    }),
  'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/ma-nhan', defaultBranch: 'main' }),
}

/** The card's action, the address, "Kiểm tra", the three statements, then the step's "Liên kết". */
async function pressLink(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
  await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
  await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
  await screen.findByText('Đúng bản nền tảng công bố')
  for (const box of within(screen.getByRole('group', { name: 'Xác nhận các lưu ý' })).getAllByRole('checkbox')) {
    await user.click(box)
  }
  await user.click(screen.getByRole('button', { name: 'Liên kết' }))
  return screen.findByRole('dialog', { name: 'Liên kết lan-nguyen/ma-nhan để nhận mã?' })
}

describe('A repository linked at the closing choice (R95, R96, Story 26.8 Tier 2)', () => {
  it('offers the link card first beside the self-download, and opens the step below the cards', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(unlinked),
    })
    renderChoice()

    expect(await screen.findByText('Chọn trước 13/11')).toBeInTheDocument()
    expect(screen.getAllByRole('heading', { level: 4 }).map((heading) => heading.textContent)).toEqual([
      'Liên kết kho GitHub để nhận mã',
      'Tôi đã tự tải / clone từ GitHub',
    ])
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    const action = screen.getByRole('button', { name: 'Liên kết kho GitHub' })
    expect(action).toHaveAttribute('aria-expanded', 'false')

    await user.click(action)

    const step = await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    const field = await within(step).findByLabelText('Đường dẫn repo trên GitHub')
    await vi.waitFor(() => expect(field).toHaveFocus())
    expect(action).toHaveAttribute('aria-expanded', 'true')
    // The Deadline chip stays while the step is open.
    expect(screen.getByText('Chọn trước 13/11')).toBeInTheDocument()

    await user.click(within(step).getByRole('button', { name: 'Đóng' }))
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    expect(action).toHaveFocus()
  })

  it('says why no repository can be linked, with no link card', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({ ...unlinked, choice: { ...unlinked.choice, link: false, linkRefusal: 'WORKFLOW_FILES_CHANGED' } }),
    })
    renderChoice()

    expect(await screen.findByRole('heading', { name: 'Liên kết kho GitHub để nhận mã' })).toBeInTheDocument()
    expect(screen.getByText(/không nhận mã bằng cách liên kết repo được/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Liên kết kho GitHub' })).toBeNull()
    expect(screen.getByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
  })

  it('gives an active Crew member the Mentor’s read-only line', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/final-merge': () => json({ ...open, audience: 'CREW', receipt: null, merge: null }),
    })
    renderChoice()

    expect(await screen.findByText('Khách hàng đang chọn cách nhận mã (hạn 13/11)')).toBeInTheDocument()
    expect(screen.queryByRole('button')).toBeNull()
    expect(screen.queryByRole('link')).toBeNull()
  })

  it('speaks of a separate branch, not of a merge on GitHub, for a repository linked at the end', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json({ ...open, linkedAtClosing: true }),
    })
    renderChoice()

    expect(await screen.findByText(/GitHub không mở được pull request từ nó\./)).toBeInTheDocument()
    expect(screen.queryByText(/Bạn tự merge nhánh đó trên GitHub\./)).toBeNull()
  })

  it('says the two warnings, asks first, links only on the confirmation, then reads the choice again', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    let now: Record<string, unknown> = unlinked
    let reads = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => {
        reads += 1
        return json(now)
      },
      'PUT /api/v1/jobs/j1/repository': async (request) => {
        sent.push(await request.json())
        now = {
          ...open,
          repository: 'lan-nguyen/ma-nhan',
          linkedAtClosing: true,
          choice: { ...open.choice, intermediaryUrl: null, link: false },
        }
        return json({ productId: 'pr1', repositoryFullName: 'lan-nguyen/ma-nhan' })
      },
    })
    renderChoice()

    let dialog = await pressLink(user)
    expect(
      screen.getByText(
        'Repo liên kết lúc kết thúc có lịch sử riêng. Mã sẽ vào một nhánh riêng và GitHub không mở được pull request từ nhánh này. Bạn nên tạo repo mới để nhận mã.',
      ),
    ).toBeInTheDocument()
    expect(
      screen.getByText('Bạn chỉ liên kết được một lần ở bước này. Sau khi liên kết, bạn không đổi hay bỏ repo được.'),
    ).toBeInTheDocument()
    expect(screen.queryByText('Tự kiểm tra trước khi người khác đọc mã')).toBeNull()
    expect(dialog).toHaveTextContent(
      'Sau khi liên kết, bạn không đổi hay bỏ repo này được. Mã sẽ vào một nhánh riêng trong lan-nguyen/ma-nhan. Bạn vẫn phải bấm “Chép mã vào dự án của tôi” trước 13/11.',
    )
    expect(sent).toEqual([])
    await user.click(within(dialog).getByRole('button', { name: 'Quay lại' }))
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(sent).toEqual([])

    await user.click(screen.getByRole('button', { name: 'Liên kết' }))
    dialog = await screen.findByRole('dialog')
    const readsBefore = reads
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    expect(
      await screen.findByText('Đã liên kết lan-nguyen/ma-nhan. Nền tảng đang kiểm tra mã trước khi chép.'),
    ).toBeInTheDocument()
    expect(await screen.findByRole('link', { name: 'Xem bước merge cuối' })).toBeInTheDocument()
    expect(sent).toEqual([
      {
        repositoryUrl: URL_OF_REPO,
        publicNoticeVersion: '2.1',
        copyPermissionVersion: '2.1',
        detectionNoticeVersion: '2.1',
      },
    ])
    expect(reads).toBeGreaterThan(readsBefore)
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    // The toast is a dialog of its own, so the Confirmation dialog is asked for by its name.
    expect(screen.queryByRole('dialog', { name: /để nhận mã\?$/ })).toBeNull()
    await vi.waitFor(() => expect(screen.getByRole('heading', { level: 3 })).toHaveFocus())
  })

  /** The view the server gives when the closing choice is read again after each refusal. */
  const afterRefusal = {
    // The code's history holds a workflow file: no repository can receive it, and the choice says so.
    refused: { ...unlinked, choice: { ...unlinked.choice, link: false, linkRefusal: 'WORKFLOW_FILES_CHANGED' } },
    // Another tab linked a repository meanwhile.
    linked: {
      ...open,
      repository: 'lan-nguyen/kho-khac',
      linkedAtClosing: true,
      choice: { ...open.choice, intermediaryUrl: null, link: false },
    },
    // The repository runs another Job: this choice is as it was.
    same: unlinked,
  }

  it.each([
    ['WORKFLOW_FILES_CHANGED', /^Mã đã nghiệm thu từng có tệp trong thư mục \.github\/workflows\. GitHub không cho bước chép mã ghi các tệp này, nên không liên kết được repo/, 'refused'],
    ['GITHUB_UNAVAILABLE', /^GitHub chưa trả lời khi nền tảng kiểm tra mã đã nghiệm thu\. Hãy thử lại sau ít phút\.$/, 'unread'],
    ['REPOSITORY_HAS_RUNNING_JOB', /^Repo này đang có một công việc khác của bạn đang chạy hoặc sắp bắt đầu\. Hãy liên kết một repo khác\.$/, 'same'],
    ['REPOSITORY_LINK_FIXED', /^Không còn liên kết được repo ở bước này: bạn đã chọn xong cách nhận mã, hạn chọn đã qua, hoặc công việc đã có repo\.$/, 'linked'],
  ] as const)('words the refusal %s in the step, and keeps the form only while the link is still offered', { timeout: 20_000 }, async (reason, sentence, after) => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    let reads = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => {
        reads += 1
        return json(now)
      },
      'PUT /api/v1/jobs/j1/repository': () => {
        if (after !== 'unread') {
          now = afterRefusal[after]
        }
        return json({ status: 422, code: 'GUARD_FAILED', reason }, 422)
      },
    })
    renderChoice()

    const dialog = await pressLink(user)
    const readsBefore = reads
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    const step = screen.getByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    expect(await within(step).findByText(sentence)).toHaveAttribute('role', 'alert')
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(reads > readsBefore).toBe(after !== 'unread')
    if (after === 'unread' || after === 'same') {
      // The link is still offered: the form stays, with the address, for another try.
      expect(screen.getByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
      expect(screen.getByRole('button', { name: 'Liên kết kho GitHub' })).toBeInTheDocument()
      return
    }
    // Nothing is left to link: the form gives way to what the step was refused, until it is closed.
    await vi.waitFor(() => expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull())
    expect(screen.queryByRole('button', { name: 'Liên kết kho GitHub' })).toBeNull()
    expect(within(step).getByText(sentence)).toBeInTheDocument()
    expect(within(step).queryByRole('button', { name: 'Liên kết' })).toBeNull()
    // The dialog and the form that held the focus are gone: "Đóng" takes it.
    await vi.waitFor(() => expect(within(step).getByRole('button', { name: 'Đóng' })).toHaveFocus())
    if (after === 'refused') {
      expect(screen.getByText(/không nhận mã bằng cách liên kết repo được/)).toBeInTheDocument()
    } else {
      expect(screen.getByRole('link', { name: 'Xem bước merge cuối' })).toBeInTheDocument()
    }
    await user.click(within(step).getByRole('button', { name: 'Đóng' }))
    expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull()
    expect(screen.getByRole('heading', { level: 3 })).toHaveFocus()
  })

  it('closes an open step that holds no refusal once the choice no longer offers the link', async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
    })
    const client = renderChoice()
    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toBeInTheDocument()
    // The person came back to the tab by clicking into another field of the page.
    const elsewhere = document.createElement('input')
    document.body.append(elsewhere)
    elsewhere.focus()

    // Another tab linked a repository; this one reads the choice again, as it does when it gets the focus back.
    now = afterRefusal.linked
    await act(() => client.invalidateQueries({ queryKey: ['final-merge', 'j1'] }))

    await vi.waitFor(() => expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull())
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    expect(screen.getByRole('link', { name: 'Xem bước merge cuối' })).toBeInTheDocument()
    // The step closed by itself: the focus stays where the person is.
    expect(elsewhere).toHaveFocus()
    elsewhere.remove()
  })

  it('drops a refusal that asks to try again once the choice no longer offers the link', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
      'PUT /api/v1/jobs/j1/repository': () => json({ status: 422, code: 'GUARD_FAILED', reason: 'GITHUB_UNAVAILABLE' }, 422),
    })
    const client = renderChoice()
    const dialog = await pressLink(user)
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))
    expect(await screen.findByText(/Hãy thử lại sau ít phút\.$/)).toHaveAttribute('role', 'alert')

    // Another tab linked a repository: "try again" would ask for what this step no longer offers.
    now = afterRefusal.linked
    await act(() => client.invalidateQueries({ queryKey: ['final-merge', 'j1'] }))

    await vi.waitFor(() => expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull())
    expect(screen.queryByText(/Hãy thử lại sau ít phút/)).toBeNull()
  })

  it('keeps the form and the dialog until the answer is handled, though the choice read again offers no link', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    let answered = false
    let release: () => void = () => {}
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
      // The slowest of the reads made again after the command: its answer is handled only once this one is back.
      'GET /api/v1/identity/github': () =>
        answered
          ? new Promise<Response>((resolve) => {
              release = () => resolve(json(gitHubLink(signedInUser)))
            })
          : json(gitHubLink(signedInUser)),
      'PUT /api/v1/jobs/j1/repository': () => {
        answered = true
        now = afterRefusal.refused
        return json({ status: 422, code: 'GUARD_FAILED', reason: 'WORKFLOW_FILES_CHANGED' }, 422)
      },
    })
    renderChoice()
    const dialog = await pressLink(user)
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    // The choice is read again and offers no link, while the command still waits for its last read.
    expect(await screen.findByText(/không nhận mã bằng cách liên kết repo được/)).toBeInTheDocument()
    expect(screen.getByRole('dialog', { name: 'Liên kết lan-nguyen/ma-nhan để nhận mã?' })).toBeInTheDocument()
    expect(within(dialog).getByRole('button', { name: 'Đang liên kết…' })).toBeDisabled()
    expect(screen.getByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
    expect(screen.queryByRole('alert')).toBeNull()

    await act(async () => release())

    const step = screen.getByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    expect(await within(step).findByText(/^Mã đã nghiệm thu từng có tệp trong thư mục \.github\/workflows\./)).toHaveAttribute(
      'role',
      'alert',
    )
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    await vi.waitFor(() => expect(within(step).getByRole('button', { name: 'Đóng' })).toHaveFocus())
  })

  it('keeps the step while the command is out, though a receipt made in another tab is read meanwhile', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    let reads = 0
    let answered = false
    let release: () => void = () => {}
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => {
        reads += 1
        return json(now)
      },
      'GET /api/v1/identity/github': () =>
        answered
          ? new Promise<Response>((resolve) => {
              release = () => resolve(json(gitHubLink(signedInUser)))
            })
          : json(gitHubLink(signedInUser)),
      'PUT /api/v1/jobs/j1/repository': () => {
        answered = true
        // The Customer confirmed the receipt in another tab: the choice is made.
        now = {
          ...unlinked,
          receipt: { confirmedBy: '00000000-0000-7000-8000-000000000001', confirmedAt: '2026-11-10T07:30:00Z' },
          outcome: 'SELF_DOWNLOAD',
          choice: { ...unlinked.choice, link: false, selfDownload: false },
        }
        return json({ status: 422, code: 'GUARD_FAILED', reason: 'REPOSITORY_LINK_FIXED' }, 422)
      },
    })
    renderChoice()
    const dialog = await pressLink(user)
    const readsBefore = reads
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))
    await vi.waitFor(() => expect(reads).toBeGreaterThan(readsBefore))
    await act(async () => {
      await new Promise((done) => setTimeout(done, 50))
    })

    // The choice read again holds a receipt, and the step with its dialog is still there for the answer.
    expect(screen.getByRole('dialog', { name: 'Liên kết lan-nguyen/ma-nhan để nhận mã?' })).toBeInTheDocument()
    expect(screen.queryByText(/^Bạn đã xác nhận đã nhận mã lúc/)).toBeNull()

    await act(async () => release())

    // The refusal is said, and only then the receipt takes the step's place.
    expect((await screen.findAllByText(/^Không còn liên kết được repo ở bước này/)).length).toBeGreaterThan(0)
    expect(await screen.findByText(/^Bạn đã xác nhận đã nhận mã lúc/)).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull()
  })

  it('says a command that got no answer at once, without waiting for the reads made again', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let failed = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => json(unlinked),
      // The connection is away: a read made again after the command never answers.
      'GET /api/v1/identity/github': () => (failed ? new Promise<Response>(() => {}) : json(gitHubLink(signedInUser))),
      'PUT /api/v1/jobs/j1/repository': () => {
        failed = true
        return Promise.reject(new TypeError('Failed to fetch'))
      },
    })
    renderChoice()
    const dialog = await pressLink(user)
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    expect(await screen.findByText('Đã có lỗi. Hãy thử lại sau ít phút.')).toHaveAttribute('role', 'alert')
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    // Nothing was linked and the link is still offered: the form stays for another try.
    expect(screen.getByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
  })

  it('gives "Đóng" the focus after a refusal though another dialog was opened on the page before', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
      'PUT /api/v1/jobs/j1/repository': () => {
        now = afterRefusal.refused
        return json({ status: 422, code: 'GUARD_FAILED', reason: 'WORKFLOW_FILES_CHANGED' }, 422)
      },
    })
    renderChoice()
    // The other card's dialog was opened and left: its button is what a dialog falls back to when its own opener is gone.
    const other = await screen.findByRole('button', { name: 'Tôi đã tự tải / clone từ GitHub' })
    await user.click(other)
    await user.click(within(await screen.findByRole('dialog', { name: 'Bạn đã có bản mã cuối cùng?' })).getByRole('button', { name: 'Quay lại' }))
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())

    const dialog = await pressLink(user)
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    const step = screen.getByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    await within(step).findByText(/^Mã đã nghiệm thu từng có tệp trong thư mục \.github\/workflows\./)
    await vi.waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    await vi.waitFor(() => expect(within(step).getByRole('button', { name: 'Đóng' })).toHaveFocus())
    // Still there a moment later: nothing hands the focus to the other card's button afterwards.
    await act(async () => {
      await new Promise((done) => setTimeout(done, 50))
    })
    expect(within(step).getByRole('button', { name: 'Đóng' })).toHaveFocus()
    expect(other).not.toHaveFocus()
  })

  it('closes a step whose GitHub read has not answered once the choice offers no link', async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
      // Neither the gate nor the step is on screen while this read is out: nothing there could close the section.
      'GET /api/v1/identity/github': () => new Promise<Response>(() => {}),
    })
    const client = renderChoice()
    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    expect(await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeInTheDocument()

    now = afterRefusal.refused
    await act(() => client.invalidateQueries({ queryKey: ['final-merge', 'j1'] }))

    await vi.waitFor(() => expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull())
  })

  it('closes the GitHub gate of an open step by hand, and by itself once the choice offers no link', async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json(now),
    })
    const client = renderChoice()
    const card = await screen.findByRole('button', { name: 'Liên kết kho GitHub' })
    await user.click(card)
    const gate = await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    expect(within(gate).queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()

    await user.click(await within(gate).findByRole('button', { name: 'Quay lại' }))
    expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeNull()
    expect(card).toHaveFocus()

    await user.click(card)
    await within(await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).findByRole('button', {
      name: 'Quay lại',
    })
    // The gate's own notice is open, with the focus in it.
    await user.click(screen.getByRole('button', { name: 'Liên kết GitHub ↗ (github.com)' }))
    expect(await screen.findByRole('dialog')).toBeInTheDocument()
    // The history scan ended meanwhile: no repository can receive this code, and nothing invites a link any more.
    now = afterRefusal.refused
    await act(() => client.invalidateQueries({ queryKey: ['final-merge', 'j1'] }))

    expect(await screen.findByText(/không nhận mã bằng cách liên kết repo được/)).toBeInTheDocument()
    // While a dialog is open the page behind it is hidden from the role queries: asked for with the hidden ones.
    await vi.waitFor(() =>
      expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub để nhận mã', hidden: true })).toBeNull(),
    )
    // The dialog went with the gate, and the card with the choice: the heading takes the focus they held.
    expect(screen.queryByRole('dialog')).toBeNull()
    await vi.waitFor(() => expect(screen.getByRole('heading', { level: 3 })).toHaveFocus())
  })

  it('keeps the dialog while the link command is out, so that leaving it is never a cancellation', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let answer: (response: Response) => void = () => {}
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      ...linkStepChecks,
      'GET /api/v1/jobs/j1/final-merge': () => json(unlinked),
      'PUT /api/v1/jobs/j1/repository': (request) => {
        sent.push(request.url)
        return new Promise<Response>((resolve) => {
          answer = resolve
        })
      },
    })
    renderChoice()

    const dialog = await pressLink(user)
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))
    await vi.waitFor(() => expect(sent).toHaveLength(1))
    expect(within(dialog).getByRole('button', { name: 'Đang liên kết…' })).toBeDisabled()

    // "Quay lại" says that the command cannot be taken back and does nothing, yet stays a place for the focus: with
    // both buttons natively disabled the keyboard would walk out of the dialog into the page behind it.
    const back = within(dialog).getByRole('button', { name: 'Quay lại' })
    expect(back).toHaveAttribute('aria-disabled', 'true')
    expect(back).not.toBeDisabled()
    await user.click(back)
    await user.keyboard('{Escape}')
    // The card that opened the step cannot take it away either.
    expect(screen.getByRole('button', { name: 'Liên kết kho GitHub', hidden: true })).toBeDisabled()

    expect(screen.getByRole('dialog', { name: 'Liên kết lan-nguyen/ma-nhan để nhận mã?' })).toBeInTheDocument()
    expect(sent).toHaveLength(1)

    // The answer is a refusal: it is said in the step, and only then the dialog goes.
    await act(async () => {
      answer(json({ status: 422, code: 'GUARD_FAILED', reason: 'GITHUB_UNAVAILABLE' }, 422))
    })
    expect(await screen.findByText(/^GitHub chưa trả lời khi nền tảng kiểm tra mã đã nghiệm thu\./)).toHaveAttribute('role', 'alert')
    await vi.waitFor(() => expect(screen.queryByRole('dialog', { name: /để nhận mã\?$/ })).toBeNull())
  })
})

describe('A closing choice that could not be read', () => {
  /** The choice's deadline runs on, so a failed read is said, with Retry; a not-found answer stays silent. */
  it('says so with Retry instead of dropping the step', async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1/final-merge': () => json({ status: 500, code: 'INTERNAL_ERROR' }, 500),
    })
    renderChoice()

    expect(within(await screen.findByRole('alert')).getByRole('button', { name: 'Thử lại' })).toBeInTheDocument()
  })
})
