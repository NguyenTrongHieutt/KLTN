import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { ApiError } from '@/lib/apiClient'
import { formatDayMonthTime } from '@/lib/dates'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, json, signedInUser } from '@/test/fakeBackend'
import { IntermediaryReadSwitch } from './IntermediaryReadSwitch'
import { switchProblem } from './readSwitchProblem'
import { READ_SWITCH_MARKER_MS, rememberReadSwitch, takeReadSwitch } from './readSwitchReturn'

vi.mock('@/lib/redirect', () => ({ redirectTo: vi.fn() }))

const INVITATION = 'https://github.com/vibefix-dev/job-1-intermediary/invitations'
const REPOSITORY = 'https://github.com/vibefix-dev/job-1-intermediary'
const AUTHORIZATION = 'https://github.com/login/oauth/authorize?client_id=dev&state=abc'

/** The Setup as the Customer reads it, once the Job is Active, with the switch and the Customer's own row as given. */
const setup = (intermediaryRead: unknown, people: unknown[] = [], extra: Record<string, unknown> = {}) => ({
  jobId: 'j1',
  jobState: 'ACTIVE',
  viewer: 'CUSTOMER',
  assessment: false,
  productId: 'p1',
  status: 'DONE',
  steps: [],
  canRetry: false,
  people,
  intermediaryRead,
  ...extra,
})

const off = { on: false, canChange: true }
const on = { on: true, canChange: true }
const mentorRow = { role: 'MENTOR', name: 'Đỗ Mạnh Hùng', state: 'WRITE' }
const invited = { role: 'CUSTOMER', name: 'lan-dev', state: 'INVITED', expiresAt: '2026-12-24T03:00:00Z', githubUrl: INVITATION }

/** A backend that holds one Setup and applies the switch's PUT to it, as the server does; the requests' bodies are kept. */
function backendWith(initial: unknown, afterOn: unknown = setup(on, [invited]), session = signedInUser) {
  let current = initial
  const bodies: unknown[] = []
  fakeBackend(session, {
    'GET /api/v1/jobs/j1/setup': () => json(current),
    'PUT /api/v1/jobs/j1/intermediary-read': async (request) => {
      const body = (await request.json()) as { on: boolean }
      bodies.push(body)
      current = body.on ? afterOn : setup(off, [mentorRow])
      return json(current)
    },
    'POST /api/v1/identity/github/link': () => json({ authorizationUrl: AUTHORIZATION }),
  })
  return bodies
}

