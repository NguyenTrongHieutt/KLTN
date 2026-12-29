import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { ApiError } from '@/lib/apiClient'
import { redirectTo } from '@/lib/redirect'
import { fakeBackend, inEveryJob, json, signedInUser, signedInWithGoogle } from '@/test/fakeBackend'
import { inLinkWindow, linkAdvised } from './linkApi'
import { linkProblem } from './linkText'

vi.mock('@/lib/redirect', () => ({ redirectTo: vi.fn() }))

function renderAt(path: string, state?: unknown) {
  const router = createMemoryRouter(routes, { initialEntries: [state === undefined ? path : { pathname: path, state }] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

/** As {@link renderAt}, for a test that opens several pages one after the other. */
function renderUnmountable(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  return render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
}

const unlinked = {
  id: 'p1',
  name: 'Sổ đặt bàn Quán Mây',
  description: 'Đặt bàn cho quán.',
  tools: ['LOVABLE'],
  createdAt: '2026-10-16T03:00:00Z',
  jobs: 1,
}

const linked = {
  ...unlinked,
  repositoryFullName: 'lan-nguyen/so-dat-ban',
  repositoryUrl: 'https://github.com/lan-nguyen/so-dat-ban',
  repositoryOwnerType: 'User',
  defaultBranch: 'main',
  sourceStatus: 'READY',
}

const job = {
  id: 'j1',
  productId: 'p1',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'OPEN',
  title: 'Sửa lỗi đặt bàn trùng giờ',
  problem: 'Hai khách đặt trùng một bàn.',
  expected: 'Mỗi bàn chỉ một khách.',
  jobTypes: ['BUG_FIX'],
  skills: [{ id: 'react', name: 'React', active: true }],
  screenshots: [],
  wantedObjects: [],
  budget: 'FROM_2M_TO_5M',
  createdAt: '2026-10-16T03:00:00Z',
  updatedAt: '2026-10-16T03:00:00Z',
  openedAt: '2026-10-16T03:00:00Z',
  lapsesAt: '2026-10-30T03:00:00Z',
  version: 3,
  selfMentored: false,
  agreementShared: false,
  agreementConfirmed: false,
  canCancelSelection: false,
}

const checked = {
  githubId: 4001,
  fullName: 'lan-nguyen/so-dat-ban',
  htmlUrl: 'https://github.com/lan-nguyen/so-dat-ban',
  ownerType: 'User',
  sizeKb: 38912,
  defaultBranch: 'main',
}

const URL_OF_REPO = 'https://github.com/lan-nguyen/so-dat-ban'

const refusal = (status: number, body: object) =>
  new Response(JSON.stringify({ status, ...body }), { status, headers: { 'Content-Type': 'application/problem+json' } })

const guard = (reason: string, repository?: string) => refusal(422, { code: 'GUARD_FAILED', reason, repository })

const catalog = () =>
  json({
    categories: [
      {
        id: 'c1',
        name: 'Giao diện web',
        skills: [
          { id: 'react', name: 'React', hint: 'Dependency dựng giao diện web.' },
          { id: 'supabase', name: 'Supabase', hint: 'Dịch vụ lưu dữ liệu và đăng nhập.' },
        ],
      },
    ],
  })

const calls = (seen: Request[]) => seen.map((request) => `${request.method} ${new URL(request.url, 'http://localhost').pathname}`)

/** The step as far as "Liên kết": the address, "Kiểm tra", and the three statements ticked. */
async function readyToLink(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
  await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
  await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
  await screen.findByText('Đúng bản nền tảng công bố')
  const statements = screen.getByRole('group', { name: 'Xác nhận các lưu ý' })
  for (const box of within(statements).getAllByRole('checkbox')) {
    await user.click(box)
  }
}

beforeEach(() => {
  window.sessionStorage.clear()
  vi.mocked(redirectTo).mockReset()
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('the link window and its advice (AD-49, R81, R82)', () => {
  it('is open in a Draft, Open, Selecting, and an Agreement with no confirmed version, and closed after', () => {
    for (const state of ['DRAFT', 'OPEN', 'SELECTING'] as const) {
      expect(inLinkWindow({ state, agreementConfirmed: false })).toBe(true)
    }
    expect(inLinkWindow({ state: 'AGREEMENT', agreementConfirmed: false })).toBe(true)
    expect(inLinkWindow({ state: 'AGREEMENT', agreementConfirmed: true })).toBe(false)
    for (const state of ['STARTING', 'ACTIVE', 'CLOSING', 'CLOSED', 'CANCELLED'] as const) {
      expect(inLinkWindow({ state, agreementConfirmed: false })).toBe(false)
    }
  })

  it('advises it for an Assessment and for the types that change a running Product, not for Documentation', () => {
    expect(linkAdvised(['ASSESSMENT'])).toBe(true)
    expect(linkAdvised(['BUG_FIX'])).toBe(true)
    expect(linkAdvised(['NEW_FEATURE', 'DOCUMENTATION'])).toBe(true)
    expect(linkAdvised(['DEPLOYMENT_OPERATIONS'])).toBe(true)
    expect(linkAdvised(['DOCUMENTATION'])).toBe(false)
    expect(linkAdvised([])).toBe(false)
  })
})

describe('"Liên kết kho GitHub (không bắt buộc)" on the Job page (Story 26.5)', () => {
  it('is collapsed until chosen, advises linking, and shows no GitHub step before the choice', { timeout: 20_000 }, async () => {
    const seen = fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    expect(within(panel).getByText('Nhóm có thể làm nhanh hơn và an toàn hơn khi có repo GitHub.')).toBeInTheDocument()
    expect(within(panel).getByRole('button', { name: 'Liên kết kho GitHub' })).toBeEnabled()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    expect(screen.queryByRole('heading', { name: /Liên kết GitHub để/ })).toBeNull()
    // Nothing of GitHub is read before the Customer chooses the option.
    expect(calls(seen)).not.toContain('GET /api/v1/identity/github')
  })

  it('gives no advice for a Job of Documentation alone, but still offers the option', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...job, jobTypes: ['DOCUMENTATION'] }),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    expect(within(panel).getByRole('button', { name: 'Liên kết kho GitHub' })).toBeInTheDocument()
    expect(within(panel).queryByText(/Nhóm có thể làm nhanh hơn/)).toBeNull()
  })

  it('shows the GitHub gate after the choice when GitHub is not linked, and returns to the same page', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let started: Record<string, unknown> | undefined
    fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/identity/github/link': async (request) => {
        started = await request.json()
        return json({ authorizationUrl: 'https://github.com/login/oauth/authorize?state=s' })
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    expect(await screen.findByRole('heading', { name: 'Liên kết GitHub để gắn kho GitHub vào công việc' })).toBeInTheDocument()
    expect(screen.getByText('Sau khi liên kết, bạn quay về đúng trang này.')).toBeInTheDocument()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()

    await user.click(screen.getByRole('button', { name: /Liên kết GitHub/ }))
    const notice = await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })
    await user.click(within(notice).getByRole('button', { name: /Liên kết GitHub ↗/ }))
    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith('https://github.com/login/oauth/authorize?state=s'))
    expect(started).toEqual({ noticeVersion: '1.1', returnTo: '/cong-viec/j1' })
    // The step reopens where it was once GitHub returns the Customer to the page.
    expect(JSON.parse(window.sessionStorage.getItem('vibefix.repositoryLink') ?? '{}')).toEqual({
      path: '/cong-viec/j1',
      jobId: 'j1',
      url: '',
      returned: true,
    })
  })

  it('reopens the step, empty and unchecked, when GitHub returns the Customer from the gate', { timeout: 20_000 }, async () => {
    window.sessionStorage.setItem(
      'vibefix.repositoryLink',
      JSON.stringify({ path: '/cong-viec/j1', jobId: 'j1', url: '', returned: true }),
    )
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue('')
    expect(screen.queryByRole('button', { name: 'Liên kết kho GitHub' })).toBeNull()
    expect(calls(seen)).not.toContain('POST /api/v1/products/repository-check')
  })

  it('goes back to the gate when the install link says GitHub is not linked', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let gitHubLinked = true
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/identity/github': () => json({ linked: gitHubLinked, blockers: [], noticeVersion: '1.1' }),
      'POST /api/v1/products/source-app/install-link': () => {
        gitHubLinked = false
        return refusal(403, { code: 'FORBIDDEN', reason: 'GITHUB_NOT_LINKED' })
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ }))

    expect(await screen.findByRole('heading', { name: 'Liên kết GitHub để gắn kho GitHub vào công việc' })).toBeInTheDocument()
    expect(redirectTo).not.toHaveBeenCalled()
  })

  it('checks the repository and the workflow, asks the three statements, and links (PUT)', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    let put: Record<string, unknown> | undefined
    let checkedWorkflow: Record<string, unknown> | undefined
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(now),
      'POST /api/v1/products/repository-check': () => json({ ...checked, forkParent: 'lovable-templates/starter' }),
      'POST /api/v1/products/workflow-check': async (request) => {
        checkedWorkflow = await request.json()
        return json({ fullName: 'lan-nguyen/so-dat-ban', defaultBranch: 'main' })
      },
      'PUT /api/v1/jobs/j1/repository': async (request) => {
        put = await request.json()
        now = linked
        return json({ productId: 'p1', repositoryFullName: 'lan-nguyen/so-dat-ban' })
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    await user.type(field, URL_OF_REPO)
    // The install is offered before the first check, as the Source App is the first thing the check needs.
    expect(screen.getByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Liên kết' })).toBeDisabled()
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))

    expect(await screen.findByText('Đúng bản nền tảng công bố')).toBeInTheDocument()
    expect(checkedWorkflow).toEqual({ url: URL_OF_REPO })
    expect(screen.getByText('Dung lượng 38 MB, dưới giới hạn 250 MB')).toBeInTheDocument()
    expect(screen.getByText('Repo này được sao từ lovable-templates/starter')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeNull()
    const add = screen.getByRole('link', { name: /Thêm file workflow/ })
    expect(add).toHaveAttribute('href', 'https://github.com/lan-nguyen/so-dat-ban/new/main?filename=.github%2Fworkflows%2Fvibefix.yml')
    expect(screen.getByRole('button', { name: 'Sao chép nội dung' })).toBeInTheDocument()
    expect(screen.getByText(/Nền tảng không quét mã của bạn\. Trước khi người khác đọc mã/)).toBeInTheDocument()

    // The three statements are asked only once every check passed, each as its own checkbox.
    expect(screen.getByText(/Lưu ý khi liên kết repo GitHub · phiên bản 2\.1/)).toBeInTheDocument()
    const link = screen.getByRole('button', { name: 'Liên kết' })
    expect(link).toBeDisabled()
    const statements = screen.getByRole('group', { name: 'Xác nhận các lưu ý' })
    const boxes = within(statements).getAllByRole('checkbox')
    expect(boxes).toHaveLength(3)
    await user.click(boxes[0])
    await user.click(boxes[1])
    expect(link).toBeDisabled()
    await user.click(boxes[2])
    expect(link).toBeEnabled()
    const todoReads = () => calls(seen).filter((call) => call === 'GET /api/v1/todos').length
    const todosBefore = todoReads()
    await user.click(link)

    // The old link's Source App and workflow to-dos close with a change of link: the to-do list is read again.
    await waitFor(() => expect(todoReads()).toBeGreaterThan(todosBefore))
    await waitFor(() =>
      expect(put).toEqual({
        repositoryUrl: URL_OF_REPO,
        publicNoticeVersion: '2.1',
        copyPermissionVersion: '2.1',
        detectionNoticeVersion: '2.1',
      }),
    )
    // The repository now shows as linked, with "Đổi repo" and "Bỏ liên kết", and the step is closed.
    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(await within(panel).findByText('Đã liên kết')).toBeInTheDocument()
    expect(within(panel).getByRole('link', { name: /lan-nguyen\/so-dat-ban/ })).toHaveAttribute('href', linked.repositoryUrl)
    expect(within(panel).getByRole('button', { name: 'Đổi repo' })).toBeInTheDocument()
    expect(within(panel).getByRole('button', { name: 'Bỏ liên kết' })).toBeInTheDocument()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    // Open: the applicants are told of any change.
    expect(within(panel).getByText(/Người đã chào giá hoặc xin vào nhóm sẽ được báo khi bạn đổi hoặc bỏ liên kết/)).toBeInTheDocument()
    expect(calls(seen)).toContain('PUT /api/v1/jobs/j1/repository')
  })

  it('shows the missing Source App with its install, keeps the address, and leaves for GitHub keeping the way back', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let asked: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => guard('SOURCE_APP_MISSING', 'lan-nguyen/so-dat-ban'),
      'POST /api/v1/products/source-app/install-link': async (request) => {
        asked = await request.json()
        return json({ url: 'https://github.com/apps/vibefix-dev-source/installations/new?state=s1' })
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    await user.type(field, URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))

    expect(
      await screen.findAllByText('Ứng dụng GitHub của nền tảng chưa được cài trên lan-nguyen/so-dat-ban. Hãy cài ứng dụng trên GitHub rồi quay lại.'),
    ).not.toHaveLength(0)
    expect(field).toHaveValue(URL_OF_REPO)
    // The Source App is not the address's fault: the install section says it and the address stays valid.
    expect(field).not.toHaveAttribute('aria-invalid')
    expect(screen.getAllByText(/Hãy cài ứng dụng trên GitHub rồi quay lại/).length).toBeGreaterThan(0)
    expect(screen.getByRole('button', { name: 'Liên kết' })).toBeDisabled()

    await user.click(screen.getByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ }))
    await waitFor(() =>
      expect(redirectTo).toHaveBeenCalledWith('https://github.com/apps/vibefix-dev-source/installations/new?state=s1'),
    )
    expect(asked).toEqual({ url: URL_OF_REPO })
    expect(JSON.parse(window.sessionStorage.getItem('vibefix.repositoryLink') ?? '{}')).toEqual({
      path: '/cong-viec/j1',
      jobId: 'j1',
      url: URL_OF_REPO,
    })
  })

  it('names a Source App on the wrong repository, a missing workflow, and a repository another account holds', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let repositoryAnswer: () => Response = () => guard('SOURCE_APP_WRONG_REPOSITORY', 'lan-nguyen/so-dat-ban')
    let workflowAnswer: () => Response = () => guard('WORKFLOW_MISSING', 'lan-nguyen/so-dat-ban')
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => repositoryAnswer(),
      'POST /api/v1/products/workflow-check': () => workflowAnswer(),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
    expect((await screen.findAllByText(/Ứng dụng GitHub của nền tảng phải được cài cho lan-nguyen\/so-dat-ban/)).length).toBeGreaterThan(0)
    expect(screen.getByRole('button', { name: /Chọn lại trên GitHub/ })).toBeInTheDocument()

    repositoryAnswer = () => guard('REPO_ALREADY_LINKED', 'lan-nguyen/so-dat-ban')
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
    expect(await screen.findAllByText('Repo này đang được một tài khoản khác dùng. Hãy dùng repo của bạn.')).not.toHaveLength(0)
    expect(screen.queryByRole('button', { name: /Chọn lại trên GitHub/ })).toBeNull()

    // The repository passes, the workflow file is missing: its own state, with the way to add it.
    repositoryAnswer = () => json(checked)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
    expect(await screen.findByText('Chưa có file workflow trong lan-nguyen/so-dat-ban')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Thêm file workflow/ })).toBeInTheDocument()
    expect(screen.queryByRole('group', { name: 'Xác nhận các lưu ý' })).toBeNull()
    expect(screen.getByRole('button', { name: 'Liên kết' })).toBeDisabled()

    // A file that differs is edited, not added, and a Windows line ending is named.
    workflowAnswer = () =>
      refusal(422, { code: 'GUARD_FAILED', reason: 'WORKFLOW_MISMATCH', repository: 'lan-nguyen/so-dat-ban', lineEndings: true })
    await user.click(screen.getByRole('button', { name: 'Kiểm tra lại' }))
    expect(await screen.findByText('File workflow khác bản nền tảng công bố')).toBeInTheDocument()
    expect(screen.getByText(/kiểu xuống dòng của Windows \(CRLF\)/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Sửa file workflow/ })).toBeInTheDocument()
  })

  it('keeps the refusal REPOSITORY_LINK_FIXED when the Job left the window while the step was open', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let past = false
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () =>
        json(past ? { ...job, state: 'AGREEMENT', agreementShared: true, agreementConfirmed: true } : job),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => json(checked),
      'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/so-dat-ban', defaultBranch: 'main' }),
      'PUT /api/v1/jobs/j1/repository': () => {
        past = true
        return guard('REPOSITORY_LINK_FIXED')
      },
    })
    renderAt('/cong-viec/j1')

    await readyToLink(user)
    await user.click(screen.getByRole('button', { name: 'Liên kết' }))

    // The refetched Job is past the window: the step is gone, and the refusal stays as a toast.
    await waitFor(() => expect(screen.queryByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })).toBeNull())
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    expect(
      (await screen.findAllByText('Liên kết repo GitHub không đổi hay bỏ được ở bước này của công việc.')).length,
    ).toBeGreaterThan(0)
  })

  it('drops the answer of a check made for an address that is no longer on screen', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let release: (response: Response) => void = () => undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => new Promise<Response>((resolve) => (release = resolve)),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    await user.type(field, URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
    await screen.findByRole('button', { name: 'Đang kiểm tra…' })
    await user.type(field, '-khac')
    release(json(checked))

    expect(await screen.findByRole('button', { name: 'Kiểm tra' })).toBeEnabled()
    expect(screen.queryByText('Kết quả kiểm tra')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Kiểm tra lại' })).toBeNull()
  })

  it('writes "đạt" or "không đạt" for each item of the checklist, for a screen reader', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => guard('NO_ADMIN_PERMISSION', 'lan-nguyen/so-dat-ban'),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))

    const list = (await screen.findByRole('region', { name: 'Kết quả kiểm tra' })).querySelector('ul') as HTMLElement
    const items = within(list).getAllByRole('listitem').map((item) => item.textContent)
    expect(items[0]).toMatch(/^Đạt: Ứng dụng GitHub của nền tảng được cài cho đúng repo này/)
    expect(items[1]).toMatch(/^Đạt: Tìm thấy repo/)
    expect(items[2]).toMatch(/^Không đạt: Bạn có quyền admin repo này/)
    expect(items[3]).toMatch(/chưa kiểm tra$/)
  })

  it('names the "Kiểm tra" limit with when to try again, and keeps the last result', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => refusal(429, { code: 'RATE_LIMITED', reason: 'CHECK_LIMIT' }),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))

    expect(await screen.findByText(/Bạn đã bấm “Kiểm tra” quá nhiều lần trong một giờ/)).toHaveAttribute('role', 'alert')
    // The address is not blamed for the limit.
    expect(screen.getByLabelText('Đường dẫn repo trên GitHub')).not.toHaveAttribute('aria-invalid')
  })
})

