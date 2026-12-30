import { Check } from 'lucide-react'
import { t, type MessageKey } from '@/i18n/t'
import { cn } from '@/lib/utils'
import type { Job } from './jobApi'
import { currentStage, STAGES } from './stages'

/**
 * The 7-stage strip under a Job's title: done stages checked, the current one marked, later ones hollow. From 768 px
 * every stage shows its name; on phones, and everywhere when `compact` (the Tổng quan list), the strip is seven
 * segments under one line naming the current stage. A compact strip often sits inside a link (a Job tile), so there the
 * line alone is read and the seven stages stay out of the link's name.
 */
export function StageStrip({
  state,
  compact = false,
  handoverWaiting,
}: {
  state: Job['state']
  compact?: boolean
  /** A Milestone is handed over and waits for the Customer. */
  handoverWaiting?: boolean
}) {
  const current = currentStage(state, handoverWaiting)
  if (current === undefined) {
    return null
  }
  const name = (stage: number) => t(`screen.public.landing.stages.${stage}` as MessageKey)
  const summary =
    current > STAGES.length
      ? t('screen.job.stages.done')
      : t('screen.job.stages.current', { n: current, total: STAGES.length, name: name(current) })
  return (
    <div
      role={compact ? undefined : 'group'}
      aria-label={compact ? undefined : t('screen.job.stages.label')}
      className="flex flex-col gap-2"
    >
      <p className={cn('text-caption text-muted-foreground', !compact && 'md:hidden')}>{summary}</p>
      <ol aria-hidden={compact || undefined} className="flex gap-1 md:gap-0">
        {STAGES.map((stage) => {
          const done = stage < current
          const now = stage === current
          return (
            <li key={stage} aria-current={now ? 'step' : undefined} className="flex min-w-0 flex-1 flex-col gap-1.5">
              <span
                aria-hidden="true"
                className={cn('h-1 rounded-full', !compact && 'md:hidden', done ? 'bg-success' : now ? 'bg-primary' : 'bg-border-strong')}
              />
              <span aria-hidden="true" className={cn('hidden items-center', !compact && 'md:flex')}>
                <span
                  className={cn(
                    'flex size-6 shrink-0 items-center justify-center rounded-full border text-caption font-semibold',
                    done && 'border-success bg-success text-success-foreground',
                    now && 'border-primary bg-primary text-primary-foreground',
                    !done && !now && 'border-border-strong bg-card text-muted-foreground',
                  )}
                >
                  {done ? <Check className="size-3.5" strokeWidth={3} /> : stage}
                </span>
                {stage < STAGES.length && (
                  <span className={cn('mx-1.5 h-px grow', done ? 'bg-success' : 'bg-border-strong')} />
                )}
              </span>
              <span
                aria-hidden="true"
                className={cn(
                  'hidden pr-3 text-caption leading-snug',
                  !compact && 'md:block',
                  now ? 'font-semibold text-foreground' : done ? 'text-foreground' : 'text-muted-foreground',
                )}
              >
                {name(stage)}
              </span>
              <span className="sr-only">
                {t(done ? 'screen.job.stages.srDone' : now ? 'screen.job.stages.srNow' : 'screen.job.stages.srLater', {
                  n: stage,
                  name: name(stage),
                })}
              </span>
            </li>
          )
        })}
      </ol>
    </div>
  )
}
