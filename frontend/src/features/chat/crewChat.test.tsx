import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, json, signedInUser, inEveryJob, heldJobs } from '@/test/fakeBackend'

function renderAt(path: string, client = createQueryClient()) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

afterEach(() => {
  vi.unstubAllGlobals()
})

const now = new Date().toISOString()

const crewChat = (overrides: object = {}) => ({
  chatId: 'cc1',
  title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
  unread: false,
  readOnly: false,
  closed: false,
  ...overrides,
})

const message = (overrides: object = {}) => ({
  id: 'm1',
  author: 'Đỗ Mạnh Hùng',
  mine: false,
  body: 'Vy viết giúp anh ghi chú cài đặt cho chị Lan nhé',
  sentAt: now,
  ...overrides,
})

const mentorJob = {
  id: 'j1',
  title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
  productName: 'Sổ đặt bàn Quán Mây',
  state: 'ACTIVE',
  version: 12,
  jobTypes: ['BUG_FIX'],
  selectedAt: '2026-10-18T03:00:00Z',
  codeJob: true,
  commitEmailNoticeAcknowledged: true,
  agreementConfirmed: true,
}

describe('JOB-8 "Trao đổi nhóm" (FR-77, UX-DR80)', () => {
  it('gives the Mentor a tab with its dot and a thread the Customer cannot read', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const sent: unknown[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false, readOnly: false }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat({ unread: true })),
      'GET /api/v1/crew-chats/cc1/messages': () =>
        json({ items: [message({ author: 'Trần Thảo Vy', body: 'Em viết xong ghi chú rồi ạ' })], hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
      'POST /api/v1/crew-chats/cc1/messages': async (request) => {
        sent.push(await request.json())
        return json(message({ id: 'm2', mine: true, body: 'Cảm ơn Vy' }), 201)
      },
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    const tab = await screen.findByRole('link', { name: /Trao đổi nhóm/ })
    expect(tab).toHaveAttribute('aria-current', 'page')
    expect(await within(tab).findByText('có tin mới')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: 'Trao đổi trong nhóm thực hiện' })).toBeInTheDocument()
    expect(screen.getByText('Chỉ người hướng dẫn và nhóm thực hiện; khách hàng không xem được')).toBeInTheDocument()
    expect(await screen.findByText('Em viết xong ghi chú rồi ạ')).toBeInTheDocument()

    await user.type(screen.getByRole('textbox', { name: 'Tin nhắn' }), 'Cảm ơn Vy')
    await user.click(screen.getByRole('button', { name: 'Gửi' }))
    await waitFor(() => expect(sent).toEqual([{ body: 'Cảm ơn Vy' }]))
  })

  it('lets the Mentor send a credential-like value as typed, with no dialog (Story 24.4a)', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    const typed = `Khóa thử của Supabase: ${'sk' + '_test_' + 'a1B2c3D4'.repeat(3)}`
    const sent: { body: string }[] = []
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false, readOnly: false }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () =>
        json({ items: sent.map((item, index) => message({ id: `s${index}`, mine: true, body: item.body })), hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
      'POST /api/v1/crew-chats/cc1/messages': async (request) => {
        const body = (await request.json()) as { body: string }
        sent.push(body)
        return json(message({ id: 'm2', mine: true, body: body.body }), 201)
      },
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    await user.type(await screen.findByRole('textbox', { name: 'Tin nhắn' }), typed)
    await user.click(screen.getByRole('button', { name: 'Gửi' }))

    await waitFor(() => expect(sent).toEqual([{ body: typed }]))
    expect(await screen.findByText(typed)).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(screen.queryByRole('button', { name: 'Che và gửi' })).toBeNull()
  })

  it('shows an active Crew member a credential-like value as the Mentor typed it', { timeout: 20_000 }, async () => {
    const typed = `Khóa thử của Supabase: ${'sk' + '_test_' + 'a1B2c3D4'.repeat(3)}`
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [message({ body: typed })], hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    expect(await screen.findByText(typed)).toBeInTheDocument()
    expect(screen.queryByText(/Đã che/)).toBeNull()
  })

  it('lets an active Crew member reach it from "Việc tôi tham gia"', { timeout: 20_000 }, async () => {
    const user = userEvent.setup()
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      ...heldJobs({ jobId: 'j1', title: 'Sửa lỗi đặt bàn và thêm nhắc lịch', role: 'CREW', crewKind: 'ACTIVE' }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [message()], hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
      'GET /api/v1/jobs/j1/crew/me': () =>
        json({
          jobId: 'j1',
          title: 'Sửa lỗi đặt bàn và thêm nhắc lịch',
          state: 'ACTIVE',
          productName: 'Sổ đặt bàn Quán Mây',
          mentorName: 'Đỗ Mạnh Hùng',
          former: false,
          canLeave: true,
          codeJob: true,
          partyMilestones: [],
          forfeitMilestones: [],
        }),
    })
    renderAt('/cong-viec')

    // The Job's tile opens JOB-1, whose tabs hold the chat.
    const joined = (await screen.findByRole('heading', { name: 'Đang tham gia' })).closest('section')!
    await user.click(within(joined).getByRole('link', { name: /Sửa lỗi đặt bàn/ }))
    await user.click((await screen.findAllByRole('link', { name: 'Trao đổi nhóm' }))[0])

    // The message first: JOB-1's heading has the Job's title too, and may still stand while JOB-8 loads.
    expect(await screen.findByText('Vy viết giúp anh ghi chú cài đặt cho chị Lan nhé')).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 1, name: 'Sửa lỗi đặt bàn và thêm nhắc lịch' })).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: 'Tin nhắn' })).toBeInTheDocument()
  })

  it('shows a former member their window read-only', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat({ readOnly: true })),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [message()], hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    expect(await screen.findByText('Vy viết giúp anh ghi chú cài đặt cho chị Lan nhé')).toBeInTheDocument()
    expect(screen.getByText(/Bạn chỉ xem được các tin nhắn trong thời gian bạn tham gia/)).toBeInTheDocument()
    expect(screen.queryByRole('textbox', { name: 'Tin nhắn' })).toBeNull()
  })

  it('tells a member of a Job with a Mentor that the Customer cannot read the thread', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json({ selfMentored: false }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [], hasOlder: false }),
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    expect(
      await screen.findByText('Chỉ người hướng dẫn và nhóm thực hiện; khách hàng không xem được'),
    ).toBeInTheDocument()
  })

  it('says nothing about who reads the thread to a member when the Job\'s mode cannot be read', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json({ status: 500, code: 'INTERNAL' }, 500),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [message()], hasOlder: false }),
      'POST /api/v1/crew-chats/cc1/read': () => new Response(null, { status: 204 }),
    })
    const client = createQueryClient()
    renderAt('/cong-viec/j1/trao-doi-nhom', client)

    expect(await screen.findByText('Vy viết giúp anh ghi chú cài đặt cho chị Lan nhé')).toBeInTheDocument()
    await waitFor(() => expect(client.getQueryState(['job', 'crew-me', 'j1'])?.status).toBe('error'))
    expect(screen.queryByText(/khách hàng không xem được/)).toBeNull()
    expect(screen.queryByText(/Chỉ khách hàng và các thành viên nhóm/)).toBeNull()
  })

  it('tells a member of a Self-mentored Job that the Customer reads the thread (UX-DR122)', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CREW'),
      'GET /api/v1/jobs/j1/crew/me': () => json({ selfMentored: true }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [], hasOlder: false }),
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    expect(
      await screen.findByText('Chỉ khách hàng và các thành viên nhóm; quản trị viên có thể đọc khi phân xử tranh chấp'),
    ).toBeInTheDocument()
    expect(await screen.findByRole('link', { name: 'Tổng quan' })).toHaveAttribute('href', '/cong-viec/j1')
  })

  it('tells the Customer of a Self-mentored Job that only the team reads with them', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER_MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json(mentorJob),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
      'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [], hasOlder: false }),
    })
    renderAt('/cong-viec/j1/trao-doi-nhom')

    expect(await screen.findByText('Chỉ bạn và các thành viên nhóm')).toBeInTheDocument()
    expect(screen.queryByText(/khách hàng không xem được/)).toBeNull()
  })

  it('is not found for a Customer', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, inEveryJob('CUSTOMER'))
    renderAt('/cong-viec/j1/trao-doi-nhom')
    expect(await screen.findByRole('heading', { name: /Không tìm thấy/ })).toBeInTheDocument()
  })

  it('is not found for a user the Crew Chat does not name', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, inEveryJob('CREW'))
    renderAt('/cong-viec/j1/trao-doi-nhom')
    expect(await screen.findByRole('heading', { name: /Không tìm thấy/ })).toBeInTheDocument()
  })

  it('shows a closed Job Chat read-only', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      ...inEveryJob('MENTOR'),
      'GET /api/v1/mentor/jobs/j1': () => json({ ...mentorJob, state: 'CLOSED' }),
      'GET /api/v1/jobs/j1/chat': () => json({ chatId: 'c1', unread: false, readOnly: true }),
      'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat({ readOnly: true, closed: true })),
      'GET /api/v1/jobs/j1/chat/messages': () => json({ items: [message({ body: 'Cảm ơn anh' })], hasOlder: false }),
      'POST /api/v1/jobs/j1/chat/read': () => new Response(null, { status: 204 }),
    })
    renderAt('/cong-viec/j1/tro-chuyen')

    expect(await screen.findByText('Cảm ơn anh')).toBeInTheDocument()
    expect(await screen.findByText('Công việc đã kết thúc. Cuộc trò chuyện chỉ còn để xem.')).toBeInTheDocument()
    expect(screen.queryByRole('textbox', { name: 'Tin nhắn' })).toBeNull()
  })
})