describe('opening and closing the step', () => {
  it('puts the focus in the address field, and gives it back to the option when the step is closed', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    await waitFor(() => expect(field).toHaveFocus())
    // Nothing is checked or linked yet, so "Kiểm tra" waits for an address and "Liên kết" for the checks.
    expect(screen.getByRole('button', { name: 'Kiểm tra' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Liên kết' })).toBeDisabled()

    await user.click(screen.getByRole('button', { name: 'Đóng' }))
    const choose = await screen.findByRole('button', { name: 'Liên kết kho GitHub' })
    await waitFor(() => expect(choose).toHaveFocus())
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
  })

  it('disables the controls while a check runs', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    let release: (response: Response) => void = () => undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => new Promise<Response>((resolve) => (release = resolve)),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))

    expect(await screen.findByRole('button', { name: 'Đang kiểm tra…' })).toBeDisabled()
    expect(screen.getByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeDisabled()
    release(guard('REPO_NOT_FOUND', 'lan-nguyen/so-dat-ban'))
    expect(await screen.findByRole('button', { name: 'Kiểm tra' })).toBeEnabled()
  })
})

describe('changing and removing the link', () => {
  it('replaces the link with "Đổi repo" running the same step, without unlinking first', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = linked
    const puts: Record<string, unknown>[] = []
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(now),
      'POST /api/v1/products/repository-check': () => json({ ...checked, fullName: 'lan-nguyen/ban-moi', htmlUrl: 'https://github.com/lan-nguyen/ban-moi' }),
      'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/ban-moi', defaultBranch: 'main' }),
      'PUT /api/v1/jobs/j1/repository': async (request) => {
        puts.push((await request.json()) as Record<string, unknown>)
        now = { ...linked, repositoryFullName: 'lan-nguyen/ban-moi', repositoryUrl: 'https://github.com/lan-nguyen/ban-moi' }
        return json({ productId: 'p1', repositoryFullName: 'lan-nguyen/ban-moi' })
      },
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(await within(panel).findByRole('link', { name: /lan-nguyen\/so-dat-ban/ })).toBeInTheDocument()
    await user.click(within(panel).getByRole('button', { name: 'Đổi repo' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    expect(field).toHaveValue('')
    await user.type(field, 'https://github.com/lan-nguyen/ban-moi')
    await user.click(screen.getByRole('button', { name: 'Kiểm tra' }))
    await screen.findByText('Đúng bản nền tảng công bố')
    for (const box of within(screen.getByRole('group', { name: 'Xác nhận các lưu ý' })).getAllByRole('checkbox')) {
      await user.click(box)
    }
    await user.click(screen.getByRole('button', { name: 'Liên kết' }))

    await waitFor(() => expect(puts).toHaveLength(1))
    expect(puts[0]).toMatchObject({ repositoryUrl: 'https://github.com/lan-nguyen/ban-moi' })
    expect(await within(panel).findByRole('link', { name: /lan-nguyen\/ban-moi/ })).toBeInTheDocument()
    expect(calls(seen)).not.toContain('DELETE /api/v1/jobs/j1/repository')
  })

  it('removes the link only after a Confirmation dialog that says applicants are told', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = linked
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(now),
      'DELETE /api/v1/jobs/j1/repository': () => {
        now = unlinked
        return new Response(null, { status: 204 })
      },
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Bỏ liên kết' }))
    const dialog = await screen.findByRole('dialog', { name: 'Bỏ liên kết repo GitHub?' })
    expect(within(dialog).getByText(/Người đã chào giá hoặc xin vào nhóm sẽ được báo\./)).toBeInTheDocument()
    expect(calls(seen)).not.toContain('DELETE /api/v1/jobs/j1/repository')
    await user.click(within(dialog).getByRole('button', { name: 'Quay lại' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(calls(seen)).not.toContain('DELETE /api/v1/jobs/j1/repository')

    await user.click(screen.getByRole('button', { name: 'Bỏ liên kết' }))
    await user.click(within(await screen.findByRole('dialog', { name: 'Bỏ liên kết repo GitHub?' })).getByRole('button', { name: 'Bỏ liên kết' }))

    await waitFor(() => expect(calls(seen)).toContain('DELETE /api/v1/jobs/j1/repository'))
    expect((await screen.findAllByText('Đã bỏ liên kết repo GitHub.')).length).toBeGreaterThan(0)
    expect(await screen.findByRole('button', { name: 'Liên kết kho GitHub' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Đổi repo' })).toBeNull()
  })

  const inAgreement = (extra: object = {}) => ({
    ...job,
    state: 'AGREEMENT',
    mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' },
    ...extra,
  })

  it('warns, before any action, that a change in Agreement clears the signatures and the Mentor sends it again', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(inAgreement({ agreementShared: true })),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/products/p1': () => json(linked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(await within(panel).findByText('Thỏa thuận nêu rõ repo này')).toBeInTheDocument()
    expect(
      within(panel).getByText('Đổi hoặc bỏ liên kết sẽ xóa các chữ ký đã có. Người hướng dẫn phải gửi lại thỏa thuận, rồi bạn duyệt lại.'),
    ).toBeInTheDocument()
    // Crew applicants still waiting are told too; the bidders' line belongs to Open and Selecting.
    expect(within(panel).getByText(/Người đã xin vào nhóm và còn đang chờ sẽ được báo khi bạn đổi hoặc bỏ liên kết/)).toBeInTheDocument()
    expect(within(panel).queryByText(/Người đã chào giá/)).toBeNull()

    await user.click(within(panel).getByRole('button', { name: 'Bỏ liên kết' }))
    const dialog = await screen.findByRole('dialog', { name: 'Bỏ liên kết repo GitHub?' })
    expect(within(dialog).getByText(/Người xin vào nhóm còn đang chờ sẽ được báo\./)).toBeInTheDocument()
    expect(within(dialog).getByText(/Các chữ ký đã có sẽ bị xóa và người hướng dẫn phải gửi lại thỏa thuận\./)).toBeInTheDocument()
  })

  it('words the Agreement warning by whether a repository is linked and a version was shared', { timeout: 40_000 }, async () => {
    for (const [linkedNow, shared, title, text] of [
      [true, false, 'Thỏa thuận nêu rõ repo này', /Người hướng dẫn chưa gửi thỏa thuận cho bạn\. Đổi hoặc bỏ liên kết thì bản nháp sẽ nêu repo mới\./],
      [false, true, 'Thỏa thuận sẽ nêu repo này', /Liên kết repo lúc này sẽ được ghi vào thỏa thuận và xóa các chữ ký đã có/],
      [false, false, 'Thỏa thuận sẽ nêu repo này', /Nếu bạn liên kết repo, bản nháp sẽ nêu repo đó\./],
    ] as const) {
      fakeBackend(signedInUser, {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(inAgreement({ agreementShared: shared })),
        'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
        'GET /api/v1/products/p1': () => json(linkedNow ? linked : unlinked),
      })
      const { unmount } = renderUnmountable('/cong-viec/j1')
      const panel = await screen.findByRole('region', { name: linkedNow ? 'Kho GitHub của công việc' : 'Liên kết kho GitHub (không bắt buộc)' })
      expect(await within(panel).findByText(title)).toBeInTheDocument()
      expect(within(panel).getByText(text)).toBeInTheDocument()
      unmount()
      vi.unstubAllGlobals()
    }
  })

  it('tells the Customer of a Self-mentored Job the draft will name it, and promises no signature to clear', { timeout: 40_000 }, async () => {
    for (const [product, text] of [
      [linked, 'Đổi hoặc bỏ liên kết thì bản nháp thỏa thuận nêu repo mới, và các thành viên nhóm đang đọc bản nháp được báo.'],
      [unlinked, 'Nếu bạn liên kết repo, bản nháp thỏa thuận sẽ nêu repo đó, và các thành viên nhóm đang đọc bản nháp được báo.'],
    ] as const) {
      fakeBackend(signedInUser, {
        ...inEveryJob('CUSTOMER_MENTOR'),
        'GET /api/v1/jobs/j1': () => json(inAgreement({ selfMentored: true })),
        'GET /api/v1/products/p1': () => json(product),
      })
      const { unmount } = renderUnmountable('/cong-viec/j1')
      const panel = await screen.findByRole('region', { name: product === linked ? 'Kho GitHub của công việc' : 'Liên kết kho GitHub (không bắt buộc)' })
      expect(await within(panel).findByText(text)).toBeInTheDocument()
      expect(within(panel).queryByText(/chữ ký|xác nhận đã có/)).toBeNull()
      unmount()
      vi.unstubAllGlobals()
    }
  })
})

describe('the link past the window (frame JOB-1-KH-repo-da-chot)', () => {
  const confirmed = { ...job, state: 'AGREEMENT', agreementShared: true, agreementConfirmed: true, mentor: { displayName: 'Đỗ Mạnh Hùng', githubLogin: 'hungdm' } }

  it('shows a linked repository as fixed, with no control', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(confirmed),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/products/p1': () => json(linked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(within(panel).getByText('Đã chốt')).toBeInTheDocument()
    expect(within(panel).getByRole('link', { name: /lan-nguyen\/so-dat-ban/ })).toBeInTheDocument()
    expect(within(panel).getByText(/Liên kết repo được chốt từ khi thỏa thuận hoàn tất, nên không đổi hay bỏ được\. Bạn nhận mã khi công việc kết thúc\./)).toBeInTheDocument()
    expect(within(panel).queryByRole('button')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Đổi repo' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Bỏ liên kết' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Liên kết kho GitHub' })).toBeNull()
  })

  it('says only that the link is fixed once the Job is closed, with no future tense', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...confirmed, state: 'CLOSED' }),
      'GET /api/v1/products/p1': () => json(linked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(within(panel).getByText('Liên kết repo đã chốt, không đổi hay bỏ được.')).toBeInTheDocument()
    expect(within(panel).queryByText(/nhận mã/)).toBeNull()
  })

  it('shows no link at all on a cancelled Job', { timeout: 20_000 }, async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...confirmed, state: 'CANCELLED' }),
      'GET /api/v1/products/p1': () => json(linked),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: job.title })).toBeInTheDocument()
    await waitFor(() => expect(calls(seen)).toContain('GET /api/v1/products/p1'))
    expect(screen.queryByRole('region', { name: 'Kho GitHub của công việc' })).toBeNull()
  })

  it('shows nothing about a repository when none is linked', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(confirmed),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: job.title })).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByRole('region', { name: 'Kho GitHub của công việc' })).toBeNull())
    expect(screen.queryByRole('heading', { name: 'Liên kết kho GitHub (không bắt buộc)' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Liên kết kho GitHub' })).toBeNull()
  })

  it('shows nothing and no error when the Product cannot be read past the window', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(confirmed),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false }),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: job.title })).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Kho GitHub của công việc' })).toBeNull()
  })
})

