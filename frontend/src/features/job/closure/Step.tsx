import { CircleCheck, Circle } from 'lucide-react'
import { t } from '@/i18n/t'

/** One step of the closing, done or pending: the closure section's own steps and the Mentor's revocation steps. */
export function Step({ done, text }: { done: boolean; text: string }) {
  return (
    <li className="flex items-start gap-2">
      {done ? (
        <CircleCheck aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-success" />
      ) : (
        <Circle aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-muted-foreground" />
      )}
      <span className="min-w-0 grow wrap-anywhere">{text}</span>
      <span className="shrink-0 text-caption whitespace-nowrap text-muted-foreground">
        {t(done ? 'screen.closure.stepDone' : 'screen.closure.stepPending')}
      </span>
    </li>
  )
}
