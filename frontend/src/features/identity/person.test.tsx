import { render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { anonymous, fakeBackend, json, signedInUser } from '@/test/fakeBackend'
import { PAYLOADS } from '@/test/payloads'
import { emptyRole, personReputation, publicPerson, verifiedFacts } from '@/test/people'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const entry = (role: string, title: string, overrides: object = {}) => ({
  title,
  role,
  jobTypes: ['BUG_FIX'],
  skills: ['React'],
  closedAt: '2026-09-20T03:00:00Z',
  milestones: 2,
  commitsAuthored: role === 'CREW' ? 4 : undefined,
  milestonesHandedOver: role === 'MENTOR' ? 2 : undefined,
  ...overrides,
})

/** Hùng has been a Mentor and a Crew member: each history with its own Ratings and Portfolio Entries. */
const bothRoles = personReputation({
  mentor: {
    jobs: 3,
    jobTypes: [{ jobType: 'BUG_FIX', count: 2, selfMentored: 0 }],
    average: 4.8,
    count: 6,
    portfolio: [entry('MENTOR', 'Sửa lỗi đặt bàn', { productName: 'Sổ đặt bàn Quán Mây', summary: 'Sửa đặt trùng bàn.' })],
  },
  crew: {
    jobs: 1,
    jobTypes: [{ jobType: 'BUG_FIX', count: 1, selfMentored: 0 }],
    average: 4,
    count: 1,
    // Story 24.2: the second entry's commits were never counted (an Assessment Job here), so it carries no fact.
    portfolio: [entry('CREW', 'Thêm thanh toán'), entry('CREW', 'Đánh giá sổ đặt bàn', { commitsAuthored: undefined })],
  },
  newcomer: false,
  selfMentoredJobs: 0,
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('PUB-4, one public profile (UX-DR96, Story 21.3)', () => {
  it('shows the Verified facts in order, the typed profile marked "Tự khai", and two histories with their own Ratings', { timeout: 15_000 }, async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/hungdm': () =>
        json(
          publicPerson('hungdm', {
            verified: verifiedFacts('hungdm', { school: 'Đại học Bách khoa Hà Nội', name: 'Đỗ Mạnh Hùng', major: 'Phần mềm' }),
            links: ['https://hung.dev/gioi-thieu'],
            repositories: ['hungdm/dat-ban'],
          }),
        ),
      'GET /api/v1/users/hungdm/reputation': () => json(bothRoles),
    })
    renderAt('/nguoi-dung/hungdm')

    expect(await screen.findByRole('heading', { level: 1, name: 'Đỗ Mạnh Hùng' })).toBeInTheDocument()
    const facts = within(screen.getByRole('region', { name: 'Đã xác minh' })).getAllByRole('listitem')
    expect(facts.map((fact) => fact.textContent)).toEqual([
      expect.stringMatching(/^GitHub@hungdmXác minh qua GitHub · 10\/2026/),
      'LinkedInChưa xác minh',
      expect.stringMatching(/^Sinh viên đã xác minhXác minh qua email trường · 09\/2026Đại học Bách khoa Hà Nội · Đỗ Mạnh Hùng · Phần mềm \(Khai khi xác minh\)/),
    ])
    const typed = screen.getByRole('region', { name: 'Tự giới thiệu' })
    expect(within(typed).getByText('Tự khai')).toBeInTheDocument()
    expect(within(typed).getByText('8 năm kinh nghiệm')).toBeInTheDocument()
    expect(within(typed).getByText('Kỹ sư phần mềm.')).toBeInTheDocument()
    expect(within(typed).getByRole('link', { name: 'https://hung.dev/gioi-thieu' })).toHaveAttribute('target', '_blank')
    expect(within(typed).getByRole('link', { name: 'hungdm/dat-ban' })).toHaveAttribute('href', 'https://github.com/hungdm/dat-ban')
    // N-11 once for the typed links, never under a repository.
    expect(within(typed).getAllByText(/Đừng nhập mật khẩu GitHub/)).toHaveLength(1)
    expect(screen.getByText('Giao diện web')).toBeInTheDocument()
    expect(screen.getByText('Tham gia nền tảng từ 06/2026')).toBeInTheDocument()

    const asMentor = await screen.findByRole('region', { name: 'Khi làm người hướng dẫn' })
    expect(within(asMentor).getByText('3 công việc hoàn thành')).toBeInTheDocument()
    expect(within(asMentor).getByText('4,8 sao')).toBeInTheDocument()
    expect(within(asMentor).getByText('(6 lượt từ khách hàng)')).toBeInTheDocument()
    expect(within(asMentor).getByText('Sửa lỗi đặt bàn')).toBeInTheDocument()
    expect(within(asMentor).getByText('Sổ đặt bàn Quán Mây')).toBeInTheDocument()
    const asCrew = screen.getByRole('region', { name: 'Khi làm thành viên nhóm' })
    expect(within(asCrew).getByText('(1 lượt từ người hướng dẫn)')).toBeInTheDocument()
    expect(within(asCrew).getByText('Thêm thanh toán')).toBeInTheDocument()
    expect(within(asCrew).queryByText('Sửa lỗi đặt bàn')).toBeNull()
    expect(within(asMentor).getByText('2 giai đoạn đã bàn giao')).toBeInTheDocument()
    expect(within(asCrew).getByText('4 commit trong giai đoạn đã nghiệm thu')).toBeInTheDocument()
    // The uncounted entry shows itself and no fact: never "0 commit" of a member who did the work.
    expect(within(asCrew).getByText('Đánh giá sổ đặt bàn')).toBeInTheDocument()
    expect(within(asCrew).queryByText(/0 commit/)).toBeNull()
    expect(within(asCrew).getAllByText(/commit trong giai đoạn đã nghiệm thu/)).toHaveLength(1)
    expect(screen.getByText(/không hiện cách liên lạc, số dư hay email trường/)).toBeInTheDocument()
    expect(screen.queryByText('Đây là hồ sơ người khác thấy.')).toBeNull()
  })

  it('shows the badge alone when the owner hides the student facts, and "Chưa có" for a role never held', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/vy': () =>
        json(publicPerson('vy', { displayName: 'Thảo Vy', verified: verifiedFacts('vy', {}), yearsOfExperience: undefined })),
      'GET /api/v1/users/vy/reputation': () => json(personReputation()),
    })
    renderAt('/nguoi-dung/vy')

    const facts = within(await screen.findByRole('region', { name: 'Đã xác minh' })).getAllByRole('listitem')
    expect(facts[2].textContent).toBe('Sinh viên đã xác minhXác minh qua email trường · 09/2026')
    expect(screen.queryByText(/Khai khi xác minh/)).toBeNull()
    expect(screen.getByText('Kinh nghiệm: Chưa khai')).toBeInTheDocument()
    expect(within(await screen.findByRole('region', { name: 'Khi làm người hướng dẫn' })).getByText('Chưa có')).toBeInTheDocument()
    expect(within(screen.getByRole('region', { name: 'Khi làm thành viên nhóm' })).getByText('Chưa có')).toBeInTheDocument()
  })

  it('tags the entry of a Self-mentored Job "Tự hướng dẫn" and no other', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/nam': () => json(publicPerson('nam', { displayName: 'Trần Văn Nam' })),
      'GET /api/v1/users/nam/reputation': () =>
        json(
          personReputation({
            crew: {
              ...emptyRole(),
              jobs: 2,
              portfolio: [
                entry('CREW', 'Thêm nhắc lịch', { selfMentored: true }),
                entry('CREW', 'Sửa lỗi đặt bàn', { selfMentored: false }),
              ],
            },
          }),
        ),
    })
    renderAt('/nguoi-dung/nam')

    const asCrew = await screen.findByRole('region', { name: 'Khi làm thành viên nhóm' })
    const tagged = within(asCrew).getByText('Thêm nhắc lịch').closest('li')!
    expect(within(tagged).getByText('Tự hướng dẫn')).toBeInTheDocument()
    const plain = within(asCrew).getByText('Sửa lỗi đặt bàn').closest('li')!
    expect(within(plain).queryByText('Tự hướng dẫn')).toBeNull()
  })

  it('shows the count of own Self-mentored Jobs on a line of its own, outside both histories (R18)', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/lan': () => json(publicPerson('lan', { displayName: 'Phạm Thu Lan' })),
      'GET /api/v1/users/lan/reputation': () => json(personReputation({ selfMentoredJobs: 2 })),
    })
    renderAt('/nguoi-dung/lan')

    const asMentor = await screen.findByRole('region', { name: 'Khi làm người hướng dẫn' })
    const line = screen.getByText('Tự hướng dẫn công việc của mình: 2')
    expect(line).toBeInTheDocument()
    expect(asMentor).not.toContainElement(line)
    expect(screen.getByRole('region', { name: 'Khi làm thành viên nhóm' })).not.toContainElement(line)
    expect(line.closest('section')).toBeNull()
    // Such a Job is never counted among the Mentor's Jobs.
    expect(within(asMentor).getByText('Chưa có')).toBeInTheDocument()
  })

  it('marks the Self-mentored Jobs a member did with the tag, in the Crew card and its Job Types only (R52)', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/nam': () => json(publicPerson('nam', { displayName: 'Trần Văn Nam' })),
      'GET /api/v1/users/nam/reputation': () =>
        json(
          personReputation({
            // The Mentor side never carries the mark; were it sent, the Mentor card must still not show it.
            mentor: {
              ...emptyRole(),
              jobs: 1,
              selfMentoredJobs: 1,
              jobTypes: [{ jobType: 'BUG_FIX', count: 1, selfMentored: 1 }],
            },
            crew: {
              ...emptyRole(),
              jobs: 3,
              selfMentoredJobs: 1,
              jobTypes: [
                { jobType: 'BUG_FIX', count: 2, selfMentored: 1 },
                { jobType: 'NEW_FEATURE', count: 1, selfMentored: 0 },
              ],
            },
            newcomer: false,
          }),
        ),
    })
    renderAt('/nguoi-dung/nam')

    const asCrew = await screen.findByRole('region', { name: 'Khi làm thành viên nhóm' })
    expect(within(asCrew).getByText('3 công việc hoàn thành')).toBeInTheDocument()
    const line = within(asCrew).getByText('Trong đó 1 công việc')
    expect(within(line).getByText('Tự hướng dẫn')).toBeInTheDocument()
    expect(within(asCrew).getByText(/Sửa lỗi 2 \(1 tự hướng dẫn\) · Tính năng mới 1$/)).toBeInTheDocument()
    // Never in the Mentor card.
    const asMentor = screen.getByRole('region', { name: 'Khi làm người hướng dẫn' })
    expect(within(asMentor).getByText('1 công việc hoàn thành')).toBeInTheDocument()
    expect(within(asMentor).queryByText(/Trong đó/)).toBeNull()
    expect(within(asMentor).queryByText('Tự hướng dẫn')).toBeNull()
    expect(within(asMentor).getByText(/Sửa lỗi 1$/)).toBeInTheDocument()
  })

  it('shows no Self-mentored mark in the Crew card at 0', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/hungdm': () => json(publicPerson('hungdm')),
      'GET /api/v1/users/hungdm/reputation': () => json(bothRoles),
    })
    renderAt('/nguoi-dung/hungdm')

    const asCrew = await screen.findByRole('region', { name: 'Khi làm thành viên nhóm' })
    expect(within(asCrew).queryByText(/Trong đó/)).toBeNull()
    expect(within(asCrew).queryByText(/tự hướng dẫn/i)).toBeNull()
  })

  it('shows no Self-mentored line at 0', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/hungdm': () => json(publicPerson('hungdm')),
      'GET /api/v1/users/hungdm/reputation': () => json(bothRoles),
    })
    renderAt('/nguoi-dung/hungdm')

    expect(await screen.findByRole('region', { name: 'Khi làm người hướng dẫn' })).toBeInTheDocument()
    expect(screen.queryByText(/Tự hướng dẫn công việc của mình/)).toBeNull()
  })

  it('shows only that a locked person is not active', async () => {
    const seen = fakeBackend(anonymous, {
      'GET /api/v1/users/khoa': () => json({ locked: true, verified: [], links: [], repositories: [], skillGroups: [], own: false }),
    })
    renderAt('/nguoi-dung/khoa')

    expect(await screen.findByText('Người dùng này hiện không hoạt động trên nền tảng')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Đã xác minh' })).toBeNull()
    expect(seen.some((request) => request.url.includes('/reputation'))).toBe(false)
  })

  it('tells the owner it is the page others see, with "Sửa hồ sơ"', async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/users/octo-cat': () => json(publicPerson('octo-cat', { own: true })),
      'GET /api/v1/users/octo-cat/reputation': () => json(personReputation({ mentor: emptyRole() })),
    })
    renderAt('/nguoi-dung/octo-cat')

    expect(await screen.findByText('Đây là hồ sơ người khác thấy.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Sửa hồ sơ' })).toHaveAttribute('href', '/ho-so')
    expect(screen.queryByRole('button', { name: /Thao tác khác với hồ sơ của/ })).toBeNull()
  })

  it("offers a signed-in visitor the report menu on someone else's profile (FR-63)", async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/users/hungdm': () => json(publicPerson('hungdm')),
      'GET /api/v1/users/hungdm/reputation': () => json(personReputation()),
    })
    renderAt('/nguoi-dung/hungdm')

    expect(await screen.findByRole('button', { name: 'Thao tác khác với hồ sơ của Đỗ Mạnh Hùng' })).toBeInTheDocument()
    expect(screen.queryByText('Đây là hồ sơ người khác thấy.')).toBeNull()
  })

  it('redirects the old Mentor and Student addresses to PUB-4', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/hungdm': () => json(publicPerson('hungdm')),
      'GET /api/v1/users/hungdm/reputation': () => json(personReputation()),
    })
    const mentor = renderAt('/mentor/hungdm')
    await waitFor(() => expect(mentor.state.location.pathname).toBe('/nguoi-dung/hungdm'))
    expect(await screen.findByRole('heading', { level: 1, name: 'Đỗ Mạnh Hùng' })).toBeInTheDocument()
  })

  it('redirects the old Student address too', async () => {
    fakeBackend(anonymous, {
      'GET /api/v1/users/minhtq': () => json(publicPerson('minhtq', { displayName: 'Trần Quang Minh' })),
      'GET /api/v1/users/minhtq/reputation': () => json(personReputation()),
    })
    const student = renderAt('/sv/minhtq')
    await waitFor(() => expect(student.state.location.pathname).toBe('/nguoi-dung/minhtq'))
  })

  it('shows the not-found screen for a username no linked account holds', async () => {
    fakeBackend(anonymous)
    renderAt('/nguoi-dung/khong-co')

    expect(await screen.findByText('Không tìm thấy nội dung này.')).toBeInTheDocument()
  })

  it('keeps planted payloads as text (SG-30)', async () => {
    const payload = PAYLOADS[0]
    fakeBackend(anonymous, {
      'GET /api/v1/users/x': () =>
        json(
          publicPerson('x', {
            displayName: payload,
            experience: payload,
            verified: verifiedFacts('x', { school: payload, name: payload, major: payload }),
            skillGroups: [{ category: payload, skills: [payload] }],
          }),
        ),
      'GET /api/v1/users/x/reputation': () =>
        json(personReputation({ mentor: { ...emptyRole(), jobs: 1, portfolio: [entry('MENTOR', payload, { summary: payload })] } })),
    })
    renderAt('/nguoi-dung/x')

    expect(await screen.findByRole('heading', { level: 1, name: payload })).toBeInTheDocument()
    expect(document.querySelector('img[src="x"]')).toBeNull()
  })
})
