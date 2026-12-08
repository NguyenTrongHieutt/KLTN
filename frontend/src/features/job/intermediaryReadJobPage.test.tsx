import { render, screen, waitFor } from '@testing-library/react'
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
}

const job = (state: string) => ({
  id: 'j1',
  productId: 'pr1',
  productName: 'Sổ đặt bàn Quán Mây',
  state,
  title: 'Sửa lỗi đặt bàn',
  jobTypes: ['BUG_FIX'],
  skills: [],
  screenshots: [],
  createdAt: '2026-10-12T03:00:00Z',
  updatedAt: '2026-10-18T03:00:00Z',
  version: 12,
  agreementShared: true,
  agreementConfirmed: true,
  canCancelSelection: false,
})

const setup = (jobState: string, intermediaryRead: unknown) => ({
  jobId: 'j1',
  jobState,
  viewer: 'CUSTOMER',
  assessment: false,
  productId: 'pr1',
  status: jobState === 'STARTING' ? 'RUNNING' : 'DONE',
  steps: ['CHECK', 'CONFIRM', 'REPOSITORIES', 'COPY', 'INVITE', 'VERIFY'].map((key) => ({ key, state: 'PENDING' })),
  canRetry: false,
  people: [],
  intermediaryRead,
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('"Xem mã trên GitHub" on JOB-1 (Story 26.6, UX-DR147)', () => {
  it.each(['CUSTOMER', 'CUSTOMER_MENTOR'] as const)('is on the Starting Job page of the %s, below the step tracker', async (role) => {
    fakeBackend(signedInUser, {
      ...inEveryJob(role),
      'GET /api/v1/jobs/j1': () => json(job('STARTING')),
      'GET /api/v1/jobs/j1/setup': () => json(setup('STARTING', { on: true, canChange: true })),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('switch', { name: 'Xem mã trên GitHub' })).toBeChecked()
    expect(screen.getByRole('heading', { name: 'Chuẩn bị repo' })).toBeInTheDocument()
  })

  it.each(['CUSTOMER', 'CUSTOMER_MENTOR'] as const)('stays on the page of an Active Job for the %s', async (role) => {
    fakeBackend(signedInUser, {
      ...inEveryJob(role),
      'GET /api/v1/jobs/j1': () => json(job('ACTIVE')),
      'GET /api/v1/jobs/j1/setup': () => json(setup('ACTIVE', { on: false, canChange: true })),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('switch', { name: 'Xem mã trên GitHub' })).not.toBeChecked()
  })

  it('has no switch on a Job without repositories (no Setup), or where the Setup gives none', async () => {
    const seen = fakeBackend(signedInUser, {
      ...inEveryJob('CUSTOMER'),
      'GET /api/v1/jobs/j1': () => json(job('ACTIVE')),
      'GET /api/v1/jobs/j1/setup': () => json({ status: 404, code: 'NOT_FOUND' }, 404),
    })
    renderAt('/cong-viec/j1')

    expect(await screen.findByRole('heading', { level: 1, name: 'Sửa lỗi đặt bàn' })).toBeInTheDocument()
    // The Setup was asked for and refused before the page is judged to have no switch.
    await waitFor(() => expect(seen.some((request) => request.url.endsWith('/api/v1/jobs/j1/setup'))).toBe(true))
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(screen.queryByRole('switch')).not.toBeInTheDocument()
  })
})
