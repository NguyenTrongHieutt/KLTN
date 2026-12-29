import type { ComponentProps } from 'react'
import { cn } from '@/lib/utils'

/**
 * An on/off control drawn as a switch: a native checkbox with the `switch` role, so it keeps the label, the keyboard and
 * the disabled behaviour of one. It only says which side is on; whether flipping it saves anything is the form's choice.
 */
export function Switch({ className, ...props }: Omit<ComponentProps<'input'>, 'type' | 'role'>) {
  return (
    <span className={cn('relative inline-flex h-6 w-11 shrink-0', className)}>
      <input
        type="checkbox"
        role="switch"
        className="peer size-full cursor-pointer appearance-none rounded-full bg-border-strong transition-colors checked:bg-primary disabled:cursor-not-allowed disabled:opacity-50 motion-reduce:transition-none"
        {...props}
      />
      <span
        aria-hidden="true"
        className="pointer-events-none absolute top-0.5 left-0.5 size-5 rounded-full bg-card shadow-sm transition-transform peer-checked:translate-x-5 peer-disabled:opacity-50 motion-reduce:transition-none"
      />
    </span>
  )
}
