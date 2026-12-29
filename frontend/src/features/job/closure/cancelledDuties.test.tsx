import { render, screen } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '@/app/queryClient'
import { Toaster } from '@/components/Toaster'
import { fakeBackend, inEveryJob, json, signedInUser } from '@/test/fakeBackend'
import { ClosureSection } from './ClosureSection'

function renderSection(cancelled: boolean) {
  const router = createMemoryRouter(
    [{ path: '/cong-viec/:jobId', element: <ClosureSection jobId="j1" cancelled={cancelled} /> }],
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

/** The reads of a Job cancelled after code was accepted: no closure view, and a download that still stands. */
function cancelledWithCode() {
  return {
    ...inEveryJob('CUSTOMER'),
    'GET /api/v1/boards/j1/cancellation': () => json({ version: 12 }),
    'GET /api/v1/jobs/j1/final-merge': () =>
      json({
        id: 'a1',
        status: 'ENDED',
        endReason: 'CANCELLED',
        repository: 'quan-may/so-dat-ban',
        deadlineAt: null,
        audience: 'CUSTOMER',
        productId: 'pr1',
        choice: {
          deadlineAt: null,
          near: false,
          finalMerge: false,
          selfDownload: true,
          download: true,
          intermediaryUrl: null,
          deletionAt: '2026-12-10T03:00:00Z',
        },
      }),
  }
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('JOB-1, the closing duties of a Cancelled Job (FR-37, FR-66)', () => {
  it('still offers the Customer the code of a Job cancelled after work was accepted', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, cancelledWithCode())
    renderSection(true)

    expect(await screen.findByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 2, name: 'Sau khi công việc bị hủy' })).toBeInTheDocument()
  })

  it('draws nothing for a Job that is not Cancelled when its closure read answers not-found', { timeout: 15_000 }, async () => {
    const requests = fakeBackend(signedInUser, cancelledWithCode())
    renderSection(false)

    // The closure read has answered (not-found) once the data-deletion read beside it was sent.
    await vi.waitFor(() => expect(requests.some((request) => request.url.includes('/closure'))).toBe(true))
    expect(screen.queryByRole('button', { name: 'Tải mã về máy' })).toBeNull()
    expect(requests.some((request) => request.url.includes('/final-merge'))).toBe(false)
  })
})