describe('"Liên kết kho GitHub (không bắt buộc)" on the posting form (CUS-6, Story 26.5)', () => {
  const draft = { ...job, state: 'DRAFT', lapsesAt: undefined, openedAt: undefined }

  it('is offered on a new Draft with the way to open it: save first', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, { ...inEveryJob('CUSTOMER'), 'GET /api/v1/catalog': catalog })
    renderAt('/cong-viec/moi')

    const panel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    expect(within(panel).getByText(/Hãy bấm “Lưu nháp” trước, rồi liên kết kho GitHub ngay tại đây\./)).toBeInTheDocument()
    expect(within(panel).queryByRole('button')).toBeNull()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
  })

  it('opens on a saved Draft, and the Enter key checks the address without sending the form', { timeout: 25_000 }, async () => {
    const user = userEvent.setup()
    let saved = false
    let checks = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': () => {
        saved = true
        return json(draft)
      },
      'POST /api/v1/products/repository-check': () => {
        checks += 1
        return guard('REPO_NOT_FOUND', 'lan-nguyen/so-dat-ban')
      },
    })
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), `${URL_OF_REPO}{Enter}`)

    await waitFor(() => expect(checks).toBe(1))
    expect(await screen.findAllByText('Không tìm thấy repo này trên GitHub. Hãy kiểm tra đường dẫn.')).not.toHaveLength(0)
    expect(saved).toBe(false)
  })

  it('saves the Draft first when the Customer leaves for the GitHub gate, and stays when the save is refused', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let saves = 0
    let refuseSave = true
    const order: string[] = []
    fakeBackend(signedInWithGoogle, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': async (request) => {
        saves += 1
        order.push('save')
        const body = (await request.json()) as { title: string }
        expect(body.title).toBe('Tên mới chưa lưu')
        return refuseSave ? guard('JOB_NOT_DRAFT') : json(draft)
      },
      'POST /api/v1/identity/github/link': () => {
        order.push('link')
        return json({ authorizationUrl: 'https://github.com/login/oauth/authorize?state=s' })
      },
    })
    renderAt('/cong-viec/j1/sua')

    const title = await screen.findByLabelText('Tên công việc')
    await user.clear(title)
    await user.type(title, 'Tên mới chưa lưu')
    await user.click(screen.getByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.click(await screen.findByRole('button', { name: /Liên kết GitHub/ }))
    await user.click(within(await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })).getByRole('button', { name: /Liên kết GitHub ↗/ }))

    // The save was refused: the browser stays, and the button can be pressed again.
    await waitFor(() => expect(saves).toBe(1))
    expect(redirectTo).not.toHaveBeenCalled()
    refuseSave = false
    await user.click(await within(screen.getByRole('dialog')).findByRole('button', { name: /Liên kết GitHub ↗/ }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith('https://github.com/login/oauth/authorize?state=s'))
    expect(saves).toBe(2)
    expect(order).toEqual(['link', 'save', 'link', 'save'])
  })

  it('saves the Draft first at the gate of "Tôi tự hướng dẫn" too (FR-80, FR-85)', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    const order: string[] = []
    let saved: Record<string, unknown> | undefined
    fakeBackend(
      { ...signedInWithGoogle, selfMentoredJobs: true },
      {
        ...inEveryJob('CUSTOMER'),
        'GET /api/v1/jobs/j1': () => json(draft),
        'GET /api/v1/products/p1': () => json(unlinked),
        'GET /api/v1/catalog': catalog,
        'PUT /api/v1/jobs/j1': async (request) => {
          order.push('save')
          saved = await request.json()
          return json(draft)
        },
        'POST /api/v1/identity/github/link': () => {
          order.push('link')
          return json({ authorizationUrl: 'https://github.com/login/oauth/authorize?state=s' })
        },
      },
    )
    renderAt('/cong-viec/j1/sua')

    await user.click(await screen.findByRole('radio', { name: /^Tôi tự hướng dẫn/ }))
    await user.click(await screen.findByRole('button', { name: /Liên kết GitHub/ }))
    await user.click(within(await screen.findByRole('dialog', { name: 'Trước khi liên kết GitHub' })).getByRole('button', { name: /Liên kết GitHub ↗/ }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalledWith('https://github.com/login/oauth/authorize?state=s'))
    expect(order).toEqual(['link', 'save'])
    expect(saved).toMatchObject({ selfMentored: true })
  })

  it('asks for "Lưu nháp" before the gate of "Tôi tự hướng dẫn" on a Draft not saved yet', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(
      { ...signedInWithGoogle, selfMentoredJobs: true },
      { ...inEveryJob('CUSTOMER'), 'GET /api/v1/catalog': catalog },
    )
    renderAt('/cong-viec/moi')

    await user.click(await screen.findByRole('radio', { name: /^Tôi tự hướng dẫn/ }))

    expect(await screen.findByText('Hãy bấm “Lưu nháp” trước, rồi liên kết GitHub ngay tại đây.')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: 'Liên kết GitHub để tự hướng dẫn công việc này' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Liên kết GitHub/ })).toBeNull()
  })

  it('saves the Draft before the Source App install takes the browser away', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let saved: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/catalog': catalog,
      'PUT /api/v1/jobs/j1': async (request) => {
        saved = await request.json()
        return json(draft)
      },
      'POST /api/v1/products/source-app/install-link': () => json({ url: 'https://github.com/apps/vibefix-dev-source/installations/new?state=s1' }),
    })
    renderAt('/cong-viec/j1/sua')

    const title = await screen.findByLabelText('Tên công việc')
    await user.clear(title)
    await user.type(title, 'Tên mới chưa lưu')
    await user.click(screen.getByRole('button', { name: 'Liên kết kho GitHub' }))
    await user.type(await screen.findByLabelText('Đường dẫn repo trên GitHub'), URL_OF_REPO)
    await user.click(screen.getByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ }))

    await waitFor(() => expect(redirectTo).toHaveBeenCalled())
    expect(saved).toMatchObject({ title: 'Tên mới chưa lưu' })
  })

  it('adds the Skills the repository suggests to a Draft after a link, and removes none', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    let now: Record<string, unknown> = unlinked
    let savedBody: Record<string, unknown> | undefined
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(draft),
      'GET /api/v1/products/p1': () => json(now),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/products/repository-check': () => json(checked),
      'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/so-dat-ban', defaultBranch: 'main' }),
      'PUT /api/v1/jobs/j1/repository': () => {
        now = linked
        return json({ productId: 'p1', repositoryFullName: 'lan-nguyen/so-dat-ban' })
      },
      'GET /api/v1/products/p1/skill-suggestions': () =>
        json([
          { id: 'react', name: 'React', hint: 'Dependency dựng giao diện web.' },
          { id: 'supabase', name: 'Supabase', hint: 'Dịch vụ lưu dữ liệu và đăng nhập.' },
        ]),
      'PUT /api/v1/jobs/j1': async (request) => {
        savedBody = await request.json()
        return json(draft)
      },
    })
    renderAt('/cong-viec/j1/sua')

    expect(await screen.findByText('1/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    await readyToLink(user)
    await user.click(screen.getByRole('button', { name: 'Liên kết' }))

    // React was there already: only Supabase is added, and the Customer is told it is unsaved.
    expect(await screen.findByText('2/10 kỹ năng. Mỗi kỹ năng có một câu giải thích ngắn.')).toBeInTheDocument()
    expect((await screen.findAllByText('Đã thêm 1 kỹ năng gợi ý từ repo. Hãy bấm “Lưu nháp” để giữ.')).length).toBeGreaterThan(0)
    expect(savedBody).toBeUndefined()
    await user.click(screen.getByRole('button', { name: 'Lưu nháp' }))
    await waitFor(() => expect(savedBody).toMatchObject({ skillIds: ['react', 'supabase'] }))
  })
})