describe('JOB-8 in a Cancelled Job, to read only (UX-DR17)', () => {
  for (const role of ['MENTOR', 'CUSTOMER_MENTOR'] as const) {
    it(`shows the ${role} the thread with no composer, even while the chat's own read still says it is open`, { timeout: 20_000 }, async () => {
      fakeBackend(signedInUser, {
        ...inEveryJob(role),
        'GET /api/v1/mentor/jobs/j1': () => json({ ...mentorJob, state: 'CANCELLED' }),
        // What a cancellation made on this very page leaves in the cache until the chat is read again.
        'GET /api/v1/jobs/j1/crew-chat': () => json(crewChat()),
        'GET /api/v1/crew-chats/cc1/messages': () => json({ items: [message()], hasOlder: false }),
      })
      renderAt('/cong-viec/j1/trao-doi-nhom')

      expect(await screen.findByText('Vy viết giúp anh ghi chú cài đặt cho chị Lan nhé')).toBeInTheDocument()
      expect(screen.getByText('Công việc đã kết thúc. Cuộc trò chuyện chỉ còn để xem.')).toBeInTheDocument()
      expect(screen.queryByRole('textbox', { name: 'Tin nhắn' })).toBeNull()
      expect(screen.getByRole('link', { name: /Trao đổi nhóm/, current: 'page' })).toBeInTheDocument()
    })
  }
})
