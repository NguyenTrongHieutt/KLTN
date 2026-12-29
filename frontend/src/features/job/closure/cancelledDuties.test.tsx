import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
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
    const client = renderSection(false)

    // The closure read has answered not-found, and the section has had the time to draw what it would.
    await waitFor(() => expect(client.getQueryState(['closure', 'j1'])?.status).toBe('error'))
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 50))
    })
    expect(screen.queryByRole('heading', { name: 'Sau khi công việc bị hủy' })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Tải mã về máy' })).toBeNull()
    expect(requests.some((request) => request.url.includes('/final-merge'))).toBe(false)
  })

  /** The page was open when the Job was cancelled: the closure view it holds is from before, and is not shown. */
  it('shows the duties, not a closure view kept from before the cancellation', { timeout: 15_000 }, async () => {
    fakeBackend(signedInUser, {
      ...cancelledWithCode(),
      'GET /api/v1/boards/j1/closure': () =>
        json({ selfMentored: false, jobId: 'j1', state: 'ACTIVE', version: 11, audience: 'CUSTOMER', canPropose: true, steps: [] }),
    })
    const client = renderSection(true)

    expect(await screen.findByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
    await waitFor(() => expect(client.getQueryState(['closure', 'j1'])?.status).toBe('success'))
    expect(screen.queryByRole('button', { name: 'Đề nghị kết thúc công việc' })).toBeNull()
  })

  it('says so, with a way to try again, when the read the download hangs on fails', { timeout: 15_000 }, async () => {
    const user = userEvent.setup()
    let fails = true
    let answer = () => {}
    const second = new Promise<void>((resolve) => {
      answer = resolve
    })
    fakeBackend(signedInUser, {
      ...cancelledWithCode(),
      'GET /api/v1/boards/j1/cancellation': () =>
        fails ? json({ status: 500, code: 'INTERNAL_ERROR' }, 500) : second.then(() => json({ version: 12 })),
    })
    renderSection(true)

    const retry = await screen.findByRole('button', { name: 'Thử lại' })
    expect(screen.queryByRole('button', { name: 'Tải mã về máy' })).toBeNull()
    fails = false
    await user.click(retry)
    // While the retry runs the card holds its place: it has no other part to show for this Customer.
    expect(screen.getByRole('heading', { level: 2, name: 'Sau khi công việc bị hủy' })).toBeInTheDocument()
    answer()
    expect(await screen.findByRole('button', { name: 'Tải mã về máy' })).toBeInTheDocument()
  })
})