describe('/lien-ket-repo, where the Source App returns (AD-49, Story 26.5)', () => {
  const start = (extra: object = {}) =>
    window.sessionStorage.setItem(
      'vibefix.repositoryLink',
      JSON.stringify({ path: '/cong-viec/j1', jobId: 'j1', url: URL_OF_REPO, ...extra }),
    )

  it('takes the Customer back to the Job they started from, reopens the step with the address, and checks again', { timeout: 30_000 }, async () => {
    start()
    let repositoryChecks = 0
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => {
        repositoryChecks += 1
        return json(checked)
      },
      'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/so-dat-ban', defaultBranch: 'main' }),
    })
    const router = renderAt('/lien-ket-repo?ung-dung=da-cai')

    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
    expect(await screen.findByText('Đúng bản nền tảng công bố')).toBeInTheDocument()
    expect(repositoryChecks).toBe(1)
    // The marker is read once and taken off the address, and the kept start is forgotten.
    await waitFor(() => expect(router.state.location.search).toBe(''))
    expect(router.state.location.pathname).toBe('/cong-viec/j1')
    expect(window.sessionStorage.getItem('vibefix.repositoryLink')).toBeNull()
  })

  it('goes back to the posting form when that is where the step started', { timeout: 30_000 }, async () => {
    start({ path: '/cong-viec/j1/sua' })
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...job, state: 'DRAFT' }),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/catalog': catalog,
      'POST /api/v1/products/repository-check': () => guard('SOURCE_APP_MISSING', 'lan-nguyen/so-dat-ban'),
    })
    const router = renderAt('/lien-ket-repo?ung-dung=chua-thay')

    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
    expect(router.state.location.pathname).toBe('/cong-viec/j1/sua')
    expect(await screen.findByText(/Chưa thấy ứng dụng GitHub của nền tảng được cài cho repo lan-nguyen\/so-dat-ban/)).toBeInTheDocument()
    expect(await screen.findByRole('button', { name: /Cài lại trên GitHub/ })).toBeInTheDocument()
  })

  it('has a message for the owner when the install waits for an organization, and no install button', { timeout: 25_000 }, async () => {
    start({ url: 'https://github.com/cong-ty/app' })
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
      'POST /api/v1/products/repository-check': () => guard('SOURCE_APP_MISSING', 'cong-ty/app'),
    })
    renderAt('/lien-ket-repo?ung-dung=cho-duyet')

    expect(await screen.findByText('Chờ chủ tổ chức duyệt')).toBeInTheDocument()
    expect(
      screen.getByText(
        'Nhờ duyệt giúp yêu cầu cài ứng dụng GitHub của nền tảng cho đúng repo cong-ty/app trên GitHub. Yêu cầu đang chờ trong phần GitHub Apps của tổ chức cong-ty.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Sao chép lời nhắn' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeNull()
  })

  it('opens the Customer’s Jobs when there is no remembered start', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {})
    const router = renderAt('/lien-ket-repo?ung-dung=da-cai')

    expect(await screen.findByText('Bạn chưa có công việc nào.')).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/cong-viec')
  })

  it('never takes the Customer to another site, whatever was kept', { timeout: 20_000 }, async () => {
    start({ path: '//evil.example/cong-viec/x' })
    fakeBackend(signedInUser, {})
    const router = renderAt('/lien-ket-repo')

    expect(await screen.findByText('Bạn chưa có công việc nào.')).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/cong-viec')
  })

  /** The whole Job page of a Closing Job: the panel is mounted long before the closing choice (Story 26.8). */
  function closingJobPage(choice: object, handlers: Parameters<typeof fakeBackend>[1] = {}) {
    return fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...job, state: 'CLOSING', agreementShared: true, agreementConfirmed: true }),
      'GET /api/v1/products/p1': () => json(unlinked),
      'GET /api/v1/boards/j1/progress': () =>
        json({
          boardId: 'j1',
          title: job.title,
          state: 'CLOSING',
          productName: job.productName,
          audience: 'CUSTOMER',
          milestones: [],
          crew: [],
          assessment: false,
        }),
      'GET /api/v1/boards/j1/closure': () =>
        json({
          selfMentored: false,
          jobId: 'j1',
          state: 'CLOSING',
          version: 9,
          audience: 'CUSTOMER',
          canPropose: false,
          steps: [{ party: 'CUSTOMER', name: 'Lan Nguyễn', step: 'CONFIRM_CLOSURE', done: true }],
        }),
      'GET /api/v1/jobs/j1/final-merge': () =>
        json({
          id: 'a1',
          status: 'REQUESTED',
          repository: '',
          productId: 'p1',
          audience: 'CUSTOMER',
          linkedAtClosing: false,
          deadlineAt: '2026-11-13T03:00:00Z',
          choice: {
            deadlineAt: '2026-11-13T03:00:00Z',
            near: false,
            finalMerge: false,
            selfDownload: true,
            download: true,
            ...choice,
          },
        }),
      'POST /api/v1/products/repository-check': () => json(checked),
      'POST /api/v1/products/workflow-check': () => json({ fullName: 'lan-nguyen/so-dat-ban', defaultBranch: 'main' }),
      ...handlers,
    })
  }

  it('leaves the return to the closing choice of a Closing Job, which reopens the step and checks again', { timeout: 30_000 }, async () => {
    start()
    const seen = closingJobPage({ link: true })
    const router = renderAt('/lien-ket-repo?ung-dung=da-cai')

    const step = await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    expect(await within(step).findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue(URL_OF_REPO)
    expect(await within(step).findByText('Đúng bản nền tảng công bố')).toBeInTheDocument()
    expect(step).toContainElement(document.activeElement as HTMLElement)
    expect(calls(seen).filter((call) => call === 'POST /api/v1/products/repository-check')).toHaveLength(1)
    await waitFor(() => expect(router.state.location.search).toBe(''))
    expect(router.state.location.pathname).toBe('/cong-viec/j1')
    expect(window.sessionStorage.getItem('vibefix.repositoryLink')).toBeNull()
  })

  it('reopens the step empty and unchecked after the GitHub gate of a Closing Job', { timeout: 30_000 }, async () => {
    start({ url: '', returned: true })
    const seen = closingJobPage({ link: true })
    renderAt('/cong-viec/j1')

    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue('')
    expect(screen.getByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })).toBeInTheDocument()
    expect(calls(seen)).not.toContain('POST /api/v1/products/repository-check')
  })

  it('shows what GitHub answered on the way back in the reopened closing step', { timeout: 30_000 }, async () => {
    start({ url: 'https://github.com/cong-ty/app' })
    closingJobPage({ link: true }, { 'POST /api/v1/products/repository-check': () => guard('SOURCE_APP_MISSING', 'cong-ty/app') })
    renderAt('/lien-ket-repo?ung-dung=cho-duyet')

    const step = await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    expect(await within(step).findByText('Chờ chủ tổ chức duyệt')).toBeInTheDocument()
    expect(within(step).queryByRole('button', { name: /Cài ứng dụng của nền tảng trên GitHub/ })).toBeNull()
  })

  it('reads the closure step again after a link at the closing choice, since the link moves the Job’s version', { timeout: 30_000 }, async () => {
    const user = userEvent.setup()
    start()
    let linked = false
    const seen = closingJobPage(
      { link: true },
      {
        'PUT /api/v1/jobs/j1/repository': () => {
          linked = true
          return json({ productId: 'p1', repositoryFullName: 'lan-nguyen/so-dat-ban' })
        },
      },
    )
    renderAt('/lien-ket-repo?ung-dung=da-cai')

    const step = await screen.findByRole('region', { name: 'Liên kết kho GitHub để nhận mã' })
    await within(step).findByText('Đúng bản nền tảng công bố')
    for (const box of within(within(step).getByRole('group', { name: 'Xác nhận các lưu ý' })).getAllByRole('checkbox')) {
      await user.click(box)
    }
    const closureReads = () => calls(seen).filter((call) => call === 'GET /api/v1/boards/j1/closure').length
    const before = closureReads()
    await user.click(within(step).getByRole('button', { name: 'Liên kết' }))
    const dialog = await screen.findByRole('dialog', { name: /để nhận mã\?$/ })
    await user.click(within(dialog).getByRole('button', { name: 'Liên kết' }))

    await waitFor(() => expect(linked).toBe(true))
    // The receipt sends the version the closure step read: one read before the link would be refused as stale.
    await waitFor(() => expect(closureReads()).toBeGreaterThan(before))
  })

  it('forgets the kept start and opens nothing when the Closing Job can no longer link', { timeout: 30_000 }, async () => {
    start()
    const seen = closingJobPage({ link: false })
    const router = renderAt('/lien-ket-repo?ung-dung=da-cai')

    expect(await screen.findByText('Chọn trước 13/11')).toBeInTheDocument()
    await waitFor(() => expect(router.state.location.search).toBe(''))
    expect(window.sessionStorage.getItem('vibefix.repositoryLink')).toBeNull()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
    expect(calls(seen)).not.toContain('POST /api/v1/products/repository-check')
  })

  it('does not reopen the step for a start that GitHub never returned from', { timeout: 20_000 }, async () => {
    start()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('button', { name: 'Liên kết kho GitHub' })).toBeInTheDocument()
    expect(screen.queryByLabelText('Đường dẫn repo trên GitHub')).toBeNull()
  })
})