function renderSwitch() {
  render(
    <MemoryRouter>
      <QueryClientProvider client={createQueryClient()}>
        <IntermediaryReadSwitch jobId="j1" />
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

const control = () => screen.findByRole('switch', { name: 'Xem mã trên GitHub' })

afterEach(() => {
  vi.unstubAllGlobals()
  vi.mocked(redirectTo).mockReset()
  window.sessionStorage.clear()
})

describe('JOB-1 "Xem mã trên GitHub" (Story 26.6, UX-DR147, R84)', () => {
  it('shows the switch off with its help text, and nothing of a read (JOB-1-KH-xem-ma-tat)', async () => {
    backendWith(setup(off, [mentorRow]))
    renderSwitch()

    const switchControl = await control()
    expect(switchControl).not.toBeChecked()
    expect(switchControl).toBeEnabled()
    // The help text is the glossary's, and the control is described by it.
    expect(switchControl).toHaveAccessibleDescription(/Bật để nhận lời mời đọc repo trung gian trên GitHub; tắt thì quyền đọc bị thu hồi/)
    expect(screen.getByText(/Không bật, bạn vẫn xem từng bàn giao ngay trên nền tảng\./)).toBeInTheDocument()
    expect(screen.getAllByText('Đang tắt')).not.toHaveLength(0)
    expect(screen.queryByText(/Lời mời đọc/)).not.toBeInTheDocument()
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
  })

  it('is operable from the keyboard, and turns on with {on: true} (JOB-1-KH-xem-ma-cho-moi)', async () => {
    const user = userEvent.setup()
    const bodies = backendWith(setup(off, [mentorRow]), setup(on, [mentorRow], { people: [mentorRow, invited] }))
    renderSwitch()

    const switchControl = await control()
    switchControl.focus()
    await user.keyboard(' ')

    await waitFor(() => expect(bodies).toEqual([{ on: true }]))
    expect(await screen.findByText('Lời mời đọc đang chờ bạn chấp nhận trên GitHub · hết hạn 24/12.')).toBeInTheDocument()
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).toBeChecked()
    expect(screen.getByRole('link', { name: /Mở lời mời trên GitHub/ })).toHaveAttribute('href', INVITATION)
    expect(screen.getByRole('link', { name: /Mở lời mời trên GitHub/ })).toHaveAttribute('target', '_blank')
  })

  it('says the two-factor step comes first, with the link to GitHub\'s security settings (JOB-1-KH-can-2fa-doc)', async () => {
    backendWith(setup(on, [mentorRow, invited]))
    renderSwitch()

    expect(
      await screen.findByText(
        'Bật xác thực hai lớp trên GitHub trước (nếu chưa bật), rồi chấp nhận lời mời. Khi chưa bật, GitHub làm mờ nút chấp nhận.',
      ),
    ).toBeInTheDocument()
    const twoFactor = screen.getByRole('link', { name: /Bật xác thực hai lớp/ })
    expect(twoFactor).toHaveAttribute('href', 'https://github.com/settings/security')
    expect(twoFactor).toHaveTextContent('(github.com)')
    // Nothing waits for the Customer's read (R84).
    expect(screen.getByText(/Không bắt buộc: công việc không chờ lời mời này/)).toBeInTheDocument()
  })

  it('says the invitation is being sent while the row is not there yet or is INVITING', async () => {
    backendWith(setup(on, [mentorRow]))
    renderSwitch()
    expect(await screen.findByText(/Đang gửi lời mời đọc\./)).toBeInTheDocument()
    // It does not promise when: an Active Job's Setup is read every 30 s.
    expect(screen.getByText(/Lời mời sẽ hiện ở đây sau ít phút/)).toBeInTheDocument()
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
  })

  it('while the Job is Starting only points to the step tracker, which shows the invitation (no duplicate)', async () => {
    backendWith(setup(on, [mentorRow, invited], { jobState: 'STARTING' }))
    renderSwitch()

    expect(
      await screen.findByText(
        'Lời mời đọc và cách bật xác thực hai lớp hiện ở bước “Mời trên GitHub” trong phần “Chuẩn bị repo” phía trên.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).toBeChecked()
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
    expect(screen.queryByText(/Bật xác thực hai lớp trên GitHub trước/)).not.toBeInTheDocument()
    expect(screen.getByRole('status')).toHaveTextContent('Lời mời đọc: chờ bạn chấp nhận trên GitHub.')
  })

  it("names an Assessment Job's own step in the Starting pointer", async () => {
    backendWith(setup(on, [mentorRow], { jobState: 'STARTING', assessment: true }))
    renderSwitch()
    expect(await screen.findByText(/hiện ở bước “Mời đọc repo trung gian trên GitHub”/)).toBeInTheDocument()
  })

  it('keeps the live region to one short sentence, not the block with its links', async () => {
    backendWith(setup(on, [mentorRow, invited]))
    renderSwitch()

    await screen.findByText(/hết hạn 24\/12/)
    const status = screen.getByRole('status')
    expect(status).toHaveTextContent('Lời mời đọc: chờ bạn chấp nhận trên GitHub.')
    expect(within(status).queryByRole('link')).not.toBeInTheDocument()
  })

  it('shows "Đang bật…" while the request runs, and keeps the switch focusable but inert', async () => {
    const user = userEvent.setup()
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => (release = resolve))
    const bodies: unknown[] = []
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup(off, [mentorRow])),
      'PUT /api/v1/jobs/j1/intermediary-read': async (request) => {
        bodies.push(await request.json())
        await held
        return json(setup(on, [mentorRow, invited]))
      },
    })
    renderSwitch()

    const switchControl = await control()
    await user.click(switchControl)

    expect((await screen.findAllByText('Đang bật…')).length).toBeGreaterThan(0)
    expect(switchControl).toHaveAttribute('aria-disabled', 'true')
    expect(switchControl).not.toBeDisabled()
    switchControl.focus()
    expect(switchControl).toHaveFocus()
    // A second change while it runs is ignored.
    await user.click(switchControl)
    expect(bodies).toEqual([{ on: true }])

    release()
    expect(await screen.findByText(/hết hạn 24\/12/)).toBeInTheDocument()
    expect(screen.queryByText('Đang bật…')).not.toBeInTheDocument()
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).not.toHaveAttribute('aria-disabled')
  })

  it('shows "Đang tắt…" while turning off', async () => {
    const user = userEvent.setup()
    let release: () => void = () => {}
    const held = new Promise<void>((resolve) => (release = resolve))
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup(on, [mentorRow, invited])),
      'PUT /api/v1/jobs/j1/intermediary-read': async () => {
        await held
        return json(setup(off, [mentorRow]))
      },
    })
    renderSwitch()

    await user.click(await control())

    expect((await screen.findAllByText('Đang tắt…')).length).toBeGreaterThan(0)
    release()
    await waitFor(() => expect(screen.queryByText('Đang tắt…')).not.toBeInTheDocument())
  })

  it('says it is being sent for an INVITING row too', async () => {
    backendWith(setup(on, [{ role: 'CUSTOMER', name: 'lan-dev', state: 'INVITING' }]))
    renderSwitch()
    expect(await screen.findByText(/Đang gửi lời mời đọc\./)).toBeInTheDocument()
  })

  it('links to the Intermediary Repository once accepted (JOB-1-KH-xem-ma-da-cap)', async () => {
    backendWith(setup(on, [mentorRow, { role: 'CUSTOMER', name: 'lan-dev', state: 'ACCEPTED', githubUrl: REPOSITORY }]))
    renderSwitch()

    expect(await screen.findByText(/Bạn đã chấp nhận lời mời/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Mở repo trung gian trên GitHub/ })).toHaveAttribute('href', REPOSITORY)
    expect(screen.queryByText(/Bật xác thực hai lớp/)).not.toBeInTheDocument()
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).toBeChecked()
  })

  it('turns off with no confirmation, sends {on: false}, and shows the state as off (JOB-1-KH-xem-ma-tat)', async () => {
    const user = userEvent.setup()
    const bodies = backendWith(setup(on, [mentorRow, invited]))
    renderSwitch()

    await user.click(await control())

    await waitFor(() => expect(bodies).toEqual([{ on: false }]))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    await waitFor(() => expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).not.toBeChecked())
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
    expect(screen.getAllByText('Đang tắt')).not.toHaveLength(0)
  })

  it('shows the state as text with no control when canChange is false', async () => {
    backendWith(setup({ on: true, canChange: false }, [mentorRow, invited]))
    renderSwitch()

    expect(await screen.findByRole('heading', { name: 'Xem mã trên GitHub' })).toBeInTheDocument()
    expect(screen.getByText('Đang bật')).toBeInTheDocument()
    expect(screen.queryByRole('switch')).not.toBeInTheDocument()
    expect(screen.getByText(/Lời mời đọc đang chờ bạn chấp nhận/)).toBeInTheDocument()
  })

  it('shows nothing to anyone without the switch (no `intermediaryRead`)', async () => {
    const seen = fakeBackend(signedInUser, { 'GET /api/v1/jobs/j1/setup': () => json(setup(null, [mentorRow])) })
    renderSwitch()

    // The Setup was read, and the page still has nothing of the switch on it.
    await waitFor(() => expect(seen.some((request) => request.url.endsWith('/api/v1/jobs/j1/setup'))).toBe(true))
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(screen.queryByRole('heading')).not.toBeInTheDocument()
    expect(screen.queryByRole('switch')).not.toBeInTheDocument()
  })

  it('shows the GitHub gate first when no account is linked, and sends nothing (JOB-1-KH-xem-ma-lien-ket-github)', async () => {
    const user = userEvent.setup()
    const bodies = backendWith(setup(off, [mentorRow]), undefined, { ...signedInUser, githubLogin: undefined })
    renderSwitch()

    await user.click(await control())

    expect(await screen.findByRole('heading', { name: 'Liên kết GitHub để bật “Xem mã trên GitHub”' })).toBeInTheDocument()
    expect(screen.getByText('Sau khi liên kết, bạn quay về đúng trang này.')).toBeInTheDocument()
    expect(bodies).toEqual([])
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).not.toBeChecked()

    // "Quay lại" closes the gate and puts the focus back on the switch.
    await user.click(screen.getByRole('button', { name: 'Quay lại' }))
    expect(screen.queryByRole('heading', { name: /Liên kết GitHub để/ })).not.toBeInTheDocument()
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).toHaveFocus()
  })

  it('keeps the Job for the way back when it leaves for GitHub, and sends the invitation once on return', async () => {
    const user = userEvent.setup()
    backendWith(setup(off, [mentorRow]), undefined, { ...signedInUser, githubLogin: undefined })
    renderSwitch()
    await user.click(await control())
    await user.click(await screen.findByRole('button', { name: /Liên kết GitHub/ }))
    const notice = await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })
    await user.click(within(notice).getByRole('button', { name: /Liên kết GitHub ↗/ }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith(AUTHORIZATION))
    expect(takeReadSwitch('j1')).toBe(true)
  })

  it('turns the switch on once when the Customer comes back linked, and never again after a reload', async () => {
    rememberReadSwitch('j1')
    const bodies = backendWith(setup(off, [mentorRow]))
    renderSwitch()

    await waitFor(() => expect(bodies).toEqual([{ on: true }]))
    expect(await screen.findByText(/Lời mời đọc đang chờ bạn chấp nhận/)).toBeInTheDocument()
    expect(takeReadSwitch('j1')).toBe(false)
  })

  it('sends nothing on return when the account is still not linked, and forgets the marker', async () => {
    rememberReadSwitch('j1')
    const bodies = backendWith(setup(off, [mentorRow]), undefined, { ...signedInUser, githubLogin: undefined })
    renderSwitch()
    await control()
    await waitFor(() => expect(takeReadSwitch('j1')).toBe(false))
    expect(bodies).toEqual([])
  })

  it('sends nothing for the marker of another Job, and drops it', async () => {
    rememberReadSwitch('j2')
    const bodies = backendWith(setup(off, [mentorRow]))
    renderSwitch()
    await control()
    await waitFor(() => expect(takeReadSwitch('j2')).toBe(false))
    expect(bodies).toEqual([])
  })

  it('sends nothing for a marker older than a few minutes, and drops it', async () => {
    rememberReadSwitch('j1', Date.now() - READ_SWITCH_MARKER_MS - 1000)
    const bodies = backendWith(setup(off, [mentorRow]))
    renderSwitch()
    await control()
    await waitFor(() => expect(takeReadSwitch('j1')).toBe(false))
    expect(bodies).toEqual([])
  })

  it('sends nothing when the marker is found with the switch already on, and drops it', async () => {
    rememberReadSwitch('j1')
    const bodies = backendWith(setup(on, [mentorRow, invited]))
    renderSwitch()
    await screen.findByText(/hết hạn 24\/12/)
    await waitFor(() => expect(takeReadSwitch('j1')).toBe(false))
    expect(bodies).toEqual([])
  })

  it('sends nothing when the marker is found with canChange false, and says nothing more', async () => {
    rememberReadSwitch('j1')
    const bodies = backendWith(setup({ on: false, canChange: false }, [mentorRow]))
    renderSwitch()
    expect(await screen.findByText('Đang tắt')).toBeInTheDocument()
    await waitFor(() => expect(takeReadSwitch('j1')).toBe(false))
    expect(bodies).toEqual([])
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(screen.queryByRole('switch')).not.toBeInTheDocument()
  })

  it('says why in place when the Job\'s repositories are not ready or are gone (READ_SWITCH_UNAVAILABLE), and reads the Setup again', async () => {
    const user = userEvent.setup()
    let gone = false
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup({ on: false, canChange: !gone }, [mentorRow])),
      'PUT /api/v1/jobs/j1/intermediary-read': () => {
        gone = true
        return json({ status: 409, code: 'CONFLICT', reason: 'READ_SWITCH_UNAVAILABLE' }, 409)
      },
    })
    renderSwitch()

    await user.click(await control())

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('Chưa bật hay tắt được “Xem mã trên GitHub”')
    expect(alert).not.toHaveTextContent('READ_SWITCH_UNAVAILABLE')
    // The Setup is read again: the repositories are gone, so the card shows the state with no control.
    await waitFor(() => expect(screen.queryByRole('switch')).not.toBeInTheDocument())
    expect(seen.filter((request) => request.method === 'GET' && request.url.endsWith('/jobs/j1/setup')).length).toBeGreaterThan(1)
    expect(screen.getByText('Đang tắt')).toBeInTheDocument()
  })

  it('ties another refusal to the switch by its description', async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup(off, [mentorRow])),
      'PUT /api/v1/jobs/j1/intermediary-read': () => json({ status: 500, code: 'INTERNAL' }, 500),
    })
    renderSwitch()

    const switchControl = await control()
    await user.click(switchControl)

    const alert = await screen.findByRole('alert')
    expect(switchControl).toHaveAccessibleDescription(new RegExp(alert.textContent ?? ''))
    expect(switchControl).toHaveAccessibleDescription(/Bật để nhận lời mời đọc/)
  })

  it('shows the GitHub gate, not a message, when the API refuses a turn-on for a missing link (GITHUB_NOT_LINKED)', async () => {
    const user = userEvent.setup()
    let linked = true
    const seen = fakeBackend(signedInUser, {
      'GET /api/v1/jobs/j1/setup': () => json(setup(off, [mentorRow])),
      'GET /api/v1/identity/github': () => json({ linked, blockers: [], noticeVersion: '1.1' }),
      'PUT /api/v1/jobs/j1/intermediary-read': () => {
        // The link was gone while the page still believed it was there.
        linked = false
        return json({ status: 403, code: 'FORBIDDEN', reason: 'GITHUB_NOT_LINKED' }, 403)
      },
    })
    renderSwitch()

    await user.click(await control())

    expect(await screen.findByRole('heading', { name: 'Liên kết GitHub để bật “Xem mã trên GitHub”' })).toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Liên kết GitHub/ })).not.toBeInTheDocument()
    expect(seen.filter((request) => request.method === 'GET' && request.url.endsWith('/identity/github')).length).toBeGreaterThan(1)
    expect(screen.getByRole('switch', { name: 'Xem mã trên GitHub' })).not.toBeChecked()
  })
})

describe('switchProblem', () => {
  it('names when the switch turns on again past three switch-ons in 24 hours, and leaves other refusals to the mapping', () => {
    const now = new Date('2026-12-10T03:00:00Z')
    const limited = new ApiError(429, { code: 'RATE_LIMITED', reason: 'READ_SWITCH_LIMIT' }, 3600)
    expect(switchProblem(limited, now).text).toBe(
      `Bạn đã bật “Xem mã trên GitHub” 3 lần trong 24 giờ, mỗi lần là một lời mời GitHub mới. Bạn bật lại được từ ${formatDayMonthTime('2026-12-10T04:00:00.000Z')}.`,
    )
    const unavailable = new ApiError(409, { code: 'CONFLICT', reason: 'READ_SWITCH_UNAVAILABLE' })
    expect(switchProblem(unavailable, now).text).toContain('công việc chưa chuẩn bị xong repo')
  })
})
