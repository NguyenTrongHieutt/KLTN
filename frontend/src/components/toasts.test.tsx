import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { Toaster } from './Toaster'
import { useToasts } from './toasts'

function Form({ name }: { name: string }) {
  const toasts = useToasts()
  return (
    <>
      <button type="button" onClick={() => toasts.error(`${name} hỏng`)}>
        {name} lỗi
      </button>
      <button type="button" onClick={() => toasts.success(`${name} xong`)}>
        {name} được
      </button>
      <button type="button" onClick={() => toasts.success(`${name} đã chép`, { keepErrors: true })}>
        {name} chép
      </button>
    </>
  )
}

function show() {
  render(
    <Toaster>
      <Form name="Một" />
      <Form name="Hai" />
    </Toaster>,
  )
}

/** A toast's title; Base UI also keeps a copy of an error for screen readers, which is not the toast. */
const toast = (title: string) =>
  screen.queryAllByText(title).filter((element) => element.closest('[data-toast-item]') !== null)

describe('toasts (UX-DR43)', () => {
  it('keeps an error until the same caller succeeds, and then closes it', async () => {
    const user = userEvent.setup()
    show()

    await user.click(screen.getByRole('button', { name: 'Một lỗi' }))
    await waitFor(() => expect(toast('Một hỏng')).toHaveLength(1))

    await user.click(screen.getByRole('button', { name: 'Một được' }))
    await waitFor(() => expect(toast('Một xong')).toHaveLength(1))
    await waitFor(() => expect(toast('Một hỏng')).toHaveLength(0))
  })

  it('keeps the error when the success is no retry of what failed', async () => {
    const user = userEvent.setup()
    show()

    await user.click(screen.getByRole('button', { name: 'Một lỗi' }))
    await waitFor(() => expect(toast('Một hỏng')).toHaveLength(1))

    await user.click(screen.getByRole('button', { name: 'Một chép' }))
    await waitFor(() => expect(toast('Một đã chép')).toHaveLength(1))
    expect(toast('Một hỏng')).toHaveLength(1)
  })

  it("leaves another caller's error alone", async () => {
    const user = userEvent.setup()
    show()

    await user.click(screen.getByRole('button', { name: 'Một lỗi' }))
    await waitFor(() => expect(toast('Một hỏng')).toHaveLength(1))

    await user.click(screen.getByRole('button', { name: 'Hai được' }))
    await waitFor(() => expect(toast('Hai xong')).toHaveLength(1))
    expect(toast('Một hỏng')).toHaveLength(1)
  })
})