describe('the earlier Job\'s repository, offered to a Draft that continues it (Story 26.9, R81)', () => {
  const continuing = {
    ...job,
    state: 'DRAFT',
    continuedBy: [],
    continuesFrom: {
      jobId: 'j0',
      title: 'Sửa lỗi đặt bàn cũ',
      state: 'CLOSED',
      productId: 'p0',
      productName: 'Sổ đặt bàn Quán Mây (cũ)',
      repositoryUrl: URL_OF_REPO,
    },
  }

  it('fills the address in the step with a hint naming the repository, and neither checks nor links it', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(continuing),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    // The hint belongs to the open step: the closed option says nothing about the earlier repository.
    expect(within(panel).queryByText(/Repo của công việc trước/)).toBeNull()
    await user.click(within(panel).getByRole('button', { name: 'Liên kết kho GitHub' }))

    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    expect(field).toHaveValue(URL_OF_REPO)
    const hint = within(panel).getByText('Repo của công việc trước: lan-nguyen/so-dat-ban. Repo chỉ được liên kết khi bạn kiểm tra rồi liên kết.')
    expect(hint).toBeInTheDocument()
    // The field is described by the hint, as well as by its own helper.
    expect(field).toHaveAttribute('aria-describedby', expect.stringContaining(hint.id))
    expect(field).toHaveAccessibleDescription(expect.stringContaining('Repo của công việc trước: lan-nguyen/so-dat-ban.'))
    expect(screen.getByRole('button', { name: 'Kiểm tra' })).toBeEnabled()
    // Offered only: nothing is checked, and nothing is linked, until the Customer says so.
    expect(screen.queryByText('Đúng bản nền tảng công bố')).toBeNull()
    expect(screen.getByRole('button', { name: 'Liên kết' })).toBeDisabled()
    expect(calls(seen).filter((call) => call.startsWith('POST'))).toEqual([])
  })

  it('drops the hint once the Customer changes the address', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(continuing),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    await user.click(await screen.findByRole('button', { name: 'Liên kết kho GitHub' }))
    const field = await screen.findByLabelText('Đường dẫn repo trên GitHub')
    await user.clear(field)
    await user.type(field, 'https://github.com/lan-nguyen/khac')

    expect(field).toHaveValue('https://github.com/lan-nguyen/khac')
    expect(screen.queryByText(/Repo của công việc trước/)).toBeNull()
    expect(field).not.toHaveAccessibleDescription(expect.stringContaining('Repo của công việc trước'))

    // The field holding the offered address again (as after a GitHub round trip) says so again.
    await user.clear(field)
    await user.type(field, URL_OF_REPO)
    expect(screen.getByText(/Repo của công việc trước: lan-nguyen\/so-dat-ban\./)).toBeInTheDocument()
  })

  it('offers nothing when the Product already has a repository, or the earlier Job had none', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(continuing),
      'GET /api/v1/products/p1': () => json(linked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Kho GitHub của công việc' })
    expect(within(panel).queryByText(/Repo của công việc trước/)).toBeNull()
    await user.click(within(panel).getByRole('button', { name: 'Đổi repo' }))
    expect(await screen.findByLabelText('Đường dẫn repo trên GitHub')).toHaveValue('')
  })

  it('offers nothing when the earlier Job had no repository', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json({ ...continuing, continuesFrom: { ...continuing.continuesFrom, repositoryUrl: undefined } }),
      'GET /api/v1/products/p1': () => json(unlinked),
    })
    renderAt('/cong-viec/j1')

    const panel = await screen.findByRole('region', { name: 'Liên kết kho GitHub (không bắt buộc)' })
    expect(within(panel).queryByText(/Repo của công việc trước/)).toBeNull()
  })
})

describe('the link refused for the Job\'s team (FR-13, FR-81, the author\'s decision of 2026-12-10)', () => {
  it('words the team\'s contribution and an unread contributor list in the Job\'s words', () => {
    const team = new ApiError(422, { code: 'GUARD_FAILED', reason: 'TEAM_MEMBER_IS_CONTRIBUTOR' })
    expect(linkProblem(team)).toBe(
      'Người hướng dẫn hoặc một thành viên nhóm của công việc đã từng đóng góp vào repo này, nên không liên kết repo này được. Hãy liên kết một repo khác hoặc để công việc không có repo.',
    )
    const unknown = new ApiError(422, { code: 'GUARD_FAILED', reason: 'REPOSITORY_CONTRIBUTORS_UNKNOWN' })
    expect(linkProblem(unknown)).toBe(
      'Nền tảng chưa đọc được danh sách người đóng góp của repo trên GitHub. Hãy kiểm tra ứng dụng GitHub của nền tảng vẫn được cài cho repo đó rồi thử lại.',
    )
  })
})
