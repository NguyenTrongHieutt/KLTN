import { TriangleAlert } from 'lucide-react'
import type { components } from '@/api/schema'
import { TermHint } from '@/components/TermHint'
import { t, type MessageKey } from '@/i18n/t'
import { cn } from '@/lib/utils'

type SensitiveChange = components['schemas']['SensitiveChangeView']

/**
 * The Sensitive change list (FR-32, FR-37, SG-19, UX-DR35): each changed file that can run code on the
 * Customer's systems, its path in mono and one plain explanation of its kind, or a line saying there is
 * none. The handover form previews it; the Delivery Report and the Final Merge show it. `level` is the
 * heading's level where it sits. The server lists up to 300 files, so a long list scrolls in its own box, which
 * takes focus so that a keyboard can scroll it.
 */
export function SensitiveChangeList({
  changes,
  headingId,
  level = 3,
}: {
  changes: SensitiveChange[]
  headingId: string
  level?: 3 | 4
}) {
  const Heading = level === 4 ? 'h4' : 'h3'
  const long = changes.length > 8
  return (
    <section aria-labelledby={headingId} className="flex flex-col gap-2">
      <Heading id={headingId} className={level === 4 ? 'text-label font-semibold' : 'text-h3'}>
        <TermHint term="sensitiveChange" />
      </Heading>
      {changes.length === 0 ? (
        <p className="text-body-sm text-muted-foreground">{t('screen.handover.code.sensitiveNone')}</p>
      ) : (
        <ul
          aria-labelledby={headingId}
          tabIndex={long ? 0 : undefined}
          className={cn(
            'divide-y divide-border rounded-md border border-border bg-card',
            long && 'max-h-96 overflow-y-auto focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring',
          )}
        >
          {changes.map((change) => (
            <li key={change.path} className="flex gap-2 p-3 text-body-sm">
              <TriangleAlert aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-warning" />
              <span className="flex min-w-0 flex-col gap-0.5">
                <code className="font-mono text-caption break-all">{change.path}</code>
                <span>{t(`screen.handover.code.kind${change.kind}` as MessageKey)}</span>
              </span>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}
