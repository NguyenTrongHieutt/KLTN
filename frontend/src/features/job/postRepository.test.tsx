import { render, screen, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { routes } from '@/app/routes'
import { fakeBackend, json, signedInUser } from '@/test/fakeBackend'

function renderAt(path: string) {
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

const summary = {
  id: 'j1',
  title: 'Sửa lỗi mất đơn hàng',
  productName: 'Shop Gốm Bát Tràng',
  jobTypes: ['BUG_FIX'],
  skills: ['React'],
  openedAt: '2026-10-15T03:00:00Z',
  phase: 'FINDING_MENTOR',
  need: 'MENTOR',
  customerKind: 'INDIVIDUAL',
  customerJoinedAt: '2026-07-14T03:00:00Z',
}

const post = {
  id: 'j1',
  productId: 'p1',
  phase: 'FINDING_MENTOR',
  need: 'MENTOR',
  title: 'Sửa lỗi mất đơn hàng',
  productName: 'Shop Gốm Bát Tràng',
  productDescription: 'Cửa hàng gốm bán online.',
  productTools: ['LOVABLE'],
  problem: 'Khách đặt nhưng đơn không hiện.',
  expected: 'Mỗi đơn hiện ngay trong danh sách.',
  jobTypes: ['BUG_FIX'],
  skills: [],
  openedAt: '2026-10-15T03:00:00Z',
  lapsesAt: '2026-10-29T03:00:00Z',
  wantedObjects: [],
  screenshots: [],
}

const page = (items: unknown[]) => json({ items, page: 0, size: 20, total: items.length })

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('"Có kho GitHub" on a Job Post and its card (R85, frames MEN-3-co-kho-github, MEN-3-khong-kho-github)', () => {
  it('shows "Có kho GitHub" with the languages on a card of "Tìm việc", never a repository name', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts': () =>
        page([
          { ...summary, repository: { languages: ['TypeScript', 'CSS'] } },
          { ...summary, id: 'j2', title: 'Thêm trang liên hệ' },
        ]),
      'GET /api/v1/mentor/customer-ratings': () => json([]),
      'GET /api/v1/catalog': () => json({ categories: [] }),
    })
    renderAt('/tim-viec')

    const linked = (await screen.findByRole('link', { name: 'Sửa lỗi mất đơn hàng' })).closest('li') as HTMLElement
    expect(within(linked).getByText('Có kho GitHub')).toBeInTheDocument()
    expect(within(linked).getByText('· TypeScript, CSS')).toBeInTheDocument()
    const bare = screen.getByRole('link', { name: 'Thêm trang liên hệ' }).closest('li') as HTMLElement
    expect(within(bare).queryByText(/kho GitHub/)).toBeNull()
  })

  it('shows "Có kho GitHub" with the languages as a list on the Job Post', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts/j1': () => json({ ...post, repository: { languages: ['TypeScript', 'Java'] } }),
      'GET /api/v1/mentor/job-posts/j1/customer-rating': () => json({ count: 0 }),
      'GET /api/v1/mentor/capacity': () => json({ activeJobs: 0, jobLimit: 3, reasons: [] }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: post.title })).toBeInTheDocument()
    expect(screen.getByText('Có kho GitHub')).toBeInTheDocument()
    const languages = screen.getByRole('list', { name: 'Ngôn ngữ của repo' })
    expect(within(languages).getAllByRole('listitem').map((item) => item.textContent)).toEqual(['TypeScript', 'Java'])
  })

  it('says nothing about a repository on a Job Post with none', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts/j1': () => json(post),
      'GET /api/v1/mentor/job-posts/j1/customer-rating': () => json({ count: 0 }),
      'GET /api/v1/mentor/capacity': () => json({ activeJobs: 0, jobLimit: 3, reasons: [] }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: post.title })).toBeInTheDocument()
    expect(screen.queryByText(/kho GitHub/)).toBeNull()
    expect(screen.queryByText(/repo/i)).toBeNull()
  })

  it('says only that a repository is linked when GitHub gave no language', { timeout: 20_000 }, async () => {
    fakeBackend(signedInUser, {
      'GET /api/v1/mentor/job-posts/j1': () => json({ ...post, repository: { languages: [] } }),
      'GET /api/v1/mentor/job-posts/j1/customer-rating': () => json({ count: 0 }),
      'GET /api/v1/mentor/capacity': () => json({ activeJobs: 0, jobLimit: 3, reasons: [] }),
    })
    renderAt('/tim-viec/j1')

    expect(await screen.findByText('Có kho GitHub')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Ngôn ngữ của repo' })).toBeNull()
  })
})
